/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal

import com.datadog.android.api.InternalLogger
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.flags.EXPIRED_MESSAGE
import com.datadog.android.flags.EvaluationContextCallback
import com.datadog.android.flags.FlagsClient
import com.datadog.android.flags.FlagsClientEventListener
import com.datadog.android.flags.FlagsConfiguration
import com.datadog.android.flags.FlagsSubscription
import com.datadog.android.flags.StateObservable
import com.datadog.android.flags._FlagsInternalProxy
import com.datadog.android.flags.internal.aggregation.EvaluationPrivacy
import com.datadog.android.flags.internal.aggregation.EvaluationTargetingKey
import com.datadog.android.flags.internal.aggregation.EvaluationTargetingKeyCache
import com.datadog.android.flags.internal.diagnostics.FlagsDebugEvent
import com.datadog.android.flags.internal.diagnostics.FlagsDebugField
import com.datadog.android.flags.internal.diagnostics.FlagsDebugLogger
import com.datadog.android.flags.internal.diagnostics.NoOpFlagsDebugLogger
import com.datadog.android.flags.internal.diagnostics.debugFields
import com.datadog.android.flags.internal.diagnostics.debugName
import com.datadog.android.flags.internal.evaluation.AssignmentAuthorization
import com.datadog.android.flags.internal.evaluation.EvaluationsManager
import com.datadog.android.flags.internal.evaluation.ExperimentationOptOut
import com.datadog.android.flags.internal.model.PrecomputedFlag
import com.datadog.android.flags.internal.model.SplitFeatureDestinations
import com.datadog.android.flags.internal.model.forDestination
import com.datadog.android.flags.internal.repository.FlagsRepository
import com.datadog.android.flags.model.ErrorCode
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.model.FlagsClientEvent
import com.datadog.android.flags.model.FlagsClientEventType
import com.datadog.android.flags.model.ResolutionDetails
import com.datadog.android.flags.model.ResolutionReason
import com.datadog.android.flags.model.UnparsedFlag
import com.datadog.android.flags.model.UnparsedFlagWithConsent
import com.datadog.android.flags.model.UnparsedFlagWithFeatures
import org.json.JSONObject

/**
 * Production implementation of [FlagsClient] that integrates with Datadog's flag evaluation system.
 *
 * This implementation fetches precomputed flag values from the local repository and handles
 * type conversion with appropriate fallback to default values.
 *
 * Thread safety: Resolve methods wait for persistence without the policy lock, then capture assignments and the
 * subject policy together under that lock. [setEvaluationContext] is thread-safe but triggers asynchronous background
 * operations for fetching updated flag evaluations.
 *
 * @param featureSdkCore the SDK core for logging and internal operations
 * @param evaluationsManager manages flag evaluations and network requests
 * @param flagsRepository local storage for precomputed flag values
 * @param flagsConfiguration configuration for the flags feature, narrowed by this client's options
 * @param rumEvaluationLogger responsible for sending flag evaluations to RUM.
 * @param exposureProcessor responsible for writing exposure batches to be sent to flags backend.
 * @param evaluationsFeature the evaluations subfeature for accessing processor and context (optional).
 * @param flagStateManager channel for managing state change listeners
 * @param evaluationTelemetryOptOutParameterEnabled whether this client accepts the local telemetry policy
 * @param experimentationOptOut validates the requested context before assignment resolution
 * @param assignmentAuthorization prevents resolving retained assignments for another authorized subject
 * @param trackExposures false to treat evaluations of this client as non-exposures, without recording them
 * @param debugLogger writes the context updates, evaluations and tracking decisions as debug records
 */
