/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.net

import androidx.annotation.WorkerThread
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.context.DatadogContext
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.core.InternalSdkCore
import com.datadog.android.flags.ExperimentationOptOutMode
import com.datadog.android.flags.internal.diagnostics.UUIDv7Generator
import com.datadog.android.flags.internal.evaluation.AssignmentAuthorization
import com.datadog.android.flags.internal.evaluation.ExperimentationOptOut
import com.datadog.android.flags.internal.evaluation.PrecomputedOptOut
import com.datadog.android.flags.internal.model.PrecomputedAssignmentsRequest.Diagnostics
import com.datadog.android.flags.internal.model.PrecomputedAssignmentsRequest.Fetch
import com.datadog.android.flags.internal.model.PrecomputedAssignmentsRequest.Sdk
import com.datadog.android.flags.internal.model.PrecomputedAssignmentsRequest.Trigger
import com.datadog.android.flags.internal.selection.logIgnoredFlagSelection
import com.datadog.android.flags.internal.serialization.PortableFlagsConfiguration.Precomputed
import com.datadog.android.flags.internal.serialization.PortableFlagsConfigurationCodec
import com.datadog.android.flags.model.EvaluationContext
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import java.util.concurrent.atomic.AtomicLong

/**
 * Fetches precomputed assignments for one context and returns them as the precomputed entry of a portable
 * configuration.
 *
 * It reuses the request and download code of [com.datadog.android.flags.FlagsClient], but it does not read or change
 * any client state, repository, cache or listener. The caller decides what to do with the result.
 *
 * @param sdkCore supplies the [com.datadog.android.api.context.DatadogContext] (site, client token, RUM context).
 * @param assignmentsReader executes the precomputed assignments request. Its request factory must use the same
 * [experimentationOptOutMode], so that an opted-out context sends `evaluation_options` as in the browser.
 * @param experimentationOptOutMode validates and acknowledges the experimentation opt-out attribute.
 * @param codec reads the response body, with the same rules as for a saved configuration.
 */
