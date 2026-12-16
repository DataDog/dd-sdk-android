/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.openfeature

import com.datadog.android.Datadog
import com.datadog.android.api.SdkCore
import com.datadog.android.flags.ExperimentalFlagsApi
import com.datadog.android.flags.ExperimentationOptOutMode
import com.datadog.android.flags._FlagsCoreInternalProxy
import com.datadog.android.flags.openfeature.internal.adapters.toCoreContext
import com.datadog.android.flags.openfeature.internal.adapters.toOpenFeatureError
import dev.openfeature.kotlin.sdk.EvaluationContext
import dev.openfeature.kotlin.sdk.exceptions.OpenFeatureError
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A flags configuration that [DatadogCoreProvider] evaluates, like the browser SDK's portable `FlagsConfiguration`:
 * assignments that Datadog precomputed for one context, rules that serve any context, or both.
 *
 * Get one with [fetchPrecomputed] or [fetchRules], or read one that you saved with [toConfigurationString]. Reading a
 * configuration makes no request, so a saved configuration serves flags at the next application start, offline too.
 */
@ExperimentalFlagsApi
class PortableFlagsConfiguration internal constructor(
    internal val configuration: _FlagsCoreInternalProxy.Configuration
) {

    /**
     * Writes the configuration as a string that [fromString] reads, like the browser's `configurationToString`. An
     * entry that could not be read is left out. A precomputed entry keeps the context that it was fetched for, without
     * its assignment token: store the string as you store the data of the user.
     *
     * @return the string.
     */
    fun toConfigurationString(): String = _FlagsCoreInternalProxy.configurationToString(configuration)

    /**
     * Names the type only, so that logging a configuration, or putting it in a string template, writes no context.
     * Save a configuration with [toConfigurationString].
     */
    override fun toString(): String = "PortableFlagsConfiguration"

    /** Reads, writes and fetches configurations. */
    companion object {

        /**
         * Reads a configuration that [toConfigurationString] wrote, like the browser's `configurationFromString`.
         *
         * It never fails. The configuration of a string that cannot be read carries the error: [DatadogCoreProvider]
         * reports it as a `PARSE_ERROR`, and each evaluation returns the default value with that error.
         *
         * @param string a string that [toConfigurationString] wrote.
         * @return the configuration.
         */
        @JvmStatic
        fun fromString(string: String): PortableFlagsConfiguration =
            PortableFlagsConfiguration(_FlagsCoreInternalProxy.configurationFromString(string))

        /**
         * Fetches the assignments that Datadog precomputes for [context], like the browser's
         * `fetchPrecomputedConfiguration`. The configuration serves this context only.
         *
         * The request uses the client token, site and environment of [sdkCore], and the custom flag endpoint and flag
         * selection of its [com.datadog.android.flags.FlagsConfiguration]. It needs
         * [com.datadog.android.flags.Flags.enable] for [sdkCore]. It runs on [Dispatchers.IO].
         *
         * @param context the evaluation context. Its `dd_assignment_token` attribute is sent as the assignment token,
         * and the configuration does not keep it.
         * @param experimentationOptOutMode the mode of the [DatadogCoreProvider] that evaluates the configuration.
         * @param sdkCore the SDK instance. If not provided, the default instance is used.
         * @return the configuration.
         * @throws OpenFeatureError when the fetch fails: [OpenFeatureError.InvalidContextError] for an invalid
         * `dd_experimentation_opt_out_at`, [OpenFeatureError.ProviderNotReadyError] when Flags is not enabled,
         * [OpenFeatureError.ParseError] for a response that cannot be read, and [OpenFeatureError.GeneralError]
         * otherwise.
         */
        @ExperimentalFlagsApi
        @Throws(OpenFeatureError::class)
        suspend fun fetchPrecomputed(
            context: EvaluationContext,
            experimentationOptOutMode: ExperimentationOptOutMode = ExperimentationOptOutMode.DISABLED,
            sdkCore: SdkCore = Datadog.getInstance()
        ): PortableFlagsConfiguration = fetch {
            @Suppress("ThreadSafety") // fetch() runs it on its I/O dispatcher.
            _FlagsCoreInternalProxy.fetchPrecomputedConfiguration(
                sdkCore,
                context.toCoreContext(),
                experimentationOptOutMode
            )
        }

        /**
         * Fetches the rules of the flags, like the browser's `fetchRulesConfiguration`. The configuration serves any
         * context: [DatadogCoreProvider] evaluates the rules on the device.
         *
         * The request uses the client token, site and environment of [sdkCore], and the custom flag endpoint of its
         * [com.datadog.android.flags.FlagsConfiguration]. It needs [com.datadog.android.flags.Flags.enable] for
         * [sdkCore]. It runs on [Dispatchers.IO].
         *
         * @param tags loads only the flags with these tags, as
         * [com.datadog.android.flags.FlagsConfiguration.Builder.flagSelection] does, or null.
         * @param keyPatterns loads only the flags whose keys match these patterns, or null.
         * @param sdkCore the SDK instance. If not provided, the default instance is used.
         * @return the configuration.
         * @throws OpenFeatureError when the fetch fails: [OpenFeatureError.ProviderNotReadyError] when Flags is not
         * enabled, [OpenFeatureError.ParseError] for a response that cannot be read, and
         * [OpenFeatureError.GeneralError] otherwise.
         */
        @ExperimentalFlagsApi
        @Throws(OpenFeatureError::class)
        suspend fun fetchRules(
            tags: List<String>? = null,
            keyPatterns: List<String>? = null,
            sdkCore: SdkCore = Datadog.getInstance()
        ): PortableFlagsConfiguration = fetch {
            @Suppress("ThreadSafety") // fetch() runs it on its I/O dispatcher.
            _FlagsCoreInternalProxy.fetchRulesConfiguration(sdkCore, tags, keyPatterns)
        }

        private suspend fun fetch(
            dispatcher: CoroutineDispatcher = Dispatchers.IO,
            request: () -> _FlagsCoreInternalProxy.FetchResult
        ): PortableFlagsConfiguration {
            @Suppress("UnsafeThirdPartyFunctionCall") // Cancellation propagates, as for any suspending call.
            val result = withContext(dispatcher) { request() }
            return when (result) {
                is _FlagsCoreInternalProxy.FetchResult.Success -> PortableFlagsConfiguration(result.configuration)
                is _FlagsCoreInternalProxy.FetchResult.Error -> {
                    @Suppress("ThrowingInternalException") // The documented failure of the fetch functions.
                    throw result.failure.toOpenFeatureError()
                }
            }
        }
    }
}
