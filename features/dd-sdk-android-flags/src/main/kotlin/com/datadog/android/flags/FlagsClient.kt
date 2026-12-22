/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags

import com.datadog.android.Datadog
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.SdkCore
import com.datadog.android.api.feature.Feature.Companion.FLAGS_EVALUATIONS_FEATURE_NAME
import com.datadog.android.api.feature.Feature.Companion.FLAGS_FEATURE_NAME
import com.datadog.android.api.feature.Feature.Companion.RUM_FEATURE_NAME
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.api.storage.datastore.DataStoreHandler
import com.datadog.android.core.InternalSdkCore
import com.datadog.android.core.internal.utils.executeSafe
import com.datadog.android.flags.internal.DatadogFlagsClient
import com.datadog.android.flags.internal.DefaultRumEvaluationLogger
import com.datadog.android.flags.internal.EvaluationsFeature
import com.datadog.android.flags.internal.FlagsFeature
import com.datadog.android.flags.internal.FlagsStateManager
import com.datadog.android.flags.internal.LogWithPolicy
import com.datadog.android.flags.internal.NoOpFlagsClient
import com.datadog.android.flags.internal.NoOpRumEvaluationLogger
import com.datadog.android.flags.internal.RumEvaluationLogger
import com.datadog.android.flags.internal.diagnostics.FlagsDebugEvent
import com.datadog.android.flags.internal.diagnostics.FlagsDebugField
import com.datadog.android.flags.internal.diagnostics.LogcatFlagsDebugLogger
import com.datadog.android.flags.internal.diagnostics.UUIDv7Generator
import com.datadog.android.flags.internal.evaluation.AssignmentAuthorization
import com.datadog.android.flags.internal.evaluation.EvaluationCallbackDispatcher
import com.datadog.android.flags.internal.evaluation.EvaluationsManager
import com.datadog.android.flags.internal.evaluation.ExperimentationOptOut
import com.datadog.android.flags.internal.net.PrecomputedAssignmentsDownloader
import com.datadog.android.flags.internal.net.PrecomputedAssignmentsRequestFactory
import com.datadog.android.flags.internal.persistence.FlagsPersistenceManager
import com.datadog.android.flags.internal.repository.AgeLimit
import com.datadog.android.flags.internal.repository.DefaultFlagsRepository
import com.datadog.android.flags.internal.repository.FlagsRepository
import com.datadog.android.flags.internal.repository.NoOpFlagsRepository
import com.datadog.android.flags.internal.repository.SigningFlagsRepository
import com.datadog.android.flags.internal.repository.net.PrecomputeMapper
import com.datadog.android.flags.internal.selection.FlagSelection
import com.datadog.android.flags.internal.selection.FlagSelectionResult
import com.datadog.android.flags.internal.signing.ResponseSigningContext
import com.datadog.android.flags.internal.signing.ResponseSigningSite
import com.datadog.android.flags.internal.signing.ResponseSigningTelemetry
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.model.FlagsClientState
import com.datadog.android.flags.model.ResolutionDetails
import com.datadog.android.internal.utils.DDCoreStateHolder
import org.json.JSONObject

/**
 * Client interface for evaluating feature flags and experiments.
 *
 * This interface defines the public API that applications use to retrieve feature flag values.
 * It follows the OpenFeature specification closely, to simplify implementing the OpenFeature
 * Provider API on top.
 *
 * ## Usage
 *
 * To create a [FlagsClient], use the [Builder]:
 * ```
 * // Default client
 * val client = FlagsClient.Builder().build()
 *
 * // Named client
 * val client = FlagsClient.Builder("analytics").build()
 *
 * // Without exposures or evaluation telemetry, for example to preview a value
 * val client = FlagsClient.Builder("preview")
 *     .trackExposures(false)
 *     .trackEvaluations(false)
 *     .build()
 * ```
 *
 * To retrieve an existing [FlagsClient], use [get]:
 * ```
 * val client = FlagsClient.get("analytics")
 * ```
 */
interface FlagsClient {

    /**
     * Invokes [listener] once with the keys from the first installed cached or downloaded flags,
     * including an empty configuration. Missing or invalid cache does not trigger this callback.
     * Obfuscated configurations return an empty key list because the original keys are not available.
     * Each registration receives a separate event with a copy of the retained first keys,
     * even after subsequent flag updates.
     * Replaying an available result reads retained memory and does not perform I/O.
     * If the first result is available, delivery is immediate on the calling thread; otherwise it runs
     * on a dedicated background thread. Exceptions from callbacks are logged and isolated; Errors are not caught.
     * Pending callbacks are retained until delivery or cancellation. Unsubscribe the returned subscription
     * when the owner is destroyed to release captured references if flags never become available.
     * Unsubscription is thread-safe and idempotent. A callback already claimed
     * for delivery may still run; cancellation does not interrupt or wait for it.
     * Immediate replay may occur before this method returns; cancellation cannot undo delivery.
     * This notification does not imply readiness. In enabled experimentation opt-out modes, cached keys can
     * arrive before a matching evaluation context is set. Resolution then returns application defaults.
     * Setting the context does not trigger a second first-flags notification. Dispatch UI work appropriately.
     */
    fun onFirstFlags(listener: FlagsClientEventListener): FlagsSubscription

