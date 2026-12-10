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
    private val expireAfter: AgeLimit = AgeLimit.NONE,
    private val staleAfter: AgeLimit = AgeLimit.NONE
) : FlagsRepository {
    private data class FlagsState(
        val context: EvaluationContext,
        val flags: Map<String, PrecomputedFlag>,
        val obfuscation: FlagKeyObfuscation?,
        val observeFullEvaluationData: Boolean,
        val receivedElapsedMs: Long,
        val retired: Boolean = false,
        val hasAcceptedConfiguration: Boolean = true,
        val isTombstone: Boolean = false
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
            retired = true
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
        // A tombstone holds no flags, so it has no age to expire.
        val expired = state != null && !state.isTombstone && expireAfter.isPast(state.receivedElapsedMs)
        if (expired) atomicState.compareAndSet(state, state.retire())
        return state.takeUnless { expired }
    }

    @Suppress("UnsafeThirdPartyFunctionCall") // CountDownLatch rejects negative counts; 1 is valid.
    private val persistenceLoadedLatch = CountDownLatch(1)

    override val firstFlags = FirstFlagsLatch()
    override val cachedFlagsLoaded = FirstFlagsLatch()

    @Volatile
    private var cachedFlagsListener: (() -> Unit)? = null

    private val persistenceManager = FlagsPersistenceManager(
        dataStore = dataStore,
        instanceName = instanceName,
        flagSelection = flagSelection,
        internalLogger = internalLogger,
        experimentationOptOutMode = experimentationOptOutMode
    ) { loadedState ->
        // State fetched with a different selection holds a different set of flags. With an age limit, flags without a
        // valid request time are not loaded.
        val persistedState = loadedState?.takeIf {
            it.flagSelection == flagSelection &&
                (it.lastUpdateTimestamp > 0L || !(expireAfter.hasLimit || staleAfter.hasLimit))
        }
        // Flags retired by expireAfter keep the slot closed, so a late load cannot serve the old cache.
        val cachedState = try {
            persistedState?.let {
                FlagsState(
                    it.evaluationContext,
                    it.flags.mapValues { (_, flag) ->
                        flag.copy(
                            reason = ResolutionReason.CACHED.name,
                            observeFullEvaluationData = it.observeFullEvaluationData
                        )
                    },
                    it.obfuscation,
                    it.observeFullEvaluationData,
                    expireAfter.receivedAt(
                        it.lastUpdateTimestamp,
                        featureSdkCore.timeProvider.getDeviceTimestampMillis()
                    )
                ).let { state ->
                    // Cached flags already past expireAfter are not installed: the slot is retired instead.
                    val expired = expireAfter.isPast(state.receivedElapsedMs)
                    val installed = installPersistedState(if (expired) state.retire() else state)
                    state.takeIf { installed && !expired }
                }
            }
        } finally {
            persistenceLoadedLatch.countDown()
        }
        try {
            cachedFlagsLoaded.complete(emptyList())
        } finally {
            if (cachedState != null && persistedState != null) {
                publishFirstFlags(cachedState, persistedState.flags.keys)
            }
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
        requestTime: RequestTime?
    ): FlagsInstallation {
        val receivedElapsedMs = requestTime?.elapsedRealtimeMs ?: expireAfter.receivedNow()
        val newState = FlagsState(context, flags, obfuscation, observeFullEvaluationData, receivedElapsedMs)
        // A response whose request is already past expireAfter is neither cached nor announced.
        val expired = expireAfter.isPast(receivedElapsedMs)

        val previousState = atomicState.getAndSet(newState)
        // Expired flags, retired or not yet read, cannot hold back the announcement. The latch delivers once.
        val firstInstallation = previousState?.hasAcceptedConfiguration != true || previousState.retired ||
            (!previousState.isTombstone && expireAfter.isPast(previousState.receivedElapsedMs)) ||
            (previousState.obfuscation != null && !obfuscationSupported)
        persistenceLoadedLatch.countDown()

        return FlagsInstallation { onInstalled ->
            if (!expired) persistFlags(context, flags, obfuscation, observeFullEvaluationData, requestTime)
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
        requestTime: RequestTime?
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
                observeFullEvaluationData = observeFullEvaluationData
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
        val state = readableState?.takeUnless { it.isTombstone } ?: return null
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

    override fun retargetInvalidatedContext(context: EvaluationContext) {
        do {
            val currentState = atomicState.get() ?: return
            if (!currentState.isTombstone || currentState.context == context) return
            val retargetedState = currentState.copy(context = context)
        } while (!atomicState.compareAndSet(currentState, retargetedState))
    }

    override fun clearFlagsIfContextChanged(context: EvaluationContext) {
        // Expired flags are retired first. A retired state serves nothing and keeps late cache reads out, and its
        // context must stay readable as the expired context.
        currentState()
        do {
            val currentState = atomicState.get()
            if (currentState?.context == context || currentState?.retired == true) return
            // Reject late cache reads without accepting or persisting an empty configuration.
            val clearedState = FlagsState(
                context,
                emptyMap(),
                obfuscation = null,
                observeFullEvaluationData = false,
                receivedElapsedMs = expireAfter.receivedNow(),
                // Retired or expired flags count as not accepted, so the next installation announces first flags.
                hasAcceptedConfiguration = currentState?.hasAcceptedConfiguration == true &&
                    !currentState.retired &&
                    (currentState.isTombstone || !expireAfter.isPast(currentState.receivedElapsedMs)) &&
                    (currentState.obfuscation == null || obfuscationSupported),
                isTombstone = true
            )
        } while (!atomicState.compareAndSet(currentState, clearedState))
    }

    override fun getEvaluationContext(): EvaluationContext? {
        waitForPersistenceLoad()
        return readableState?.takeUnless { it.isTombstone }?.context
    }

    override fun hasConfiguration(): Boolean {
        waitForPersistenceLoad()
        return readableState?.isTombstone == false
    }

    override fun hasConfigurationForContext(context: EvaluationContext): Boolean =
        readableState?.let { it.context == context && !it.isTombstone } == true

    override fun getEvaluationSnapshot(key: String): FlagEvaluationSnapshot? {
        val state = readableState?.takeUnless { it.isTombstone } ?: return null
        // Flags past staleAfter are still served; their reason reports the age in place of the server reason.
        val flag = state[key]?.let { if (staleAfter.isPast(state.receivedElapsedMs)) it.asStale() else it }
        return FlagEvaluationSnapshot(flag, state.context, state.observeFullEvaluationData, state.telemetryTargetingKey)
    }

    override fun staleAfterRemainingMs(): Long? = atomicState.get()
        ?.takeUnless { it.retired || it.isTombstone }
        ?.let { staleAfter.remainingMs(it.receivedElapsedMs) }

    override fun isExpired(): Boolean = expiredContext() != null

    // currentState() retires expired flags first, so the read after it sees the retirement.
    override fun expiredContext(): EvaluationContext? =
        if (currentState() == null) atomicState.get()?.takeIf { it.retired }?.context else null

    override fun expireAfterRemainingMs(): Long? = atomicState.get()
        ?.takeUnless { it.retired || it.isTombstone }
        ?.let { expireAfter.remainingMs(it.receivedElapsedMs) }

    override fun waitForPersistenceLoad() {
        try {
            persistenceLoadedLatch.await(persistenceLoadTimeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            @Suppress("UnsafeThirdPartyFunctionCall") // Safe: self-interruption is always permitted
            Thread.currentThread().interrupt()
        }
    }

    private fun installPersistedState(persistedState: FlagsState): Boolean {
        do {
            val currentState = atomicState.get()
            if (currentState != null &&
                (!currentState.isTombstone || currentState.context != persistedState.context)
            ) {
                return false
            }
        } while (!atomicState.compareAndSet(currentState, persistedState))
        return true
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
