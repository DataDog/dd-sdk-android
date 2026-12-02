/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.okhttp.internal.llm

import androidx.annotation.WorkerThread
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.internal.network.HttpSpec
import com.datadog.android.okhttp.internal.OkHttpRequestInfo
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.Locale

/**
 * Adds the `llm.*` attributes to RUM resources of requests sent to an LLM provider.
 *
 * Responses to other requests are not touched. JSON responses are read with `peekBody`, so the resource stops as
 * usual. Streamed (`text/event-stream`) responses can't be read ahead without blocking until the stream ends, so
 * their body is wrapped and the resource stops once the app has read or closed it.
 */
internal class OkHttpLlmAdapter(
    private val isEnabled: Boolean = LlmTracking.IS_ENABLED
) {

    @WorkerThread
    fun tagRequest(request: Request, builder: Request.Builder, sdkCore: FeatureSdkCore) {
        if (!isEnabled) return
        val provider = LlmProvider.from(request.url) ?: return
        val requestStartNs = sdkCore.timeProvider.getDeviceElapsedTimeNanos()
        // Skips one-shot and duplex bodies, which can't be read twice.
        val requestBody = OkHttpRequestInfo(request, sdkCore.internalLogger)
            .peekBody(LlmResponseBody.MAX_CAPTURED_BYTES)
            ?.takeIf { !it.isTruncated }
            ?.bytes
        val call = LlmCall(provider, requestStartNs, provider.requestedModel(request.url, requestBody))
        @Suppress("UnsafeThirdPartyFunctionCall") // the tag type matches the tag
        builder.tag(LlmCall::class.java, call)
    }

    /** Returns the LLM attributes of a request that failed without a response. */
    fun failureAttributes(request: Request): Map<String, Any?> {
        val call = request.tag(LlmCall::class.java) ?: return emptyMap()
        return LlmResourceAttributes.build(call, request, response = null, body = null, chunkTiming = null)
    }

    /**
     * Calls [stopResource] with the LLM attributes now, or once the app has read a streamed response body.
     * For requests not sent to an LLM provider, calls [stopResource] with no attributes.
     */
    @WorkerThread
    fun onResponse(
        request: Request,
        response: Response,
        sdkCore: FeatureSdkCore,
        stopResource: (llmAttributes: Map<String, Any?>) -> Unit,
        stopResourceWithError: (error: IOException, llmAttributes: Map<String, Any?>) -> Unit
    ) {
        val call = request.tag(LlmCall::class.java)
        if (call == null) {
            stopResource(emptyMap())
            return
        }
        val body = response.body
        val mimeType = response.header(HttpSpec.Header.CONTENT_TYPE)?.lowercase(Locale.US).orEmpty()
        if (body != null && mimeType.contains(HttpSpec.ContentType.TEXT_EVENT_STREAM)) {
            call.responseBody = LlmResponseBody(body, sdkCore.timeProvider) { end ->
                val llmAttributes =
                    LlmResourceAttributes.build(call, response.request, response, end.body, end.chunkTiming)
                stopAfterStream(sdkCore.internalLogger) {
                    val error = end.error
                    if (error == null) stopResource(llmAttributes) else stopResourceWithError(error, llmAttributes)
                }
            }
        } else {
            val peekedBody = if (mimeType.contains(JSON)) peekBody(response, sdkCore.internalLogger) else null
            stopResource(LlmResourceAttributes.build(call, response.request, response, peekedBody, null))
        }
    }

    /** Returns the response to give to the app: with the wrapped body if [onResponse] wrapped it. */
    fun wrapResponse(request: Request, response: Response): Response {
        val body = request.tag(LlmCall::class.java)?.responseBody ?: return response
        @Suppress("UnsafeThirdPartyFunctionCall") // the response is already built, so all fields are set
        return response.newBuilder().body(body).build()
    }

    /**
     * Stopping the resource also runs the customer's attributes provider. This now happens inside the app's read
     * of the body, so an exception there must not reach the app.
     */
    private fun stopAfterStream(internalLogger: InternalLogger, stop: () -> Unit) {
        try {
            stop()
        } catch (@Suppress("TooGenericExceptionCaught") e: RuntimeException) {
            internalLogger.log(
                InternalLogger.Level.ERROR,
                InternalLogger.Target.MAINTAINER,
                { ERROR_STOP_STREAMED_RESOURCE },
                e
            )
        }
    }

    private fun peekBody(response: Response, internalLogger: InternalLogger): ByteArray? = try {
        @Suppress("UnsafeThirdPartyFunctionCall") // exceptions are caught below
        response.peekBody(LlmResponseBody.MAX_CAPTURED_BYTES + 1).bytes()
            .takeIf { it.size <= LlmResponseBody.MAX_CAPTURED_BYTES }
    } catch (e: IOException) {
        logPeekError(internalLogger, e)
        null
    } catch (e: IllegalStateException) {
        logPeekError(internalLogger, e)
        null
    }

    private fun logPeekError(internalLogger: InternalLogger, e: Exception) {
        internalLogger.log(
            InternalLogger.Level.ERROR,
            InternalLogger.Target.MAINTAINER,
            { ERROR_PEEK_BODY },
            e
        )
    }

    internal companion object {
        private const val JSON = "json"
        internal const val ERROR_PEEK_BODY = "Unable to peek the LLM response body."
        internal const val ERROR_STOP_STREAMED_RESOURCE = "Unable to stop the RUM resource of a streamed LLM response."
    }
}
