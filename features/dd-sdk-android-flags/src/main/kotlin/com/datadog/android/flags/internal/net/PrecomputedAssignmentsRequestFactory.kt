/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.net

import com.datadog.android.api.InternalLogger
import com.datadog.android.api.context.DatadogContext
import com.datadog.android.api.feature.Feature
import com.datadog.android.flags.ExperimentationOptOutMode
import com.datadog.android.flags.internal.evaluation.AssignmentAuthorization
import com.datadog.android.flags.internal.evaluation.ExperimentationOptOut
import com.datadog.android.flags.internal.evaluation.wireValue
import com.datadog.android.flags.internal.getFlagsEndpoint
import com.datadog.android.flags.internal.model.FlagKeyObfuscation
import com.datadog.android.flags.internal.model.PrecomputedAssignmentsRequest
import com.datadog.android.flags.internal.selection.CanonicalFlagSelection
import com.datadog.android.flags.internal.selection.FlagSelection
import com.datadog.android.flags.internal.selection.FlagSelectionCanonicalizer
import com.datadog.android.flags.internal.selection.FlagSelectionError
import com.datadog.android.flags.internal.selection.FlagSelectionResult
import com.datadog.android.flags.internal.selection.logDroppedFlagSelection
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.internal.rum.rumContext
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Factory for creating HTTP requests to fetch precomputed flag assignments, and the rules-based configuration.
 */
