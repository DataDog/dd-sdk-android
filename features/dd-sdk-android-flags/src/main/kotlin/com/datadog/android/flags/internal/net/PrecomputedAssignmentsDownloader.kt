/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.net

import androidx.annotation.WorkerThread
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.context.DatadogContext
import com.datadog.android.flags.ResponseSigningFailureReason
import com.datadog.android.flags.ResponseSigningMode
import com.datadog.android.flags.internal.diagnostics.FlagsDebugEvent
import com.datadog.android.flags.internal.diagnostics.FlagsDebugField
import com.datadog.android.flags.internal.diagnostics.FlagsDebugLogger
import com.datadog.android.flags.internal.diagnostics.NoOpFlagsDebugLogger
import com.datadog.android.flags.internal.evaluation.AssignmentAuthorization
import com.datadog.android.flags.internal.model.AssignmentAuthorizationErrorResponse
import com.datadog.android.flags.internal.model.PrecomputedAssignmentsRequest.Diagnostics
import com.datadog.android.flags.internal.selection.FlagSelectionIgnoredReason
import com.datadog.android.flags.internal.signing.ResponseSigningRequest
import com.datadog.android.flags.internal.signing.ResponseSigningState
import com.datadog.android.flags.internal.signing.ResponseSigningVerifier
import com.datadog.android.flags.internal.signing.rfc9421.ResponseSigningV1
import com.datadog.android.flags.model.EvaluationContext
import com.google.gson.JsonParseException
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Buffer
import org.json.JSONObject
import java.io.IOException

/**
 * Downloads precomputed flag assignments from Datadog Feature Flags service.
 *
 * @param callFactory Factory for creating HTTP calls
 * @param internalLogger Logger for error and debug messages
 * @param requestFactory Factory for creating precomputed assignments requests
 * @param signing optional signing verification state; null for clients that did not opt in
 * @param customEndpointConfigured true when the customer set the endpoint. Its path can hold credentials.
 * @param debugLogger writes the requests and their outcomes as debug records, without credential values
 */
