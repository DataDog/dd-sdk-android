/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.openfeature

import com.datadog.android.Datadog
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.SdkCore
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.flags.ExperimentalFlagsApi
import com.datadog.android.flags.ExperimentationOptOutMode
import com.datadog.android.flags._FlagsCoreInternalProxy
import com.datadog.android.flags._FlagsTrackingInternalProxy
import com.datadog.android.flags.model.UnparsedFlagWithConsent
import com.datadog.android.flags.openfeature.internal.adapters.convertToValue
import com.datadog.android.flags.openfeature.internal.adapters.hookFeatures
import com.datadog.android.flags.openfeature.internal.adapters.openFeatureErrorCode
import com.datadog.android.flags.openfeature.internal.adapters.toCoreContext
import com.datadog.android.flags.openfeature.internal.adapters.toEvaluationMetadata
import com.datadog.android.flags.openfeature.internal.adapters.toOpenFeatureError
import com.datadog.android.flags.openfeature.internal.exposure.DatadogProviderMetadata
import com.datadog.android.flags.openfeature.internal.exposure.ExposureAdmissionHook
import com.datadog.android.flags.openfeature.internal.exposure.ExposureDecisions
import com.datadog.android.flags.openfeature.internal.exposure.ExposureMetadata
import dev.openfeature.kotlin.sdk.EvaluationContext
import dev.openfeature.kotlin.sdk.FeatureProvider
import dev.openfeature.kotlin.sdk.Hook
import dev.openfeature.kotlin.sdk.ProviderEvaluation
import dev.openfeature.kotlin.sdk.ProviderMetadata
import dev.openfeature.kotlin.sdk.Value
import dev.openfeature.kotlin.sdk.events.OpenFeatureProviderEvents
import dev.openfeature.kotlin.sdk.exceptions.OpenFeatureError
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger

/**
 * An OpenFeature [FeatureProvider] that evaluates a [PortableFlagsConfiguration] that the application supplies, like
 * the browser SDK's `DatadogCoreProvider`.
 *
 * The provider makes no request. Give it a configuration that you fetched or saved, with [setConfiguration], before or
 * after you set it with OpenFeature:
 *
 * ```kotlin
 * val provider = DatadogCoreProvider.Builder().build()
 * provider.setConfiguration(PortableFlagsConfiguration.fromString(savedConfiguration))
 * OpenFeatureAPI.setProviderAndWait(provider, initialContext = ImmutableContext("user-123"))
 * val enabled = OpenFeatureAPI.getClient().getBooleanValue("new-checkout", false)
 * ```
 *
 * A precomputed configuration serves the context that it was fetched for. Rules serve any context. A context change
 * fetches nothing.
 *
 * When the Flags feature of the SDK instance is enabled, the provider sends exposures, evaluation events and RUM flag
 * evaluations, as its [com.datadog.android.flags.FlagsConfiguration] enables them. [Builder.recordExposures] and
 * [Builder.trackEvaluations] turn them off for this provider only. A repeat exposure follows the browser SDK's rule: it
 * is sent again when the subject, the assignment or the configuration changes. An [ExposureHook] gets the same
 * exposure decisions.
 *
 * Thread safety: all methods are thread-safe.
 */