internal class PrecomputedConfigurationFetcher(
    private val sdkCore: FeatureSdkCore,
    private val assignmentsReader: PrecomputedAssignmentsReader,
    private val experimentationOptOutMode: ExperimentationOptOutMode = ExperimentationOptOutMode.DISABLED,
    private val codec: PortableFlagsConfigurationCodec = PortableFlagsConfigurationCodec()
) {
    private val instanceId = UUIDv7Generator.generate(sdkCore.timeProvider.getDeviceTimestampMillis()).toString()
    private val fetchSequence = AtomicLong(0)

    /**
     * Fetches the configuration for [context]. Blocks until the request completes.
     *
     * @param context the targeting key and the typed attributes at the top level, like the context of a saved
     * configuration and of the evaluation-only core. Its `dd_assignment_token` member is the assignment token: the
     * request sends it in a header, and the configuration never keeps it. The fetch uses a copy taken when it starts,
     * so changes to [context] during the request change neither the request nor the configuration.
     */
    @WorkerThread
    @Suppress("ReturnCount") // Each failure has its own early exit.
    fun fetch(context: JsonObject): PrecomputedConfigurationFetchResult {
        // Like the browser, check, send and save one copy, so the assignments stay bound to the context that the
        // server evaluated. The browser copies nested values only for signed responses; this copy always does.
        val snapshot = context.deepCopy()
        if (isInvalidContext(snapshot)) {
            return failure(PrecomputedConfigurationFetchResult.Reason.INVALID_CONTEXT)
        }
        // Fresh instances: the fetch must not share request state with any client.
        val authorization = AssignmentAuthorization(sdkCore.internalLogger, Any()).prepare(requestContext(snapshot))
        val request = ExperimentationOptOut(experimentationOptOutMode).prepare(authorization.context, authorization)

        val datadogContext = sdkCore.flagsRequestContext()
            ?: return failure(PrecomputedConfigurationFetchResult.Reason.UNAVAILABLE)

        val sequence = fetchSequence.incrementAndGet()
        val diagnostics = Diagnostics(
            Sdk(instanceId),
            Fetch(sequence, if (sequence == 1L) Trigger.INITIALIZATION else Trigger.CONTEXT_CHANGE)
        )
        // Taken before the request, like the browser SDK, so the value never overstates freshness.
        val fetchedAt = sdkCore.timeProvider.getDeviceTimestampMillis()
        val result = assignmentsReader.readPrecomputedFlags(
            request.context,
            datadogContext,
            diagnostics,
            authorization.token,
            attributeValues(snapshot, request.context)
        )

        return when (result) {
            is PrecomputedAssignmentsResponse -> {
                // The codec reads the body as it reads a saved configuration, so the flag errors, the server error
                // records and their dependency evaluations are the same after configurationToString and back.
                // The configuration removes the assignment token from the context.
                val precomputed = codec.readPrecomputed(result.body, snapshot, fetchedAt.toDouble(), result.etag)
                // The React Native bridge requires original flag names, which encoded data omits.
                val supportsObfuscation = datadogContext.source == SOURCE_ANDROID
                val optedOutRequest = request.takeIf { it.optedOut }
                when {
                    precomputed == null || (precomputed.assignments.obfuscation != null && !supportsObfuscation) ->
                        failure(PrecomputedConfigurationFetchResult.Reason.INVALID_RESPONSE)

                    !ExperimentationOptOut.acknowledges(
                        PrecomputedOptOut.evaluationOptions(result.body),
                        optedOutRequest
                    ) -> {
                        sdkCore.internalLogger.log(
                            InternalLogger.Level.WARN,
                            InternalLogger.Target.USER,
                            { OPT_OUT_NOT_ACKNOWLEDGED }
                        )
                        failure(PrecomputedConfigurationFetchResult.Reason.INVALID_RESPONSE)
                    }

                    else -> {
                        // As for FlagsClient and the rules fetch, an ignored selection is reported only once the
                        // configuration is accepted.
                        result.flagSelectionIgnoredReason?.let { sdkCore.internalLogger.logIgnoredFlagSelection(it) }
                        PrecomputedConfigurationFetchResult.Success(
                            configuration = precomputed,
                            flagSelectionIgnoredReason = result.flagSelectionIgnoredReason
                        )
                    }
                }
            }

            PrecomputedAssignmentsResult.AuthorizationRejected ->
                failure(PrecomputedConfigurationFetchResult.Reason.AUTHORIZATION_REJECTED)

            is PrecomputedAssignmentsResult.Rejected ->
                failure(PrecomputedConfigurationFetchResult.Reason.NETWORK_ERROR, result.message)

            null -> failure(PrecomputedConfigurationFetchResult.Reason.NETWORK_ERROR)
        }
    }

    /**
     * Returns the context for the assignment-token and opt-out checks, as `DatadogFlagsClient` has it: the targeting
     * key, and every other member as a string attribute. The request sends [attributeValues] instead.
     */
    private fun requestContext(context: JsonObject): EvaluationContext {
        val attributes = mutableMapOf<String, String>()
        context.entrySet().forEach { (key, value) ->
            when {
                key == TARGETING_KEY -> Unit
                key == AssignmentAuthorization.ATTRIBUTE -> assignmentToken(value)?.let { attributes[key] = it }
                else -> attributes[key] = if (isString(value)) value.asString else value.toString()
            }
        }
        return EvaluationContext(context.get(TARGETING_KEY)?.asString.orEmpty(), attributes)
    }

    /**
     * Returns the attribute values of the request, typed as `DatadogFlagsClient` sends them, for the attributes of
     * [requestContext], which has no assignment token. The endpoint takes a string, a boolean, a number or null, and
     * converts it for each condition. It takes no nested value, so an object or an array is sent as its JSON text.
     */
    private fun attributeValues(context: JsonObject, requestContext: EvaluationContext): Map<String, Any?> {
        val values = LinkedHashMap<String, Any?>()
        requestContext.attributes.keys.forEach { key -> values[key] = context.get(key)?.let(::attributeValue) }
        return values
    }

    private fun attributeValue(value: JsonElement): Any? = when {
        value.isJsonNull -> null
        !value.isJsonPrimitive -> value.toString()
        value.asJsonPrimitive.isString -> value.asString
        value.asJsonPrimitive.isBoolean -> value.asBoolean
        // The Double that the server reads and that the saved context holds (PortableContext.withJsonNumbers). A number
        // that is not finite has no JSON form.
        value.asDouble.isFinite() -> JsonPrimitive(value.asDouble)
        else -> null
    }

    /**
     * Like the browser, only a string can be an assignment token. A null token is no token, and another value is
     * dropped with the warning of [AssignmentAuthorization], which checks the string.
     */
    private fun assignmentToken(value: JsonElement): String? = when {
        isString(value) -> value.asString
        value.isJsonNull -> null
        else -> {
            sdkCore.internalLogger.log(
                InternalLogger.Level.WARN,
                InternalLogger.Target.USER,
                { AssignmentAuthorization.INVALID_TOKEN_MESSAGE },
                onlyOnce = true
            )
            null
        }
    }

    /**
     * Like the core and the browser's `experimentationOptOutPolicy`: when the opt-out is enabled, the opt-out member
     * of the context, if present, must be a string with a valid timestamp.
     */
    private fun hasInvalidOptOut(context: JsonObject): Boolean {
        val optOut = context.get(ExperimentationOptOut.ATTRIBUTE)
        return experimentationOptOutMode != ExperimentationOptOutMode.DISABLED && optOut != null &&
            !(isString(optOut) && ExperimentationOptOut.isValidTimestamp(optOut.asString))
    }

    private fun isString(value: JsonElement): Boolean = value.isJsonPrimitive && value.asJsonPrimitive.isString

    /**
     * The request needs a string targeting key, and a saved configuration with another one cannot be read back. A
     * number that is not finite has no JSON form, so the request would send another value than the context that the
     * configuration saves, and NaN never equals itself: that configuration would never match its own context.
     */
    private fun isInvalidContext(context: JsonObject): Boolean {
        val targetingKey = context.get(TARGETING_KEY)
        // The assignment token is neither sent as an attribute nor saved, and its own check drops one that is not a
        // string, so it is not checked here.
        return (targetingKey != null && !isString(targetingKey)) || hasInvalidOptOut(context) ||
            context.entrySet().any { (key, value) ->
                key != AssignmentAuthorization.ATTRIBUTE && hasNonFiniteNumber(value)
            }
    }

    // Recursive like Gson's own deepCopy(). A decoded context has at most 255 levels.
    private fun hasNonFiniteNumber(value: JsonElement): Boolean = when {
        value.isJsonObject -> value.asJsonObject.entrySet().any { (_, member) -> hasNonFiniteNumber(member) }
        value.isJsonArray -> value.asJsonArray.any { hasNonFiniteNumber(it) }
        value.isJsonPrimitive && value.asJsonPrimitive.isNumber -> !value.asDouble.isFinite()
        else -> false
    }

    private fun failure(reason: PrecomputedConfigurationFetchResult.Reason, message: String? = null) =
        PrecomputedConfigurationFetchResult.Failure(reason, message)

    private companion object {
        const val SOURCE_ANDROID = "android"
        const val TARGETING_KEY = "targetingKey"
        const val OPT_OUT_NOT_ACKNOWLEDGED = "The response does not match the requested experimentation opt-out policy."
    }
}

