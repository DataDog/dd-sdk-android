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
import com.datadog.android.flags.FlagsResponseSigningException
import com.datadog.android.flags.ResponseSigningFailureReason
import com.datadog.android.flags.ResponseSigningMode
import com.datadog.android.flags.internal.FlagsStateManager
import com.datadog.android.flags.internal.diagnostics.FlagsDebugEvent
import com.datadog.android.flags.internal.diagnostics.FlagsDebugField
import com.datadog.android.flags.internal.diagnostics.FlagsDebugLogger
import com.datadog.android.flags.internal.diagnostics.NoOpFlagsDebugLogger
import com.datadog.android.flags.internal.diagnostics.UUIDv7Generator
import com.datadog.android.flags.internal.diagnostics.debugFields
import com.datadog.android.flags.internal.diagnostics.debugName
import com.datadog.android.flags.internal.model.PrecomputedAssignments
import com.datadog.android.flags.internal.model.PrecomputedAssignmentsRequest.Diagnostics
import com.datadog.android.flags.internal.model.PrecomputedAssignmentsRequest.Fetch
import com.datadog.android.flags.internal.model.PrecomputedAssignmentsRequest.Sdk
import com.datadog.android.flags.internal.model.PrecomputedAssignmentsRequest.Trigger
import com.datadog.android.flags.internal.net.NetworkRequestFailedException
import com.datadog.android.flags.internal.net.PrecomputedAssignmentsReader
import com.datadog.android.flags.internal.net.PrecomputedAssignmentsResponse
import com.datadog.android.flags.internal.net.PrecomputedAssignmentsResult
import com.datadog.android.flags.internal.net.SignedAssignmentsResponse
import com.datadog.android.flags.internal.repository.FlagsInstallation
import com.datadog.android.flags.internal.repository.FlagsRepository
import com.datadog.android.flags.internal.repository.RequestTime
import com.datadog.android.flags.internal.repository.net.PrecomputeMapper
import com.datadog.android.flags.internal.selection.logIgnoredFlagSelection
import com.datadog.android.flags.internal.signing.ResponseSigningState
import com.datadog.android.flags.internal.signing.VerifiedResponse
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

private class DeadlineClaim(val result: InitializationResult, val superseded: Boolean)

private class InitializationCompletion(private var callback: EvaluationContextCallback?) {
    private val lock = Any()
    private var isPending = true

    // A superseded request delivered its callback, but the deadline still applies to the newer request.
    private var deadlinePending = false
    private var cancelTimeout: (() -> Unit)? = null
    private var cancelTimeoutWhenArmed = false

    // A newer request settled initialization while this one was still pending; its deadline no longer applies.
    private var deadlineRetired = false

    fun armTimeoutCancellation(cancellation: () -> Unit) {
        val cancelNow = synchronized(lock) {
            if (isPending && deadlineRetired) {
                true
            } else if (isPending) {
                cancelTimeout = cancellation
                false
            } else {
                cancelTimeoutWhenArmed
            }
        }
        if (cancelNow) cancellation()
    }

    fun take(): InitializationResult? {
        val outcome = synchronized(lock) {
            if (!isPending) return null
            isPending = false
            val timeoutCancellation = cancelTimeout
            cancelTimeoutWhenArmed = timeoutCancellation == null
            val outcome = callback to timeoutCancellation
            callback = null
            cancelTimeout = null
            outcome
        }
        return InitializationResult(outcome.first, outcome.second)
    }

    fun takeKeepingDeadline(): InitializationResult? = synchronized(lock) {
        if (!isPending) return null
        isPending = false
        deadlinePending = true
        InitializationResult(callback).also { callback = null }
    }

    // A terminal result of the newer request ends the kept deadline, so it cannot change a later request's state.
    fun retireDeadline(): (() -> Unit)? = synchronized(lock) {
        if (!deadlinePending) return null
        deadlinePending = false
        cancelTimeout.also { cancelTimeout = null }
    }

    // The callback stays pending, so the request still completes it when it finishes.
    fun retirePendingDeadline(): (() -> Unit)? = synchronized(lock) {
        if (!isPending) return null
        deadlineRetired = true
        cancelTimeout.also { cancelTimeout = null }
    }