internal class PrecomputedAssignmentsRequestFactory(
    private val internalLogger: InternalLogger,
    private val customFlagEndpoint: String?,
    private val flagSelection: CanonicalFlagSelection?,
    private val experimentationOptOutMode: ExperimentationOptOutMode = ExperimentationOptOutMode.DISABLED
) {

    val sendsFlagSelection: Boolean = flagSelection != null

    /**
     * Creates an OkHttp Request for fetching precomputed flag assignments.
     *
     * This method constructs a complete HTTP POST request including:
     * - URL (endpoint) determination based on site or custom configuration
     * - Headers (authentication, content-type, etc.)
     * - Request body (evaluation context data)
     *
     * @param context The evaluation context containing targeting key and custom attributes
     *                for flag evaluation
     * @param datadogContext The [DatadogContext] holding common information about SDK
     * @param diagnostics Snapshot for the logical fetch that created this request.
     * @param assignmentToken Opaque subject-authorization credential, already validated and removed from [context].
     * @param attributeValues Typed targeting attributes to send in place of the string attributes of [context]: a
     *                        string, a boolean, a number or null. The standalone fetch sends them.
     * @return A fully-formed OkHttp Request ready for execution, or null if the request
     *         cannot be constructed (e.g., invalid endpoint or headers)
     */
    @Suppress("ReturnCount")
    fun create(
        context: EvaluationContext,
        datadogContext: DatadogContext,
        diagnostics: PrecomputedAssignmentsRequest.Diagnostics,
        assignmentToken: String? = null,
        attributeValues: Map<String, Any?>? = null
    ): Request? {
        val url = customFlagEndpoint
            ?: datadogContext.site.getFlagsEndpoint(PREVIEW_CUSTOMER_DOMAIN)
            ?: return null

        val headers = buildHeaders(datadogContext, assignmentToken, rules = false) ?: return null

        val body = buildRequestBody(context, datadogContext, diagnostics, attributeValues)

        @Suppress("UnsafeThirdPartyFunctionCall") // Safe: inputs validated, caller handles null
        return Request.Builder()
            .url(url)
            .headers(headers)
            .post(body)
            .build()
    }

    /**
     * Creates the `GET` of the rules endpoint, as the browser's `fetchRulesConfiguration` sends it.
     *
     * The URL is [customFlagEndpoint], as the browser uses its `flaggingProxy` for both endpoints, or the rules
     * endpoint of the site's `ufc-client` host. `dd_env` is set in the query, and [flagSelection] is added as query
     * parameters. A selection over a limit, or one that makes the URL longer than [MAX_RULES_URL_BYTES], is not sent:
     * it is logged, and the request loads the full configuration. The factory's own selection is the selection of the
     * precomputed request, so this request does not use it.
     *
     * The headers are `Accept: application/protobuf`, the SDK name and version, which the browser sends only to this
     * endpoint, and the client token, application ID and service of the precomputed request. There is no body.
     *
     * @param datadogContext The [DatadogContext] holding common information about SDK
     * @param flagSelection The selection of this request, before canonicalization, or null.
     * @return the request, or null if it cannot be built (no endpoint for the site, an invalid URL or headers)
     */
    @Suppress("ReturnCount")
    fun createRulesRequest(datadogContext: DatadogContext, flagSelection: FlagSelection?): RulesConfigurationRequest? {
        val endpoint = customFlagEndpoint
            ?: datadogContext.site.getFlagsEndpoint(RULES_CUSTOMER_DOMAIN, RULES_PATH)
        val url = endpoint?.toHttpUrlOrNull()?.withDatadogEnvironment(datadogContext.env) ?: return null

        val selection = when (val result = FlagSelectionCanonicalizer.canonicalize(flagSelection)) {
            is FlagSelectionResult.Selected -> result.selection
            is FlagSelectionResult.Dropped -> null.also { internalLogger.logDroppedFlagSelection(result.error) }
            FlagSelectionResult.None -> null
        }
        val selectedUrl = selection?.let { url.withFlagSelection(it) }
        if (selection != null && selectedUrl == null) {
            internalLogger.logDroppedFlagSelection(
                FlagSelectionError.TOO_MANY_VALUES,
                "the request URL is at most $MAX_RULES_URL_BYTES bytes"
            )
        }

        val headers = buildHeaders(datadogContext, assignmentToken = null, rules = true) ?: return null

        @Suppress("UnsafeThirdPartyFunctionCall") // Safe: the URL is parsed and the headers are built
        val request = Request.Builder()
            .url(selectedUrl ?: url)
            .headers(headers)
            .get()
            .build()
        return RulesConfigurationRequest(request, sendsFlagSelection = selectedUrl != null)
    }

    /**
     * The headers of both requests, as the browser's `buildConfigurationHeaders` writes them for each endpoint. Both
     * have the client token, the application ID and the service. The browser's main branch sends the last two to the
     * rules endpoint too.
     */
    private fun buildHeaders(datadogContext: DatadogContext, assignmentToken: String?, rules: Boolean): Headers? {
        val headersBuilder = Headers.Builder()

        try {
            headersBuilder.add(HEADER_CLIENT_TOKEN, datadogContext.clientToken)

            if (rules) {
                // The browser sends the SDK name and version only to the rules endpoint, with the values of the
                // precomputed body's `source`.
                headersBuilder
                    .add(HEADER_ACCEPT, CONTENT_TYPE_PROTOBUF)
                    .add(HEADER_LIBRARY_LANGUAGE, sdkName(datadogContext))
                    .add(HEADER_LIBRARY_VERSION, datadogContext.sdkVersion)
            } else {
                headersBuilder.add(HEADER_CONTENT_TYPE, CONTENT_TYPE_VND_JSON)
            }

            // Bridge SDKs that consume raw snapshots cannot resolve encoded keys yet.
            if (!rules && datadogContext.source == "android") {
                headersBuilder.add(
                    "X-DD-FEATURE-FLAGS-CAPABILITIES",
                    listOf(FlagKeyObfuscation.CAPABILITY).sorted().joinToString(",")
                )
            }

            datadogContext.rumApplicationId?.let {
                headersBuilder.add(HEADER_APPLICATION_ID, it)
            }
            assignmentToken?.let {
                headersBuilder.add(AssignmentAuthorization.HEADER, it)
            }

            addService(headersBuilder, datadogContext.service)
        } catch (e: IllegalArgumentException) {
            internalLogger.log(
                InternalLogger.Level.ERROR,
                InternalLogger.Target.MAINTAINER,
                { "Failed to build HTTP headers: invalid header values" },
                e
            )
            return null
        }

        return headersBuilder.build()
    }

    // Same value RUM puts on its events: the configured service, or the package name.
    private fun addService(headersBuilder: Headers.Builder, service: String) {
        if (service.isEmpty()) return

        // OkHttp validates the value. A rejected service drops only this header, not the request.
        try {
            headersBuilder.add(HEADER_SERVICE, service)
        } catch (e: IllegalArgumentException) {
            internalLogger.log(
                InternalLogger.Level.WARN,
                InternalLogger.Target.USER,
                { "The service is not a valid HTTP header value, so flag requests do not send it." },
                e
            )
        }
    }

    private fun buildRequestBody(
        context: EvaluationContext,
        datadogContext: DatadogContext,
        diagnostics: PrecomputedAssignmentsRequest.Diagnostics,
        attributeValues: Map<String, Any?>?
    ): RequestBody {
        val targetingAttributes = attributeValues?.filterKeys { it != AssignmentAuthorization.ATTRIBUTE }
            ?: stringAttributes(context)
        val body = PrecomputedAssignmentsRequest(
            diagnostics = diagnostics,
            data = PrecomputedAssignmentsRequest.Data(
                attributes = PrecomputedAssignmentsRequest.Attributes(
                    evaluationOptions = if (experimentationOptOutMode != ExperimentationOptOutMode.DISABLED &&
                        context.attributes.containsKey(ExperimentationOptOut.ATTRIBUTE)
                    ) {
                        PrecomputedAssignmentsRequest.EvaluationOptions(experimentationOptOutMode.wireValue)
                    } else {
                        null
                    },
                    env = PrecomputedAssignmentsRequest.Env(ddEnv = datadogContext.env),
                    source = PrecomputedAssignmentsRequest.Source(
                        sdkName = sdkName(datadogContext),
                        sdkVersion = datadogContext.sdkVersion
                    ),
                    subject = PrecomputedAssignmentsRequest.Subject(
                        targetingKey = context.targetingKey,
                        targetingAttributes = PrecomputedAssignmentsRequest.TargetingAttributes(
                            additionalProperties = targetingAttributes.toMutableMap()
                        )
                    ),
                    flagSelection = flagSelection?.let {
                        PrecomputedAssignmentsRequest.FlagSelection(tags = it.tags, keyPatterns = it.keyPatterns)
                    }
                )
            )
        )
        @Suppress("UnsafeThirdPartyFunctionCall") // Generated JSON is a valid string for the request body.
        return body.toJson().toString().toRequestBody()
    }

    private fun stringAttributes(context: EvaluationContext): Map<String, Any?> {
        // Java callers can supply null entries despite the Kotlin map type.
        val inputAttributes: Map<out String?, String?> = context.attributes
        val targetingAttributes = mutableMapOf<String, Any?>()
        for ((key, value) in inputAttributes) {
            if (key != null && key != AssignmentAuthorization.ATTRIBUTE && value != null) {
                targetingAttributes[key] = value
            }
        }
        return targetingAttributes
    }

    // The SDK that sends the request: `dd-sdk-android`, or the source of a bridge SDK.
    private fun sdkName(datadogContext: DatadogContext): String =
        if (datadogContext.source == "android") "dd-sdk-android" else datadogContext.source

    private val DatadogContext.rumApplicationId: String?
        get() = featuresContext[Feature.RUM_FEATURE_NAME]?.rumContext()?.applicationId

    companion object {
        private const val HEADER_ACCEPT = "Accept"
        private const val HEADER_APPLICATION_ID = "dd-application-id"
        private const val HEADER_CLIENT_TOKEN = "dd-client-token"
        private const val HEADER_LIBRARY_LANGUAGE = "DD-Client-Library-Language"
        private const val HEADER_LIBRARY_VERSION = "DD-Client-Library-Version"
        private const val HEADER_SERVICE = "dd-service"
        private const val HEADER_CONTENT_TYPE = "Content-Type"
        private const val CONTENT_TYPE_PROTOBUF = "application/protobuf"
        private const val CONTENT_TYPE_VND_JSON = "application/vnd.api+json"
        private const val PREVIEW_CUSTOMER_DOMAIN = "preview"
        private const val RULES_CUSTOMER_DOMAIN = "ufc-client"
        private const val RULES_PATH = "/api/v2/feature-flagging/config/rules-based/client"
    }
}

