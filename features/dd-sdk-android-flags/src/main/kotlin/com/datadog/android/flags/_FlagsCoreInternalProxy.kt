/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags

import androidx.annotation.WorkerThread
import com.datadog.android.api.SdkCore
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.flags.internal.FlagsFeature
import com.datadog.android.flags.internal.evaluation.ExperimentationOptOut
import com.datadog.android.flags.internal.evaluation.FlagsCoreEvaluator
import com.datadog.android.flags.internal.net.PrecomputedAssignmentsDownloader
import com.datadog.android.flags.internal.net.PrecomputedAssignmentsRequestFactory
import com.datadog.android.flags.internal.net.PrecomputedConfigurationFetchResult
import com.datadog.android.flags.internal.net.PrecomputedConfigurationFetcher
import com.datadog.android.flags.internal.net.RulesConfigurationFetchResult
import com.datadog.android.flags.internal.net.RulesConfigurationFetcher
import com.datadog.android.flags.internal.selection.FlagSelection
import com.datadog.android.flags.internal.serialization.PortableContext
import com.datadog.android.flags.internal.serialization.PortableFlagsConfiguration
import com.datadog.android.flags.internal.serialization.PortableFlagsConfigurationCodec
import com.datadog.android.flags.model.ErrorCode
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.model.ResolutionDetails
import com.datadog.android.flags.model.UnparsedFlagWithConsent
import com.datadog.android.lint.InternalApi

/**
 * This class exposes internal methods that are used by other Datadog modules and cross-platform
 * frameworks. It is not meant for public use.
 *
 * DO NOT USE this class or its methods if you are not working on the internals of the Datadog SDK
 * or one of the cross-platform frameworks.
 *
 * Methods, members, and functionality of this class are subject to change without notice, as they
 * are not considered part of the public interface of the Datadog SDK.
 *
 * It opens the evaluation-only core, the portable configuration codec and the configuration fetches to the
 * OpenFeature `DatadogCoreProvider`, as the browser SDK's `DatadogCoreProvider` uses them. It sends no events: the
 * provider tracks evaluations with [_FlagsTrackingInternalProxy].
 *
 * A context is a map with the targeting key under `targetingKey` and the attributes, as the browser's evaluation
 * context. Its values are JSON values: a [String], a [Boolean], a [Number], a [Map] with [String] keys, a [List], or
 * null. Any other value is its `toString()` text. The `dd_assignment_token` member is the assignment token: the core
 * never evaluates or keeps it.
 *
 * Thread safety: all methods are thread-safe.
 *
 * @param experimentationOptOutMode how the context's `dd_experimentation_opt_out_at` member is used.
 * @param onEvent receives the events that [setConfiguration] causes, on the thread that calls it, in installation
 * order. It must be fast, and it must not wait for another thread that uses this instance.
 */