@ExperimentalFlagsApi
class DatadogCoreProvider internal constructor(
    sdkCore: SdkCore,
    enableEvaluationTelemetryOptOutParameter: Boolean,
    experimentationOptOutMode: ExperimentationOptOutMode,
    private val recordExposures: Boolean,
    private val trackEvaluations: Boolean,
    private val tracking: _FlagsTrackingInternalProxy,
    private val exposureCacheDispatcher: CoroutineDispatcher = Dispatchers.IO
) : FeatureProvider {

    private val featureSdkCore = sdkCore as? FeatureSdkCore
    private val internalLogger = featureSdkCore?.internalLogger ?: InternalLogger.UNBOUND

    @Suppress("UnsafeThirdPartyFunctionCall") // The buffer capacity is positive.
    private val events = MutableSharedFlow<OpenFeatureProviderEvents>(
        extraBufferCapacity = EVENT_BUFFER_CAPACITY,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    private val core = _FlagsCoreInternalProxy(experimentationOptOutMode) { event ->
        events.tryEmit(providerEvent(event))
    }
    private val telemetryPolicy = EvaluationTelemetryPolicy(enableEvaluationTelemetryOptOutParameter)
    private val exposureDecisions = ExposureDecisions()
    private val nextDecisionId = AtomicInteger(0)

    /** The provider name, `datadog-core`, as in the browser. */
    override val metadata: ProviderMetadata = DatadogProviderMetadata(PROVIDER_NAME, exposureDecisions, internalLogger)

    /**
     * The browser's provider hook: in the final stage, it completes the exposure decision of a successful evaluation,
     * which records the exposure and sends it when it is new.
     */
    override val hooks: List<Hook<*>> = listOf(ExposureAdmissionHook(exposureDecisions))

    /**
     * Returns the installed configuration, like the browser's `getConfiguration`.
     *
     * @return the configuration, or null before the first [setConfiguration].
     */
    fun getConfiguration(): PortableFlagsConfiguration? =
        core.getConfiguration()?.let { PortableFlagsConfiguration(it) }

    /**
     * Installs [configuration] in place of the previous one, like the browser's `setConfiguration`. A configuration
     * that carries an error is installed too.
     *
     * With a context set, the provider emits [OpenFeatureProviderEvents.ProviderError] when the configuration cannot
     * serve the context. Otherwise it emits [OpenFeatureProviderEvents.ProviderReady] the first time it can serve it,
     * then [OpenFeatureProviderEvents.ProviderConfigurationChanged].
     *
     * @param configuration the configuration.
     */
    fun setConfiguration(configuration: PortableFlagsConfiguration) {
        core.setConfiguration(configuration.configuration)
    }

    /**
     * Sets the context, as the browser's `initialize` does, then waits until the recorded exposures are loaded, so that
     * exposures recorded before a restart are repeats. A provider that does not record exposures does not wait.
     *
     * @throws OpenFeatureError when the configuration cannot serve the context: a parse error for a configuration
     * that cannot be read, an invalid context for a context that it was not computed for, and not ready without a
     * configuration.
     */
    @Throws(OpenFeatureError::class)
    override suspend fun initialize(initialContext: EvaluationContext?) {
        setContext(initialContext)
        if (!recordExposures) return
        @Suppress("UnsafeThirdPartyFunctionCall") // Cancellation propagates, as for any suspending call.
        withContext(exposureCacheDispatcher) { tracking.waitForExposureCache(EXPOSURE_CACHE_TIMEOUT_MS) }
    }

    /**
     * Sets the context, as the browser's `onContextChange` does. It fetches nothing.
     *
     * @throws OpenFeatureError when the configuration cannot serve the context, as for [initialize].
     */
    @Throws(OpenFeatureError::class)
    override suspend fun onContextSet(oldContext: EvaluationContext?, newContext: EvaluationContext) {
        setContext(newContext)
    }

    override fun getBooleanEvaluation(
        key: String,
        defaultValue: Boolean,
        context: EvaluationContext?
    ): ProviderEvaluation<Boolean> = resolve(key, defaultValue, context) { it }

    override fun getStringEvaluation(
        key: String,
        defaultValue: String,
        context: EvaluationContext?
    ): ProviderEvaluation<String> = resolve(key, defaultValue, context) { it }

    override fun getIntegerEvaluation(
        key: String,
        defaultValue: Int,
        context: EvaluationContext?
    ): ProviderEvaluation<Int> = resolve(key, defaultValue, context) { it }

    override fun getDoubleEvaluation(
        key: String,
        defaultValue: Double,
        context: EvaluationContext?
    ): ProviderEvaluation<Double> = resolve(key, defaultValue, context) { it }

    override fun getObjectEvaluation(
        key: String,
        defaultValue: Value,
        context: EvaluationContext?
    ): ProviderEvaluation<Value> = resolve(key, SENTINEL_DEFAULT_VALUE, context) { value ->
        // The sentinel comes back for every result without a served value, so the default needs no conversion.
        if (value === SENTINEL_DEFAULT_VALUE) defaultValue else convertToValue(value, internalLogger)
    }

    override fun shutdown() {
        // No-op: the provider holds no resources.
    }

    /**
     * Returns the events of [setConfiguration]. OpenFeature emits the events of [initialize] and [onContextSet].
     *
     * @return the events.
     */
    override fun observe(): Flow<OpenFeatureProviderEvents> = events

    /**
     * The browser's `initialize` and `onContextChange` checks: an error for a context that the configuration cannot
     * serve, as the browser's `toOpenFeatureError` picks it.
     */
    private fun setContext(context: EvaluationContext?) {
        telemetryPolicy.setContext(context)
        val failure = core.setContext(context.toCoreContext()) ?: return
        @Suppress("ThrowingInternalException") // OpenFeature's contract for initialize() and onContextSet().
        throw failure.toOpenFeatureError()
    }

    /**
     * The browser's `resolve`, with its provider hook and the tracking of the iOS provider:
     * 1. evaluate the context that OpenFeature passes with the core, which removes the assignment token and puts the
     * configuration ID in the flag metadata;
     * 2. register the exposure decision that [hooks] completes, with the verdict of the repeat rule in the metadata, as
     * the browser's `stampExposureCacheVerdict` does. Like the browser, the prerequisites that the served allocation
     * selected expose with it, first. Without [recordExposures], the decision is not an exposure, and the recorded
     * exposures are neither read nor written;
     * 3. send the evaluation events and the RUM flag evaluations, unless [trackEvaluations] is off or the subject opted
     * out of evaluation telemetry.
     */
    private fun <T : Any, V : Any> resolve(
        key: String,
        defaultValue: T,
        context: EvaluationContext?,
        value: (T) -> V
    ): ProviderEvaluation<V> {
        val evaluation = core.evaluate(key, defaultValue, context.toCoreContext())
        val details = evaluation.details
        val flag = evaluation.flag
        val evaluationTimestampMs = featureSdkCore?.timeProvider?.getDeviceTimestampMillis() ?: 0L
        val configurationId = details.flagMetadata[CONFIGURATION_ID] as? String
        val isRecorded = flag?.takeIf { recordExposures }
            ?.let { tracking.isExposureRecorded(key, it, evaluation.context, configurationId) }
        val recordExposure: (() -> Boolean?)? = if (flag != null && isRecorded != null) {
            { tracking.recordExposure(key, flag, evaluation.context, configurationId, evaluationTimestampMs) }
        } else {
            null
        }
        val hookFeatures = details.hookFeatures()
        val dependencies = dependencyDecisions(evaluation, evaluationTimestampMs)
        val hasDecision = recordExposure != null || hookFeatures.isNotEmpty() || dependencies.isNotEmpty()
        val metadata = details.flagMetadata.toMutableMap()
        flag?.let { metadata.putAll(assignmentMetadata(it)) }
        isRecorded?.let { metadata[EXPOSURE_CACHE_HIT] = it }
        // A decision ID makes the metadata unique, so it keys the decision of this evaluation.
        if (hasDecision) metadata[ExposureMetadata.DECISION_ID] = nextDecisionId.incrementAndGet()
        if (trackEvaluations && telemetryPolicy.allowsTelemetry(context)) {
            trackEvaluation(key, evaluation, evaluationTimestampMs)
        }
        val providerEvaluation = ProviderEvaluation(
            value = value(details.value),
            variant = details.variant,
            reason = evaluation.reason,
            errorCode = evaluation.errorCode?.let { openFeatureErrorCode(it) },
            errorMessage = details.errorMessage,
            metadata = metadata.toEvaluationMetadata()
        )
        if (hasDecision) {
            exposureDecisions.register(
                providerEvaluation.metadata,
                hookFeatures,
                evaluation.context,
                dependencies,
                recordExposure
            )
        }
        return providerEvaluation
    }

    /**
     * The exposure decisions of the prerequisites that the served allocation selected. Like the browser, only a served
     * value exposes its prerequisites. As for the requested flag, only a prerequisite whose allocation logs exposures
     * carries the configuration ID.
     */
    private fun dependencyDecisions(
        evaluation: _FlagsCoreInternalProxy.Evaluation<*>,
        evaluationTimestampMs: Long
    ): List<ExposureDecisions.Dependency> = evaluation.dependencies.mapNotNull { dependency ->
        val isServed = evaluation.errorCode == null && evaluation.details.variant != null
        val flag = dependency.flag?.takeIf { isServed && dependency.isSelected } ?: return@mapNotNull null
        val configurationId = evaluation.configurationId?.takeIf { flag.doLog }
        val isRecorded = if (recordExposures) {
            tracking.isExposureRecorded(dependency.flagKey, flag, evaluation.context, configurationId)
        } else {
            null
        }
        val recordExposure: (() -> Boolean?)? = if (isRecorded != null) {
            {
                tracking.recordExposure(
                    dependency.flagKey,
                    flag,
                    evaluation.context,
                    configurationId,
                    evaluationTimestampMs
                )
            }
        } else {
            null
        }
        ExposureDecisions.Dependency(
            dependency.flagKey,
            flag.variationKey,
            flag.allocationKey,
            ExposureDecisions.Decision(dependency.hookFeatures, evaluation.context, recordExposure = recordExposure)
        )
    }

    /**
     * Sends the evaluation events and the RUM flag evaluations. Like the browser, the events of the prerequisites come
     * first, failed ones included, and a served value also sends the RUM evaluations of the selected prerequisites.
     */
    private fun trackEvaluation(
        key: String,
        evaluation: _FlagsCoreInternalProxy.Evaluation<*>,
        evaluationTimestampMs: Long
    ) {
        val consent = evaluation.details.flagMetadata[OBSERVE_FULL_EVALUATION_DATA] == true
        for (dependency in evaluation.dependencies) {
            tracking.trackEvaluationEvent(
                dependency.flagKey,
                dependency.flag,
                evaluation.context,
                dependency.errorCode,
                observeFullEvaluationData = consent,
                evaluationTimestampMs = evaluationTimestampMs
            )
        }
        tracking.trackEvaluationEvent(
            key,
            evaluation.flag,
            evaluation.context,
            evaluation.errorCode,
            observeFullEvaluationData = consent,
            evaluationTimestampMs = evaluationTimestampMs
        )
        val variant = evaluation.details.variant
        if (evaluation.errorCode == null && variant != null) {
            for (dependency in evaluation.dependencies) {
                val dependencyVariant = dependency.flag?.variationKey
                if (dependency.isSelected && dependencyVariant != null) {
                    tracking.trackRumEvaluation(dependency.flagKey, dependencyVariant)
                }
            }
            tracking.trackRumEvaluation(key, variant)
        }
    }

    /**
     * Builds a [DatadogCoreProvider], with the options of the browser's `DatadogCoreProviderConfiguration`.
     *
     * @param sdkCore the SDK instance whose Flags feature tracks the evaluations. If not provided, the default instance
     * is used.
     */
    @ExperimentalFlagsApi
    class Builder @JvmOverloads constructor(private val sdkCore: SdkCore = Datadog.getInstance()) {

        private var enableEvaluationTelemetryOptOutParameter = false
        private var experimentationOptOutMode = ExperimentationOptOutMode.DISABLED
        private var recordExposures = true
        private var trackEvaluations = true

        /**
         * Enables the per-subject opt-out from evaluation telemetry with `dd_evaluation_telemetry_opt_out`, as
         * [com.datadog.android.flags.FlagsClient.Builder.enableEvaluationTelemetryOptOutParameter] does. When enabled,
         * boolean `true` in the evaluated context, or in the last context set, stops evaluation events and RUM flag
         * evaluations. Exposures are still sent, and the attribute stays available to targeting. Disabled by default.
         *
         * @param enabled whether the attribute is honored.
         * @return this [Builder] instance for method chaining.
         */
        fun enableEvaluationTelemetryOptOutParameter(enabled: Boolean): Builder = apply {
            enableEvaluationTelemetryOptOutParameter = enabled
        }

        /**
         * Sets how the subject's `dd_experimentation_opt_out_at` attribute applies, as
         * [com.datadog.android.flags.FlagsClient.Builder.experimentationOptOutMode] does. Use the same mode for
         * [PortableFlagsConfiguration.fetchPrecomputed]. The default is [ExperimentationOptOutMode.DISABLED].
         *
         * @param mode the mode.
         * @return this [Builder] instance for method chaining.
         */
        fun experimentationOptOutMode(mode: ExperimentationOptOutMode): Builder = apply {
            experimentationOptOutMode = mode
        }

        /**
         * Sets whether the evaluations of this provider are exposures, as the browser's `recordExposures` does. When
         * disabled, the provider sends no exposure, neither reads nor writes the recorded exposures, and an
         * [ExposureHook] gets [ExposureEvaluation.isExposure] false. A later evaluation of the same flag through
         * another provider still records its exposure. It only narrows what the
         * [com.datadog.android.flags.FlagsConfiguration] of the SDK instance enables. Enabled by default.
         *
         * @param enabled whether the evaluations are exposures.
         * @return this [Builder] instance for method chaining.
         */
        fun recordExposures(enabled: Boolean): Builder = apply {
            recordExposures = enabled
        }

        /**
         * Sets whether this provider sends evaluation events and RUM flag evaluations, as the browser's
         * `trackEvaluations` does. When disabled, the provider sends neither, and exposures do not change. It only
         * narrows what the [com.datadog.android.flags.FlagsConfiguration] of the SDK instance enables. Enabled by
         * default.
         *
         * @param enabled whether the evaluations are tracked.
         * @return this [Builder] instance for method chaining.
         */
        fun trackEvaluations(enabled: Boolean): Builder = apply {
            trackEvaluations = enabled
        }

        /**
         * Creates the provider, without a configuration.
         *
         * @return the provider.
         */
        fun build(): DatadogCoreProvider = DatadogCoreProvider(
            sdkCore,
            enableEvaluationTelemetryOptOutParameter,
            experimentationOptOutMode,
            recordExposures,
            trackEvaluations,
            _FlagsTrackingInternalProxy(sdkCore)
        )
    }

    /**
     * The browser's evaluation telemetry policy of `DatadogCoreProvider`: with the option enabled, boolean `true` in
     * `dd_evaluation_telemetry_opt_out` stops evaluation telemetry, in the evaluated context or in the last context
     * set.
     */
    private class EvaluationTelemetryPolicy(private val enabled: Boolean) {

        @Volatile
        private var currentContextOptedOut = false

        fun setContext(context: EvaluationContext?) {
            currentContextOptedOut = enabled && isOptedOut(context)
        }

        fun allowsTelemetry(context: EvaluationContext?): Boolean =
            !enabled || !(isOptedOut(context) || currentContextOptedOut)

        private fun isOptedOut(context: EvaluationContext?): Boolean =
            context?.getValue(EVALUATION_TELEMETRY_OPT_OUT) == Value.Boolean(true)
    }

    private companion object {
        private const val PROVIDER_NAME = "datadog-core"
        private const val EVALUATION_TELEMETRY_OPT_OUT = "dd_evaluation_telemetry_opt_out"
        private const val EVENT_BUFFER_CAPACITY = 16

        // The client's default initialization timeout. The browser waits for its cache without a timeout.
        private const val EXPOSURE_CACHE_TIMEOUT_MS = 5_000L

        // The flag metadata keys of the browser's provider.
        private const val CONFIGURATION_ID = "__dd_core_configuration_id"
        private const val EXPOSURE_CACHE_HIT = "__dd_exposure_cache_hit"
        private const val OBSERVE_FULL_EVALUATION_DATA = "__dd_observe_full_evaluation_data"

        /**
         * The default of an object evaluation. Its type, [Any], requests a JSON object or array: the core serves a JSON
         * object as a [Map] and a JSON array as a [List], and returns this instance when it serves no value.
         */
        private val SENTINEL_DEFAULT_VALUE = Any()

        /** The browser's metadata of a served value that the core does not add. */
        private fun assignmentMetadata(flag: UnparsedFlagWithConsent): Map<String, Any> {
            val metadata = mutableMapOf<String, Any>(
                "doLog" to flag.doLog,
                "__dd_allocation_key" to flag.allocationKey,
                "__dd_do_log" to flag.doLog
            )
            flag.serialId?.let { serialId ->
                metadata["__dd_split_serial_id"] = if (serialId in Int.MIN_VALUE..Int.MAX_VALUE) {
                    serialId.toInt()
                } else {
                    serialId.toDouble()
                }
            }
            return metadata
        }

        private fun providerEvent(event: _FlagsCoreInternalProxy.Event): OpenFeatureProviderEvents = when (event) {
            _FlagsCoreInternalProxy.Event.Ready -> OpenFeatureProviderEvents.ProviderReady
            _FlagsCoreInternalProxy.Event.ConfigurationChanged ->
                OpenFeatureProviderEvents.ProviderConfigurationChanged
            is _FlagsCoreInternalProxy.Event.Error -> OpenFeatureProviderEvents.ProviderError(
                event.failure.toOpenFeatureError()
            )
        }
    }
}