internal class PrecomputedAssignmentsDownloader(
    private val callFactory: Call.Factory,
    private val internalLogger: InternalLogger,
    private val requestFactory: PrecomputedAssignmentsRequestFactory,
    private val signing: ResponseSigningState? = null,
    private val customEndpointConfigured: Boolean = false,
    private val debugLogger: FlagsDebugLogger = NoOpFlagsDebugLogger()
) : PrecomputedAssignmentsReader {

    @WorkerThread
    override fun readPrecomputedFlags(
        context: EvaluationContext,
        datadogContext: DatadogContext,
        diagnostics: Diagnostics
    ): PrecomputedAssignmentsResult? = readPrecomputedFlagsInternal(context, datadogContext, diagnostics, null)

    @WorkerThread
    override fun readPrecomputedFlags(
        context: EvaluationContext,
        datadogContext: DatadogContext,
        diagnostics: Diagnostics,
        assignmentToken: String
    ): PrecomputedAssignmentsResult? =
        readPrecomputedFlagsInternal(context, datadogContext, diagnostics, assignmentToken)

    private fun readPrecomputedFlagsInternal(
        context: EvaluationContext,
        datadogContext: DatadogContext,
        diagnostics: Diagnostics,
        assignmentToken: String?
    ): PrecomputedAssignmentsResult? {
        val request = requestFactory.create(context, datadogContext, diagnostics, assignmentToken)
        if (request == null) {
            debugLogger.event(FlagsDebugEvent.FETCH_FAILED) { mapOf(FlagsDebugField.REASON to "request_not_built") }
            return null
        }
        debugLogger.event(FlagsDebugEvent.FETCH_STARTED) { fetchStartedFields(request, assignmentToken != null) }
        return executeDownloadRequest(request, assignmentToken != null)
    }

    // Transport failures and proof failures have different fallback rules. The OkHttp and okio calls throw
    // IOException, IllegalArgumentException or IllegalStateException, and a transport can throw another
    // RuntimeException; the catch blocks handle each one as a failed download.
    @WorkerThread
    @Suppress("ReturnCount", "CyclomaticComplexMethod", "LongMethod", "UnsafeThirdPartyFunctionCall")
    override fun readSignedPrecomputedFlags(
        context: EvaluationContext,
        datadogContext: DatadogContext,
        diagnostics: Diagnostics,
        assignmentToken: String?,
        generation: Long,
        onPrepared: () -> Unit
    ): PrecomputedAssignmentsResult? {
        val state = signing
            ?: return super.readSignedPrecomputedFlags(
                context,
                datadogContext,
                diagnostics,
                assignmentToken,
                generation,
                onPrepared
            )
        if (!state.isCurrent(generation)) return null
        // The first signed fetch reads the site. REQUIRED sends no request to a site without a pinned root.
        val pinnedRoot = state.hasPinnedRoot()
        val required = state.configuration.mode == ResponseSigningMode.REQUIRED
        if (required && !pinnedRoot) {
            return PrecomputedAssignmentsResult.SigningRejected(ResponseSigningFailureReason.UNSUPPORTED_SITE)
        }
        val credentialUsed = assignmentToken != null
        val original = requestFactory.create(context, datadogContext, diagnostics, assignmentToken) ?: return null
        val preparation = state.prepare(original, generation)
        val prepared = preparation.request
        if (prepared == null && required) {
            return PrecomputedAssignmentsResult.SigningRejected(
                preparation.failure ?: ResponseSigningFailureReason.UNSUPPORTED_REQUEST
            )
        }
        onPrepared()
        // onPrepared() can wait for the persistence load; a newer context during that wait supersedes this request.
        if (!state.isCurrent(generation)) return null
        val request = prepared ?: original
        val transport =
            (callFactory as? OkHttpClient)?.newBuilder()?.followRedirects(false)?.followSslRedirects(false)?.build()
                ?: callFactory
        return try {
            val call = transport.newCall(request)
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    return handleResponse(response, credentialUsed)
                }
                if (redirected(response, request) || call.isCanceled()) return null
                val body = response.body ?: return null
                if (required && body.source().request(ResponseSigningV1.MAX_RESPONSE_BYTES.toLong() + 1)) {
                    state.report(ResponseSigningFailureReason.RESPONSE_TOO_LARGE)
                    return PrecomputedAssignmentsResult.SigningRejected(ResponseSigningFailureReason.RESPONSE_TOO_LARGE)
                }
                val bytes = body.bytes()
                val verification = when {
                    // Preparation already reported its failure.
                    prepared == null -> ResponseSigningVerifier.Verification(null, preparation.failure)
                    // A transport that rewrote the request cannot match the signed request.
                    !ResponseSigningRequest.matchesRequest(prepared, response.request) ->
                        ResponseSigningVerifier.Verification(null, ResponseSigningFailureReason.UNSUPPORTED_REQUEST)
                    else -> state.verification(prepared, response.code, response.headers, bytes)
                }
                val proof = verification.proof
                if (prepared != null) {
                    // Never trusted: the header only explains an unsigned answer in logs and OBSERVE telemetry.
                    state.report(
                        verification.failure,
                        verification.rule,
                        response.header(ResponseSigningState.SIGNING_SKIPPED_HEADER),
                        proof?.anchorId
                    )
                }
                if (prepared != null && !required &&
                    !ResponseSigningRequest.matchesRequest(prepared, response.request)
                ) {
                    state.rescope(generation, response.request)
                }
                if (proof == null && required) {
                    return PrecomputedAssignmentsResult.SigningRejected(
                        verification.failure ?: ResponseSigningFailureReason.INVALID_PROOF
                    )
                }
                SignedAssignmentsResponse(
                    bytes.toString(Charsets.UTF_8),
                    proof,
                    if (requestFactory.sendsFlagSelection) {
                        // A verified response acts only on the signed value, never on a second read of the header.
                        val ignored = if (proof != null) {
                            proof.responseHeaders[ResponseSigningV1.FLAG_SELECTION_IGNORED_HEADER]
                        } else {
                            response.header(HEADER_FLAG_SELECTION_IGNORED)
                        }
                        ignored?.takeIf(String::isNotEmpty)
                            ?.let { if (credentialUsed) REDACTED_REASON else FlagSelectionIgnoredReason.sanitize(it) }
                    } else {
                        null
                    }
                ) { call.isCanceled() }
            }
        } catch (_: IllegalArgumentException) {
            failedSignedDownload(null)
        } catch (_: IllegalStateException) {
            failedSignedDownload(null)
        } catch (exception: IOException) {
            // Transports may include request headers in exception messages, causes, or custom fields.
            failedSignedDownload(if (credentialUsed) null else exception)
        } catch (_: RuntimeException) {
            // A transport can throw other RuntimeExceptions, for example SecurityException when network access is
            // denied. The unsigned path catches Throwable; this keeps the exception inside the network worker.
            failedSignedDownload(null)
        }
    }

    private fun redirected(response: Response, request: Request): Boolean {
        var prior = response.priorResponse
        var redirected = response.request.url != request.url || response.request.method != request.method
        while (prior != null) {
            redirected = redirected || prior.isRedirect
            prior = prior.priorResponse
        }
        return redirected
    }

    private fun failedSignedDownload(exception: IOException?): PrecomputedAssignmentsResult? {
        internalLogger.log(
            InternalLogger.Level.WARN,
            InternalLogger.Target.MAINTAINER,
            { "Unable to download signed flag assignments" },
            exception,
            onlyOnce = true
        )
        return null
    }

    @Suppress("TooGenericExceptionCaught")
    private fun executeDownloadRequest(request: Request, credentialUsed: Boolean): PrecomputedAssignmentsResult? = try {
        val response = callFactory.newCall(request).execute()
        handleResponse(response, credentialUsed)
    } catch (e: Throwable) {
        debugLogger.event(FlagsDebugEvent.FETCH_FAILED) {
            // Like the logs below, a credentialed failure omits the exception message.
            mapOf(
                FlagsDebugField.REASON to "transport_failure",
                "errorType" to e.javaClass.name,
                "message" to if (credentialUsed) null else e.message
            )
        }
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
        credentialUsed: Boolean
    ): PrecomputedAssignmentsResult? = if (response.isSuccessful) {
        @Suppress("UnsafeThirdPartyFunctionCall") // Safe: wrapped in outer try-catch
        val body = response.body?.use { it.string() }
        debugLogger.event(FlagsDebugEvent.FETCH_COMPLETED) {
            fetchCompletedFields(response) + ("bodyPresent" to (body != null))
        }
        body?.let { responseBody ->
            PrecomputedAssignmentsResponse(
                body = responseBody,
                flagSelectionIgnoredReason = if (requestFactory.sendsFlagSelection) {
                    response.header(HEADER_FLAG_SELECTION_IGNORED)
                        ?.takeIf(String::isNotEmpty)
                        ?.let { if (credentialUsed) REDACTED_REASON else FlagSelectionIgnoredReason.sanitize(it) }
                } else {
                    null
                }
            )
        }
    } else {
        val authorizationRejected = response.body?.use {
            if (response.code == HTTP_UNAUTHORIZED) {
                @Suppress("UnsafeThirdPartyFunctionCall") // Bounded read; malformed JSON is an ordinary failure.
                isAuthorizationRejection(response.peekBody(MAX_ERROR_BODY_BYTES).string())
            } else {
                false
            }
        } ?: false
        // Error bodies can echo request data, so only the status is logged.
        debugLogger.event(FlagsDebugEvent.FETCH_COMPLETED) {
            fetchCompletedFields(response) + ("authorizationRejected" to authorizationRejected)
        }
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

        if (authorizationRejected) PrecomputedAssignmentsResult.AuthorizationRejected else null
    }

    // Header values, the URL query and a custom endpoint path can hold credentials, so the record omits them.
    private fun fetchStartedFields(request: Request, credentialUsed: Boolean): Map<String, Any?> = mapOf(
        "endpoint" to request.url.let { url ->
            "${url.scheme}://${url.host}:${url.port}${if (customEndpointConfigured) "" else url.encodedPath}"
        },
        "customEndpointConfigured" to customEndpointConfigured,
        "endpointQueryPresent" to (request.url.encodedQuery != null),
        "method" to request.method,
        "headerNames" to request.headers.names().filter { !it.equals(AssignmentAuthorization.HEADER, true) },
        "assignmentCredentialPresent" to credentialUsed,
        "body" to requestBody(request)
    )

    private fun fetchCompletedFields(response: Response): Map<String, Any?> = mapOf(
        "httpStatus" to response.code,
        "ok" to response.isSuccessful,
        "durationMs" to response.receivedResponseAtMillis - response.sentRequestAtMillis
    )

    // The debug logger reports a failure to read or parse the body.
    @Suppress("UnsafeThirdPartyFunctionCall")
    private fun requestBody(request: Request): Any? = request.body?.let { body ->
        val buffer = Buffer()
        body.writeTo(buffer)
        JSONObject(buffer.readUtf8())
    }

    private fun isAuthorizationRejection(body: String): Boolean = try {
        AssignmentAuthorizationErrorResponse.fromJson(body).errors.any {
            it.code == AssignmentAuthorization.AUTHORIZATION_FAILED
        }
    } catch (_: JsonParseException) {
        false
    }

    private companion object {
        const val HEADER_FLAG_SELECTION_IGNORED = "DD-Flag-Selection-Ignored"
        const val HTTP_UNAUTHORIZED = 401
        const val MAX_ERROR_BODY_BYTES = 64L * 1024L
        const val REDACTED_REASON = "redacted"
    }
}