@InternalApi
@Suppress("ClassName", "ClassNaming")
class _FlagsCoreInternalProxy(
    experimentationOptOutMode: ExperimentationOptOutMode,
    onEvent: (Event) -> Unit
) {

    private val evaluator = FlagsCoreEvaluator(experimentationOptOutMode = experimentationOptOutMode) { event ->
        onEvent(
            when (event) {
                FlagsCoreEvaluator.Event.Ready -> Event.Ready
                FlagsCoreEvaluator.Event.ConfigurationChanged -> Event.ConfigurationChanged
                is FlagsCoreEvaluator.Event.Error -> Event.Error(Failure(event.errorCode, event.errorMessage))
            }
        )
    }

    /**
     * Installs [configuration] in place of the previous one, like the browser's `setConfiguration`. A configuration
     * that carries a decoding error is installed too.
     *
     * When a context is set, it emits [Event.Error] if the configuration cannot evaluate that context. Otherwise it
     * emits [Event.Ready], if no configuration could evaluate the context before, then [Event.ConfigurationChanged].
     */
    fun setConfiguration(configuration: Configuration) {
        evaluator.setConfiguration(configuration.portable)
    }

    /** @return the installed configuration, or null before the first [setConfiguration]. */
    fun getConfiguration(): Configuration? = evaluator.configuration?.let { Configuration(it) }

    /**
     * Sets the evaluation context of the browser's `initialize` and `onContextChange`. It emits no event.
     *
     * @return why the installed configuration cannot evaluate [context], or null when it can.
     */
    fun setContext(context: Map<String, Any?>): Failure? =
        evaluator.setContext(PortableContext.fromMap(context))?.let { Failure(it.errorCode, it.errorMessage) }

    /**
     * Evaluates [flagKey] for [context] as the type of [defaultValue], like the browser's `resolve`. The type is a
     * [Boolean], a [String], an [Int], a [Double] or a [Map], as for [FlagsClient.resolve], or [Any], which reads an
     * object flag's JSON object as a [Map] and its JSON array as a [List], as the browser's object type does.
     */
    fun <T : Any> evaluate(flagKey: String, defaultValue: T, context: Map<String, Any?>): Evaluation<T> {
        val jsonContext = PortableContext.fromMap(context)
        val evaluation = evaluator.evaluate(flagKey, defaultValue, jsonContext)
        return Evaluation(
            evaluation.details,
            evaluation.flag,
            evaluation.errorCode,
            PortableContext.toEvaluationContext(jsonContext),
            evaluation.reason,
            evaluation.dependencies.map {
                DependencyEvaluation(it.flagKey, it.flag, it.errorCode, it.isSelected, it.hookFeatures)
            },
            evaluation.configurationId
        )
    }

    /**
     * A portable configuration, like the browser's `FlagsConfiguration`: a precomputed entry, a rules entry, or both,
     * and the errors of the entries that could not be read.
     */
    class Configuration internal constructor(internal val portable: PortableFlagsConfiguration)

    /**
     * One evaluation.
     *
     * @param T the type of the default value.
     * @property details the result. An error result has the default value, the reason `ERROR` and a message that
     * starts with the flag key. A served value of an allocation that logs exposures has the configuration ID under
     * `__dd_core_configuration_id`.
     * @property flag the assignment that served the value, or null when the result is the default value.
     * @property errorCode the OpenFeature error code, or null on success. Unlike [ResolutionDetails.errorCode], it can
     * be `TARGETING_KEY_MISSING`.
     * @property context the evaluated context for [_FlagsTrackingInternalProxy], without the assignment token. Strings
     * are kept, and other values are their `JSON.stringify` text, as the precomputed fetch sends them.
     * @property reason the exact reason, as the browser reports it. [ResolutionDetails.reason] has no case for an
     * unknown or future reason, such as `UNKNOWN`.
     * @property dependencies the prerequisite flags that a rules evaluation reached, in the order their evaluation
     * completed, failed ones included. Empty for a precomputed evaluation.
     * @property configurationId the ID of the installed configuration, for the exposures of [dependencies]: unlike
     * [details], it is there also when the requested flag does not log exposures.
     */
    class Evaluation<T : Any> internal constructor(
        val details: ResolutionDetails<T>,
        val flag: UnparsedFlagWithConsent?,
        val errorCode: String?,
        val context: EvaluationContext,
        val reason: String?,
        val dependencies: List<DependencyEvaluation>,
        val configurationId: String?
    )

    /**
     * One prerequisite flag of a rules evaluation, like the browser's dependency evaluations.
     *
     * @property flagKey the key of the prerequisite flag.
     * @property flag its assignment, or null when it failed or no allocation served it.
     * @property errorCode the exact error code when it failed, or null.
     * @property isSelected whether the served allocation of the requested flag selected it, so that its exposure
     * belongs to that assignment.
     * @property hookFeatures the `HOOK` features of its split.
     */
    class DependencyEvaluation internal constructor(
        val flagKey: String,
        val flag: UnparsedFlagWithConsent?,
        val errorCode: String?,
        val isSelected: Boolean,
        val hookFeatures: Map<String, Any>
    )

    /**
     * Why a configuration cannot evaluate a context, or why a fetch failed, with the browser's message.
     *
     * @property errorCode the code. The browser's provider reports [ErrorCode.PARSE_ERROR] as a parse error,
     * [ErrorCode.INVALID_CONTEXT] as an invalid context, and any other code as not ready.
     * @property errorMessage the message.
     */
    class Failure internal constructor(val errorCode: ErrorCode, val errorMessage: String)

    /** An event of [setConfiguration], like the browser's provider events. */
    sealed interface Event {
        /** The configuration can now evaluate the current context, and the previous one could not. */
        object Ready : Event

        /** A configuration that can evaluate the current context was installed. */
        object ConfigurationChanged : Event

        /**
         * The installed configuration cannot evaluate the current context.
         *
         * @property failure why it cannot.
         */
        class Error internal constructor(val failure: Failure) : Event
    }

    /** The outcome of a fetch. */
    sealed interface FetchResult {
        /**
         * The fetch succeeded.
         *
         * @property configuration the fetched configuration.
         */
        class Success internal constructor(val configuration: Configuration) : FetchResult

        /**
         * The fetch failed.
         *
         * @property failure why it failed.
         */
        class Error internal constructor(val failure: Failure) : FetchResult
    }

    /** The codec and the fetches. */
    companion object {

        private const val FETCH_FAILED = "Failed to fetch flag configuration"
        private val FLAGS_NOT_ENABLED = Failure(
            ErrorCode.PROVIDER_NOT_READY,
            "$FETCH_FAILED: enable Flags for this SDK instance first"
        )

        // The codec has no state.
        private val codec = PortableFlagsConfigurationCodec()

        /**
         * Reads [string], like the browser's `configurationFromString`. It never fails: the configuration of a string
         * that cannot be read carries the error.
         */
        @JvmStatic
        fun configurationFromString(string: String): Configuration = Configuration(codec.decode(string))

        /**
         * Writes [configuration], like the browser's `configurationToString`. An entry that could not be read is left
         * out.
         */
        @JvmStatic
        fun configurationToString(configuration: Configuration): String = codec.encode(configuration.portable)

        /**
         * Fetches the assignments that the server precomputes for [context], like the browser's
         * `fetchPrecomputedConfiguration`. The request uses the site, client token and environment of [sdkCore], and
         * the custom flag endpoint and flag selection of its Flags feature. It blocks until the request completes.
         *
         * @param sdkCore the SDK instance. Its Flags feature must be enabled.
         * @param context the context, with its assignment token. The configuration keeps the context without it.
         * @param experimentationOptOutMode the mode of the core that evaluates the configuration.
         */
        @JvmStatic
        @WorkerThread
        fun fetchPrecomputedConfiguration(
            sdkCore: SdkCore,
            context: Map<String, Any?>,
            experimentationOptOutMode: ExperimentationOptOutMode
        ): FetchResult {
            val featureSdkCore = sdkCore as? FeatureSdkCore
            val flagsFeature = featureSdkCore?.let { flagsFeature(it) }
            if (featureSdkCore == null || flagsFeature == null) return FetchResult.Error(FLAGS_NOT_ENABLED)
            val requestFactory = PrecomputedAssignmentsRequestFactory(
                internalLogger = featureSdkCore.internalLogger,
                customFlagEndpoint = flagsFeature.flagsConfiguration.customFlagEndpoint,
                flagSelection = flagsFeature.flagSelection,
                experimentationOptOutMode = experimentationOptOutMode
            )
            val fetcher = PrecomputedConfigurationFetcher(
                sdkCore = featureSdkCore,
                assignmentsReader = downloader(featureSdkCore, requestFactory),
                experimentationOptOutMode = experimentationOptOutMode,
                codec = codec
            )
            return when (val result = fetcher.fetch(PortableContext.fromMap(context))) {
                is PrecomputedConfigurationFetchResult.Success ->
                    FetchResult.Success(Configuration(PortableFlagsConfiguration(precomputed = result.configuration)))

                is PrecomputedConfigurationFetchResult.Failure ->
                    FetchResult.Error(failure(result.reason, result.message))
            }
        }

        /**
         * Fetches the rules of the flags, like the browser's `fetchRulesConfiguration`. The request uses the site,
         * client token and environment of [sdkCore], and the custom flag endpoint of its Flags feature. It blocks until
         * the request completes.
         *
         * @param sdkCore the SDK instance. Its Flags feature must be enabled.
         * @param tags loads only the flags with these tags, or null.
         * @param keyPatterns loads only the flags whose keys match these patterns, or null.
         */
        @JvmStatic
        @WorkerThread
        fun fetchRulesConfiguration(
            sdkCore: SdkCore,
            tags: List<String>?,
            keyPatterns: List<String>?
        ): FetchResult {
            val featureSdkCore = sdkCore as? FeatureSdkCore
            val flagsFeature = featureSdkCore?.let { flagsFeature(it) }
            if (featureSdkCore == null || flagsFeature == null) return FetchResult.Error(FLAGS_NOT_ENABLED)
            val requestFactory = PrecomputedAssignmentsRequestFactory(
                internalLogger = featureSdkCore.internalLogger,
                customFlagEndpoint = flagsFeature.flagsConfiguration.customFlagEndpoint,
                flagSelection = null
            )
            val fetcher = RulesConfigurationFetcher(featureSdkCore, downloader(featureSdkCore, requestFactory), codec)
            val flagSelection = if (tags == null && keyPatterns == null) null else FlagSelection(tags, keyPatterns)
            return when (val result = fetcher.fetch(flagSelection)) {
                is RulesConfigurationFetchResult.Success -> FetchResult.Success(Configuration(result.configuration))
                is RulesConfigurationFetchResult.Failure -> FetchResult.Error(failure(result.reason, result.message))
            }
        }

        private fun flagsFeature(sdkCore: FeatureSdkCore): FlagsFeature? =
            sdkCore.getFeature(Feature.FLAGS_FEATURE_NAME)?.unwrap<FlagsFeature>()

        private fun downloader(sdkCore: FeatureSdkCore, requestFactory: PrecomputedAssignmentsRequestFactory) =
            PrecomputedAssignmentsDownloader(
                internalLogger = sdkCore.internalLogger,
                callFactory = sdkCore.createOkHttpCallFactory(),
                requestFactory = requestFactory
            )

        private fun failure(
            reason: PrecomputedConfigurationFetchResult.Reason,
            message: String?
        ): Failure = when (reason) {
            PrecomputedConfigurationFetchResult.Reason.INVALID_CONTEXT ->
                Failure(ErrorCode.INVALID_CONTEXT, ExperimentationOptOut.INVALID_CONTEXT_MESSAGE)

            PrecomputedConfigurationFetchResult.Reason.UNAVAILABLE -> FLAGS_NOT_ENABLED

            PrecomputedConfigurationFetchResult.Reason.NETWORK_ERROR ->
                Failure(ErrorCode.GENERAL, message ?: FETCH_FAILED)

            PrecomputedConfigurationFetchResult.Reason.AUTHORIZATION_REJECTED ->
                Failure(ErrorCode.GENERAL, "$FETCH_FAILED: the server rejected the assignment token")

            PrecomputedConfigurationFetchResult.Reason.INVALID_RESPONSE ->
                Failure(ErrorCode.PARSE_ERROR, "$FETCH_FAILED: the response is not a valid precomputed configuration")
        }

        private fun failure(reason: RulesConfigurationFetchResult.Reason, message: String?): Failure = when (reason) {
            RulesConfigurationFetchResult.Reason.UNAVAILABLE -> FLAGS_NOT_ENABLED

            RulesConfigurationFetchResult.Reason.NETWORK_ERROR -> Failure(ErrorCode.GENERAL, message ?: FETCH_FAILED)

            RulesConfigurationFetchResult.Reason.INVALID_RESPONSE ->
                Failure(ErrorCode.PARSE_ERROR, PortableFlagsConfiguration.Failure.UNDECODABLE_RULES.message)
        }
    }
}