    /**
     * Sets the [EvaluationContext] for flag resolution.
     *
     * The context is used to determine which flag values to return based on user targeting
     * rules. This method triggers a background fetch of updated flag evaluations.
     *
     * This method returns immediately without blocking. The actual context update and flag
     * fetching happen asynchronously on a background thread.
     * For the first context, the configured initialization timeout bounds the callback wait.
     * The operation continues after a timeout and can make the client ready later.
     *
     * In enabled experimentation opt-out modes, assignments are unavailable until they match this context,
     * including when the timestamp attribute is absent. Resolutions return defaults with PROVIDER_NOT_READY.
     * An invalid timestamp prevents the assignment request and fails with [FlagsInvalidContextException].
     * When experimentation opt-out or subject-authorization ordering is active, if a newer context replaces this
     * request before its result is processed, the callback fails with [FlagsContextSupersededException], unless its
     * initialization timeout already completed it.
     * An exact subject-authorization rejection fails with [FlagsAssignmentAuthorizationException]. Eligible cached
     * assignments can remain available in [FlagsClientState.Stale] while the callback reports the failed refresh.
     *
     * @param context The [EvaluationContext] containing targeting key and attributes.
     * @param callback Optional callback to notify when the operation completes or fails.
     */
    fun setEvaluationContext(context: EvaluationContext, callback: EvaluationContextCallback? = null)

    /**
     * Resolves a boolean flag value.
     *
     * @param flagKey The unique identifier of the flag to resolve.
     * @param defaultValue The value to return if the flag cannot be retrieved or parsed.
     * @return The boolean value of the flag, or the default value if unavailable.
     */
    fun resolveBooleanValue(flagKey: String, defaultValue: Boolean): Boolean

    /**
     * Resolves a string flag value.
     *
     * @param flagKey The unique identifier of the flag to resolve.
     * @param defaultValue The value to return if the flag cannot be retrieved or parsed.
     * @return The string value of the flag, or the default value if unavailable.
     */
    fun resolveStringValue(flagKey: String, defaultValue: String): String

    /**
     * Resolves a numeric flag value.
     *
     * Any numeric flag type is accepted. A fractional value, such as `1.2`, resolves to the nearest [Double]. A
     * whole value resolves only when the [Double] has exactly that value. A value such as `9007199254740993` or
     * `1e300` returns the default value. So does a nonzero value that rounds to zero, such as `1e-400`, a value
     * that can't be parsed, such as `NaN`, and a value longer than 64 characters whose [Double] is zero or 2^53 or
     * more in magnitude.
     *
     * @param flagKey The unique identifier of the flag to resolve.
     * @param defaultValue The value to return if the flag cannot be retrieved or parsed.
     * @return The numeric value of the flag as a double, or the default value if unavailable.
     */
    fun resolveDoubleValue(flagKey: String, defaultValue: Double): Double

    /**
     * Resolves an integer flag value.
     *
     * Any numeric flag resolves when its value is a whole number within [Int] range, such as `5` or `5.0`. A fractional
     * value, such as `1.2`, or a value outside [Int] range returns the default value. So does a value longer than
     * 64 characters, unless it is a plain integer within [Int] range.
     *
     * @param flagKey The unique identifier of the flag to resolve.
     * @param defaultValue The value to return if the flag cannot be retrieved or parsed.
     * @return The integer value of the flag, or the default value if unavailable.
     */
    fun resolveIntValue(flagKey: String, defaultValue: Int): Int

    /**
     * Resolves a structured flag value as a [JSONObject].
     *
     * @param flagKey The unique identifier of the flag to resolve.
     * @param defaultValue The value to return if the flag cannot be retrieved or parsed.
     * @return The JSON object value of the flag, or the default value if unavailable.
     */
    fun resolveStructureValue(flagKey: String, defaultValue: JSONObject): JSONObject