/**
 * The `GET` of the rules endpoint. [sendsFlagSelection] is true when the URL has the selection, so the server can
 * report that it ignored it.
 */
internal class RulesConfigurationRequest(val request: Request, val sendsFlagSelection: Boolean)

/**
 * The URL with its `dd_env` query parameter set to [environment], as the browser's
 * `url.searchParams.set('dd_env', ...)` does: the first parameter whose decoded name is `dd_env` takes the value and
 * the others are removed, or the parameter is added at the end. So `%64d_env` is a `dd_env` parameter too. The value
 * is written as `URLSearchParams` writes it: a space is `+`, and every byte but letters, digits and `*-._` is
 * percent-encoded. The other parameters keep their encoding, where the browser writes them again in its own.
 */
@Suppress("UnsafeThirdPartyFunctionCall") // Safe: each `&` part of the encoded query is one parameter, in order.
private fun HttpUrl.withDatadogEnvironment(environment: String): HttpUrl {
    val parameter = "$DD_ENV=" + percentEncoded(environment, spaceAsPlus = true) { it in FORM_UNRESERVED }
    val parameters = mutableListOf<String>()
    var isSet = false
    encodedQuery.orEmpty().split('&').forEachIndexed { index, existing ->
        if (existing.isEmpty()) return@forEachIndexed
        if (queryParameterName(index) != DD_ENV) {
            parameters.add(existing)
        } else if (!isSet) {
            parameters.add(parameter)
            isSet = true
        }
    }
    if (!isSet) parameters.add(parameter)
    return withEncodedQuery(parameters.joinToString("&"))
}