/**
 * Returns the SDK context of a standalone configuration request, with the RUM context for the application ID, or null
 * when Flags is not enabled or the context is not available.
 */
internal fun FeatureSdkCore.flagsRequestContext(): DatadogContext? =
    if (getFeature(Feature.FLAGS_FEATURE_NAME) != null) {
        (this as? InternalSdkCore)?.getDatadogContext(setOf(Feature.RUM_FEATURE_NAME))
    } else {
        null
    }

/**
 * The outcome of [PrecomputedConfigurationFetcher.fetch].
 */
internal sealed interface PrecomputedConfigurationFetchResult {

    /**
     * [configuration] is the `precomputed` entry of a portable configuration. Its context keeps the typed values that
     * the caller gave, without the assignment token, so it is safe to store. Its `fetchedAt` is in milliseconds since
     * the epoch, taken before the request.
     * [flagSelectionIgnoredReason] is the sanitized `DD-Flag-Selection-Ignored` reason, or null when absent.
     */
    data class Success(
        val configuration: Precomputed,
        val flagSelectionIgnoredReason: String?
    ) : PrecomputedConfigurationFetchResult

    /**
     * [message] is the browser's error message, "Failed to fetch flag configuration: " and the server's error detail,
     * when the server answered with a status that is not OK. Otherwise it is null.
     */
    data class Failure(val reason: Reason, val message: String? = null) : PrecomputedConfigurationFetchResult

    enum class Reason {
        /**
         * The targeting key is not a string, the experimentation opt-out attribute is not a valid timestamp, or a
         * number is not finite. No request was sent.
         */
        INVALID_CONTEXT,

        /** Flags is not enabled, or the SDK context is not available. No request was sent. */
        UNAVAILABLE,

        /** The request could not be built or did not get a successful response. */
        NETWORK_ERROR,

        /** The server rejected the assignment authorization token. */
        AUTHORIZATION_REJECTED,

        /**
         * The response body is not a valid precomputed response, it is encoded in a way this caller cannot read, or it
         * does not acknowledge the experimentation opt-out policy of the request.
         */
        INVALID_RESPONSE
    }
}