    /**
     * Resolves a structured flag value as a Map.
     *
     * The returned Map contains only primitives (String, Int, Long, Double, Boolean),
     * null values, nested Maps, and Lists. All nested structures are recursively
     * converted.
     *
     * This method is useful for integrations that prefer working with Kotlin collections
     * over JSON types.
     *
     * @param flagKey The unique identifier of the flag to resolve.
     * @param defaultValue The map to return if the flag cannot be retrieved or parsed.
     * @return The map value of the flag, or the default value if unavailable.
     */
    fun resolveStructureValue(flagKey: String, defaultValue: Map<String, Any?>): Map<String, Any?>

    /**
     * Resolves a flag value with detailed resolution information.
     *
     * This is the core resolution method that provides comprehensive details about the flag
     * resolution process, including the resolved value, variant identifier, resolution reason,
     * error information, and any associated metadata.
     *
     * ## Usage Examples
     *
     * ```kotlin
     * // Boolean flag
     * val boolResult = client.resolve("feature-enabled", false)
     * if (boolResult.errorCode == null) {
     *     println("Feature is ${boolResult.value}, variant: ${boolResult.variant}")
     * }
     *
     * // String flag
     * val stringResult = client.resolve("api-endpoint", "https://default.com")
     * println("Using endpoint: ${stringResult.value}")
     *
     * // With metadata
     * val result = client.resolve("experiment", "control")
     * result.flagMetadata?.let { metadata ->
     *     println("Experiment metadata: $metadata")
     * }
     * ```
     *
     * @param T The type of the flag value (Boolean, String, Int, Double, or JSONObject). Must be non-null.
     * @param flagKey The unique identifier of the flag to resolve.
     * @param defaultValue The value to return if the flag cannot be retrieved or parsed. Cannot be null.
     * @return [ResolutionDetails] containing the value, variant, reason, error info, and metadata.
     */
    fun <T : Any> resolve(flagKey: String, defaultValue: T): ResolutionDetails<T>

    /**
     * Observable interface for tracking client state changes.
     *
     * Provides three ways to observe state:
     * - Synchronous: [StateObservable.getCurrentState] for immediate queries (Java-friendly)
     * - Callback: [StateObservable.addListener] for traditional observers (Java-friendly)
     *
     * Example:
     * ```kotlin
     * // Synchronous
     * val current = client.state.getCurrentState()
     *
     * // Callback
     * client.state.addListener(listener)
     * ```
     */
    val state: StateObservable

    /**
     * Builder for creating [FlagsClient] instances with custom configuration.
     *
     * The builder uses a selective override pattern: configuration fields set explicitly
     * on the builder override the defaults from [FlagsFeature]. Fields not set on the
     * builder use the feature-level defaults.
     *
     * ## Usage Examples
     *
     * Default [FlagsClient]:
     * ```
     * val client = FlagsClient.Builder().build()
     * ```
     *
     * Named [FlagsClient]:
     * ```
     * val client = FlagsClient.Builder("analytics").build()
     * ```
     *
     * With custom SDK core:
     * ```
     * val client = FlagsClient.Builder(sdkCore = customCore)
     *     .build()
     * ```
     */
    class Builder {
        private val name: String
        private val sdkCore: FeatureSdkCore
        private var experimentationOptOutMode = ExperimentationOptOutMode.DISABLED
        private var evaluationTelemetryOptOutParameterEnabled: Boolean = false
        private var trackExposures: Boolean = true
        private var trackEvaluations: Boolean = true

        /**
         * Controls how this client uses the subject's `dd_experimentation_opt_out_at` attribute.
         * Configure this before building the client. An existing named client retains its configuration.
         *
         * @param mode the opt-out mode. Defaults to [ExperimentationOptOutMode.DISABLED].
         * @return this [Builder] instance.
         */
        fun experimentationOptOutMode(mode: ExperimentationOptOutMode): Builder = apply {
            experimentationOptOutMode = mode
        }

        /**
         * Creates a builder for a named [FlagsClient].
         *
         * The name is used to identify and retrieve this [FlagsClient] later via [get].
         * Multiple [FlagsClient] instances with different names can coexist within the same [SdkCore].
         *
         * @param name the client name. Must be non-empty.
         * @param sdkCore the SDK instance to associate with this client. Defaults to main instance.
         */
        constructor(name: String = DEFAULT_CLIENT_NAME, sdkCore: SdkCore = Datadog.getInstance()) {
            this.name = name.ifBlank {
                val flagsFeature = (sdkCore as FeatureSdkCore)
                    .getFeature(FLAGS_FEATURE_NAME)
                    ?.unwrap<FlagsFeature>()
                flagsFeature?.logErrorWithPolicy(
                    message = "FlagsClient name cannot be blank. Using default client name",
                    level = InternalLogger.Level.ERROR,
                    shouldCrashInStrict = true
                )
                DEFAULT_CLIENT_NAME
            }
            this.sdkCore = sdkCore as FeatureSdkCore
        }