@Suppress("TooManyFunctions", "LargeClass") // All functions are necessary for flag evaluation lifecycle
internal class DatadogFlagsClient(
    internal val featureSdkCore: FeatureSdkCore,
    private val evaluationsManager: EvaluationsManager,
    private val flagsRepository: FlagsRepository,
    private val flagsConfiguration: FlagsConfiguration,
    private val rumEvaluationLogger: RumEvaluationLogger,
    private val exposureProcessor: EventsProcessor,
    private val evaluationsFeature: EvaluationsFeature?,
    flagStateManager: FlagsStateManager,
    internal val evaluationTelemetryOptOutParameterEnabled: Boolean,
    internal val experimentationOptOut: ExperimentationOptOut,
    private val assignmentAuthorization: AssignmentAuthorization =
        AssignmentAuthorization(null, experimentationOptOut.stateLock),
    private val trackExposures: Boolean = true,
    internal val debugLogger: FlagsDebugLogger = NoOpFlagsDebugLogger()
) : FlagsClient {

    private val evaluationDebugLogger = debugLogger.child(FlagsDebugEvent.COMPONENT_EVALUATION)

    private val replayTargetingKeyCache = EvaluationTargetingKeyCache()
    private val requestedTargetingKeyCache = EvaluationTargetingKeyCache()

    @Volatile
    private var evaluationTelemetryOptOut: Boolean = false
    private val telemetryLock = experimentationOptOut.stateLock
    private val subjectOptOut = mutableMapOf<String, Boolean>()
    private val pendingSubjects = mutableMapOf<String, Int>()
    private var requestedSubject: String? = null

    override val state: StateObservable = flagStateManager

    override fun onFirstFlags(listener: FlagsClientEventListener): FlagsSubscription {
        val unsubscribe = flagsRepository.firstFlags.whenComplete { keys ->
            val event = FlagsClientEvent(FlagsClientEventType.CONFIGURATION_CHANGED, keys)
            try {
                listener.onEvent(event)
            } catch (
                // Callbacks must not break other registrations or the delivering thread.
                @Suppress("TooGenericExceptionCaught")
                exception: Exception
            ) {
                featureSdkCore.internalLogger.log(
                    InternalLogger.Level.ERROR,
                    InternalLogger.Target.USER,
                    { "First flags callback failed" },
                    exception
                )
            }
        }
        return FlagsSubscription(unsubscribe)
    }

    // region FlagsClient

    /**
     * Sets the evaluation context and triggers a background fetch of precomputed flags.
     *
     * This method converts the public [EvaluationContext] to an internal format,
     * validates the context data, and asynchronously fetches updated flag evaluations
     * from the Datadog service. If experimentation opt-out validation fails, the client enters
     * [FlagsClientState.Error] and the callback receives a [com.datadog.android.flags.FlagsInvalidContextException].
     *
     * This method is thread-safe and non-blocking. Flag updates will be available
     * for subsequent resolve calls once the background operation completes.
     *
     * @param context The evaluation context containing targeting key and attributes.
     * Must contain a valid targeting key. An invalid experimentation opt-out timestamp fails the operation.
     * @param callback Optional callback to notify when the operation completes or fails.
     * Invoked on a background executor thread. See [EvaluationContextCallback] for timeout behavior.
     */
    override fun setEvaluationContext(context: EvaluationContext, callback: EvaluationContextCallback?) {
        setEvaluationContext(context, callback, null)
    }

    internal fun setEvaluationContext(
        context: EvaluationContext,
        callback: EvaluationContextCallback?,
        telemetryOptedOut: Boolean?
    ) {
        val snapshotContext = context.copy(attributes = context.attributes.toMap())
        debugLogger.event(FlagsDebugEvent.CONTEXT_RECEIVED) {
            mapOf(
                FlagsDebugField.CONTEXT to snapshotContext.debugFields(),
                "assignmentCredentialPresent" to
                    (snapshotContext.attributes[AssignmentAuthorization.ATTRIBUTE] != null)
            )
        }
        if (!evaluationTelemetryOptOutParameterEnabled) {
            evaluationsManager.updateEvaluationsForContext(snapshotContext, callback)
            return
        }
        val request = synchronized(telemetryLock) {
            // Register the typed decision and its request together, before any callbacks or dispatch.
            if (telemetryOptedOut != null) subjectOptOut[context.targetingKey] = telemetryOptedOut
            requestedSubject = context.targetingKey
            pendingSubjects[context.targetingKey] = (pendingSubjects[context.targetingKey] ?: 0) + 1
            val authorization = assignmentAuthorization.prepare(snapshotContext)
            experimentationOptOut.prepare(authorization.context, authorization)
        }
        evaluationsManager.updatePreparedEvaluations(request, callback) {
            synchronized(telemetryLock) {
                val installedSubject = flagsRepository.getAssignmentsSnapshot()?.context?.targetingKey
                val remaining = (pendingSubjects[context.targetingKey] ?: 1) - 1
                if (remaining == 0) {
                    pendingSubjects.remove(context.targetingKey)
                } else {
                    pendingSubjects[context.targetingKey] = remaining
                }
                subjectOptOut.keys.retainAll(pendingSubjects.keys + listOfNotNull(installedSubject, requestedSubject))
            }
        }
    }

    internal fun setEvaluationTelemetryOptOut(optOut: Boolean) {
        evaluationTelemetryOptOut = evaluationTelemetryOptOutParameterEnabled && optOut
    }

    internal fun checkServedFlags() = evaluationsManager.checkServedFlags()

    internal fun stop() {
        evaluationsManager.stop()
        debugLogger.event(FlagsDebugEvent.SHUTDOWN_COMPLETED) {
            mapOf(FlagsDebugField.STATE to state.getCurrentState().debugName())
        }
    }

    private fun isSubjectOptedOut(subject: String?): Boolean =
        evaluationTelemetryOptOut ||
            (subjectOptOut[requestedSubject] == true) || (subjectOptOut[subject] == true)

    private fun isEvaluationTelemetryOptedOut(context: EvaluationContext): Boolean =
        evaluationTelemetryOptOutParameterEnabled &&
            synchronized(telemetryLock) { isSubjectOptedOut(context.targetingKey) }

    /**
     * Resolves a boolean flag value.
     *
     * If the flag cannot be found, is not a boolean, or an error occurs, the default value is returned.
     *
     * @param flagKey The key of the flag to query. Cannot be null.
     * @param defaultValue The value to return if the flag cannot be found or resolved for any reason. Cannot be null.
     * @return The boolean value of the flag, or the default value if the flag cannot be resolved for any reason.
     */
    override fun resolveBooleanValue(flagKey: String, defaultValue: Boolean): Boolean =
        resolveValue(flagKey, defaultValue)

    /**
     * Resolves a string flag value.
     *
     * If the flag cannot be found, is not a string, or an error occurs, the default value is returned.
     *
     * @param flagKey The key of the flag to query. Cannot be null.
     * @param defaultValue The value to return if the flag cannot be found or resolved for any reason. Cannot be null.
     * @return The string value of the flag, or the default value if the flag cannot be resolved for any reason.
     */
    override fun resolveStringValue(flagKey: String, defaultValue: String): String = resolveValue(flagKey, defaultValue)

    /**
     * Resolves an integer flag value.
     *
     * If the flag cannot be found, is not an integer, or an error occurs, the default value is returned.
     *
     * @param flagKey The key of the flag to query. Cannot be null.
     * @param defaultValue The value to return if the flag cannot be found or resolved for any reason. Cannot be null.
     * @return The integer value of the flag, or the default value if the flag cannot be resolved for any reason.
     */
    override fun resolveIntValue(flagKey: String, defaultValue: Int): Int = resolveValue(flagKey, defaultValue)

    /**
     * Resolves a double flag value.
     *
     * If the flag cannot be found, is not a double, or an error occurs, the default value is returned.
     *
     * @param flagKey The key of the flag to query. Cannot be null.
     * @param defaultValue The value to return if the flag cannot be found or resolved for any reason. Cannot be null.
     * @return The double value of the flag, or the default value if the flag cannot be resolved for any reason.
     */
    override fun resolveDoubleValue(flagKey: String, defaultValue: Double): Double = resolveValue(flagKey, defaultValue)

    /**
     * Resolves a structured flag value.
     *
     * If the flag cannot be found or an error occurs, the default value is returned.
     *
     * @param flagKey The key of the flag to query. Cannot be null.
     * @param defaultValue The value to return if the flag cannot be found or resolved for any reason. Cannot be null.
     * @return The JSON object value of the flag, or the default value if the flag cannot be resolved for any reason.
     */
    override fun resolveStructureValue(flagKey: String, defaultValue: JSONObject): JSONObject =
        resolveValue(flagKey, defaultValue)

    /**
     * Resolves a structured flag value as a Map (overload).
     *
     * The returned Map contains no JSON types - all nested structures are recursively
     * converted to Maps and Lists with only primitives, null, and nested collections.
     *
     * If the flag cannot be found or an error occurs, the default value is returned.
     *
     * @param flagKey The key of the flag to query. Cannot be null.
     * @param defaultValue The map to return if the flag cannot be found or resolved.
     * @return The map value of the flag, or the default value if unavailable.
     */
    override fun resolveStructureValue(flagKey: String, defaultValue: Map<String, Any?>): Map<String, Any?> {
        val result = resolveValue(flagKey, defaultValue)
        return result
    }

    /**
     * Resolves a flag value with detailed resolution information.
     *
     * @param T The type of the flag value (Boolean, String, Int, Double, or JSONObject).
     * @param flagKey The key of the flag to query.
     * @param defaultValue The value to return if the flag cannot be retrieved or parsed.
     * @return [ResolutionDetails] with either the parsed value and metadata, or an error.
     */
    override fun <T : Any> resolve(flagKey: String, defaultValue: T): ResolutionDetails<T> {
        val resolution = evaluate(flagKey, defaultValue)

        return when (resolution) {
            is InternalResolution.Success -> {
                trackResolution(resolution)
                createSuccessResolution(resolution.flag, resolution.value, resolution.observeFullEvaluationData)
            }

            is InternalResolution.Error -> errorResolution(resolution)
        }
    }

    // endregion

    /**
     * Resolves like [resolve], but leaves the exposure to the caller, which records it with
     * [_FlagsInternalProxy.DeferredExposureResolution.recordExposure] once the evaluation has succeeded.
     */
    internal fun <T : Any> resolveDeferringExposure(
        flagKey: String,
        defaultValue: T
    ): _FlagsInternalProxy.DeferredExposureResolution<T> {
        val resolution = when (val result = evaluate(flagKey, defaultValue)) {
            is InternalResolution.Success -> result
            is InternalResolution.Error -> return _FlagsInternalProxy.DeferredExposureResolution(
                errorResolution(result),
                null,
                null
            )
        }
        val flag = resolution.flag
        val context = resolution.context
        trackEvaluationTelemetry(
            flagKey,
            flag,
            context,
            resolution.telemetryOptedOut,
            resolution.observeFullEvaluationData,
            context.targetingKey,
            resolution.telemetryTargetingKey
        )
        val details = createSuccessResolution(flag, resolution.value, resolution.observeFullEvaluationData)
        val skipReason = when {
            !trackExposures -> EXPOSURE_SKIP_DISABLED
            !flag.doLog -> EXPOSURE_SKIP_DO_LOG_FALSE
            flag.allocationKey.isBlank() -> EXPOSURE_SKIP_MISSING_ALLOCATION
            flag.variationKey.isBlank() -> EXPOSURE_SKIP_MISSING_VARIANT
            !isCurrentResolutionContext(context) -> EXPOSURE_SKIP_CONTEXT_NOT_CURRENT
            else -> null
        }
        return if (skipReason == null) {
            // The provider records the exposure later, so the decision is written when it does.
            _FlagsInternalProxy.DeferredExposureResolution(details, context) {
                val duplicate = if (isCurrentResolutionContext(context)) {
                    exposureProcessor.processEvent(flagKey, context, flag)
                } else {
                    null
                }
                val reason = when (duplicate) {
                    null -> EXPOSURE_SKIP_CONTEXT_NOT_CURRENT
                    true -> EXPOSURE_SKIP_DUPLICATE
                    false -> null
                }
                logExposureDecision(flagKey, flag, reason)
                duplicate
            }
        } else {
            logExposureDecision(flagKey, flag, skipReason)
            _FlagsInternalProxy.DeferredExposureResolution(details, context, null)
        }
    }

    private fun <T : Any> errorResolution(resolution: InternalResolution.Error<T>): ResolutionDetails<T> {
        trackErrorResolution(resolution)
        return createErrorResolution(
            flagKey = resolution.flagKey,
            defaultValue = resolution.defaultValue,
            errorCode = resolution.errorCode,
            errorMessage = resolution.errorMessage,
            observeFullEvaluationData = resolution.observeFullEvaluationData
        )
    }

    // region Private Implementation

    /**
     * Resolves a flag value by chaining internal resolution and tracking.
     *
     * This helper method simplifies the convenience methods by encapsulating the common pattern
     * of resolving a flag internally and then processing it through the tracking layer.
     *
     * @param T The type of the flag value
     * @param flagKey The key of the flag to query
     * @param defaultValue The default value to return if resolution fails
     * @return The resolved value or the default value
     */
    private fun <T : Any> resolveValue(flagKey: String, defaultValue: T): T =
        resolveTracked(evaluate(flagKey, defaultValue))

    private fun <T : Any> evaluate(flagKey: String, defaultValue: T): InternalResolution<T> {
        val resolution = readAndParseAssignment(flagKey, defaultValue)
        evaluationDebugLogger.event(FlagsDebugEvent.EVALUATION_COMPLETED) {
            evaluationDebugFields(defaultValue, resolution)
        }
        return resolution
    }

    private fun <T : Any> evaluationDebugFields(defaultValue: T, resolution: InternalResolution<T>): Map<String, Any?> {
        val fields = mutableMapOf<String, Any?>(
            FlagsDebugField.FLAG_KEY to resolution.flagKey,
            "requestedType" to FlagValueConverter.getTypeName(defaultValue::class),
            "defaultValue" to defaultValue
        )
        when (resolution) {
            is InternalResolution.Success -> {
                fields[FlagsDebugField.VALUE] = resolution.value
                fields[FlagsDebugField.VARIANT] = resolution.flag.variationKey
                fields[FlagsDebugField.ALLOCATION_KEY] = resolution.flag.allocationKey
                fields[FlagsDebugField.REASON] = resolution.flag.reason
                fields["doLog"] = resolution.flag.doLog
                fields[FlagsDebugField.CONTEXT] = resolution.context.debugFields()
            }

            is InternalResolution.Error -> {
                fields[FlagsDebugField.VALUE] = resolution.defaultValue
                fields[FlagsDebugField.REASON] = ResolutionReason.ERROR.name
                fields["errorCode"] = resolution.errorCode.name
                fields["errorMessage"] = resolution.errorMessage
                fields[FlagsDebugField.CONTEXT] = resolution.context?.debugFields()
            }
        }
        return fields
    }

    private fun writeEvaluationEvent(
        flagKey: String,
        context: EvaluationContext?,
        variantKey: String?,
        allocationKey: String?,
        errorCode: String?,
        errorMessage: String?,
        observeFullEvaluationData: Boolean,
        telemetryTargetingKey: String? = context?.targetingKey,
        preparedTargetingKey: EvaluationTargetingKey? = null,
        flag: UnparsedFlag? = null
    ) {
        evaluationsFeature?.processEvaluation(
            flagKey = flagKey,
            context = context,
            variantKey = variantKey,
            allocationKey = allocationKey,
            errorCode = errorCode,
            errorMessage = errorMessage,
            observeFullEvaluationData = observeFullEvaluationData,
            telemetryTargetingKey = telemetryTargetingKey,
            preparedTargetingKey = preparedTargetingKey ?: replayTargetingKeyCache.get(
                telemetryTargetingKey,
                observeFullEvaluationData
            ),
            features = (flag as? UnparsedFlagWithFeatures)?.features
                ?.forDestination(SplitFeatureDestinations.DESTINATION_EVALUATION).orEmpty()
        )
    }

    private fun logEvaluation(key: String, value: Any) {
        rumEvaluationLogger.logEvaluation(
            flagKey = key,
            value = value
        )
        evaluationDebugLogger.event(FlagsDebugEvent.RUM_ANNOTATION) {
            mapOf(
                FlagsDebugField.FLAG_KEY to key,
                FlagsDebugField.VALUE to value,
                "rumFeatureRegistered" to (rumEvaluationLogger !is NoOpRumEvaluationLogger)
            )
        }
    }

    // endregion

    // region InternalResolution

    private sealed class InternalResolution<T : Any> {
        abstract val flagKey: String
        abstract val telemetryOptedOut: Boolean

        data class Success<T : Any>(
            override val flagKey: String,
            val value: T,
            val flag: PrecomputedFlag,
            val context: EvaluationContext,
            val observeFullEvaluationData: Boolean = false,
            val telemetryTargetingKey: EvaluationTargetingKey? = null,
            override val telemetryOptedOut: Boolean = false
        ) : InternalResolution<T>()

        data class Error<T : Any>(
            override val flagKey: String,
            val defaultValue: T,
            val errorCode: ErrorCode,
            val errorMessage: String,
            val context: EvaluationContext? = null,
            val observeFullEvaluationData: Boolean = false,
            val telemetryTargetingKey: EvaluationTargetingKey? = null,
            override val telemetryOptedOut: Boolean = false
        ) : InternalResolution<T>()
    }

    private data class EvaluationSnapshot(
        val context: EvaluationContext?,
        val flag: PrecomputedFlag?,
        val telemetryOptedOut: Boolean,
        val observeFullEvaluationData: Boolean,
        val telemetryTargetingKey: EvaluationTargetingKey?,
        val errorCode: ErrorCode?,
        val flagsExpired: Boolean
    )

    private fun evaluationSnapshot(flagKey: String): EvaluationSnapshot {
        // A read after expires-at or past expireAfter changes the state at once, even before the timers run. The
        // age check comes after the persistence load, so it also applies to the loaded cache.
        flagsRepository.waitForPersistenceLoad()
        evaluationsManager.checkServedFlags()
        // Keep the subject decision alive until it has been captured with the
        // assignments. Repository reads inside this lock must not wait for persistence.
        return synchronized(telemetryLock) { readEvaluationSnapshot(flagKey) }
    }

    private fun readEvaluationSnapshot(flagKey: String): EvaluationSnapshot {
        val snapshot = flagsRepository.getEvaluationSnapshot(flagKey)
        val expiredContext = if (snapshot == null) flagsRepository.expiredContext() else null
        // Expired flags keep their context, so the opt-out policy can tell an expiry from a context change. The
        // authorization check does not get it: a rejection after the expiry is reported as itself.
        val policy = resolutionContext(snapshot?.context, optOutContext = snapshot?.context ?: expiredContext)
        val context = if (experimentationOptOut.enabled || policy.errorCode == ErrorCode.GENERAL) {
            policy.context
        } else {
            snapshot?.context
        }
        val observeFullEvaluationData = snapshot?.observeFullEvaluationData == true
        val telemetryTargetingKey = if (policy.errorCode != null) {
            requestedTargetingKeyCache.get(context?.targetingKey, observeFullEvaluationData)
        } else {
            snapshot?.telemetryTargetingKey ?: EvaluationTargetingKey.MISSING
        }
        return EvaluationSnapshot(
            context,
            snapshot?.flag,
            evaluationTelemetryOptOutParameterEnabled && isSubjectOptedOut(context?.targetingKey),
            observeFullEvaluationData,
            telemetryTargetingKey,
            policy.errorCode,
            flagsExpired = expiredContext != null && evaluationsManager.reportsExpiry(expiredContext)
        )
    }

    private fun <T : Any> unavailableResolution(
        flagKey: String,
        defaultValue: T,
        snapshot: EvaluationSnapshot
    ): InternalResolution.Error<T> {
        val ready = snapshot.context != null
        // A client whose flags passed expireAfter was ready, so the provider is not in its not-ready status.
        val expiredError = snapshot.errorCode == null && snapshot.flagsExpired
        val error = when {
            snapshot.errorCode != null -> snapshot.errorCode
            expiredError -> ErrorCode.GENERAL
            ready -> ErrorCode.FLAG_NOT_FOUND
            else -> ErrorCode.PROVIDER_NOT_READY
        }
        val message = if (expiredError) {
            EXPIRED_MESSAGE
        } else {
            unavailableResolutionMessage(error, experimentationOptOut.enabled)
        }
        return InternalResolution.Error(
            flagKey,
            defaultValue,
            error,
            message,
            context = snapshot.context,
            observeFullEvaluationData = snapshot.observeFullEvaluationData,
            telemetryTargetingKey = snapshot.telemetryTargetingKey,
            telemetryOptedOut = snapshot.telemetryOptedOut
        )
    }

    /**
     * Fetches a flag from the repository and parses its value to the expected type.
     *
     * This side-effect free function is the single source of truth for:
     * - Checking if the provider is ready (evaluation context has been set)
     * - Fetching flags from the repository
     * - Validating type compatibility via [FlagValueConverter]
     * - Parsing flag values using the [FlagValueConverter]
     *
     * @param T The type of the flag value to resolve
     * @param flagKey The flag key to resolve
     * @param defaultValue The default value (also determines expected type)
     * @return [InternalResolution.Success] with parsed value and metadata if resolution succeeded,
     *         [InternalResolution.Error] with default value and error details otherwise
     */
    @Suppress("ReturnCount") // Early returns for improved readability
    private fun <T : Any> readAndParseAssignment(
        flagKey: String,
        defaultValue: T
    ): InternalResolution<T> {
        val snapshot = evaluationSnapshot(flagKey)
        val context = snapshot.context
        val flag = snapshot.flag
        if (snapshot.errorCode != null || context == null || flag == null) {
            return unavailableResolution(flagKey, defaultValue, snapshot)
        }

        val conversionResult = FlagValueConverter.convert(
            variationValue = flag.variationValue,
            variationType = flag.variationType,
            targetType = defaultValue::class
        )

        return conversionResult.fold(
            onSuccess = { parsedValue ->
                InternalResolution.Success(
                    flagKey = flagKey,
                    value = parsedValue,
                    flag = flag,
                    context = context,
                    observeFullEvaluationData = snapshot.observeFullEvaluationData,
                    telemetryTargetingKey = snapshot.telemetryTargetingKey,
                    telemetryOptedOut = snapshot.telemetryOptedOut
                )
            },
            onFailure = { exception ->
                createConversionError(flagKey, defaultValue, flag.variationValue, snapshot, exception)
            }
        )
    }

    private fun <T : Any> createConversionError(
        flagKey: String,
        defaultValue: T,
        variationValue: String,
        snapshot: EvaluationSnapshot,
        exception: Throwable
    ): InternalResolution.Error<T> {
        val errorCode: ErrorCode
        val errorMessage: String

        when (exception) {
            is TypeMismatchException -> {
                errorCode = ErrorCode.TYPE_MISMATCH
                errorMessage = exception.message ?: "Type mismatch"
            }

            is UnsupportedVariationTypeException -> {
                errorCode = ErrorCode.PARSE_ERROR
                errorMessage = exception.message ?: "Unsupported variation type"
            }

            else -> {
                errorCode = ErrorCode.PARSE_ERROR
                val typeName = FlagValueConverter.getTypeName(defaultValue::class)
                errorMessage = "Failed to parse value '$variationValue' as $typeName"

                featureSdkCore.internalLogger.log(
                    InternalLogger.Level.WARN,
                    InternalLogger.Target.USER,
                    { "Flag '$flagKey': $errorMessage - ${exception.message}" }
                )
            }
        }

        return InternalResolution.Error(
            flagKey = flagKey,
            defaultValue = defaultValue,
            errorCode = errorCode,
            errorMessage = errorMessage,
            context = snapshot.context,
            observeFullEvaluationData = snapshot.observeFullEvaluationData,
            telemetryTargetingKey = snapshot.telemetryTargetingKey,
            telemetryOptedOut = snapshot.telemetryOptedOut
        )
    }

    // endregion

    // region Type Checking

    /**
     * Typed resolution layer that handles side effects for convenience methods.
     *
     * This helper method acts as a middle layer to the public API, handling:
     * - Exposure event tracking on successful resolution (via [trackFlagExposure])
     * - Type mismatch warning logs for developer feedback (via [InternalLogger])
     * - Returning the typed value on success or the default value on error
     *
     * @param T The type of the flag value
     * @param resolution The [InternalResolution] result from [readAndParseAssignment]
     * @return The resolved value from [InternalResolution.Success.value] on success,
     *         or [InternalResolution.Error.defaultValue] on error
     */
    private fun <T : Any> resolveTracked(resolution: InternalResolution<T>): T = when (resolution) {
        is InternalResolution.Success -> {
            trackResolution(resolution)
            resolution.value
        }

        is InternalResolution.Error -> {
            // Only log type mismatches as warnings to help developers identify configuration issues.
            // Other errors (FLAG_NOT_FOUND, PARSE_ERROR) are expected in normal operation.
            if (resolution.errorCode == ErrorCode.TYPE_MISMATCH) {
                featureSdkCore.internalLogger.log(
                    InternalLogger.Level.WARN,
                    InternalLogger.Target.USER,
                    { "Flag '${resolution.flagKey}': ${resolution.errorMessage}" }
                )
            }

            // Log evaluation events for errors
            trackErrorResolution(resolution)

            resolution.defaultValue
        }
    }

    // endregion

    // region Helper Methods

    private fun <T : Any> createSuccessResolution(
        precomputedFlag: PrecomputedFlag,
        value: T,
        observeFullEvaluationData: Boolean
    ): ResolutionDetails<T> =
        ResolutionDetails(
            value = value,
            variant = precomputedFlag.variationKey.takeIf { it.isNotBlank() },
            reason = parseReason(precomputedFlag.reason),
            errorCode = null,
            errorMessage = null,
            flagMetadata = buildMetadata(precomputedFlag, observeFullEvaluationData)
        )

    private fun buildMetadata(precomputedFlag: PrecomputedFlag, observeFullEvaluationData: Boolean): Map<String, Any> {
        val metadata = mutableMapOf<String, Any>()
        precomputedFlag.extraLogging.keys().forEach { key ->
            val value = precomputedFlag.extraLogging.opt(key)
            when (value) {
                is String, is Number, is Boolean -> if (!key.startsWith(RESERVED_METADATA_PREFIX)) metadata[key] = value
            }
        }
        if (precomputedFlag.allocationKey.isNotBlank()) {
            metadata["allocationKey"] = precomputedFlag.allocationKey
        }
        metadata[OBSERVE_FULL_EVALUATION_DATA_METADATA_KEY] = observeFullEvaluationData
        precomputedFlag.features.forEach { feature ->
            if (SplitFeatureDestinations.DESTINATION_HOOK in feature.destinations) {
                metadata[HOOK_FEATURE_METADATA_PREFIX + feature.key] = feature.value.scalar
            }
        }
        return metadata
    }

    private fun <T : Any> createErrorResolution(
        flagKey: String,
        defaultValue: T,
        errorCode: ErrorCode,
        errorMessage: String,
        observeFullEvaluationData: Boolean
    ): ResolutionDetails<T> = ResolutionDetails(
        value = defaultValue,
        variant = null,
        reason = ResolutionReason.ERROR,
        errorCode = errorCode,
        errorMessage = "Flag '$flagKey': $errorMessage",
        flagMetadata = mapOf(OBSERVE_FULL_EVALUATION_DATA_METADATA_KEY to observeFullEvaluationData)
    )

    private fun parseReason(reasonString: String): ResolutionReason? {
        if (reasonString.isBlank()) {
            return null
        }

        return try {
            ResolutionReason.valueOf(reasonString)
        } catch (e: IllegalArgumentException) {
            featureSdkCore.internalLogger.log(
                InternalLogger.Level.WARN,
                InternalLogger.Target.TELEMETRY,
                { "Unknown resolution reason: $reasonString - ${e.message}" }
            )
            // Unknown reason string - return null
            null
        }
    }

    private fun <T : Any> trackResolution(resolution: InternalResolution.Success<T>) {
        trackResolution(
            resolution.flagKey,
            resolution.flag,
            resolution.context,
            resolution.telemetryOptedOut,
            resolution.observeFullEvaluationData,
            preparedTargetingKey = resolution.telemetryTargetingKey
        )
    }

    private fun trackResolution(
        flagKey: String,
        flag: UnparsedFlag,
        context: EvaluationContext,
        telemetryOptedOut: Boolean,
        observeFullEvaluationData: Boolean = (flag as? UnparsedFlagWithConsent)?.observeFullEvaluationData == true,
        telemetryTargetingKey: String? = context.targetingKey,
        preparedTargetingKey: EvaluationTargetingKey? = null
    ) {
        trackFlagExposure(flagKey, flag, context)
        trackEvaluationTelemetry(
            flagKey,
            flag,
            context,
            telemetryOptedOut,
            observeFullEvaluationData,
            telemetryTargetingKey,
            preparedTargetingKey
        )
    }

    private fun trackEvaluationTelemetry(
        flagKey: String,
        flag: UnparsedFlag,
        context: EvaluationContext,
        telemetryOptedOut: Boolean,
        observeFullEvaluationData: Boolean,
        telemetryTargetingKey: String?,
        preparedTargetingKey: EvaluationTargetingKey?
    ) {
        if (telemetryOptedOut) {
            evaluationDebugLogger.event(FlagsDebugEvent.TRACKING_SKIPPED) {
                mapOf(FlagsDebugField.FLAG_KEY to flagKey, FlagsDebugField.REASON to "evaluation_telemetry_opt_out")
            }
            return
        }

        // RUM feature flag tracking - fires for all successful evaluations with a variant key
        if (flagsConfiguration.rumIntegrationEnabled && flag.variationKey.isNotBlank()) {
            logEvaluation(flagKey, flag.variationKey)
        }

        if (flagsConfiguration.trackEvaluations) {
            writeEvaluationEvent(
                flagKey = flagKey,
                context = context,
                variantKey = flag.variationKey,
                allocationKey = flag.allocationKey,
                errorCode = null,
                errorMessage = null,
                observeFullEvaluationData = observeFullEvaluationData,
                telemetryTargetingKey = telemetryTargetingKey,
                preparedTargetingKey = preparedTargetingKey,
                flag = flag
            )
        }
    }

    private fun <T : Any> trackErrorResolution(resolution: InternalResolution.Error<T>) {
        if (resolution.telemetryOptedOut || !flagsConfiguration.trackEvaluations) {
            return
        }

        writeEvaluationEvent(
            flagKey = resolution.flagKey,
            context = resolution.context,
            variantKey = null,
            allocationKey = null,
            errorCode = resolution.errorCode.name,
            errorMessage = resolution.errorMessage,
            observeFullEvaluationData = resolution.observeFullEvaluationData,
            preparedTargetingKey = resolution.telemetryTargetingKey
        )
    }

    // endregion

    // region Internal APIs exposed through _FlagsInternalProxy

    /**
     * Retrieves the installed flag assignments only when they belong to [context].
     *
     * Completion callbacks run after later requests can install, so a caller that reads assignments
     * for a specific request uses this variant.
     *
     * @return A map of flag key to an unparsed flag if the installed assignments were fetched for [context] and,
     * with an enabled opt-out mode, [context] is still the current request; null otherwise.
     */
    internal fun getFlagAssignmentsSnapshot(context: EvaluationContext): Map<String, UnparsedFlag>? {
        flagsRepository.waitForPersistenceLoad()
        evaluationsManager.checkServedFlags()
        val targetingContext = assignmentAuthorization.targetingContext(context)
        return synchronized(telemetryLock) {
            flagsRepository.getAssignmentsSnapshot()
                ?.takeIf { it.context == targetingContext && resolutionContext(it.context).errorCode == null }
                ?.flags
                ?.let { FlagValueConverter.exportable(it) }
        }
    }

    /**
     * Retrieves a snapshot of all flag assignments.
     *
     * Explicitly for use by the Datadog React Native SDK to get flags state snapshot for a given evaluation context.
     *
     * @return A map of flag key to an unparsed flag, or an empty map if no flags are available or the client is not ready.
     */
    internal fun getFlagAssignmentsSnapshot(): Map<String, UnparsedFlag> {
        flagsRepository.waitForPersistenceLoad()
        evaluationsManager.checkServedFlags()
        return synchronized(telemetryLock) {
            val snapshot = flagsRepository.getAssignmentsSnapshot()
            if (snapshot != null && resolutionContext(snapshot.context).errorCode == null) {
                FlagValueConverter.exportable(snapshot.flags)
            } else {
                emptyMap()
            }
        }
    }

    /**
     * Tracks the evaluation of a flag from an exact flags state snapshot.
     *
     * Supposed to be used by internal Datadog packages to track flag evaluations from an exact flags state snapshot.
     */
    internal fun trackFlagSnapshotEvaluation(
        flagKey: String,
        flag: UnparsedFlag,
        context: EvaluationContext,
        telemetryTargetingKey: String? = context.targetingKey
    ) {
        val targetingContext = assignmentAuthorization.targetingContext(context)
        val optedOut = synchronized(telemetryLock) {
            if (resolutionContext(targetingContext).errorCode != null) return
            isSubjectOptedOut(targetingContext.targetingKey)
        }
        trackResolution(
            flagKey,
            flag,
            targetingContext,
            optedOut,
            telemetryTargetingKey = telemetryTargetingKey
        )
    }

    /**
     * Records the exposure, and sends it unless exposure tracking is off.
     * A client without exposure tracking neither records nor sends it.
     */
    internal fun trackFlagExposure(flagKey: String, flag: UnparsedFlag, context: EvaluationContext) {
        if (!trackExposures || !flag.doLog) {
            val reason = if (trackExposures) EXPOSURE_SKIP_DO_LOG_FALSE else EXPOSURE_SKIP_DISABLED
            logExposureDecision(flagKey, flag, reason)
            return
        }
        val targetingContext = assignmentAuthorization.targetingContext(context)
        if (!isCurrentResolutionContext(targetingContext)) {
            logExposureDecision(flagKey, flag, EXPOSURE_SKIP_CONTEXT_NOT_CURRENT)
            return
        }
        val duplicate = exposureProcessor.processEvent(flagKey, targetingContext, flag)
        logExposureDecision(flagKey, flag, if (duplicate) EXPOSURE_SKIP_DUPLICATE else null)
    }

    // A null skip reason means the exposure went to the exposure writer, which applies the tracking consent.
    private fun logExposureDecision(flagKey: String, flag: UnparsedFlag, skipReason: String?) {
        evaluationDebugLogger.event(FlagsDebugEvent.EXPOSURE_DECISION) {
            mapOf(
                FlagsDebugField.FLAG_KEY to flagKey,
                "decision" to if (skipReason == null) "recorded" else "skipped",
                FlagsDebugField.REASON to skipReason,
                FlagsDebugField.ALLOCATION_KEY to flag.allocationKey,
                FlagsDebugField.VARIANT to flag.variationKey
            )
        }
    }

    internal fun trackFlagEvaluationEvent(
        flagKey: String,
        flag: UnparsedFlag?,
        context: EvaluationContext,
        errorCode: String?,
        observeFullEvaluationData: Boolean = (flag as? UnparsedFlagWithConsent)?.observeFullEvaluationData == true,
        telemetryTargetingKey: String? = context.targetingKey
    ) {
        val targetingContext = assignmentAuthorization.targetingContext(context)
        val policy = resolutionContext(targetingContext)
        val requestedError = flag == null && errorCode != null && policy.context == targetingContext
        if (policy.errorCode != null && !requestedError) return
        if (!flagsConfiguration.trackEvaluations || isEvaluationTelemetryOptedOut(targetingContext)) {
            return
        }

        // Hook errors can contain arbitrary customer data. Only forward standard OpenFeature codes.
        val sanitizedErrorCode = EvaluationPrivacy.errorCode(errorCode, null)
        writeEvaluationEvent(
            flagKey = flagKey,
            context = targetingContext,
            variantKey = flag?.variationKey.takeIf { sanitizedErrorCode == null },
            allocationKey = flag?.allocationKey.takeIf { sanitizedErrorCode == null },
            errorCode = sanitizedErrorCode,
            errorMessage = sanitizedErrorCode,
            observeFullEvaluationData = observeFullEvaluationData,
            telemetryTargetingKey = telemetryTargetingKey,
            flag = flag.takeIf { sanitizedErrorCode == null }
        )
    }

    internal fun trackFlagRumEvaluation(flagKey: String, variantKey: String, context: EvaluationContext) {
        val targetingContext = assignmentAuthorization.targetingContext(context)
        if (!isCurrentResolutionContext(targetingContext)) return
        if (flagsConfiguration.rumIntegrationEnabled && variantKey.isNotBlank() &&
            !isEvaluationTelemetryOptedOut(targetingContext)
        ) {
            logEvaluation(flagKey, variantKey)
        }
    }

    // endregion

    private fun isCurrentResolutionContext(targetingContext: EvaluationContext): Boolean =
        synchronized(telemetryLock) { resolutionContext(targetingContext).errorCode == null }

    private fun resolutionContext(
        installedContext: EvaluationContext?,
        optOutContext: EvaluationContext? = installedContext
    ): ExperimentationOptOut.ResolutionContext {
        val optOut = experimentationOptOut.resolutionContext(optOutContext)
        val authorization = assignmentAuthorization.resolutionContext(installedContext)
        return when {
            optOut.errorCode == ErrorCode.INVALID_CONTEXT -> optOut
            authorization.errorCode != null -> ExperimentationOptOut.ResolutionContext(
                authorization.context ?: EvaluationContext.EMPTY,
                authorization.errorCode
            )

            else -> optOut
        }
    }

    private companion object {
        const val OBSERVE_FULL_EVALUATION_DATA_METADATA_KEY = "__dd_observe_full_evaluation_data"
        const val RESERVED_METADATA_PREFIX = "__dd_"
        const val HOOK_FEATURE_METADATA_PREFIX = "__dd_feature."

        // Exposure skip reasons. They match the browser SDK reasons.
        const val EXPOSURE_SKIP_DISABLED = "exposures_disabled"
        const val EXPOSURE_SKIP_DO_LOG_FALSE = "do_log_false"
        const val EXPOSURE_SKIP_MISSING_ALLOCATION = "missing_allocation"
        const val EXPOSURE_SKIP_MISSING_VARIANT = "missing_variant"
        const val EXPOSURE_SKIP_CONTEXT_NOT_CURRENT = "context_not_current"
        const val EXPOSURE_SKIP_DUPLICATE = "duplicate"
    }
}

private fun unavailableResolutionMessage(error: ErrorCode, experimentationOptOutEnabled: Boolean): String =
    when (error) {
        ErrorCode.GENERAL -> AssignmentAuthorization.AUTHORIZATION_FAILED
        ErrorCode.INVALID_CONTEXT -> ExperimentationOptOut.INVALID_CONTEXT_MESSAGE
        ErrorCode.FLAG_NOT_FOUND -> "Flag not found"
        ErrorCode.PARSE_ERROR,
        ErrorCode.TYPE_MISMATCH,
        ErrorCode.PROVIDER_NOT_READY -> if (experimentationOptOutEnabled) {
            "Assignments for the current evaluation context are not available."
        } else {
            "Provider not ready - call setEvaluationContext() before resolving flags"
        }
    }
