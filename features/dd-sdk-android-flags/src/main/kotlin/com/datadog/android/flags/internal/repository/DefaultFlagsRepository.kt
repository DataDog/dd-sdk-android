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
import com.datadog.android.flags.internal.model.DependencyFlagKeyEncryption
import com.datadog.android.flags.internal.model.FlagEvaluationSnapshot
import com.datadog.android.flags.internal.model.FlagKeyObfuscation
import com.datadog.android.flags.internal.model.PrecomputedDependencyEvaluation
import com.datadog.android.flags.internal.model.PrecomputedFlag
import com.datadog.android.flags.internal.model.PrecomputedFlagEvaluationError
import com.datadog.android.flags.internal.model.ResolvedDependencyEvaluation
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
        val flagEvaluationErrors: Map<String, PrecomputedFlagEvaluationError>,
        val obfuscation: FlagKeyObfuscation?,
        val observeFullEvaluationData: Boolean,
        val receivedElapsedMs: Long,
        val retired: Boolean = false
    ) {
        val telemetryTargetingKey = EvaluationTargetingKey.create(context.targetingKey, observeFullEvaluationData)
        private val resolvedDependencies =
            mutableMapOf<String, Pair<List<ResolvedDependencyEvaluation>, String?>>()

        private fun lookupKey(key: String): String? = obfuscation?.encode(key) ?: key.takeIf { obfuscation == null }

        operator fun get(key: String): PrecomputedFlag? = lookupKey(key)?.let { flags[it] }

        fun evaluationError(key: String): PrecomputedFlagEvaluationError? =
            lookupKey(key)?.let { flagEvaluationErrors[it] }

        @Suppress("ReturnCount") // Invalid graph references fail immediately with their specific reason.
        fun resolveDependencies(
            rootFlagKey: String,
            dependencies: List<PrecomputedDependencyEvaluation>,
            rootSucceeded: Boolean
        ): Pair<List<ResolvedDependencyEvaluation>, String?> {
            val resolved = mutableListOf<ResolvedDependencyEvaluation>()
            dependencies.forEach { dependency ->
                val plaintextKey = if (obfuscation == null) {
                    dependency.flagKey
                } else {
                    DependencyFlagKeyEncryption.decrypt(dependency.flagKey, rootFlagKey, obfuscation.salt)
                        ?: return emptyList<ResolvedDependencyEvaluation>() to "Invalid encrypted dependency flag key"
                }
                when (dependency) {
                    is PrecomputedDependencyEvaluation.Error -> {
                        if (rootSucceeded) {
                            return emptyList<ResolvedDependencyEvaluation>() to
                                "Successful root assignment contains a failed dependency evaluation"
                        }
                        resolved += ResolvedDependencyEvaluation(
                            flagKey = plaintextKey,
                            errorCode = dependency.errorCode,
                            errorMessage = dependency.errorMessage
                        )
                    }
                    is PrecomputedDependencyEvaluation.Success -> {
                        val lookupKey = lookupKey(plaintextKey)
                            ?: return emptyList<ResolvedDependencyEvaluation>() to "Invalid dependency flag key"
                        val flag = flags[lookupKey]
                        if (flag == null || flagEvaluationErrors.containsKey(lookupKey)) {
                            return emptyList<ResolvedDependencyEvaluation>() to
                                "Successful dependency evaluation is missing its top-level assignment"
                        }
                        resolved += ResolvedDependencyEvaluation(
                            flagKey = plaintextKey,
                            flag = flag,
                            isPresentInAssignment = dependency.isPresentInAssignment
                        )
                    }
                }
            }
            return resolved to null
        }

        @Suppress("UnsafeThirdPartyFunctionCall") // Monitor and map operations use trusted immutable state facts.
        fun resolveDependenciesCached(
            rootFlagKey: String,
            dependencies: List<PrecomputedDependencyEvaluation>,
            rootSucceeded: Boolean
        ): Pair<List<ResolvedDependencyEvaluation>, String?> {
            if (dependencies.isEmpty()) return emptyList<ResolvedDependencyEvaluation>() to null
            // A state contains at most one dependency trace for a configured root. Because this cache lives on the
            // immutable state object, its size is bounded by configured roots and replacement clears it naturally.
            return synchronized(resolvedDependencies) {
                resolvedDependencies[rootFlagKey] ?: resolveDependencies(
                    rootFlagKey,
                    dependencies,
                    rootSucceeded
                ).also { resolvedDependencies[rootFlagKey] = it }
            }
        }
        fun retire(): FlagsState = FlagsState(
            context,
            emptyMap(),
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
                    it.flagEvaluationErrors,
                    it.obfuscation,
                    it.observeFullEvaluationData,
                    expireAfter.receivedAt(
                        it.lastUpdateTimestamp,
                        featureSdkCore.timeProvider.getDeviceTimestampMillis()
                    )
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
            publishFirstFlags(cachedState, cachedState.flags.keys)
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
        flagEvaluationErrors: Map<String, PrecomputedFlagEvaluationError>,
        requestTime: RequestTime?
    ): FlagsInstallation {
        val receivedElapsedMs = requestTime?.elapsedRealtimeMs ?: expireAfter.receivedNow()
        val newState = FlagsState(
            context,
            flags,
            flagEvaluationErrors,
            obfuscation,
            observeFullEvaluationData,
            receivedElapsedMs
        )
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
                persistFlags(context, flags, flagEvaluationErrors, obfuscation, observeFullEvaluationData, requestTime)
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
        flagEvaluationErrors: Map<String, PrecomputedFlagEvaluationError>,
        obfuscation: FlagKeyObfuscation?,
        observeFullEvaluationData: Boolean,
        requestTime: RequestTime?
    ) {
        try {
            persistenceManager.saveFlagsState(
                context = context,
                flags = flags,
                flagEvaluationErrors = flagEvaluationErrors,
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
        val flag = state[key]
        val evaluationError = state.evaluationError(key)
        val dependencies = flag?.dependencyEvaluations ?: evaluationError?.dependencyEvaluations.orEmpty()
        val (resolvedDependencies, dependencyResolutionError) = state.resolveDependenciesCached(
            key,
            dependencies,
            rootSucceeded = flag != null
        )
        return FlagEvaluationSnapshot(
            flag = flag?.let { if (staleAfter.isPast(state.receivedElapsedMs)) it.asStale() else it },
            context = state.context,
            observeFullEvaluationData = state.observeFullEvaluationData,
            telemetryTargetingKey = state.telemetryTargetingKey,
            evaluationError = evaluationError,
            dependencyEvaluations = resolvedDependencies,
            dependencyResolutionError = dependencyResolutionError
        )
    }

    override fun staleAfterRemainingMs(): Long? =
        atomicState.get()?.takeUnless { it.retired }?.let { staleAfter.remainingMs(it.receivedElapsedMs) }

    override fun isExpired(): Boolean = expiredContext() != null

    // currentState() retires expired flags first, so the read after it sees the retirement.
    override fun expiredContext(): EvaluationContext? =
        if (currentState() == null) atomicState.get()?.takeIf { it.retired }?.context else null

    override fun expireAfterRemainingMs(): Long? =
        atomicState.get()?.takeUnless { it.retired }?.let { expireAfter.remainingMs(it.receivedElapsedMs) }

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