        /**
         * Enables the local evaluation telemetry opt-out parameter for this client.
         *
         * Disabled by default. When enabled, [setEvaluationTelemetryOptOut] controls new evaluation
         * telemetry and automatic RUM flag annotations. Flag values and exposures remain unchanged.
         * OpenFeature accepts only Boolean `true` in `dd_evaluation_telemetry_opt_out`.
         *
         * @param enabled whether to enable the parameter.
         * @return this [Builder] instance.
         */
        fun enableEvaluationTelemetryOptOutParameter(enabled: Boolean): Builder = apply {
            evaluationTelemetryOptOutParameterEnabled = enabled
        }

        /**
         * Sets whether this client tracks exposures.
         *
         * Enabled by default. When disabled, evaluations through this client are not exposures: they send no exposure
         * events and are not recorded for deduplication, so a later evaluation of the same flag and subject through
         * another client still sends its exposure. Flag values are unchanged. This can only narrow
         * [FlagsConfiguration.Builder.trackExposures]; it never enables exposures that the feature configuration
         * disables. Configure this before building the client. An existing named client retains its configuration,
         * so use a separate client name for each set of tracking options.
         *
         * @param enabled whether this client tracks exposures.
         * @return this [Builder] instance.
         */
        fun trackExposures(enabled: Boolean): Builder = apply {
            trackExposures = enabled
        }

        /**
         * Sets whether this client tracks evaluations.
         *
         * Enabled by default. When disabled, evaluations through this client send no evaluation telemetry and add no
         * RUM feature flag evaluations. Flag values and exposures are unchanged. This can only narrow
         * [FlagsConfiguration.Builder.trackEvaluations] and [FlagsConfiguration.Builder.rumIntegrationEnabled]; it
         * never enables them when the feature configuration disables them. Configure this before building the client.
         * An existing named client retains its configuration, so use a separate client name for each set of tracking
         * options.
         *
         * @param enabled whether this client tracks evaluations.
         * @return this [Builder] instance.
         */
        fun trackEvaluations(enabled: Boolean): Builder = apply {
            trackEvaluations = enabled
        }

        /**
         * Builds and registers a [FlagsClient] instance.
         *
         * This method:
         * 1. Validates the [FlagsFeature] is enabled
         * 2. Creates and registers the client
         * 3. Returns the created client or [NoOpFlagsClient] on failure
         *
         * If a [FlagsClient] with the same name already exists for this [SdkCore]:
         * - Logs a warning according to the graceful mode policy
         * - Returns the existing [FlagsClient]
         * - In strict mode (debug builds with gracefulModeEnabled=false), throws an exception
         *
         * @return the created [FlagsClient], existing client, or [NoOpFlagsClient].
         * @throws IllegalStateException in strict mode (debug builds with gracefulModeEnabled=false)
         *         if a client with the same name already exists. This prevents accidental duplicate
         *         client creation during development.
         */
        fun build(): FlagsClient {
            // Validate that the Flags feature is enabled
            val flagsFeature = sdkCore
                .getFeature(FLAGS_FEATURE_NAME)
                ?.unwrap<FlagsFeature>()

            if (flagsFeature == null) {
                // Feature not enabled - use fallback logging (no feature to determine policy)
                // Default to graceful behavior when feature not available
                val logger = sdkCore.internalLogger
                val logWithPolicy: LogWithPolicy = { message, level ->
                    logger.log(level, InternalLogger.Target.USER, { message })
                }

                logWithPolicy(
                    "Failed to create FlagsClient named '$name': Flags feature must be " +
                        "enabled first. Call Flags.enable() before creating clients. " +
                        "Operating in no-op mode.",
                    InternalLogger.Level.ERROR
                )

                return NoOpFlagsClient(
                    name = name,
                    reason = "Flags feature not enabled",
                    sdkCore = sdkCore,
                    logWithPolicy = logWithPolicy
                )
            }
            val evaluationsFeature = sdkCore
                .getFeature(FLAGS_EVALUATIONS_FEATURE_NAME)
                ?.unwrap<EvaluationsFeature>()

            return flagsFeature.getOrRegisterNewClient(name, experimentationOptOutMode) {
                createInternal(
                    configuration = flagsFeature.flagsConfiguration,
                    featureSdkCore = sdkCore,
                    flagsFeature = flagsFeature,
                    evaluationsFeature = evaluationsFeature,
                    name = name,
                    experimentationOptOutMode = experimentationOptOutMode,
                    evaluationTelemetryOptOutParameterEnabled = evaluationTelemetryOptOutParameterEnabled,
                    trackExposures = trackExposures,
                    trackEvaluations = trackEvaluations
                )
            }
        }
    }

