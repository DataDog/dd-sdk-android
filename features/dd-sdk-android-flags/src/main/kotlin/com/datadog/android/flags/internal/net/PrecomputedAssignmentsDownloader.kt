/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.net

import androidx.annotation.WorkerThread
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.context.DatadogContext
import com.datadog.android.flags.internal.evaluation.AssignmentAuthorization
import com.datadog.android.flags.internal.model.AssignmentAuthorizationErrorResponse
import com.datadog.android.flags.internal.model.PrecomputedAssignmentsRequest.Diagnostics
import com.datadog.android.flags.internal.selection.FlagSelection
import com.datadog.android.flags.internal.selection.FlagSelectionIgnoredReason
import com.datadog.android.flags.model.EvaluationContext
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import okhttp3.Call
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

/**
 * Downloads precomputed flag assignments, and the rules-based configuration, from Datadog Feature Flags service.
 *
 * @param callFactory Factory for creating HTTP calls
 * @param internalLogger Logger for error and debug messages
 * @param requestFactory Factory for creating precomputed assignments requests
 */
internal class PrecomputedAssignmentsDownloader(
    private val callFactory: Call.Factory,
    private val internalLogger: InternalLogger,
    private val requestFactory: PrecomputedAssignmentsRequestFactory
) : PrecomputedAssignmentsReader {

    @WorkerThread
    override fun readPrecomputedFlags(
        context: EvaluationContext,
        datadogContext: DatadogContext,
        diagnostics: Diagnostics
    ): PrecomputedAssignmentsResult? =
        readPrecomputedFlagsInternal(context, datadogContext, diagnostics, null, readsErrorDetail = false)
            .takeUnless { it is PrecomputedAssignmentsResult.Rejected }

    @WorkerThread
    override fun readPrecomputedFlags(
        context: EvaluationContext,
        datadogContext: DatadogContext,
        diagnostics: Diagnostics,
        assignmentToken: String
    ): PrecomputedAssignmentsResult? =
        readPrecomputedFlagsInternal(context, datadogContext, diagnostics, assignmentToken, readsErrorDetail = false)
            .takeUnless { it is PrecomputedAssignmentsResult.Rejected }

    @WorkerThread
    override fun readPrecomputedFlags(
        context: EvaluationContext,
        datadogContext: DatadogContext,
        diagnostics: Diagnostics,
        assignmentToken: String?,
        attributeValues: Map<String, Any?>
    ): PrecomputedAssignmentsResult? =
        readPrecomputedFlagsInternal(
            context,
            datadogContext,
            diagnostics,
            assignmentToken,
            readsErrorDetail = true,
            attributeValues = attributeValues
        )

    /**
     * Downloads the rules-based configuration, as the browser's `fetchRulesConfiguration` does, with the request of
     * [PrecomputedAssignmentsRequestFactory.createRulesRequest].
     *
     * @param datadogContext The [DatadogContext] holding common information about SDK
     * @param flagSelection The selection of this request, before canonicalization, or null.
     * @return the OK response, a [RulesConfigurationResult.Rejected] with the browser's message for another status,
     * or null when the request could not be built or sent.
     */
    @WorkerThread
    fun readRulesConfiguration(
        datadogContext: DatadogContext,
        flagSelection: FlagSelection?
    ): RulesConfigurationResult? {
        val rulesRequest = requestFactory.createRulesRequest(datadogContext, flagSelection) ?: return null
        // No credential is sent to the rules endpoint.
        return execute(rulesRequest.request, credentialUsed = false) {
            handleRulesResponse(it, rulesRequest.sendsFlagSelection)
        }
    }

    private fun readPrecomputedFlagsInternal(
        context: EvaluationContext,
        datadogContext: DatadogContext,
        diagnostics: Diagnostics,
        assignmentToken: String?,
        readsErrorDetail: Boolean,
        attributeValues: Map<String, Any?>? = null
    ): PrecomputedAssignmentsResult? {
        val request = requestFactory.create(context, datadogContext, diagnostics, assignmentToken, attributeValues)
            ?: return null
        val credentialUsed = assignmentToken != null
        return execute(request, credentialUsed) { handleResponse(it, credentialUsed, readsErrorDetail) }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun <T> execute(request: Request, credentialUsed: Boolean, handle: (Response) -> T?): T? = try {
        val response = callFactory.newCall(request).execute()
        handle(response)
    } catch (e: Throwable) {
        if (credentialUsed) {
            // Transports may include request headers in exception messages, causes, or custom fields.
            internalLogger.log(
                InternalLogger.Level.ERROR,
                InternalLogger.Target.MAINTAINER,
                { "Unexpected error while downloading flags with assignment authorization" }
            )
        } else {
            internalLogger.log(
                InternalLogger.Level.ERROR,
                InternalLogger.Target.MAINTAINER,
                { "Unexpected error while downloading flags" },
                e
            )
        }
        null
    }

    @Suppress("UnsafeThirdPartyFunctionCall") // Bounded OkHttp and JSON reads are handled as ordinary request failures.
    private fun handleResponse(
        response: Response,
        credentialUsed: Boolean,
        readsErrorDetail: Boolean
    ): PrecomputedAssignmentsResult? = if (response.isSuccessful) {
        @Suppress("UnsafeThirdPartyFunctionCall") // Safe: wrapped in outer try-catch
        response.body?.use { it.string() }?.let { body ->
            PrecomputedAssignmentsResponse(
                body = body,
                flagSelectionIgnoredReason = if (requestFactory.sendsFlagSelection) {
                    flagSelectionIgnoredReason(response, credentialUsed)
                } else {
                    null
                },
                etag = etag(response)
            )
        }
    } else {
        // The browser's message for a status that is not OK, as for the rules, or null for a rejected assignment
        // authorization. Both reads come before the body closes, and the body closes when a read fails.
        val rejectionMessage = response.body.use { body ->
            @Suppress("UnsafeThirdPartyFunctionCall") // Bounded read; malformed JSON is an ordinary failure.
            val isRejection = body != null &&
                response.code == HTTP_UNAUTHORIZED &&
                isAuthorizationRejection(response.peekBody(MAX_ERROR_BODY_BYTES).string())
            when {
                isRejection -> null
                // A proxy can reflect the assignment token in the detail or the status text, and a native refresh
                // drops the message, so neither reads it.
                credentialUsed || !readsErrorDetail -> FETCH_FAILED_MESSAGE
                else -> "$FETCH_FAILED_MESSAGE: ${errorMessage(response)}"
            }
        }
        val authorizationRejected = rejectionMessage == null
        internalLogger.log(
            InternalLogger.Level.ERROR,
            InternalLogger.Target.MAINTAINER,
            {
                if (authorizationRejected) {
                    "Assignment download failed: ${AssignmentAuthorization.AUTHORIZATION_FAILED}"
                } else {
                    "Failed to download flags: ${response.code}"
                }
            }
        )

        internalLogger.log(
            level = InternalLogger.Level.ERROR,
            target = InternalLogger.Target.TELEMETRY,
            messageBuilder = { "Flag assignment server returned error (${response.code})" },
            onlyOnce = true
        )

        if (rejectionMessage == null) {
            PrecomputedAssignmentsResult.AuthorizationRejected
        } else {
            PrecomputedAssignmentsResult.Rejected(rejectionMessage)
        }
    }

    /**
     * Reads a rules response as the browser's `fetchRulesConfiguration` does: an OK response gives its body, and
     * another status gives the browser's error message.
     */
    @Suppress("UnsafeThirdPartyFunctionCall") // Bounded OkHttp reads are handled as ordinary request failures.
    private fun handleRulesResponse(response: Response, sendsFlagSelection: Boolean): RulesConfigurationResult =
        response.use {
            if (it.isSuccessful) {
                RulesConfigurationResponse(
                    body = it.body?.bytes() ?: ByteArray(0),
                    flagSelectionIgnoredReason = if (sendsFlagSelection) {
                        flagSelectionIgnoredReason(it, credentialUsed = false)
                    } else {
                        null
                    },
                    etag = etag(it)
                )
            } else {
                internalLogger.log(
                    InternalLogger.Level.ERROR,
                    InternalLogger.Target.MAINTAINER,
                    { "Failed to download the rules-based configuration: ${it.code}" }
                )
                RulesConfigurationResult.Rejected("$FETCH_FAILED_MESSAGE: ${errorMessage(it)}")
            }
        }

    /**
     * The browser's `getErrorMessage`: for a body of type `application/vnd.api+json` or `application/json`, the
     * `detail` of its first JSON:API error, or "Unknown error" when it has none. For another type, the status text,
     * which HTTP/2 does not have, or "Unknown error" when there is none.
     *
     * A JSON body that has no string `detail` is also an "Unknown error". There, the browser fails with the error of
     * reading the body, or writes the JavaScript text of the value, such as "undefined".
     */
    @Suppress("UnsafeThirdPartyFunctionCall") // Bounded read; a body that is not JSON is an unknown error.
    private fun errorMessage(response: Response): String {
        val contentType = response.header(HEADER_CONTENT_TYPE)
        if (contentType != CONTENT_TYPE_VND_JSON && contentType != CONTENT_TYPE_JSON) {
            return response.message.ifEmpty { UNKNOWN_ERROR }
        }
        val detail = try {
            val errors = (JsonParser.parseString(response.peekBody(MAX_ERROR_BODY_BYTES).string()) as? JsonObject)
                ?.get("errors")
            val first = (errors?.takeIf { it.isJsonArray }?.asJsonArray?.firstOrNull() as? JsonObject)?.get("detail")
            first?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
        } catch (_: JsonParseException) {
            null
        } catch (_: IOException) {
            null
        }
        return detail ?: UNKNOWN_ERROR
    }

    // A proxy can reflect request headers in this header, so a reason sent with a credential is never logged.
    private fun flagSelectionIgnoredReason(response: Response, credentialUsed: Boolean): String? =
        response.header(HEADER_FLAG_SELECTION_IGNORED)
            ?.takeIf(String::isNotEmpty)
            ?.let { if (credentialUsed) REDACTED_REASON else FlagSelectionIgnoredReason.sanitize(it) }

    private fun etag(response: Response): String? = response.header(HEADER_ETAG)?.takeIf(String::isNotEmpty)

    private fun isAuthorizationRejection(body: String): Boolean = try {
        AssignmentAuthorizationErrorResponse.fromJson(body).errors.any {
            it.code == AssignmentAuthorization.AUTHORIZATION_FAILED
        }
    } catch (_: JsonParseException) {
        false
    }

    private companion object {
        const val HEADER_CONTENT_TYPE = "Content-Type"
        const val HEADER_FLAG_SELECTION_IGNORED = "DD-Flag-Selection-Ignored"
        const val HEADER_ETAG = "ETag"
        const val CONTENT_TYPE_JSON = "application/json"
        const val CONTENT_TYPE_VND_JSON = "application/vnd.api+json"
        const val HTTP_UNAUTHORIZED = 401
        const val MAX_ERROR_BODY_BYTES = 64L * 1024L
        const val REDACTED_REASON = "redacted"
        const val UNKNOWN_ERROR = "Unknown error"
        const val FETCH_FAILED_MESSAGE = "Failed to fetch flag configuration"
    }
}

/** The outcome of [PrecomputedAssignmentsDownloader.readRulesConfiguration] when the server answered. */
internal sealed interface RulesConfigurationResult {
    /**
     * The server answered with a status that is not OK. [message] is the browser's error message: "Failed to fetch
     * flag configuration: ", then the server's error detail.
     */
    data class Rejected(val message: String) : RulesConfigurationResult
}

/**
 * An OK response of the rules endpoint.
 * [body] is the protobuf body, empty when the response has none.
 * [flagSelectionIgnoredReason] is the sanitized `DD-Flag-Selection-Ignored` reason, or null when the header is absent
 * or the request had no selection.
 * [etag] is the response `ETag` header, or null when the header is absent or empty.
 */
internal class RulesConfigurationResponse(
    val body: ByteArray,
    val flagSelectionIgnoredReason: String?,
    val etag: String?
) : RulesConfigurationResult
