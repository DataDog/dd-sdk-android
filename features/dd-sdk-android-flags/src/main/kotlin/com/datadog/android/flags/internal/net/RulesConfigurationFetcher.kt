/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.net

import androidx.annotation.WorkerThread
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.flags.internal.selection.FlagSelection
import com.datadog.android.flags.internal.selection.logIgnoredFlagSelection
import com.datadog.android.flags.internal.serialization.PortableFlagsConfiguration
import com.datadog.android.flags.internal.serialization.PortableFlagsConfigurationCodec

/**
 * Fetches the rules-based configuration and returns it as a detached configuration, like the browser's
 * `fetchRulesConfiguration`.
 *
 * It reuses the request and download code of the precomputed fetch, but it does not read or change any client state,
 * repository, cache or listener. The caller decides what to do with the result.
 *
 * @param sdkCore supplies the [com.datadog.android.api.context.DatadogContext] (site, environment, client token, RUM
 * context) and the clock of `fetchedAt`.
 * @param downloader sends the request. The custom flag endpoint of its request factory, when set, replaces the rules
 * URL, as the browser's `flaggingProxy` does.
 * @param codec reads the response body, with the same rules as for a saved configuration.
 */
internal class RulesConfigurationFetcher(
    private val sdkCore: FeatureSdkCore,
    private val downloader: PrecomputedAssignmentsDownloader,
    private val codec: PortableFlagsConfigurationCodec = PortableFlagsConfigurationCodec()
) {

    /**
     * Fetches the configuration. Blocks until the request completes.
     *
     * @param flagSelection loads only the flags that match these tags or key patterns, as the browser's option does.
     * The selection is sent in the URL. A selection over a limit, or one that makes the URL longer than 8,192 bytes, is
     * not sent: the fetch logs an error with each call and loads the full configuration.
     */
    @WorkerThread
    fun fetch(flagSelection: FlagSelection? = null): RulesConfigurationFetchResult {
        val datadogContext = sdkCore.flagsRequestContext()
            ?: return failure(RulesConfigurationFetchResult.Reason.UNAVAILABLE)
        // Taken before the request, like the browser SDK, so the value never overstates freshness.
        val fetchedAt = sdkCore.timeProvider.getDeviceTimestampMillis()
        return when (val result = downloader.readRulesConfiguration(datadogContext, flagSelection)) {
            is RulesConfigurationResponse -> read(result, fetchedAt.toDouble())
            is RulesConfigurationResult.Rejected ->
                failure(RulesConfigurationFetchResult.Reason.NETWORK_ERROR, result.message)
            null -> failure(RulesConfigurationFetchResult.Reason.NETWORK_ERROR)
        }
    }

    private fun read(response: RulesConfigurationResponse, fetchedAt: Double): RulesConfigurationFetchResult {
        // The codec's binary entry point, as the browser's `configurationFromRulesBinary`. Like it, a body that does
        // not decode fails the fetch, where a saved string that does not decode gives a `rulesError`.
        val configuration = codec.decodeRulesBinary(response.body, fetchedAt, response.etag)
        if (configuration == null) {
            sdkCore.internalLogger.log(
                InternalLogger.Level.ERROR,
                InternalLogger.Target.TELEMETRY,
                { "Failed to decode the rules-based configuration response" }
            )
            return failure(RulesConfigurationFetchResult.Reason.INVALID_RESPONSE)
        }
        // As for FlagsClient, an ignored selection is reported only once the configuration is accepted.
        response.flagSelectionIgnoredReason?.let { sdkCore.internalLogger.logIgnoredFlagSelection(it) }
        return RulesConfigurationFetchResult.Success(configuration)
    }

    private fun failure(reason: RulesConfigurationFetchResult.Reason, message: String? = null) =
        RulesConfigurationFetchResult.Failure(reason, message)
}

/**
 * The outcome of [RulesConfigurationFetcher.fetch].
 */
internal sealed interface RulesConfigurationFetchResult {

    /**
     * [configuration] has only the rules entry: the protobuf body in base64, `fetchedAt` in milliseconds since the
     * epoch, taken before the request, and the `ETag` of the response, or null when it is absent or empty. The entry
     * evaluates any flag for any context, with no other request.
     */
    data class Success(val configuration: PortableFlagsConfiguration) : RulesConfigurationFetchResult

    /**
     * [message] is the browser's error message, "Failed to fetch flag configuration: " and the server's error detail,
     * when the server answered with a status that is not OK. Otherwise it is null.
     */
    data class Failure(val reason: Reason, val message: String? = null) : RulesConfigurationFetchResult

    enum class Reason {
        /** Flags is not enabled, or the SDK context is not available. No request was sent. */
        UNAVAILABLE,

        /** The request could not be built or sent, or the status is not OK. */
        NETWORK_ERROR,

        /** The body is not a valid rules-based configuration. */
        INVALID_RESPONSE
    }
}