    /**
     * Companion object providing static access to [FlagsClient] instances.
     *
     * This companion manages the retrieval of [FlagsClient] instances from the [FlagsFeature],
     * ensuring thread-safe access and proper lifecycle management.
     */
    companion object {
        private const val SIGNING_MILLIS_PER_SECOND = 1000
        private const val RESPONSE_SIGNING_DEFAULT_ENDPOINT_ONLY =
            "Flags response signing is supported only on the default flags endpoint of a Datadog site. A custom or" +
                " proxy flags endpoint has no pinned root."
        internal val RESPONSE_SIGNING_REQUIRED_UNAVAILABLE_MESSAGE =
            ResponseSigningFailureReason.UNSUPPORTED_SITE.message +
                " ResponseSigningMode.REQUIRED fails every flag fetch on this site or endpoint and sends no request." +
                " Remove ResponseSigningMode.REQUIRED or use ResponseSigningMode.OBSERVE."
        internal const val RESPONSE_SIGNING_OBSERVE_UNAVAILABLE_MESSAGE = RESPONSE_SIGNING_DEFAULT_ENDPOINT_ONLY +
            " ResponseSigningMode.OBSERVE has no effect on this site or endpoint: requests are sent without signing," +
            " and flags are not verified."
        private const val DEFAULT_CLIENT_NAME = "default"

        /**
         * Gets the [FlagsClient] with the specified name from the SDK core.
         *
         * If no [FlagsClient] exists with the given name, returns a [NoOpFlagsClient] that logs
         * errors according to the graceful mode policy.
         *
         * @param name the [FlagsClient] name. Defaults to "default".
         * @param sdkCore the SDK instance. Defaults to the default Datadog instance.
         * @return the [FlagsClient] with the specified name, or [NoOpFlagsClient] if not found.
         * @throws IllegalStateException in strict mode (debug builds with gracefulModeEnabled=false)
         *         if the client doesn't exist. This helps catch configuration errors during development.
         */
        @JvmOverloads
        @JvmStatic
        fun get(name: String = DEFAULT_CLIENT_NAME, sdkCore: SdkCore = Datadog.getInstance()): FlagsClient {
            val featureCore = sdkCore as FeatureSdkCore
            val logger = featureCore.internalLogger

            val flagsFeature = featureCore.getFeature(FLAGS_FEATURE_NAME)?.unwrap<FlagsFeature>()

            if (flagsFeature == null) {
                logger.log(
                    InternalLogger.Level.ERROR,
                    InternalLogger.Target.USER,
                    { "Flags feature is not enabled. Returning NoOpFlagsClient." }
                )

                // No feature available to log through, so we use the logger directly.
                return NoOpFlagsClient(
                    name = name,
                    reason = "Flags feature not enabled",
                    sdkCore = featureCore,
                    logWithPolicy = { message, level ->
                        logger.log(level, InternalLogger.Target.USER, { message })
                    }
                )
            }
            return flagsFeature.getClient(name) ?: handleClientNotFound(name, flagsFeature, sdkCore)
        }

        private fun handleClientNotFound(
            name: String,
            flagsFeature: FlagsFeature,
            sdkCore: FeatureSdkCore
        ): FlagsClient {
            val buildHint = if (name == DEFAULT_CLIENT_NAME) {
                "FlagsClient.Builder().build()"
            } else {
                "FlagsClient.Builder(\"$name\").build()"
            }

            // Client not found, in strict mode this call will crash the app.
            flagsFeature.logErrorWithPolicy(
                message = "No FlagsClient with name '$name' exists for SDK instance '${sdkCore.name}'. " +
                    "Create a client first using: $buildHint. " +
                    "Operating in no-op mode.",
                level = InternalLogger.Level.ERROR,
                shouldCrashInStrict = true
            )

            // Did not crash, not in strict mode, so return a NoOpFlagsClient that logs through the Feature's policy-driven logger.
            return NoOpFlagsClient(
                name = name,
                reason = "Client '$name' not found - get() called before build()",
                sdkCore = sdkCore,
                logWithPolicy = { message, level ->
                    flagsFeature.logErrorWithPolicy(message, level, shouldCrashInStrict = false)
                }
            )
        }

        // region Internal

        internal const val FLAGS_NETWORK_EXECUTOR_NAME = "flags-network"
        internal const val FLAGS_FIRST_FLAGS_EXECUTOR_NAME = "flags-first-flags"
        internal const val FLAGS_CALLBACK_EXECUTOR_NAME = "flags-callbacks"

        @Suppress("LongMethod")
        internal fun createInternal(
            configuration: FlagsConfiguration,
            featureSdkCore: FeatureSdkCore,
            flagsFeature: FlagsFeature,
            evaluationsFeature: EvaluationsFeature?,
            name: String,
            experimentationOptOutMode: ExperimentationOptOutMode = ExperimentationOptOutMode.DISABLED,
            evaluationTelemetryOptOutParameterEnabled: Boolean,
            trackExposures: Boolean = true,
            trackEvaluations: Boolean = true
        ): FlagsClient {
            // Client options only narrow the feature configuration.
            val clientConfiguration = configuration.copy(
                trackEvaluations = configuration.trackEvaluations && trackEvaluations,
                rumIntegrationEnabled = configuration.rumIntegrationEnabled && trackEvaluations
            )
            // Debug records and assignment requests share this ID, so a record can be matched to its requests.
            val providerInstanceId = UUIDv7Generator.generate(featureSdkCore.timeProvider.getDeviceTimestampMillis())
                .toString()
            val debugLogger = LogcatFlagsDebugLogger(
                featureSdkCore.internalLogger,
                featureSdkCore.timeProvider,
                name,
                providerInstanceId
            )
            debugLogger.event(FlagsDebugEvent.DEBUG_ENABLED) {
                debugEnabledFields(
                    clientConfiguration,
                    experimentationOptOutMode,
                    trackExposures,
                    evaluationTelemetryOptOutParameterEnabled
                )
            }
            debugLogger.event(FlagsDebugEvent.CONFIGURATION_SELECTION) {
                configurationSelectionFields(configuration.flagSelection, flagsFeature.flagSelectionResult)
            }
            val signingMode = configuration.responseSigning.mode
            val signingSetup = signingSetup(featureSdkCore, configuration, flagsFeature.signingContext)
            val signingContext = signingSetup?.first
            val unsupportedSigningError = unsupportedSigningError(signingMode, signingContext)
            val experimentationOptOut = ExperimentationOptOut(
                experimentationOptOutMode,
                signingContext?.lock ?: Any()
            )
            val assignmentAuthorization = AssignmentAuthorization(
                featureSdkCore.internalLogger,
                experimentationOptOut.stateLock
            )
            val networkExecutorService = featureSdkCore.createSingleThreadExecutorService(
                executorContext = FLAGS_NETWORK_EXECUTOR_NAME
            )
            val signing = signingSetup?.let { (context, site) ->
                configuration.responseSigningFactory?.state(
                    configuration.responseSigning,
                    site,
                    featureSdkCore.internalLogger,
                    context = context,
                    minimumNotBefore = flagsFeature.minimumNotBefore,
                    elapsedRealtimeMillis = { featureSdkCore.timeProvider.getDeviceElapsedRealtimeMillis() }
                ) {
                    featureSdkCore.timeProvider.getDeviceTimestampMillis() / SIGNING_MILLIS_PER_SECOND
                }
            }
            val deliverFirstFlags: (Runnable) -> Unit = { delivery ->
                val worker = featureSdkCore.createSingleThreadExecutorService(FLAGS_FIRST_FLAGS_EXECUTOR_NAME)
                try {
                    worker.executeSafe("Deliver first flags", featureSdkCore.internalLogger, delivery)
                } finally {
                    worker.shutdown()
                }
            }
            val datastore = featureSdkCore.getFeature(FLAGS_FEATURE_NAME)
                ?.dataStore
            datastore?.let { removeOtherModeEntries(it, name, signingMode) }
            val expireAfter = AgeLimit(configuration.expireAfterMs) {
                featureSdkCore.timeProvider.getDeviceElapsedRealtimeMillis()
            }
            val staleAfter = AgeLimit(configuration.staleAfterMs) {
                featureSdkCore.timeProvider.getDeviceElapsedRealtimeMillis()
            }
            val ordinaryRepository: (String?, Boolean) -> FlagsRepository = { scope, observeSigning ->
                if (datastore != null) {
                    DefaultFlagsRepository(
                        featureSdkCore = featureSdkCore,
                        dataStore = datastore,
                        instanceName = name,
                        flagSelection = flagsFeature.flagSelection,
                        experimentationOptOutMode = experimentationOptOutMode,
                        deliverFirstFlags = deliverFirstFlags,
                        responseSigningCacheScope = scope,
                        observeSigning = observeSigning,
                        expireAfter = expireAfter,
                        staleAfter = staleAfter,
                        debugLogger = debugLogger.child(FlagsDebugEvent.COMPONENT_CACHE)
                    )
                } else {
                    NoOpFlagsRepository()
                }
            }
            val flagsRepository = if (unsupportedSigningError != null) {
                NoOpFlagsRepository()
            } else {
                signing?.let {
                    SigningFlagsRepository(
                        { scope -> ordinaryRepository(scope, true) },
                        it,
                        deliverFirstFlags,
                        expireAfter,
                        staleAfter
                    )
                } ?: ordinaryRepository(null, false)
            }

            @Suppress("UnsafeThirdPartyFunctionCall") // The OkHttp builder setters only store a flag.
            val callFactory = if (signing == null) {
                featureSdkCore.createOkHttpCallFactory()
            } else {
                featureSdkCore.createOkHttpCallFactory {
                    followRedirects(false)
                    followSslRedirects(false)
                }
            }
            val assignmentsDownloader = PrecomputedAssignmentsDownloader(
                internalLogger = featureSdkCore.internalLogger,
                callFactory = callFactory,
                requestFactory = if (experimentationOptOut.enabled) {
                    PrecomputedAssignmentsRequestFactory(
                        featureSdkCore.internalLogger,
                        configuration.customFlagEndpoint,
                        flagSelection = flagsFeature.flagSelection,
                        experimentationOptOutMode = experimentationOptOutMode
                    )
                } else {
                    flagsFeature.precomputedRequestFactory
                },
                signing = signing,
                customEndpointConfigured = configuration.customFlagEndpoint != null,
                debugLogger = debugLogger.child(FlagsDebugEvent.COMPONENT_NETWORK)
            )

            val precomputeMapper = PrecomputeMapper(
                featureSdkCore.internalLogger,
                experimentationOptOutMode,
                debugLogger.child(FlagsDebugEvent.COMPONENT_CONFIGURATION)
            )

            val flagStateManager = FlagsStateManager(
                stateHolder = DDCoreStateHolder.create(
                    initialState = FlagsClientState.NotReady,
                    onStateChanged = FlagsStateListener::onStateChanged
                )
            )

            val evaluationsManager = EvaluationsManager(
                sdkCore = featureSdkCore,
                executorService = networkExecutorService,
                internalLogger = featureSdkCore.internalLogger,
                flagsRepository = flagsRepository,
                assignmentsReader = assignmentsDownloader,
                precomputeMapper = precomputeMapper,
                flagStateManager = flagStateManager,
                initializationTimeoutMs = configuration.initializationTimeoutMs,
                initializationTimeoutScheduler = flagsFeature.initializationTimeoutScheduler,
                signing = signing,
                ageCheckScheduler = flagsFeature.ageCheckScheduler,
                experimentationOptOut = experimentationOptOut,
                callbackExecutor = EvaluationCallbackDispatcher(featureSdkCore.internalLogger) {
                    featureSdkCore.createSingleThreadExecutorService(FLAGS_CALLBACK_EXECUTOR_NAME)
                },
                assignmentAuthorization = assignmentAuthorization,
                unsupportedSigningError = unsupportedSigningError,
                expireAfterMs = configuration.expireAfterMs,
                staleAfterMs = configuration.staleAfterMs,
                instanceId = providerInstanceId,
                debugLogger = debugLogger.child(FlagsDebugEvent.COMPONENT_PROVIDER)
            )

            val rumEvaluationLogger = createRumEvaluationLogger(featureSdkCore)

            return DatadogFlagsClient(
                featureSdkCore = featureSdkCore,
                evaluationsManager = evaluationsManager,
                flagsRepository = flagsRepository,
                flagsConfiguration = clientConfiguration,
                trackExposures = trackExposures,
                rumEvaluationLogger = rumEvaluationLogger,
                exposureProcessor = flagsFeature.processor,
                evaluationsFeature = evaluationsFeature,
                flagStateManager = flagStateManager,
                experimentationOptOut = experimentationOptOut,
                evaluationTelemetryOptOutParameterEnabled = evaluationTelemetryOptOutParameterEnabled,
                assignmentAuthorization = assignmentAuthorization,
                debugLogger = debugLogger
            )
        }

        // A mode change must not leave the other mode's persisted targeting data on disk.
        private fun removeOtherModeEntries(dataStore: DataStoreHandler, name: String, mode: ResponseSigningMode) {
            listOf(false, true).forEach { observeSigning ->
                val remove = when (mode) {
                    ResponseSigningMode.OFF -> observeSigning
                    ResponseSigningMode.OBSERVE -> false
                    ResponseSigningMode.REQUIRED -> true
                }
                if (!remove) return@forEach
                ExperimentationOptOutMode.values().forEach { optOut ->
                    listOf(false, true).forEach { selected ->
                        dataStore.removeValue(
                            FlagsPersistenceManager.stateKey(name, optOut, selected, observeSigning)
                        )
                    }
                }
            }
        }

        // No production anchor exists yet, so required signing off staging must not accept unsigned flags.
        private fun unsupportedSigningError(
            mode: ResponseSigningMode,
            signingContext: ResponseSigningContext?
        ): FlagsResponseSigningException? = if (mode == ResponseSigningMode.REQUIRED && signingContext == null) {
            FlagsResponseSigningException(ResponseSigningFailureReason.UNSUPPORTED_SITE)
        } else {
            null
        }

        /**
         * Only the staging flags endpoint has pinned anchors. Elsewhere OBSERVE keeps today's requests.
         *
         * A custom endpoint needs no site, so build() decides it. The site needs getDatadogContext(), which waits for
         * the core context executor, so the state reads it once, on the network worker before the first request.
         */
        private fun signingSetup(
            featureSdkCore: FeatureSdkCore,
            configuration: FlagsConfiguration,
            signingContext: ResponseSigningContext?
        ): Pair<ResponseSigningContext, () -> ResponseSigningSite>? {
            if (signingContext == null) return null
            val customEndpoint = configuration.customFlagEndpoint
            val signing = configuration.responseSigning
            // Without test roots, the environment of a custom endpoint does not depend on the site.
            val customUnavailable = customEndpoint != null && signing.testTrustedRoots.isEmpty() &&
                signing.environment(null, customEndpoint) == null
            if (customUnavailable) logSigningUnavailable(featureSdkCore.internalLogger, signing.mode)
            val site = lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
                val datadogContext = (featureSdkCore as? InternalSdkCore)?.getDatadogContext()
                val environment = signing.environment(datadogContext?.site, customEndpoint)
                if (environment == null) logSigningUnavailable(featureSdkCore.internalLogger, signing.mode)
                ResponseSigningSite(
                    environment,
                    datadogContext?.site?.intakeEndpoint?.let { ResponseSigningTelemetry.siteName(it) }.orEmpty(),
                    datadogContext?.sdkVersion.orEmpty()
                )
            }
            return if (customUnavailable) null else signingContext to { site.value }
        }

