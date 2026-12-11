/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.evaluation

import com.datadog.android.api.InternalLogger
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.core.InternalSdkCore
import com.datadog.android.core.internal.utils.executeSafe
import com.datadog.android.flags.EXPIRED_MESSAGE
import com.datadog.android.flags.EvaluationContextCallback
import com.datadog.android.flags.FlagsAssignmentAuthorizationException
import com.datadog.android.flags.FlagsContextSupersededException
import com.datadog.android.flags.FlagsExpiredException
import com.datadog.android.flags.FlagsInitializationTimeoutException
import com.datadog.android.flags.FlagsInvalidContextException
import com.datadog.android.flags.internal.FlagsStateManager
import com.datadog.android.flags.internal.diagnostics.UUIDv7Generator
import com.datadog.android.flags.internal.model.PrecomputedAssignments
import com.datadog.android.flags.internal.model.PrecomputedAssignmentsRequest.Diagnostics
import com.datadog.android.flags.internal.model.PrecomputedAssignmentsRequest.Fetch
import com.datadog.android.flags.internal.model.PrecomputedAssignmentsRequest.Sdk
import com.datadog.android.flags.internal.model.PrecomputedAssignmentsRequest.Trigger
import com.datadog.android.flags.internal.net.NetworkRequestFailedException
import com.datadog.android.flags.internal.net.PrecomputedAssignmentsReader
import com.datadog.android.flags.internal.net.PrecomputedAssignmentsResponse
import com.datadog.android.flags.internal.net.PrecomputedAssignmentsResult
import com.datadog.android.flags.internal.repository.FlagsRepository
import com.datadog.android.flags.internal.repository.RequestTime
import com.datadog.android.flags.internal.repository.net.PrecomputeMapper
import com.datadog.android.flags.internal.selection.logIgnoredFlagSelection
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.model.FlagsClientState
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

internal fun interface InitializationTimeoutScheduler {
    fun schedule(timeoutMs: Long, action: () -> Unit): () -> Unit
}

private data class InitializationResult(
    val callback: EvaluationContextCallback?,
    val cancelTimeout: (() -> Unit)? = null
)

private data class AcceptedTimeoutFallback(
    val request: ExperimentationOptOut.Request,
    val authorizationProtected: Boolean
)

private class InitializationCompletion(private var callback: EvaluationContextCallback?) {
    private val lock = Any()
    private var isPending = true
    private var cancelTimeout: (() -> Unit)? = null
    private var cancelTimeoutWhenArmed = false

    fun armTimeoutCancellation(cancellation: () -> Unit) {
        val cancelNow = synchronized(lock) {
            if (isPending) {
                cancelTimeout = cancellation
                false
            } else {
                cancelTimeoutWhenArmed
            }
        }
        if (cancelNow) cancellation()
    }

    fun take(shouldCancelTimeout: Boolean = true): InitializationResult? {
        val outcome = synchronized(lock) {
            if (!isPending) return null
            isPending = false
            val timeoutCancellation = cancelTimeout
            cancelTimeoutWhenArmed = shouldCancelTimeout && timeoutCancellation == null
            val outcome = callback to if (shouldCancelTimeout) timeoutCancellation else null
            callback = null
            cancelTimeout = null
            outcome
        }
        return InitializationResult(outcome.first, outcome.second)
    }
}

/**
 * Orchestrates evaluations for a given context and stores the results in the repository.
 *
 * This class coordinates between network operations, data transformation, and local storage
 * to provide atomic updates of flag evaluations. All operations are performed asynchronously
 * on a dedicated executor to avoid blocking the calling thread.
 *
 * @param sdkCore SDK core
 * @param executorService dedicated executor for background operations
 * @param internalLogger logger for debug and error messages
 * @param flagsRepository local storage for flag data and evaluation context
 * @param assignmentsReader handles reading assignments for the context.
 * @param precomputeMapper transforms network responses into internal flag format
 * @param flagStateManager channel for notifying state change listeners
 * @param initializationTimeoutMs optional maximum duration of the first context operation
 * @param initializationTimeoutScheduler schedules the first context timeout
 * @param experimentationOptOut validates contexts and prevents superseded installations
 * @param callbackExecutor delivers customer callbacks outside state delivery and network operations
 * @param assignmentAuthorization extracts assignment credentials and enforces subject isolation
 * @param expireAfterMs the maximum age of served flags from their request; null is no limit
 * @param ageCheckScheduler schedules the expireAfter and staleAfter checks of the served flags
 * @param staleAfterMs the age of served flags from their request after which they are stale; null is no limit
 */