/**
 * The URL with the selection as query parameters, as the browser's `appendFlagSelectionToUrl` writes them: one
 * `selected_flag_tags` per tag, then one `selected_flag_key_patterns` per key pattern, in canonical order.
 * Returns null when the URL would be longer than [MAX_RULES_URL_BYTES].
 */
private fun HttpUrl.withFlagSelection(selection: CanonicalFlagSelection): HttpUrl? {
    val parameters = selection.tags.map { "selected_flag_tags=${encodeQueryValue(it)}" } +
        selection.keyPatterns.map { "selected_flag_key_patterns=${encodeQueryValue(it)}" }
    val query = (listOfNotNull(encodedQuery) + parameters).filter { it.isNotEmpty() }.joinToString("&")
    val selected = withEncodedQuery(query)
    // Every character is ASCII after percent-encoding, so the length of the string is its length in bytes.
    return if (selected.toString().length <= MAX_RULES_URL_BYTES) selected else null
}

@Suppress("UnsafeThirdPartyFunctionCall") // Safe: the URL is valid, and the query is already percent-encoded.
private fun HttpUrl.withEncodedQuery(query: String): HttpUrl = newBuilder().encodedQuery(query).build()

/**
 * The browser's `encodeQueryValue`: `encodeURIComponent`, which also encodes `!'()*`. So every UTF-8 byte is
 * percent-encoded, except the unreserved characters of RFC 3986: letters, digits, `-`, `.`, `_` and `~`.
 */
private fun encodeQueryValue(value: String): String =
    percentEncoded(value, spaceAsPlus = false) { it in URI_UNRESERVED }

/** Percent-encodes the UTF-8 bytes of [value] that [keeps] rejects, with uppercase hexadecimal digits. */
private fun percentEncoded(value: String, spaceAsPlus: Boolean, keeps: (Char) -> Boolean): String {
    val encoded = StringBuilder()
    for (byte in value.toByteArray(Charsets.UTF_8)) {
        val unsigned = byte.toInt() and BYTE_MASK
        val char = unsigned.toChar()
        when {
            unsigned < ASCII_LIMIT && (char.isAsciiLetterOrDigit() || keeps(char)) -> encoded.append(char)
            spaceAsPlus && char == ' ' -> encoded.append('+')
            else -> encoded.append('%')
                .append(HEX_DIGITS[unsigned shr HALF_BYTE_BITS])
                .append(HEX_DIGITS[unsigned and HALF_BYTE_MASK])
        }
    }
    return encoded.toString()
}

private fun Char.isAsciiLetterOrDigit(): Boolean = this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'

/** The longest URL of a rules request with a selection. The CDN answers a longer URL with 414 URI Too Long. */
internal const val MAX_RULES_URL_BYTES = 8192

private const val DD_ENV = "dd_env"

// `URLSearchParams` keeps these bytes, with letters and digits.
private const val FORM_UNRESERVED = "*-._"

// `encodeURIComponent` keeps these bytes, with letters and digits, once `!'()*` are encoded too.
private const val URI_UNRESERVED = "-._~"
private const val HEX_DIGITS = "0123456789ABCDEF"
private const val BYTE_MASK = 0xFF
private const val ASCII_LIMIT = 0x80
private const val HALF_BYTE_BITS = 4
private const val HALF_BYTE_MASK = 0x0F