        private fun logSigningUnavailable(logger: InternalLogger, mode: ResponseSigningMode) {
            val required = mode == ResponseSigningMode.REQUIRED
            logger.log(
                if (required) InternalLogger.Level.ERROR else InternalLogger.Level.WARN,
                InternalLogger.Target.USER,
                {
                    if (required) {
                        RESPONSE_SIGNING_REQUIRED_UNAVAILABLE_MESSAGE
                    } else {
                        RESPONSE_SIGNING_OBSERVE_UNAVAILABLE_MESSAGE
                    }
                },
                onlyOnce = true
            )
        }

        // The endpoint can hold credentials, so the record says only whether one is set.
        private fun debugEnabledFields(
            configuration: FlagsConfiguration,
            experimentationOptOutMode: ExperimentationOptOutMode,
            trackExposures: Boolean,
            evaluationTelemetryOptOutParameterEnabled: Boolean
        ): Map<String, Any?> = mapOf(
            "destination" to "logcat",
            "filter" to FlagsFeature.LOG_TAG,
            "rawValues" to true,
            "refresh" to "initialization_or_context_change",
            "automaticPolling" to false,
            "options" to mapOf(
                "customFlagEndpointConfigured" to (configuration.customFlagEndpoint != null),
                "initializationTimeoutMs" to configuration.initializationTimeoutMs,
                "expireAfterMs" to configuration.expireAfterMs,
                "staleAfterMs" to configuration.staleAfterMs,
                "trackExposures" to (configuration.trackExposures && trackExposures),
                "trackEvaluations" to configuration.trackEvaluations,
                "rumIntegrationEnabled" to configuration.rumIntegrationEnabled,
                "gracefulModeEnabled" to configuration.gracefulModeEnabled,
                "flagSelectionConfigured" to (configuration.flagSelection != null),
                "experimentationOptOutMode" to experimentationOptOutMode,
                "evaluationTelemetryOptOutParameterEnabled" to evaluationTelemetryOptOutParameterEnabled
            )
        )

        // The requested selection is the configured value, and the effective selection is the value the requests send.
        private fun configurationSelectionFields(
            requested: FlagSelection?,
            result: FlagSelectionResult
        ): Map<String, Any?> = mapOf(
            "requested" to requested?.let { mapOf("tags" to it.tags, "keyPatterns" to it.keyPatterns) },
            "effective" to (result as? FlagSelectionResult.Selected)?.selection?.let {
                mapOf("tags" to it.tags, "keyPatterns" to it.keyPatterns)
            },
            FlagsDebugField.ERROR to (result as? FlagSelectionResult.Dropped)?.error?.reason
        )

        private fun createRumEvaluationLogger(featureSdkCore: FeatureSdkCore): RumEvaluationLogger {
            val rumFeatureScope = featureSdkCore.getFeature(RUM_FEATURE_NAME)

            return rumFeatureScope?.let {
                DefaultRumEvaluationLogger(it)
            } ?: NoOpRumEvaluationLogger()
        }
    }
}