// Each step of the fetch, install and completion lifecycle is a separate function, and the age limits share its lock.
@Suppress("TooManyFunctions", "LargeClass")
internal class EvaluationsManager(
    private val sdkCore: FeatureSdkCore,
    private val executorService: ExecutorService,
    private val internalLogger: InternalLogger,
    private val flagsRepository: FlagsRepository,
    private val assignmentsReader: PrecomputedAssignmentsReader,
    private val precomputeMapper: PrecomputeMapper,
    private val flagStateManager: FlagsStateManager,
    private val initializationTimeoutMs: Long?,
    private val initializationTimeoutScheduler: InitializationTimeoutScheduler,
    private val experimentationOptOut: ExperimentationOptOut,
    private val callbackExecutor: Executor = InlineExecutor,
    private val assignmentAuthorization: AssignmentAuthorization =
        AssignmentAuthorization(internalLogger, experimentationOptOut.stateLock),
    private val expireAfterMs: Long? = null,
    private val ageCheckScheduler: InitializationTimeoutScheduler = initializationTimeoutScheduler,
    private val staleAfterMs: Long? = null
) {
    private val instanceId = UUIDv7Generator.generate(sdkCore.timeProvider.getDeviceTimestampMillis()).toString()
    private val fetchSequence = AtomicLong(0)
    private val didStartInitialization = AtomicBoolean(false)
    private val initializationTerminalLock = experimentationOptOut.stateLock
    private val effects = EvaluationEffects(initializationTerminalLock, internalLogger)
    private var currentState: FlagsClientState = FlagsClientState.NotReady
    private var acceptedTimeoutFallback: AcceptedTimeoutFallback? = null
    private var cancelAgeCheck: (() -> Unit)? = null

    // Counts age timer scheduling calls, so that an older call cannot replace the timer of a newer one.
    private var ageCheckGeneration = 0L

    // Set when the Flags feature stops; the expireAfter timer and check then change no state.
    private var stopped = false

    // Set at the first Ready or Stale state. Before it, expired flags report the expiry only to their own context.
    private var servedFlags = false

    // Set when an expiry is published, cleared when new flags are installed: one expiry episode, one log.
    private var expiryPublished = false

    // Set when staleAfter is logged, cleared when new flags are installed: one stale episode, one log.
    private var staleLogged = false

    init {
        // The persisted flags can load after the state that serves them, so their timer starts at the load too.
        if (expireAfterMs != null || staleAfterMs != null) {
            flagsRepository.setCachedFlagsListener { onCachedFlagsLoaded() }
        }
    }

    internal var cacheRecovery: Pair<Long, ExperimentationOptOut.Request>? = null
        private set
    private var cacheReadCompleted = false

    init {
        flagsRepository.cachedFlagsLoaded.whenComplete {
            synchronized(initializationTerminalLock) {
                cacheReadCompleted = true
                val recovery = cacheRecovery
                cacheRecovery = null
                if (recovery == null) return@synchronized
                val error = currentState as? FlagsClientState.Error ?: return@synchronized
                val matches = flagsRepository.hasConfigurationForContext(recovery.second.context)
                val authoritative = checksRequestIdentity() || recovery.first == fetchSequence.get()
                if (matches && authoritative && currentState === error) {
                    ifCurrent(recovery.second) {
                        val authorization = recovery.second.assignmentAuthorization
                        val fallback = assignmentAuthorization.fallback(
                            authorization,
                            recovery.second.context,
                            experimentationOptOut.enabled
                        )
                        if (fallback.authorizationProtected) {
                            assignmentAuthorization.onAssignmentsAccepted(authorization)
                        }
                        cacheRecovery = null
                        currentState = FlagsClientState.Stale
                        servedFlags = true
                        effects.enqueue { flagStateManager.recoverFromError(error) }
                        effects.enqueue { scheduleAgeCheck() }
                    }
                }
            }
            effects.drain()
        }
    }

    /**
     * Processes a new evaluation context by fetching flags and storing atomically.
     *
     * This method asynchronously fetches precomputed flag evaluations for the given context
     * and atomically updates the context, flag data, and encoding descriptor in the repository. A failed or unreadable
     * response retains assignments only when their context matches the failed request. Disk caches remain unchanged.
     *
     * The operation is performed on the configured executor service and will not block the
     * calling thread. Errors are logged but do not propagate to the caller.
     *
     * @param context The evaluation context to process. Must be non-null and contain
     * a valid targeting key.
     * @param callback Optional callback invoked when the context is set and the flags have been fetched successfully or not.
     * @param onFetchFinished releases pending request state when the fetch ends, including rejected dispatch.
     */
    fun updateEvaluationsForContext(
        context: EvaluationContext,
        callback: EvaluationContextCallback? = null,
        onFetchFinished: () -> Unit = {}
    ) {
        updatePreparedEvaluations(prepare(context), callback, onFetchFinished)
    }

    internal fun prepare(context: EvaluationContext): ExperimentationOptOut.Request {
        return synchronized(initializationTerminalLock) {
            acceptedTimeoutFallback = null
            val authorization = assignmentAuthorization.prepare(context)
            experimentationOptOut.prepare(authorization.context, authorization, ::prepareRequest)
        }
    }

    // Called by prepare under the policy lock, before the request becomes current.
    fun prepareRequest(request: ExperimentationOptOut.Request) {
        cacheRecovery = null
        if (!request.invalid) flagsRepository.retargetInvalidatedContext(request.context)
    }

    fun updatePreparedEvaluations(
        request: ExperimentationOptOut.Request,
        callback: EvaluationContextCallback?,
        onFetchFinished: () -> Unit
    ) {
        if (request.invalid) {
            val error = FlagsInvalidContextException(ExperimentationOptOut.INVALID_CONTEXT_MESSAGE)
            synchronized(initializationTerminalLock) {
                ifCurrent(request) {
                    cacheRecovery = null
                    enqueueState(FlagsClientState.Error(error))
                }
                enqueueCompletion(InitializationResult(callback), error)
            }
            effects.drain()
            internalLogger.log(
                InternalLogger.Level.WARN,
                InternalLogger.Target.USER,
                { ExperimentationOptOut.INVALID_CONTEXT_MESSAGE }
            )
            onFetchFinished()
            return
        }
        fetchEvaluations(request, callback, onFetchFinished)
    }

    /**
     * Whether expired flags of [expiredContext] report the expiry: after a Ready or Stale state, or for their own
     * context. Before that, the client is not ready.
     */
    fun reportsExpiry(expiredContext: EvaluationContext): Boolean =
        synchronized(initializationTerminalLock) { reportsExpiryLocked(expiredContext) }

    private fun reportsExpiryLocked(expiredContext: EvaluationContext): Boolean =
        servedFlags || expiredContext == experimentationOptOut.currentValidRequest()?.context

    /** Read-time expireAfter and staleAfter check; the timer does it when no read happens. */
    fun checkAge() {
        if (!checkExpiry()) checkStale()
    }

    /** Cancels the age timer when the Flags feature stops; the client then changes no state. */
    fun stop() {
        val cancel = synchronized(initializationTerminalLock) {
            stopped = true
            cancelAgeCheck.also { cancelAgeCheck = null }
        }
        cancel?.invoke()
    }

    // True when the served flags are past expireAfter.
    private fun checkExpiry(): Boolean {
        if (expireAfterMs == null || !flagsRepository.isExpired()) return false
        val changed = synchronized(initializationTerminalLock) {
            // An installation can run between the first check and the lock, so check again under the lock.
            // While Reconciling, a cache retired before this process served flags reports only to its own context.
            val reconcilingExpired = currentState == FlagsClientState.Reconciling &&
                flagsRepository.expiredContext()?.let { reportsExpiryLocked(it) } == true
            // After the expiry is published, a new stalled request stays Reconciling.
            val serving = !stopped && flagsRepository.isExpired() && (
                currentState == FlagsClientState.Ready || currentState == FlagsClientState.Stale ||
                    (reconcilingExpired && !expiryPublished)
                )
            if (serving) enqueueState(FlagsClientState.Error(FlagsExpiredException()))
            serving
        }
        if (changed) effects.drain()
        return true
    }

    // Only a Ready client becomes Stale by age: a Stale client already reports it, and Reconciling stays.
    private fun checkStale() {
        if (!isStale()) return
        var changed = false
        val log = synchronized(initializationTerminalLock) {
            changed = !stopped && currentState == FlagsClientState.Ready && isStale()
            if (changed) enqueueState(FlagsClientState.Stale)
            // A Stale fallback changes no state at staleAfter, but its episode still gets the log.
            val log = !stopped && !staleLogged && isStale() && (changed || currentState == FlagsClientState.Stale)
            if (log) staleLogged = true
            log
        }
        if (changed) effects.drain()
        if (log) logStale()
    }

    private fun logExpired() {
        internalLogger.log(InternalLogger.Level.WARN, InternalLogger.Target.USER, { EXPIRED_MESSAGE })
    }

    private fun logStale() {
        internalLogger.log(InternalLogger.Level.INFO, InternalLogger.Target.USER, { STALE_MESSAGE })
    }

    @Suppress("LongMethod") // Keep diagnostics and opt-out checks with the fetch lifecycle.
    private fun fetchEvaluations(
        request: ExperimentationOptOut.Request,
        callback: EvaluationContextCallback?,
        onFetchFinished: () -> Unit
    ) {
        val context = request.context
        val sequence = synchronized(initializationTerminalLock) {
            fetchSequence.incrementAndGet().also {
                // A superseded request must not clear the recovery or retarget the invalidation of a newer request.
                ifCurrent(request) {
                    cacheRecovery = null
                    flagsRepository.retargetInvalidatedContext(context)
                }
            }
        }
        val diagnostics = Diagnostics(
            Sdk(instanceId),
            Fetch(sequence, if (sequence == 1L) Trigger.INITIALIZATION else Trigger.CONTEXT_CHANGE)
        )
        val cachedContext = AtomicReference<EvaluationContext?>()
        val initializationCompletion = startInitializationTimeout(request, sequence, callback, cachedContext) {
            ifCurrent(request) { enqueueState(FlagsClientState.Reconciling) }
            effects.drain()
        }
        if (initializationCompletion == null) {
            ifCurrent(request) { enqueueState(FlagsClientState.Reconciling) }
            effects.drain()
        }

        completionAwareExecutor(
            executorService,
            onFetchFinished
        ).executeSafe(FETCH_AND_STORE_OPERATION_NAME, internalLogger) {
            try {
                // Read on the fetch executor so unavailable core context still releases pending telemetry state.
                // withContext can silently skip its callback after shutdown or rejected dispatch.
                val datadogContext = if (sdkCore.getFeature(Feature.FLAGS_FEATURE_NAME) != null) {
                    (sdkCore as? InternalSdkCore)?.getDatadogContext(setOf(Feature.RUM_FEATURE_NAME))
                } else {
                    null
                }
                // The React Native bridge requires original flag names, which encoded data omits.
                val supportsObfuscation = datadogContext?.source == "android"
                internalLogger.log(
                    InternalLogger.Level.DEBUG,
                    InternalLogger.Target.MAINTAINER,
                    { "Processing evaluation context: ${context.targetingKey}" }
                )
                @Suppress("UnsafeThirdPartyFunctionCall") // AtomicReference accepts the repository's nullable snapshot.
                cachedContext.set(
                    if (flagsRepository.hasConfiguration()) flagsRepository.getEvaluationContext() else null
                )
                // expireAfter counts the age of the flags from the request, not from their installation.
                val requestTime = RequestTime(
                    sdkCore.timeProvider.getDeviceElapsedRealtimeMillis(),
                    sdkCore.timeProvider.getDeviceTimestampMillis()
                )
                val result = datadogContext?.let { datadogContext ->
                    val assignmentToken = request.assignmentAuthorization?.token
                    if (assignmentToken == null) {
                        assignmentsReader.readPrecomputedFlags(context, datadogContext, diagnostics)
                    } else {
                        assignmentsReader.readPrecomputedFlags(
                            context,
                            datadogContext,
                            diagnostics,
                            assignmentToken
                        )
                    }
                }
                when (result) {
                    is PrecomputedAssignmentsResponse -> {
                        val response = result
                        val assignments = mapAssignments(response, request, supportsObfuscation)
                        if (assignments != null) {
                            installFlags(
                                request,
                                assignments,
                                response.flagSelectionIgnoredReason,
                                initializationCompletion,
                                callback,
                                requestTime
                            )
                        } else {
                            handleRequestFailure(
                                request,
                                sequence,
                                initializationCompletion,
                                callback,
                                cachedContext.get(),
                                networkFailed = false,
                                authorizationRejected = false
                            )
                        }
                    }

                    PrecomputedAssignmentsResult.AuthorizationRejected -> handleRequestFailure(
                        request,
                        sequence,
                        initializationCompletion,
                        callback,
                        cachedContext.get(),
                        networkFailed = false,
                        authorizationRejected = true
                    )

                    null -> handleRequestFailure(
                        request,
                        sequence,
                        initializationCompletion,
                        callback,
                        cachedContext.get(),
                        networkFailed = true,
                        authorizationRejected = false
                    )
                }
            } finally {
                // Timeouts complete the public callback but do not stop this fetch.
                onFetchFinished()
            }
        }
    }

    private fun mapAssignments(
        response: PrecomputedAssignmentsResponse,
        request: ExperimentationOptOut.Request,
        supportsObfuscation: Boolean
    ): PrecomputedAssignments? {
        val experimentationOptOut = request.takeIf { it.optedOut }
        val assignments = if (request.assignmentAuthorization?.token == null) {
            precomputeMapper.map(response.body, experimentationOptOut)
        } else {
            precomputeMapper.map(response.body, experimentationOptOut, redactErrors = true)
        }
        return assignments?.takeIf { it.obfuscation == null || supportsObfuscation }
    }

    private fun handleRequestFailure(
        request: ExperimentationOptOut.Request,
        sequence: Long,
        initializationCompletion: InitializationCompletion?,
        callback: EvaluationContextCallback?,
        cachedContext: EvaluationContext?,
        networkFailed: Boolean,
        authorizationRejected: Boolean
    ) {
        val message = when {
            authorizationRejected -> AssignmentAuthorization.AUTHORIZATION_FAILED
            networkFailed -> NETWORK_REQUEST_FAILED_MESSAGE
            else -> INVALID_RESPONSE_MESSAGE
        }
        internalLogger.log(InternalLogger.Level.WARN, InternalLogger.Target.USER, { message })
        val throwable = if (authorizationRejected) {
            FlagsAssignmentAuthorizationException()
        } else {
            NetworkRequestFailedException(message)
        }
        synchronized(initializationTerminalLock) {
            val result = takeCompletion(initializationCompletion, callback)
            val current = ifCurrent(request) {
                val timeoutFallback = acceptedTimeoutFallback?.takeIf { it.request === request }
                if (timeoutFallback != null) acceptedTimeoutFallback = null
                if (authorizationRejected) {
                    assignmentAuthorization.onAuthorizationRejected(request.assignmentAuthorization)
                }
                // In default mode, a superseded failure must not change the newer request's isolation target.
                if (checksRequestIdentity() || sequence == fetchSequence.get()) {
                    applyRequestFailure(
                        request,
                        sequence,
                        cachedContext,
                        timeoutFallback,
                        throwable,
                        authorizationRejected
                    )
                }
                enqueueCompletion(result, throwable)
            }
            if (!current) {
                enqueueCompletion(result, FlagsContextSupersededException(SUPERSEDED_MESSAGE))
            }
        }
        effects.drain()
    }

    // Called under the policy lock for the request that owns the lifecycle state.
    private fun applyRequestFailure(
        request: ExperimentationOptOut.Request,
        sequence: Long,
        cachedContext: EvaluationContext?,
        timeoutFallback: AcceptedTimeoutFallback?,
        throwable: Throwable,
        authorizationRejected: Boolean
    ) {
        val installedContext = fallbackContext(request, cachedContext)
        val fallback = assignmentAuthorization.fallback(
            request.assignmentAuthorization,
            installedContext,
            experimentationOptOut.enabled
        )
        if (fallback.usable && fallback.authorizationProtected) {
            assignmentAuthorization.onAssignmentsAccepted(request.assignmentAuthorization)
        }
        // The age stays the cause only for the context of the retired flags. A typed authorization rejection
        // and a failure for another context report their own error. Read before the invalidation below, which can
        // replace the retired flags of another context.
        val retiredContext = flagsRepository.expiredContext()
        val retiredForRequest = !authorizationRejected && retiredContext == request.context
        // Retained assignments for another context must not stay readable after the failure.
        // Cache loading can finish during the invalidation and still match the failed request.
        val usable = fallback.usable || run {
            flagsRepository.clearFlagsIfContextChanged(request.context)
            flagsRepository.hasConfigurationForContext(request.context)
        }
        when {
            // An Error that already reports the age is not repeated.
            retiredForRequest -> if (!isExpiredError(currentState)) {
                enqueueState(FlagsClientState.Error(FlagsExpiredException()))
            }
            // The timeout already published Stale for this request. A late failure cannot make that accepted
            // cache ineligible, but a request that had no timeout fallback still uses the terminal result.
            // After expireAfter retires the accepted cache, the failure reports its own error.
            timeoutFallback != null && retiredContext == null -> Unit
            usable -> enqueueState(FlagsClientState.Stale)
            else -> {
                // Cache loading can finish after this failure and still recover the request.
                if (!cacheReadCompleted) cacheRecovery = sequence to request
                enqueueState(FlagsClientState.Error(throwable))
            }
        }
    }

    private fun installFlags(
        request: ExperimentationOptOut.Request,
        assignments: PrecomputedAssignments,
        flagSelectionIgnoredReason: String?,
        initializationCompletion: InitializationCompletion?,
        callback: EvaluationContextCallback?,
        requestTime: RequestTime
    ) {
        val context = request.context
        val installed = synchronized(initializationTerminalLock) {
            val isCurrent = ifCurrent(request) {
                installCurrentFlags(request, context, assignments, initializationCompletion, callback, requestTime)
            }
            if (!isCurrent) {
                enqueueCompletion(
                    takeCompletion(initializationCompletion, callback),
                    FlagsContextSupersededException(SUPERSEDED_MESSAGE)
                )
            }
            isCurrent
        }
        effects.drain()
        // A superseded response is not installed, so its ignored reason would describe flags that never loaded.
        if (installed) {
            flagSelectionIgnoredReason?.let { internalLogger.logIgnoredFlagSelection(it) }
            internalLogger.log(
                InternalLogger.Level.DEBUG,
                InternalLogger.Target.MAINTAINER,
                { "Successfully processed context ${context.targetingKey} with ${assignments.flags.size} flags" }
            )
        }
    }

    // Callers hold initializationTerminalLock; the Ready notification and callback run later from effects.drain().
    private fun installCurrentFlags(
        request: ExperimentationOptOut.Request,
        context: EvaluationContext,
        assignments: PrecomputedAssignments,
        initializationCompletion: InitializationCompletion?,
        callback: EvaluationContextCallback?,
        requestTime: RequestTime
    ) {
        val installation = flagsRepository.installFlagsAndContext(
            context,
            assignments.flags,
            assignments.obfuscation,
            assignments.observeFullEvaluationData,
            requestTime
        )
        assignmentAuthorization.onAssignmentsAccepted(request.assignmentAuthorization)
        if (acceptedTimeoutFallback?.request === request) acceptedTimeoutFallback = null
        val result = takeCompletion(initializationCompletion, callback)
        cacheRecovery = null
        // A response whose request is already past expireAfter is neither cached nor served.
        if (flagsRepository.isExpired()) {
            val error = FlagsExpiredException()
            effects.enqueue { installation.complete {} }
            if (!isExpiredError(currentState)) enqueueState(FlagsClientState.Error(error))
            enqueueCompletion(result, error)
            return
        }
        // A response whose request is already past staleAfter is served, with reason STALE.
        val installedState = if (isStale()) {
            FlagsClientState.Stale
        } else {
            FlagsClientState.Ready
        }
        // A Stale fallback from the initialization timeout already reported Stale: do not report it twice.
        val repeatedStale = installedState == FlagsClientState.Stale && currentState == FlagsClientState.Stale
        currentState = installedState
        servedFlags = true
        // New flags start a new expiry and stale episode. The installation logs staleAfter itself.
        expiryPublished = false
        staleLogged = installedState == FlagsClientState.Stale
        effects.enqueue {
            installation.complete {
                if (!repeatedStale) effects.notifySafely { flagStateManager.updateState(installedState) }
                complete(result, installedState)
            }
        }
        // The timeout fallback does not log, so the installation logs staleAfter even when Stale is repeated.
        if (installedState == FlagsClientState.Stale) effects.enqueue { logStale() }
        effects.enqueue { scheduleAgeCheck() }
    }

    // Timeout completion atomically reconciles request, state, and fallback policy.
    @Suppress("CyclomaticComplexMethod")
    private fun startInitializationTimeout(
        request: ExperimentationOptOut.Request,
        sequence: Long,
        callback: EvaluationContextCallback?,
        cachedContext: AtomicReference<EvaluationContext?>,
        beforeScheduling: () -> Unit
    ): InitializationCompletion? {
        val timeoutMs = initializationTimeoutMs
        if (!didStartInitialization.compareAndSet(false, true) || timeoutMs == null) return null

        beforeScheduling()
        return InitializationCompletion(callback).also { completion ->
            val cancelTimeout = initializationTimeoutScheduler.schedule(timeoutMs) {
                val error = FlagsInitializationTimeoutException(timeoutMs)
                synchronized(initializationTerminalLock) {
                    val claimedResult = completion.take(shouldCancelTimeout = false)
                        ?: return@synchronized null
                    val identityChecked = checksRequestIdentity()
                    val target = if (identityChecked) experimentationOptOut.currentValidRequest() else request
                    val newerFailed = target !== request && currentState is FlagsClientState.Error
                    // In default mode, a newer fetch owns the lifecycle state and isolation target.
                    // Other modes select the current request by identity, whatever its fetch order.
                    val superseded = !identityChecked && sequence != fetchSequence.get()
                    if (target != null && !newerFailed && !superseded) {
                        if (currentState != FlagsClientState.Ready && currentState != FlagsClientState.Stale) {
                            timeoutState(target, request, sequence, cachedContext.get(), error)?.let(::enqueueState)
                        }
                    }
                    enqueueCompletion(claimedResult, error)
                }
                effects.drain()
            }
            completion.armTimeoutCancellation(cancelTimeout)
        }
    }

    // Called under the policy lock. Returns null when the published expiry already reports this timeout.
    private fun timeoutState(
        target: ExperimentationOptOut.Request,
        request: ExperimentationOptOut.Request,
        sequence: Long,
        capturedContext: EvaluationContext?,
        error: FlagsInitializationTimeoutException
    ): FlagsClientState? {
        val installedContext = fallbackContext(target, capturedContext.takeIf { target === request })
        val fallback = assignmentAuthorization.fallback(
            target.assignmentAuthorization,
            installedContext,
            experimentationOptOut.enabled
        )
        // Read before the invalidation below, which can replace the retired flags of another context.
        val retiredContext = flagsRepository.expiredContext()
        // Cache loading can finish during the invalidation and still match the target.
        val usable = fallback.usable || run {
            flagsRepository.clearFlagsIfContextChanged(target.context)
            flagsRepository.hasConfigurationForContext(target.context)
        }
        if (usable) {
            acceptedTimeoutFallback = AcceptedTimeoutFallback(target, fallback.authorizationProtected)
            if (fallback.authorizationProtected) {
                assignmentAuthorization.onAssignmentsAccepted(target.assignmentAuthorization)
            }
        }
        return when {
            // Like a failed request, the timeout keeps the age as the cause for the context of the retired flags.
            retiredContext == target.context -> if (isExpiredError(currentState)) {
                null
            } else {
                FlagsClientState.Error(FlagsExpiredException())
            }
            usable -> FlagsClientState.Stale
            else -> {
                val targetSequence = if (target === request) sequence else fetchSequence.get()
                if (!cacheReadCompleted && (checksRequestIdentity() || targetSequence == fetchSequence.get())) {
                    cacheRecovery = targetSequence to target
                }
                FlagsClientState.Error(error)
            }
        }
    }

    private fun fallbackContext(
        request: ExperimentationOptOut.Request,
        capturedContext: EvaluationContext?
    ): EvaluationContext? {
        // Flags retired by expireAfter are not a fallback, even when the fetch captured their context.
        if (flagsRepository.isExpired()) return null
        val installedContext = flagsRepository.getAssignmentsSnapshot()?.context ?: capturedContext
        return when {
            installedContext != null -> installedContext
            flagsRepository.hasConfigurationForContext(request.context) -> request.context
            else -> null
        }
    }

    // Opt-out and stale-response protection track the current request by identity. Default mode orders by fetch.
    private fun checksRequestIdentity(): Boolean =
        experimentationOptOut.enabled || assignmentAuthorization.isStaleResponseProtectionEnabled()

    // Called under the policy lock. State delivery must not acquire the state-holder lock here.
    private fun enqueueState(state: FlagsClientState) {
        if (state !is FlagsClientState.Error) cacheRecovery = null
        // A cache that the load already retired has no timer: check it when a request starts, unless its expiry is
        // already published.
        val checkRetiredCache = state == FlagsClientState.Reconciling && !servedFlags && !isExpiredError(currentState)
        currentState = state
        if (state == FlagsClientState.Ready || state == FlagsClientState.Stale) servedFlags = true
        effects.enqueue { flagStateManager.updateState(state) }
        // Every path that publishes the expiry comes here, so each episode logs it once.
        if (isExpiredError(state) && !expiryPublished) {
            expiryPublished = true
            effects.enqueue { logExpired() }
        }
        // Reconciling keeps serving the installed flags while a fetch is in flight, so it needs the timer too.
        val servesFlags = state == FlagsClientState.Ready || state == FlagsClientState.Stale ||
            state == FlagsClientState.Reconciling
        if (servesFlags) {
            effects.enqueue { scheduleAgeCheck() }
        }
        if (checkRetiredCache) effects.enqueue { checkExpiry() }
    }

    // One timer for the served flags: each Ready, Stale or Reconciling state replaces it.
    private fun scheduleAgeCheck() {
        val noLimit = expireAfterMs == null && staleAfterMs == null
        // The number comes before the reads. An installation during the reads starts a later call with a newer
        // number, so a call that mixes the limits of old and new flags cannot replace the timer.
        val generation = synchronized(initializationTerminalLock) {
            if (noLimit || stopped) null else ++ageCheckGeneration
        } ?: return
        // The next limit decides the delay. A passed staleAfter limit needs an immediate check only while Ready.
        val staleAfterRemainingMs = staleAfterMs?.let { flagsRepository.staleAfterRemainingMs() }?.takeIf {
            it > 0L || synchronized(initializationTerminalLock) { currentState == FlagsClientState.Ready }
        }
        val delayMs = listOfNotNull(flagsRepository.expireAfterRemainingMs(), staleAfterRemainingMs).minOrNull()
            ?: return
        val cancel = ageCheckScheduler.schedule(delayMs) { onAgeTimer() }
        // The timer can run and schedule the next one before this call publishes its own.
        val obsolete = synchronized(initializationTerminalLock) {
            if (stopped || generation != ageCheckGeneration) {
                cancel
            } else {
                cancelAgeCheck.also { cancelAgeCheck = cancel }
            }
        }
        obsolete?.invoke()
    }

    // After a check, the timer starts again for the next limit of the served flags. This also covers a timer that runs
    // early, for example when an older scheduling call replaced the timer of newer flags.
    private fun onAgeTimer() {
        checkAge()
        // expireAfter can pass after the check; the second check then publishes the expiry.
        if (flagsRepository.isExpired()) checkExpiry() else scheduleAgeCheck()
    }

    // The load runs on the persistence thread, so the timer change goes through the effects like the others.
    private fun onCachedFlagsLoaded() {
        checkAge()
        synchronized(initializationTerminalLock) {
            val serving = currentState == FlagsClientState.Ready || currentState == FlagsClientState.Stale ||
                currentState == FlagsClientState.Reconciling
            if (serving) effects.enqueue { scheduleAgeCheck() }
        }
        effects.drain()
    }

    // The remaining time is 0 once the served flags reach staleAfter. With staleAfter not less than expireAfter there
    // is no stale period, even when the clock passes both limits between the expiry read and this read.
    private fun isStale(): Boolean = staleAfterMs != null &&
        (expireAfterMs == null || staleAfterMs < expireAfterMs) &&
        flagsRepository.staleAfterRemainingMs() == 0L

    private fun isExpiredError(state: FlagsClientState): Boolean =
        (state as? FlagsClientState.Error)?.error is FlagsExpiredException

    private fun takeCompletion(
        initializationCompletion: InitializationCompletion?,
        callback: EvaluationContextCallback?
    ): InitializationResult? = if (initializationCompletion == null) {
        InitializationResult(callback)
    } else {
        initializationCompletion.take()
    }

    private fun enqueueCompletion(result: InitializationResult?, error: Throwable?) {
        val state = currentState
        effects.enqueue { complete(result, state, error) }
    }

    private fun ifCurrent(request: ExperimentationOptOut.Request, action: () -> Unit): Boolean {
        var authorizationCurrent = false
        val optOutCurrent = experimentationOptOut.ifCurrent(request) {
            authorizationCurrent = assignmentAuthorization.ifCurrent(request.assignmentAuthorization, action)
        }
        return optOutCurrent && authorizationCurrent
    }

    private fun complete(
        result: InitializationResult?,
        state: FlagsClientState,
        error: Throwable? = null
    ) {
        effects.notifySafely { result?.cancelTimeout?.invoke() }
        val callback = result?.callback ?: return
        callbackExecutor.executeSafe("Deliver evaluation context callback", internalLogger) {
            effects.notifySafely {
                when {
                    callback is EvaluationContextOutcomeCallback && error == null -> callback.onSuccess(state)
                    callback is EvaluationContextOutcomeCallback && error != null -> callback.onFailure(error, state)
                    error == null -> callback.onSuccess()
                    else -> callback.onFailure(error)
                }
            }
        }
    }

    private object InlineExecutor : Executor {
        override fun execute(command: Runnable) = command.run()
    }

    companion object {
        private const val SUPERSEDED_MESSAGE = "A newer evaluation context replaced this request."
        internal const val STALE_MESSAGE =
            "Flags reached `staleAfter`. The client serves them with reason STALE until a new response arrives."
        private const val FETCH_AND_STORE_OPERATION_NAME = "Fetch and store flags for evaluation context"
        private const val INVALID_RESPONSE_MESSAGE = "Unable to read the feature flags response."
        private const val NETWORK_REQUEST_FAILED_MESSAGE =
            "Unable to fetch feature flags. Please check your network connection."
    }
}

// Executor construction does not run the task. Rejection is rethrown only
// to executeSafe, which logs it without exposing it to the caller.
@Suppress("UnsafeThirdPartyFunctionCall", "ThrowingInternalException")
private fun completionAwareExecutor(
    executorService: ExecutorService,
    onFetchFinished: () -> Unit
): Executor = Executor { task ->
    try {
        @Suppress("UnsafeThirdPartyFunctionCall") // Rejection releases request state before executeSafe logs it.
        executorService.execute(task)
    } catch (exception: RejectedExecutionException) {
        onFetchFinished()
        throw exception
    }
}
