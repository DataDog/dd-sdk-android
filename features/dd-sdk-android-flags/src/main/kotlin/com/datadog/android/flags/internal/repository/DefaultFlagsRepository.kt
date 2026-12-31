/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.repository

import com.datadog.android.api.InternalLogger
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.api.storage.datastore.DataStoreHandler
import com.datadog.android.api.storage.datastore.DataStoreWriteCallback
import com.datadog.android.core.InternalSdkCore
import com.datadog.android.flags.ExperimentationOptOutMode
import com.datadog.android.flags.internal.aggregation.EvaluationTargetingKey
import com.datadog.android.flags.internal.model.FlagEvaluationSnapshot
import com.datadog.android.flags.internal.model.FlagKeyObfuscation
import com.datadog.android.flags.internal.model.PrecomputedFlag
import com.datadog.android.flags.internal.persistence.FlagsPersistenceManager
import com.datadog.android.flags.internal.selection.CanonicalFlagSelection
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.model.ResolutionReason
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal class DefaultFlagsRepository(
    private val featureSdkCore: FeatureSdkCore,
    instanceName: String,
    dataStore: DataStoreHandler,
    flagSelection: CanonicalFlagSelection?,
    private val internalLogger: InternalLogger = featureSdkCore.internalLogger,
    private val persistenceLoadTimeoutMs: Long = PERSISTENCE_LOAD_TIMEOUT_MS,
    private val deliverFirstFlags: (Runnable) -> Unit = Runnable::run,
    experimentationOptOutMode: ExperimentationOptOutMode = ExperimentationOptOutMode.DISABLED,
    responseSigningCacheScope: String? = null,
    observeSigning: Boolean = false,
    private val expireAfter: AgeLimit = AgeLimit.NONE,
    private val staleAfter: AgeLimit = AgeLimit.NONE,
    backendScope: () -> String? = { null }
) : FlagsRepository {
    private data class FlagsState(
        val context: EvaluationContext,
        val flags: Map<String, PrecomputedFlag>,
        val obfuscation: FlagKeyObfuscation?,
        val observeFullEvaluationData: Boolean,
        val receivedElapsedMs: Long,
        val retired: Boolean = false,
        // The device time of the request for the flags; 0 or less is unknown.
        val requestTimestampMs: Long = 0L,
        // The elapsed time of the request, for flags received in this process; null for flags from the local cache.
        val requestElapsedMs: Long? = null,
        // Flags received with an assignment token never replace a request.
        val reuseExcluded: Boolean = true,
        // The backend configuration that fetched the flags (see BackendScope); null when unknown.
        val backendScope: String? = null
    ) {
        val telemetryTargetingKey = EvaluationTargetingKey.create(context.targetingKey, observeFullEvaluationData)

        operator fun get(key: String): PrecomputedFlag? =
            if (obfuscation == null) flags[key] else obfuscation.encode(key)?.let { flags[it] }

        fun retire(): FlagsState = FlagsState(
            context,
            emptyMap(),
            null,
            observeFullEvaluationData,
            Long.MIN_VALUE,
            true
        )
    }

    // Holds the served flags, null before the first flags, or a retired state after expireAfter. A retired state keeps
    // only the context of its flags. One reference holds both the flags and the retirement, so an installation cannot
    // overwrite a concurrent retirement.
    private val atomicState = AtomicReference<FlagsState?>(null)
    private val obfuscationSupported = (featureSdkCore as? InternalSdkCore)?.source == "android"

    private val readableState: FlagsState?
        get() = currentState()?.takeIf { it.obfuscation == null || obfuscationSupported }

    // Flags past expireAfter stay retired: only a new installation serves flags again.
    private fun currentState(): FlagsState? {
        val state = atomicState.get()?.takeUnless { it.retired }
        val expired = state != null && expireAfter.isPast(state.receivedElapsedMs)
        if (expired) atomicState.compareAndSet(state, state.retire())
        return state.takeUnless { expired }
    }

    // The client token, the env and the flags endpoint do not change while the SDK core runs.
    private val currentBackendScope: String? by lazy { backendScope() }

    // An authorization rejection blocks reuse until new flags are installed, also for flags the local cache loads later.
    private val reuseBlockedByRejection = AtomicBoolean(false)

    @Suppress("UnsafeThirdPartyFunctionCall") // CountDownLatch rejects negative counts; 1 is valid.
    private val persistenceLoadedLatch = CountDownLatch(1)

    override val firstFlags = FirstFlagsLatch()

    @Volatile
    private var cachedFlagsListener: (() -> Unit)? = null

    private val persistenceManager = FlagsPersistenceManager(
        dataStore = dataStore,
        instanceName = instanceName,
        flagSelection = flagSelection,
        internalLogger = internalLogger,
        experimentationOptOutMode = experimentationOptOutMode,
        responseSigningCacheScope = responseSigningCacheScope,
        observeSigning = observeSigning
    ) { loadedState ->
        // State fetched with a different selection holds a different set of flags. With an age limit, flags without a
        // valid request time are not loaded. State of another signing cache scope is not loaded either.
        val persistedState = loadedState?.takeIf {
            it.flagSelection == flagSelection && it.responseSigningCacheScope == responseSigningCacheScope &&
                (it.lastUpdateTimestamp > 0L || !(expireAfter.hasLimit || staleAfter.hasLimit))
        }
        // Flags retired by expireAfter keep the slot closed, so a late load cannot serve the old cache.
        val cachedState = try {
            persistedState?.let {
                val cachedFlags = it.flags.mapValues { (_, flag) ->
                    flag.copy(
                        reason = ResolutionReason.CACHED.name,
                        observeFullEvaluationData = it.observeFullEvaluationData
                    )
                }
                // Read the clocks after the copy, so the time of the copy counts toward the age.
                val timeProvider = featureSdkCore.timeProvider
                val nowMs = timeProvider.getDeviceTimestampMillis()
                FlagsState(
                    it.evaluationContext,
                    cachedFlags,
                    it.obfuscation,
                    it.observeFullEvaluationData,
                    expireAfter.receivedAt(it.lastUpdateTimestamp, nowMs),
                    requestTimestampMs = it.lastUpdateTimestamp,
                    // The age at the load continues on the elapsed clock, so a device clock set back after the load
                    // does not make the cached flags younger.
                    requestElapsedMs = (nowMs - it.lastUpdateTimestamp)
                        .takeIf { ageMs -> it.lastUpdateTimestamp > 0L && ageMs >= 0L }
                        ?.let { ageMs -> timeProvider.getDeviceElapsedRealtimeMillis() - ageMs },
                    // Entries written before the marker can hold flags received with an assignment token.
                    reuseExcluded = it.assignmentAuthorized != false,
                    backendScope = it.backendScope
                ).let { state ->
                    // Cached flags already past expireAfter are not installed: the slot is retired instead.
                    val expired = expireAfter.isPast(state.receivedElapsedMs)
                    val installed = atomicState.compareAndSet(null, if (expired) state.retire() else state)
                    state.takeIf { installed && !expired }
                }
            }
        } finally {
            persistenceLoadedLatch.countDown()
        }
        if (cachedState != null && persistedState != null) {
            publishFirstFlags(cachedState, persistedState.flags.keys)
        }
        if (persistedState != null) cachedFlagsListener?.invoke()
    }

    override fun setCachedFlagsListener(listener: () -> Unit) {
        cachedFlagsListener = listener
    }

    override fun installFlagsAndContext(
        context: EvaluationContext,
        flags: Map<String, PrecomputedFlag>,
        obfuscation: FlagKeyObfuscation?,
        observeFullEvaluationData: Boolean,
        requestTime: RequestTime?,
        assignmentAuthorized: Boolean
    ): FlagsInstallation {
        val receivedElapsedMs = requestTime?.elapsedRealtimeMs ?: expireAfter.receivedNow()
        val timeProvider = featureSdkCore.timeProvider
        val newState = FlagsState(
            context,
            flags,
            obfuscation,
            observeFullEvaluationData,
            receivedElapsedMs,
            requestTimestampMs = requestTime?.deviceTimestampMs ?: timeProvider.getDeviceTimestampMillis(),
            requestElapsedMs = requestTime?.elapsedRealtimeMs ?: timeProvider.getDeviceElapsedRealtimeMillis(),
            reuseExcluded = assignmentAuthorized,
            backendScope = currentBackendScope
        )
        reuseBlockedByRejection.set(false)
        // A response whose request is already past expireAfter is neither cached nor announced.
        val expired = expireAfter.isPast(receivedElapsedMs)

        val previousState = atomicState.getAndSet(newState)
        // Expired flags, retired or not yet read, cannot hold back the announcement. The latch delivers once.
        val firstInstallation = previousState == null || previousState.retired ||
            expireAfter.isPast(previousState.receivedElapsedMs) ||
            (previousState.obfuscation != null && !obfuscationSupported)
        persistenceLoadedLatch.countDown()

        return FlagsInstallation { onInstalled ->
            if (!expired) {
                persistFlags(context, flags, obfuscation, observeFullEvaluationData, requestTime, assignmentAuthorized)
            }
            try {
                onInstalled()
            } finally {
                if (firstInstallation && !expired) publishFirstFlags(newState, flags.keys)
            }
        }
    }

    private fun persistFlags(
        context: EvaluationContext,
        flags: Map<String, PrecomputedFlag>,
        obfuscation: FlagKeyObfuscation?,
        observeFullEvaluationData: Boolean,
        requestTime: RequestTime?,
        assignmentAuthorized: Boolean
    ) {
        try {
            persistenceManager.saveFlagsState(
                context = context,
                flags = flags,
                // expireAfter counts the age of cached flags from the request.
                currentTimestamp = requestTime?.deviceTimestampMs
                    ?: featureSdkCore.timeProvider.getDeviceTimestampMillis(),
                callback = object : DataStoreWriteCallback {
                    override fun onSuccess() {
                    }

                    override fun onFailure() {
                        internalLogger.log(
                            target = InternalLogger.Target.MAINTAINER,
                            level = InternalLogger.Level.WARN,
                            messageBuilder = { ERROR_SAVING_FLAGS_STATE }
                        )
                    }
                },
                obfuscation = obfuscation,
                observeFullEvaluationData = observeFullEvaluationData,
                assignmentAuthorized = assignmentAuthorized,
                backendScope = currentBackendScope
            )
        } catch (
            // Storage submission failure must not abort an accepted installation.
            @Suppress("TooGenericExceptionCaught")
            exception: Exception
        ) {
            internalLogger.log(
                InternalLogger.Level.ERROR,
                listOf(InternalLogger.Target.MAINTAINER, InternalLogger.Target.TELEMETRY),
                { ERROR_SAVING_FLAGS_STATE },
                exception
            )
        }
    }

    override fun getAssignmentsSnapshot(): FlagsAssignmentsSnapshot? {
        val state = readableState ?: return null
        val flags = if (state.obfuscation == null) state.flags else emptyMap()
        val stale = staleAfter.isPast(state.receivedElapsedMs)
        return FlagsAssignmentsSnapshot(
            if (stale) {
                flags.mapValues { (_, flag) ->
                    flag.asStale()
                }
            } else {
                flags
            },
            state.context
        )
    }

    override fun getEvaluationContext(): EvaluationContext? {
        waitForPersistenceLoad()
        return readableState?.context
    }

    override fun hasConfiguration(): Boolean {
        waitForPersistenceLoad()
        return readableState != null
    }

    override fun hasConfigurationForContext(context: EvaluationContext): Boolean =
        readableState?.context == context

    override fun getEvaluationSnapshot(key: String): FlagEvaluationSnapshot? {
        val state = readableState ?: return null
        // Flags past staleAfter are still served; their reason reports the age in place of the server reason.
        val flag = state[key]?.let { if (staleAfter.isPast(state.receivedElapsedMs)) it.asStale() else it }
        return FlagEvaluationSnapshot(flag, state.context, state.observeFullEvaluationData, state.telemetryTargetingKey)
    }

    override fun staleAfterRemainingMs(): Long? =
        atomicState.get()?.takeUnless { it.retired }?.let { staleAfter.remainingMs(it.receivedElapsedMs) }

    override fun isExpired(): Boolean = expiredContext() != null

    // currentState() retires expired flags first, so the read after it sees the retirement.
    override fun expiredContext(): EvaluationContext? =
        if (currentState() == null) atomicState.get()?.takeIf { it.retired }?.context else null

    override fun expireAfterRemainingMs(): Long? =
        atomicState.get()?.takeUnless { it.retired }?.let { expireAfter.remainingMs(it.receivedElapsedMs) }

    override fun reusableFlags(context: EvaluationContext, refetchAfterMs: Long): FlagsReuse {
        val state = readableState?.takeIf { it.context == context }
        val ageMs = state?.let { requestAgeMs(it) }
        val reason = when {
            persistenceLoadedLatch.count > 0L -> FlagsReuse.Reason.CACHE_READ_TIMEOUT
            state == null -> FlagsReuse.Reason.NO_ELIGIBLE_CONFIGURATION
            // Flags from another client token, env or flags endpoint are not for this backend.
            state.backendScope == null || state.backendScope != currentBackendScope ->
                FlagsReuse.Reason.NO_ELIGIBLE_CONFIGURATION
            state.reuseExcluded || reuseBlockedByRejection.get() -> FlagsReuse.Reason.ASSIGNMENT_TOKEN
            ageMs == null -> FlagsReuse.Reason.NO_FETCH_TIME
            ageMs >= refetchAfterMs -> FlagsReuse.Reason.TOO_OLD
            expireAfter.isPast(state.receivedElapsedMs) || staleAfter.isPast(state.receivedElapsedMs) ->
                FlagsReuse.Reason.AGE_LIMIT
            else -> null
        }
        return if (reason == null && ageMs != null) {
            FlagsReuse.Hit(ageMs)
        } else {
            FlagsReuse.Miss(reason ?: FlagsReuse.Reason.NO_FETCH_TIME, ageMs)
        }
    }

    override fun excludeFromReuse() {
        reuseBlockedByRejection.set(true)
    }

    // The age counts on the device clock from the stored request time. A request time that is unknown or in the
    // future gives no age. For flags received in this process, a device clock set back does not make them younger.
    private fun requestAgeMs(state: FlagsState): Long? {
        val timeProvider = featureSdkCore.timeProvider
        val deviceAgeMs = (timeProvider.getDeviceTimestampMillis() - state.requestTimestampMs)
            .takeIf { state.requestTimestampMs > 0L && it >= 0L }
        val elapsedAgeMs = state.requestElapsedMs?.let { timeProvider.getDeviceElapsedRealtimeMillis() - it }
        return if (deviceAgeMs == null || elapsedAgeMs == null) deviceAgeMs else maxOf(deviceAgeMs, elapsedAgeMs)
    }

    override fun waitForPersistenceLoad() {
        try {
            persistenceLoadedLatch.await(persistenceLoadTimeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            @Suppress("UnsafeThirdPartyFunctionCall") // Safe: self-interruption is always permitted
            Thread.currentThread().interrupt()
        }
    }

    private fun publishFirstFlags(state: FlagsState, installedKeys: Collection<String>) {
        if (state.obfuscation == null || obfuscationSupported) {
            // Encoded responses cannot enumerate the original application keys.
            val keys = if (state.obfuscation == null) installedKeys else emptySet()
            firstFlags.complete(keys, deliverFirstFlags)
        }
    }

    private fun PrecomputedFlag.asStale(): PrecomputedFlag = copy(reason = ResolutionReason.STALE.name)

    companion object {
        const val ERROR_SAVING_FLAGS_STATE = "Failed to save flags state to persistent storage"
        private const val PERSISTENCE_LOAD_TIMEOUT_MS = 100L
    }
}