    fun claimDeadline(): DeadlineClaim? = synchronized(lock) {
        when {
            isPending && deadlineRetired -> null
            isPending -> {
                isPending = false
                cancelTimeout = null
                DeadlineClaim(InitializationResult(callback), superseded = false).also { callback = null }
            }
            deadlinePending -> {
                deadlinePending = false
                cancelTimeout = null
                DeadlineClaim(InitializationResult(null), superseded = true)
            }
            else -> null
        }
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
 * @param signing verifies proof lifetime and request scope before admission; null without signing opt-in
 * @param experimentationOptOut validates contexts and prevents superseded installations
 * @param callbackExecutor delivers customer callbacks outside state delivery and network operations
 * @param assignmentAuthorization extracts assignment credentials and enforces subject isolation
 * @param unsupportedSigningError fails every fetch without a request; null unless signing is required but unavailable
 * @param expireAfterMs the maximum age of served flags from their request; null is no limit
 * @param ageCheckScheduler schedules the proof expiry and the expireAfter and staleAfter checks of the served flags
 * @param staleAfterMs the age of served flags from their request after which they are stale; null is no limit
 * @param instanceId the provider instance ID sent with each request
 * @param debugLogger writes the context, fetch and installation steps as debug records
 */
// Each step of the fetch, install and completion lifecycle is a separate function.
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
    private val signing: ResponseSigningState? = null,
    private val experimentationOptOut: ExperimentationOptOut,
    private val callbackExecutor: Executor = InlineExecutor,
    private val assignmentAuthorization: AssignmentAuthorization =
        AssignmentAuthorization(internalLogger, experimentationOptOut.stateLock),
    private val unsupportedSigningError: Throwable? = null,
    private val expireAfterMs: Long? = null,
    private val ageCheckScheduler: InitializationTimeoutScheduler = initializationTimeoutScheduler,
    private val staleAfterMs: Long? = null,
    private val instanceId: String =
        UUIDv7Generator.generate(sdkCore.timeProvider.getDeviceTimestampMillis()).toString(),
    private val debugLogger: FlagsDebugLogger = NoOpFlagsDebugLogger()
) {
    private val fetchSequence = AtomicLong(0)
    private val didStartInitialization = AtomicBoolean(false)
    private val initializationTerminalLock = experimentationOptOut.stateLock
    private val effects = EvaluationEffects(initializationTerminalLock, internalLogger, debugLogger)
    private var currentState: FlagsClientState = FlagsClientState.NotReady

    // Changes with every state transition, so a clock step can tell whether it still owns the state.
    private var stateRevision = 0L
    private var acceptedTimeoutFallback: AcceptedTimeoutFallback? = null
    private var retainedDeadline: InitializationCompletion? = null

    // Set when a current request reaches a terminal result; a later superseded request then keeps no deadline.
    private var initializationSettled = false

    // The signed request that owns the initialization deadline, until a current request settles initialization.
    private var signedInitialization: InitializationCompletion? = null
    private var proofExpiryToken: Any? = null
    private var proofExpiresAt: Long = Long.MAX_VALUE
    private var proofVerifiedAt: Long = Long.MIN_VALUE

    // The installed proof; its expiry uses ResponseSigningState.expiryNow, which a wall-clock step back cannot lower.
    private var expiringProof: VerifiedResponse? = null

    // The state before a backward clock step changed it; null without a step.
    private var clockStep: ClockStep? = null
    private var cancelProofExpiry: (() -> Unit)? = null

    // Set when the Flags feature stops; the timers and the time checks then change no state.
    private var stopped = false

    private var cancelAgeCheck: (() -> Unit)? = null

    // Counts age timer scheduling calls, so that an older call cannot replace the timer of a newer one.
    private var ageCheckGeneration = 0L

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

    /**
     * Processes a new evaluation context by fetching flags and storing atomically.
     *
     * This method asynchronously fetches precomputed flag evaluations for the given context
     * and atomically updates the context, flag data, and encoding descriptor in the repository. A failed or unreadable
     * response keeps the last known good flags and their context.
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
            experimentationOptOut.prepare(authorization.context, authorization)
        }
    }

    fun updatePreparedEvaluations(
        request: ExperimentationOptOut.Request,
        callback: EvaluationContextCallback?,
        onFetchFinished: () -> Unit
    ) {
        var generation: Long? = null
        if (signing != null && !experimentationOptOut.ifLatest(request) {
                generation = signing.begin(request.context)
            }
        ) {
            synchronized(initializationTerminalLock) {
                enqueueCompletion(InitializationResult(callback), FlagsContextSupersededException(SUPERSEDED_MESSAGE))
            }
            effects.drain()
            onFetchFinished()
            return
        }
        // Unsupported required signing fails before any request; the client logged it once at build.
        val rejection = unsupportedSigningError ?: if (request.invalid) {
            FlagsInvalidContextException(ExperimentationOptOut.INVALID_CONTEXT_MESSAGE)
        } else {
            null
        }
        if (rejection != null) {
            if (rejection is FlagsInvalidContextException) {
                debugLogger.event(FlagsDebugEvent.CONTEXT_INVALID) {
                    mapOf(
                        FlagsDebugField.CONTEXT to request.context.debugFields(),
                        FlagsDebugField.REASON to ExperimentationOptOut.INVALID_CONTEXT_MESSAGE
                    )
                }
            }
            synchronized(initializationTerminalLock) {
                ifCurrent(request) { enqueueState(FlagsClientState.Error(rejection)) }
                enqueueCompletion(InitializationResult(callback), rejection)
            }
            effects.drain()
            if (rejection is FlagsInvalidContextException) {
                internalLogger.log(
                    InternalLogger.Level.WARN,
                    InternalLogger.Target.USER,
                    { ExperimentationOptOut.INVALID_CONTEXT_MESSAGE }
                )
            }
            onFetchFinished()
            return
        }
        val registeredGeneration = generation
        if (signing != null && registeredGeneration != null) {
            fetchSignedEvaluations(request, registeredGeneration, callback, onFetchFinished, signing)
        } else {
            fetchEvaluations(request, callback, onFetchFinished)
        }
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

    // True when the served flags are past expireAfter.
    private fun checkExpiry(): Boolean {
        if (expireAfterMs == null || !flagsRepository.isExpired()) return false
        val changed = synchronized(initializationTerminalLock) {
            // An installation can run between the first check and the lock, so check again under the lock.
            // While Reconciling, a cache retired before this process served flags reports only to its own context.
            val reconcilingExpired = currentState == FlagsClientState.Reconciling &&
                flagsRepository.expiredContext()?.let { reportsExpiryLocked(it) } == true
            // After the expiry is published, a new stalled request stays Reconciling.
            val serving = !inactiveLocked() && flagsRepository.isExpired() && (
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
            changed = !inactiveLocked() && currentState == FlagsClientState.Ready && isStale()
            if (changed) enqueueState(FlagsClientState.Stale)
            // A Stale fallback changes no state at staleAfter, but its episode still gets the log.
            val log =
                !inactiveLocked() && !staleLogged && isStale() && (changed || currentState == FlagsClientState.Stale)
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
        val sequence = fetchSequence.incrementAndGet()
        val diagnostics = Diagnostics(
            Sdk(instanceId),
            Fetch(sequence, if (sequence == 1L) Trigger.INITIALIZATION else Trigger.CONTEXT_CHANGE)
        )
        val cachedContext = AtomicReference<EvaluationContext?>()
        val initializationCompletion = startInitializationTimeout(request, callback, cachedContext) {
            ifCurrent(request) { enqueueState(FlagsClientState.Reconciling) }
            effects.drain()
        }
        if (initializationCompletion == null) {
            ifCurrent(request) { enqueueState(FlagsClientState.Reconciling) }
            effects.drain()
        }

        completionAwareExecutor(onFetchFinished).executeSafe(FETCH_AND_STORE_OPERATION_NAME, internalLogger) {
            try {
                // Read on the fetch executor so unavailable core context still releases pending telemetry state.
                // withContext can silently skip its callback after shutdown or rejected dispatch.
                val datadogContext = if (sdkCore.getFeature(Feature.FLAGS_FEATURE_NAME) != null) {
                    (sdkCore as? InternalSdkCore)?.getDatadogContext(setOf(Feature.RUM_FEATURE_NAME))
                } else {
                    null
                }
                if (datadogContext == null) {
                    debugLogger.event(FlagsDebugEvent.FETCH_FAILED) {
                        mapOf(FlagsDebugField.REASON to "sdk_context_unavailable")
                    }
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
                        val assignments = mapAssignments(response.body, request, supportsObfuscation)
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
                        initializationCompletion,
                        callback,
                        cachedContext.get(),
                        networkFailed = false,
                        authorizationRejected = true
                    )

                    // Only the signed read returns these types; an unsigned fetch treats them as a network failure.
                    is SignedAssignmentsResponse,
                    is PrecomputedAssignmentsResult.SigningRejected,
                    null -> handleRequestFailure(
                        request,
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
        body: String,
        request: ExperimentationOptOut.Request,
        supportsObfuscation: Boolean
    ): PrecomputedAssignments? {
        val experimentationOptOut = request.takeIf { it.optedOut }
        val assignments = if (request.assignmentAuthorization?.token == null) {
            precomputeMapper.map(body, experimentationOptOut)
        } else {
            precomputeMapper.map(body, experimentationOptOut, redactErrors = true)
        }
        if (assignments?.obfuscation != null && !supportsObfuscation) {
            debugLogger.event(FlagsDebugEvent.CONFIGURATION_REJECTED) {
                mapOf(FlagsDebugField.REASON to "obfuscated_keys_unsupported")
            }
            return null
        }
        return assignments
    }

    // Keep proof, cancellation and context gates atomic with installation.
    @Suppress("LongMethod", "CyclomaticComplexMethod")
    private fun fetchSignedEvaluations(
        request: ExperimentationOptOut.Request,
        generation: Long,
        callback: EvaluationContextCallback?,
        onFetchFinished: () -> Unit,
        signing: ResponseSigningState
    ) {
        val context = request.context
        val sequence = fetchSequence.incrementAndGet()
        val diagnostics = Diagnostics(
            Sdk(instanceId),
            Fetch(sequence, if (sequence == 1L) Trigger.INITIALIZATION else Trigger.CONTEXT_CHANGE)
        )
        val cachedContext = AtomicReference<EvaluationContext?>()
        val completion = startInitializationTimeout(
            request,
            callback,
            cachedContext,
            // A newer context keeps the initialization deadline; only a lifecycle change cancels its transition.
            { signing.isIdentityCurrent() },
            { registerSignedInitialization(it) }
        ) {
            enqueueSignedReconciling(request, generation, signing)
        }
        if (completion == null) enqueueSignedReconciling(request, generation, signing)
        completionAwareExecutor(onFetchFinished).executeSafe(FETCH_AND_STORE_OPERATION_NAME, internalLogger) {
            try {
                val datadogContext = if (sdkCore.getFeature(Feature.FLAGS_FEATURE_NAME) != null) {
                    (sdkCore as? InternalSdkCore)?.getDatadogContext(setOf(Feature.RUM_FEATURE_NAME))
                } else {
                    null
                }
                val supportsObfuscation = datadogContext?.source == "android"
                // expireAfter counts the age of the flags from the request, not from their installation. Without an age
                // limit, the signed path reads no extra clock value.
                val requestTime = if (expireAfterMs != null || staleAfterMs != null) {
                    RequestTime(
                        sdkCore.timeProvider.getDeviceElapsedRealtimeMillis(),
                        sdkCore.timeProvider.getDeviceTimestampMillis()
                    )
                } else {
                    null
                }
                val result = datadogContext?.let {
                    assignmentsReader.readSignedPrecomputedFlags(
                        context,
                        it,
                        diagnostics,
                        request.assignmentAuthorization?.token,
                        generation
                    ) {
                        flagsRepository.waitForPersistenceLoad()
                        @Suppress("UnsafeThirdPartyFunctionCall") // AtomicReference accepts a nullable snapshot.
                        cachedContext.set(
                            if (flagsRepository.hasConfiguration()) flagsRepository.getEvaluationContext() else null
                        )
                    }
                }
                val response = result as? SignedAssignmentsResponse
                val assignments = response?.let { mapAssignments(it.json, request, supportsObfuscation) }
                val authorizationRejected = result === PrecomputedAssignmentsResult.AuthorizationRejected
                val eligible = assignments != null && sdkCore.getFeature(Feature.FLAGS_FEATURE_NAME) != null
                val signingRejected = result as? PrecomputedAssignmentsResult.SigningRejected
                // The signing state already logged the reason; the caller gets a signing error, not a network error.
                val throwable = signingRejected?.let { FlagsResponseSigningException(it.reason) }
                    ?: failure(networkFailed = result == null, authorizationRejected = authorizationRejected)
                var installed = false
                var proofTimer: ProofTimer? = null
                val admitted = signing.admit(generation) {
                    synchronized(initializationTerminalLock) {
                        val current = ifCurrent(request) {
                            val outcome = takeCompletion(completion, callback)
                            val installable = eligible && !response.isCancelled()
                            var installation = if (installable) {
                                flagsRepository.installSignedFlagsAndContext(
                                    context,
                                    assignments.flags,
                                    assignments.obfuscation,
                                    response.proof,
                                    assignments.observeFullEvaluationData,
                                    requestTime
                                )
                            } else {
                                null
                            }
                            // One expiry read after installation decides the result, so the outcome never contradicts
                            // the expiry that the timer applies later.
                            val proof = response?.proof
                            val expired = signing.configuration.mode == ResponseSigningMode.REQUIRED &&
                                proof != null && signing.isExpired(proof)
                            val strictExpiry = expired && signing.configuration.expireVerifiedFlags
                            // A clock that moved back before verifiedAt makes installation refuse the proof.
                            val clockBehind = installable && installation == null && proof != null &&
                                signing.now() + ResponseSigningState.CLOCK_STEP_ALLOWANCE_SECONDS < proof.verifiedAt
                            if (installation != null && strictExpiry) {
                                flagsRepository.retireVerifiedFlags(proof.expiresAt)
                                installation = null
                            }
                            if (installation != null) {
                                proofTimer = proof?.let { replaceProofExpiryLocked(signing, it) }
                                // By default, a proof that expired before installation is Stale at once, never Ready.
                                completeInstallation(
                                    request,
                                    assignments,
                                    installation,
                                    outcome,
                                    if (expired) FlagsClientState.Stale else FlagsClientState.Ready
                                )
                                installed = true
                            } else {
                                flagsRepository.restoreVerifiedFlags()?.let { effects.enqueue { it.complete {} } }
                                // REQUIRED rechecks eligibility: the proof may have expired while the refresh was
                                // pending. It reads verified assignments from memory, so this read does not wait.
                                // OBSERVE reads the current scope without waiting: a transport can change the scope
                                // after the context was captured.
                                val eligibleContext = if (signing.configuration.mode == ResponseSigningMode.REQUIRED) {
                                    flagsRepository.takeIf { it.hasConfiguration() }?.getEvaluationContext()
                                } else {
                                    flagsRepository.getAssignmentsSnapshot()?.context
                                }
                                applyRequestFailure(
                                    request,
                                    outcome,
                                    eligibleContext,
                                    authorizationRejected,
                                    if (strictExpiry || clockBehind) {
                                        FlagsResponseSigningException(ResponseSigningFailureReason.EXPIRED_PROOF)
                                    } else {
                                        throwable
                                    }
                                )
                            }
                        }
                        if (!current) completeSuperseded(completion, callback)
                    }
                }
                if (!admitted) {
                    // A newer context superseded this request; a lifecycle change keeps the ordinary failure.
                    val latest = signing.isLatest(generation)
                    synchronized(initializationTerminalLock) {
                        if (latest) {
                            enqueueCompletion(takeCompletion(completion, callback), throwable)
                        } else {
                            completeSuperseded(completion, callback)
                        }
                    }
                }
                effects.drain()
                proofTimer?.let { startProofTimer(signing, it) }
                if (installed) {
                    response?.flagSelectionIgnoredReason?.let { internalLogger.logIgnoredFlagSelection(it) }
                } else if (admitted && signingRejected == null) {
                    val message = failureMessage(result == null, authorizationRejected)
                    internalLogger.log(InternalLogger.Level.WARN, InternalLogger.Target.USER, { message })
                }
            } finally {
                onFetchFinished()
            }
        }
    }

    // Required mode moves Ready to Stale, or to Error with expireVerifiedFlags, when the installed proof expires.
    // Callers hold initializationTerminalLock: the new token disarms the previous timer before Ready is delivered.
    private fun replaceProofExpiryLocked(signing: ResponseSigningState, proof: VerifiedResponse): ProofTimer? {
        if (signing.configuration.mode != ResponseSigningMode.REQUIRED) return null
        val token = Any()
        proofExpiryToken = token
        proofExpiresAt = proof.expiresAt
        proofVerifiedAt = proof.verifiedAt
        expiringProof = proof
        clockStep = null
        val previous = cancelProofExpiry
        cancelProofExpiry = null
        return ProofTimer(token, previous)
    }

    private fun startProofTimer(signing: ResponseSigningState, timer: ProofTimer) {
        timer.cancelPrevious?.invoke()
        scheduleProofTimer(signing, timer.token)
    }

    private fun scheduleProofTimer(signing: ResponseSigningState, token: Any) {
        val delayMs = synchronized(initializationTerminalLock) {
            if (proofExpiryToken !== token) return
            (proofExpiresAt - expiryNowLocked(signing)).coerceAtLeast(0) * MILLIS_PER_SECOND
        }
        // The feature-shared scheduler: a refresh replaces only this timer, not a worker thread.
        val cancel = ageCheckScheduler.schedule(delayMs) { onProofTimer(signing, token) }
        val superseded = synchronized(initializationTerminalLock) {
            if (proofExpiryToken === token) cancelProofExpiry = cancel
            proofExpiryToken !== token
        }
        if (superseded) cancel()
    }

    // The timer runs on elapsed time, and expiryNow also counts elapsed time, so a backward wall-clock step does not
    // delay expiry. A forward step can make expiry earlier than the timer; the read-time check then applies it.
    private fun onProofTimer(signing: ResponseSigningState, token: Any) {
        var deadline = Long.MAX_VALUE
        val early = synchronized(initializationTerminalLock) {
            if (inactiveLocked()) return
            deadline = proofExpiresAt
            proofExpiryToken === token && expiryNowLocked(signing) < deadline
        }
        if (early) scheduleProofTimer(signing, token) else onProofExpired(signing, token, deadline)
    }

    /**
     * Read-time proof check; the timer at expires-at does the expiry part when no read happens. A clock that moved
     * back more than [ResponseSigningState.CLOCK_STEP_ALLOWANCE_SECONDS] before admission behaves as at expiry, and
     * the state recovers when the clock returns into the proof window.
     */
    fun checkProofExpiry() {
        val signing = signing ?: return
        val now = signing.now()
        val check = synchronized(initializationTerminalLock) {
            val token = proofExpiryToken
            if (token == null || inactiveLocked()) {
                null
            } else {
                when {
                    expiryNowLocked(signing) >= proofExpiresAt -> ProofCheck(token, ProofTime.EXPIRED, proofExpiresAt)
                    now + ResponseSigningState.CLOCK_STEP_ALLOWANCE_SECONDS < proofVerifiedAt ->
                        ProofCheck(token, ProofTime.CLOCK_BEHIND, proofExpiresAt)
                    clockStep != null -> ProofCheck(token, ProofTime.VALID, proofExpiresAt)
                    else -> null
                }
            }
        } ?: return
        when (check.time) {
            ProofTime.EXPIRED -> onProofExpired(signing, check.token, check.deadline)
            ProofTime.CLOCK_BEHIND -> onClockBehind(signing, check.token)
            ProofTime.VALID -> onClockRestored(check.token)
        }
    }

    private fun expiryNowLocked(signing: ResponseSigningState): Long =
        expiringProof?.let { signing.expiryNow(it) } ?: signing.now()

    private enum class ProofTime { EXPIRED, CLOCK_BEHIND, VALID }

    private class ProofCheck(val token: Any, val time: ProofTime, val deadline: Long)

    private class ProofTimer(val token: Any, val cancelPrevious: (() -> Unit)?)

    private class ClockStep(val previous: FlagsClientState, val revision: Long)

    // Ready and Reconciling go Stale by default; with expireVerifiedFlags, Ready, Reconciling and Stale go to Error.
    // A pending refresh stays pending: its verified response still restores Ready.
    private fun expiryAppliesLocked(expireFlags: Boolean): Boolean = when (currentState) {
        FlagsClientState.Ready -> true
        // Stale must describe assignments that the pending context can use.
        FlagsClientState.Reconciling -> expireFlags || pendingRequestHasFallbackLocked()
        FlagsClientState.Stale -> expireFlags
        FlagsClientState.NotReady, is FlagsClientState.Error -> false
    }

    private fun pendingRequestHasFallbackLocked(): Boolean {
        val request = experimentationOptOut.currentValidRequest() ?: return false
        return assignmentAuthorization.fallback(
            request.assignmentAuthorization,
            fallbackContext(request, null),
            experimentationOptOut.enabled
        ).usable
    }

    private fun expiredState(expireFlags: Boolean): FlagsClientState = if (expireFlags) {
        FlagsClientState.Error(FlagsResponseSigningException(ResponseSigningFailureReason.EXPIRED_PROOF))
    } else {
        FlagsClientState.Stale
    }

    private fun onClockBehind(signing: ResponseSigningState, token: Any) {
        val expireFlags = signing.configuration.expireVerifiedFlags
        synchronized(initializationTerminalLock) {
            if (proofExpiryToken !== token || clockStep != null || !expiryAppliesLocked(expireFlags)) return
            val previous = currentState
            enqueueState(expiredState(expireFlags))
            clockStep = ClockStep(previous, stateRevision)
        }
        effects.drain()
        internalLogger.log(
            InternalLogger.Level.WARN,
            InternalLogger.Target.USER,
            { VERIFIED_FLAGS_CLOCK_BEHIND_MESSAGE },
            onlyOnce = true
        )
    }

    private fun onClockRestored(token: Any) {
        val restored = synchronized(initializationTerminalLock) {
            val step = if (proofExpiryToken === token) clockStep else null
            if (step != null) clockStep = null
            val state = when {
                step == null -> null
                stateRevision == step.revision -> step.previous
                // A refresh failed while the clock was behind; the verified flags are readable again.
                refreshFailedLocked() && pendingRequestHasFallbackLocked() -> FlagsClientState.Stale
                // Another transition since the clock step owns the state now.
                else -> null
            }
            state?.let { enqueueState(it) }
            state != null
        }
        if (restored) effects.drain()
    }

    private fun refreshFailedLocked(): Boolean {
        val error = (currentState as? FlagsClientState.Error)?.error ?: return false
        return error !is FlagsExpiredException && error !is FlagsInvalidContextException
    }

    // At expires-at the client goes Stale, or Error with expireVerifiedFlags. A caller passes the deadline that it saw
    // pass: when another caller has handled that deadline, this one has nothing left to do.
    private fun onProofExpired(signing: ResponseSigningState, token: Any, deadline: Long) {
        val expireFlags = signing.configuration.expireVerifiedFlags
        val cancelTimer = synchronized(initializationTerminalLock) {
            val stepCurrent = clockStep?.revision == stateRevision
            if (inactiveLocked() || proofExpiryToken !== token || proofExpiresAt != deadline) return
            // The caller saw this proof expire; the clock is not read again, so a rollback cannot skip it. The
            // snapshot is retired even when no state change applies, for example in Error after a failed switch.
            if (expireFlags) flagsRepository.retireVerifiedFlags(proofExpiresAt)
            if (!expiryAppliesLocked(expireFlags) && !stepCurrent) return
            proofExpiryToken = null
            proofExpiresAt = Long.MAX_VALUE
            expiringProof = null
            clockStep = null
            val cancel = cancelProofExpiry
            cancelProofExpiry = null
            // A clock step already published the same expired state.
            if (!stepCurrent) enqueueState(expiredState(expireFlags))
            cancel
        }
        cancelTimer?.invoke()
        effects.drain()
        internalLogger.log(
            InternalLogger.Level.WARN,
            InternalLogger.Target.USER,
            { if (expireFlags) VERIFIED_FLAGS_EXPIRED_MESSAGE else VERIFIED_FLAGS_STALE_MESSAGE },
            onlyOnce = true
        )
    }

    /**
     * Rechecks proof expiry, expireAfter and staleAfter on a read and when the app returns to the foreground: timers
     * pause in deep sleep.
     */
    fun checkServedFlags() {
        checkProofExpiry()
        checkAge()
    }

    /** Cancels the proof and age timers when the Flags feature stops; the client then changes no state. */
    fun stop() {
        val cancellations = synchronized(initializationTerminalLock) {
            stopped = true
            proofExpiryToken = null
            proofExpiresAt = Long.MAX_VALUE
            expiringProof = null
            clockStep = null
            listOfNotNull(cancelProofExpiry, cancelAgeCheck).also {
                cancelProofExpiry = null
                cancelAgeCheck = null
            }
        }
        cancellations.forEach { it() }
    }

    // Callers hold initializationTerminalLock, which is the signing lock when signing is on.
    private fun inactiveLocked(): Boolean = stopped || signing?.isIdentityCurrent() == false

    private fun failureMessage(networkFailed: Boolean, authorizationRejected: Boolean): String = when {
        authorizationRejected -> AssignmentAuthorization.AUTHORIZATION_FAILED
        networkFailed -> NETWORK_REQUEST_FAILED_MESSAGE
        else -> INVALID_RESPONSE_MESSAGE
    }

    private fun failure(networkFailed: Boolean, authorizationRejected: Boolean): Throwable =
        if (authorizationRejected) {
            FlagsAssignmentAuthorizationException()
        } else {
            NetworkRequestFailedException(failureMessage(networkFailed, authorizationRejected = false))
        }

    // Executor construction does not run the task. Rejection is rethrown only
    // to executeSafe, which logs it without exposing it to the caller.
    @Suppress("UnsafeThirdPartyFunctionCall", "ThrowingInternalException")
    private fun completionAwareExecutor(onFetchFinished: () -> Unit): Executor = Executor { task ->
        try {
            @Suppress("UnsafeThirdPartyFunctionCall") // Rejection releases request state before executeSafe logs it.
            executorService.execute(task)
        } catch (exception: RejectedExecutionException) {
            onFetchFinished()
            throw exception
        }
    }

    private fun handleRequestFailure(
        request: ExperimentationOptOut.Request,
        initializationCompletion: InitializationCompletion?,
        callback: EvaluationContextCallback?,
        cachedContext: EvaluationContext?,
        networkFailed: Boolean,
        authorizationRejected: Boolean
    ) {
        val message = failureMessage(networkFailed, authorizationRejected)
        internalLogger.log(InternalLogger.Level.WARN, InternalLogger.Target.USER, { message })
        val throwable = failure(networkFailed, authorizationRejected)
        synchronized(initializationTerminalLock) {
            val result = takeCompletion(initializationCompletion, callback)
            val current = ifCurrent(request) {
                applyRequestFailure(request, result, cachedContext, authorizationRejected, throwable)
            }
            if (!current) {
                enqueueCompletion(result, FlagsContextSupersededException(SUPERSEDED_MESSAGE))
            }
        }
        effects.drain()
    }

    // Callers hold initializationTerminalLock and checked that the request is current.
    private fun applyRequestFailure(
        request: ExperimentationOptOut.Request,
        result: InitializationResult?,
        cachedContext: EvaluationContext?,
        authorizationRejected: Boolean,
        throwable: Throwable
    ) {
        val timeoutFallback = acceptedTimeoutFallback?.takeIf { it.request === request }
        if (timeoutFallback != null) acceptedTimeoutFallback = null
        retireRetainedDeadlineLocked()
        if (authorizationRejected) {
            assignmentAuthorization.onAuthorizationRejected(request.assignmentAuthorization)
        }
        val installedContext = fallbackContext(request, cachedContext)
        val fallback = assignmentAuthorization.fallback(
            request.assignmentAuthorization,
            installedContext,
            experimentationOptOut.enabled
        )
        if (fallback.usable) {
            if (fallback.authorizationProtected) {
                assignmentAuthorization.onAssignmentsAccepted(request.assignmentAuthorization)
            }
        }
        // The timeout already published Stale for this request. A late failure cannot make that accepted
        // cache ineligible, but a request that had no timeout fallback still uses the terminal result.
        // The age stays the cause only for the context of the retired flags. A typed authorization rejection
        // and a failure for another context report their own error.
        val retiredContext = flagsRepository.expiredContext()
        val retiredForRequest = !authorizationRejected && retiredContext == request.context
        when {
            // An Error that already reports the age is not repeated.
            retiredForRequest -> if (!isExpiredError(currentState)) {
                enqueueState(FlagsClientState.Error(FlagsExpiredException()))
            }
            // After expireAfter retires the accepted cache, the failure reports its own error.
            timeoutFallback != null && retiredContext == null -> Unit
            fallback.usable -> enqueueState(FlagsClientState.Stale)
            else -> enqueueState(FlagsClientState.Error(throwable))
        }
        enqueueCompletion(result, throwable)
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
        } else {
            debugLogger.event(FlagsDebugEvent.CONFIGURATION_DISCARDED) {
                mapOf(FlagsDebugField.REASON to "superseded", FlagsDebugField.CONTEXT to context.debugFields())
            }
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
        completeInstallation(request, assignments, installation, takeCompletion(initializationCompletion, callback))
    }

    // Callers hold initializationTerminalLock. With signing, the initialization deadline still applies to the newer
    // request: superseded completion is decided after admission, when the newer request has no timer of its own.
    private fun completeSuperseded(completion: InitializationCompletion?, callback: EvaluationContextCallback?) {
        val result = when {
            completion == null -> InitializationResult(callback)
            initializationSettled -> completion.take()
            else -> completion.takeKeepingDeadline()?.also { retainedDeadline = completion }
        }
        enqueueCompletion(result, FlagsContextSupersededException(SUPERSEDED_MESSAGE))
    }

    // A request that a newer one superseded after registration must not replace the newer request's state.
    private fun enqueueSignedReconciling(
        request: ExperimentationOptOut.Request,
        generation: Long,
        signing: ResponseSigningState
    ) {
        signing.admit(generation) {
            synchronized(initializationTerminalLock) {
                ifCurrent(request) { enqueueState(FlagsClientState.Reconciling) }
            }
        }
        effects.drain()
    }

    // Runs before the timer is scheduled, so no settlement can happen between arming and registration.
    private fun registerSignedInitialization(completion: InitializationCompletion) {
        synchronized(initializationTerminalLock) {
            if (initializationSettled) {
                // No timer is armed yet; armTimeoutCancellation() cancels it as soon as it is.
                completion.retirePendingDeadline()
            } else {
                signedInitialization = completion
            }
        }
    }

    // Callers hold initializationTerminalLock.
    private fun retireRetainedDeadlineLocked() {
        initializationSettled = true
        val cancel = retainedDeadline?.retireDeadline()
        retainedDeadline = null
        // The request that owns the deadline can still be pending, before it reaches completeSuperseded().
        val cancelPending = signedInitialization?.retirePendingDeadline()
        signedInitialization = null
        listOfNotNull(cancel, cancelPending).forEach { effects.enqueue { effects.notifySafely { it() } } }
    }

    // Callers hold initializationTerminalLock and checked that the request is current.
    private fun completeInstallation(
        request: ExperimentationOptOut.Request,
        assignments: PrecomputedAssignments?,
        installation: FlagsInstallation,
        result: InitializationResult?,
        state: FlagsClientState = FlagsClientState.Ready
    ) {
        assignmentAuthorization.onAssignmentsAccepted(request.assignmentAuthorization)
        if (acceptedTimeoutFallback?.request === request) acceptedTimeoutFallback = null
        retireRetainedDeadlineLocked()
        // A response whose request is already past expireAfter is neither cached nor served.
        if (flagsRepository.isExpired()) {
            val error = FlagsExpiredException()
            effects.enqueue {
                debugLogger.event(FlagsDebugEvent.CONFIGURATION_DISCARDED) {
                    mapOf(FlagsDebugField.REASON to "expired", FlagsDebugField.CONTEXT to request.context.debugFields())
                }
            }
            effects.enqueue { installation.complete {} }
            if (!isExpiredError(currentState)) enqueueState(FlagsClientState.Error(error))
            enqueueCompletion(result, error)
            return
        }
        // A response whose request is already past staleAfter is served, with reason STALE.
        val ageStale = state == FlagsClientState.Ready && isStale()
        val installedState = if (ageStale) FlagsClientState.Stale else state
        // A Stale fallback from the initialization timeout already reported Stale: do not report it twice.
        val repeatedStale = installedState == FlagsClientState.Stale && currentState == FlagsClientState.Stale
        val previousState = currentState
        setStateLocked(installedState)
        servedFlags = true
        // New flags start a new expiry and stale episode. The installation logs staleAfter itself.
        expiryPublished = false
        staleLogged = ageStale
        effects.enqueue { debugLogger.logInstalled(request.context, assignments, installedState) }
        effects.enqueue {
            installation.complete {
                if (!repeatedStale) {
                    debugLogger.logStateChange(previousState, installedState)
                    effects.notifySafely { flagStateManager.updateState(installedState) }
                }
                complete(result, installedState)
            }
        }
        // The timeout fallback does not log, so the installation logs staleAfter even when Stale is repeated.
        if (ageStale) effects.enqueue { logStale() }
        effects.enqueue { scheduleAgeCheck() }
    }

    // Timeout completion atomically reconciles request, state, and fallback policy.
    @Suppress("CyclomaticComplexMethod")
    private fun startInitializationTimeout(
        request: ExperimentationOptOut.Request,
        callback: EvaluationContextCallback?,
        cachedContext: AtomicReference<EvaluationContext?>,
        isCurrent: () -> Boolean = { true },
        register: (InitializationCompletion) -> Unit = {},
        beforeScheduling: () -> Unit
    ): InitializationCompletion? {
        val timeoutMs = initializationTimeoutMs
        if (!didStartInitialization.compareAndSet(false, true) || timeoutMs == null) return null

        beforeScheduling()
        return InitializationCompletion(callback).also { completion ->
            register(completion)
            val cancelTimeout = initializationTimeoutScheduler.schedule(timeoutMs) {
                val error = FlagsInitializationTimeoutException(timeoutMs)
                synchronized(initializationTerminalLock) {
                    val claim = completion.claimDeadline() ?: return@synchronized null
                    effects.enqueue {
                        debugLogger.event(FlagsDebugEvent.FETCH_TIMEOUT) { mapOf("timeoutMs" to timeoutMs) }
                    }
                    // With signing, the cache scope follows the latest context, so an older request's cache is not a
                    // fallback for the newer one.
                    val latestContextScoped = signing != null || experimentationOptOut.enabled ||
                        assignmentAuthorization.isStaleResponseProtectionEnabled()
                    val target = if (claim.superseded || latestContextScoped) {
                        experimentationOptOut.currentValidRequest()
                    } else {
                        request
                    }
                    val newerFailed = target !== request && currentState is FlagsClientState.Error
                    if (isCurrent() && target != null && !newerFailed) {
                        if (currentState != FlagsClientState.Ready && currentState != FlagsClientState.Stale) {
                            val installedContext = fallbackContext(
                                target,
                                cachedContext.get().takeIf { target === request }
                            )
                            val fallback = assignmentAuthorization.fallback(
                                target.assignmentAuthorization,
                                installedContext,
                                experimentationOptOut.enabled
                            )
                            if (fallback.usable) {
                                acceptedTimeoutFallback = AcceptedTimeoutFallback(
                                    target,
                                    fallback.authorizationProtected
                                )
                            }
                            if (fallback.authorizationProtected) {
                                assignmentAuthorization.onAssignmentsAccepted(target.assignmentAuthorization)
                            }
                            enqueueTimeoutState(target, fallback.usable, error)
                        }
                    }
                    enqueueCompletion(claim.result, error)
                }
                effects.drain()
            }
            completion.armTimeoutCancellation(cancelTimeout)
        }
    }

    // Called under the policy lock. Like a failed request, the timeout keeps the age as the cause for the context
    // of the retired flags.
    private fun enqueueTimeoutState(
        target: ExperimentationOptOut.Request,
        fallbackUsable: Boolean,
        timeoutError: FlagsInitializationTimeoutException
    ) {
        when {
            flagsRepository.expiredContext() == target.context -> if (!isExpiredError(currentState)) {
                enqueueState(FlagsClientState.Error(FlagsExpiredException()))
            }
            fallbackUsable -> enqueueState(FlagsClientState.Stale)
            else -> enqueueState(FlagsClientState.Error(timeoutError))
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

    // Called under the policy lock. State delivery must not acquire the state-holder lock here.
    private fun enqueueState(state: FlagsClientState) {
        // A cache that the load already retired has no timer: check it when a request starts, unless its expiry is
        // already published.
        val checkRetiredCache = state == FlagsClientState.Reconciling && !servedFlags && !isExpiredError(currentState)
        val previousState = currentState
        setStateLocked(state)
        if (state == FlagsClientState.Ready || state == FlagsClientState.Stale) servedFlags = true
        effects.enqueue { debugLogger.logStateChange(previousState, state) }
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

    private fun setStateLocked(state: FlagsClientState) {
        currentState = state
        stateRevision++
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
            // With signing, a queued success can run after an expiry changed the state, so it reports the live
            // expiry outcome. Signing off keeps the outcome it had when it was queued.
            val live = if (error == null && signing != null) liveOutcome(state) else Outcome(state, error)
            effects.notifySafely {
                val liveError = live.error
                when {
                    callback is EvaluationContextOutcomeCallback && liveError == null -> callback.onSuccess(live.state)
                    callback is EvaluationContextOutcomeCallback && liveError != null ->
                        callback.onFailure(liveError, live.state)
                    liveError == null -> callback.onSuccess()
                    else -> callback.onFailure(liveError)
                }
            }
        }
    }

    private fun liveOutcome(state: FlagsClientState): Outcome {
        checkServedFlags()
        val live = synchronized(initializationTerminalLock) { currentState }
        val error = (live as? FlagsClientState.Error)?.error
        val expiry = if (error != null && isExpiry(error)) error else null
        // Only REQUIRED proof expiry moves Ready to Stale without a request.
        val required = signing?.configuration?.mode == ResponseSigningMode.REQUIRED
        return when {
            expiry != null -> Outcome(live, expiry)
            required && state == FlagsClientState.Ready && live == FlagsClientState.Stale -> Outcome(live, null)
            else -> Outcome(state, null)
        }
    }

    private fun isExpiry(error: Throwable): Boolean = error is FlagsExpiredException ||
        (error as? FlagsResponseSigningException)?.reason == ResponseSigningFailureReason.EXPIRED_PROOF

    private class Outcome(val state: FlagsClientState, val error: Throwable?)

    private object InlineExecutor : Executor {
        override fun execute(command: Runnable) = command.run()
    }

    companion object {
        private const val SUPERSEDED_MESSAGE = "A newer evaluation context replaced this request."
        private const val MILLIS_PER_SECOND = 1000L
        internal const val VERIFIED_FLAGS_STALE_MESSAGE =
            "The proof of the last verified flag assignments expired. The client keeps serving them as stale" +
                " until a new verified response arrives."
        internal const val VERIFIED_FLAGS_CLOCK_BEHIND_MESSAGE =
            "The device clock moved back before the last verified flag assignments. They are handled as expired" +
                " until the clock returns into their proof window."
        internal const val VERIFIED_FLAGS_EXPIRED_MESSAGE =
            "The proof of the last verified flag assignments expired. Evaluations return defaults" +
                " until a new verified response arrives."
        internal const val STALE_MESSAGE =
            "Flags reached `staleAfter`. The client serves them with reason STALE until a new response arrives."
        private const val FETCH_AND_STORE_OPERATION_NAME = "Fetch and store flags for evaluation context"
        private const val INVALID_RESPONSE_MESSAGE = "Unable to read the feature flags response."
        private const val NETWORK_REQUEST_FAILED_MESSAGE =
            "Unable to fetch feature flags. Please check your network connection."
    }
}

// The previous state comes from the manager: reading it from the state holder takes the holder lock.
private fun FlagsDebugLogger.logStateChange(previousState: FlagsClientState, state: FlagsClientState) {
    event(FlagsDebugEvent.PROVIDER_STATE_CHANGED) {
        mapOf(
            "previousState" to previousState.debugName(),
            FlagsDebugField.STATE to state.debugName(),
            FlagsDebugField.ERROR to (state as? FlagsClientState.Error)?.error
        )
    }
}

private fun FlagsDebugLogger.logInstalled(
    context: EvaluationContext,
    assignments: PrecomputedAssignments?,
    state: FlagsClientState
) {
    event(FlagsDebugEvent.CONFIGURATION_INSTALLED) {
        mapOf(
            "source" to "network",
            FlagsDebugField.CONTEXT to context.debugFields(),
            FlagsDebugField.FLAG_COUNT to assignments?.flags?.size,
            "obfuscated" to (assignments?.obfuscation != null),
            FlagsDebugField.STATE to state.debugName()
        )
    }
}
