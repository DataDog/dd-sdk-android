/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
package com.datadog.android.cronet.internal

import com.datadog.android.rum.internal.net.RumNetworkInstrumentation
import com.datadog.android.trace.ApmNetworkTracingScope
import com.datadog.android.trace.internal.ApmNetworkInstrumentation
import com.datadog.android.trace.internal.net.RequestTracingState
import org.chromium.net.CronetException
import org.chromium.net.UrlRequest
import org.chromium.net.UrlResponseInfo
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicReference

@Suppress("UnsafeThirdPartyFunctionCall") // Cronet callback delegation is safe
internal class CronetRequestCallback(
    private val delegate: UrlRequest.Callback,
    private val apmNetworkInstrumentation: ApmNetworkInstrumentation?,
    private val rumNetworkInstrumentation: RumNetworkInstrumentation?,
    private val distributedTracingInstrumentation: ApmNetworkInstrumentation?
) : UrlRequest.Callback() {

    private val apmTracingStateHolder = AtomicReference<RequestTracingState?>(null)
    private val distributedTracingStateHolder = AtomicReference<RequestTracingState?>(null)

    private val requestInfoHolder = AtomicReference<CronetHttpRequestInfo?>(null)
    private val capturingRequestHolder = AtomicReference<CronetBodyCapturingRequestWrapper?>(null)

    /** Creates a callback for another request: the state of this class belongs to one request. */
    internal fun newInstance() = CronetRequestCallback(
        delegate = delegate,
        apmNetworkInstrumentation = apmNetworkInstrumentation,
        rumNetworkInstrumentation = rumNetworkInstrumentation,
        distributedTracingInstrumentation = distributedTracingInstrumentation
    )

    /**
     * Must be called before [onRequestStarted], and the result used instead of [requestInfo] from then on.
     */
    internal fun saveApolloData(requestInfo: CronetHttpRequestInfo): CronetHttpRequestInfo =
        rumNetworkInstrumentation?.saveApolloData(requestInfo) as? CronetHttpRequestInfo ?: requestInfo

    /** Must be called for each read which is not requested through the request given to the [delegate]. */
    internal fun onRead(buffer: ByteBuffer) {
        capturingRequestHolder.get()?.responseBody?.onRead(buffer)
    }

    /**
     * Hands over the response body, if it was captured. It is not kept here anymore, as it can be large:
     * the caller must release it after use.
     */
    internal fun takeResponseBody(): CronetResponseBodyCapture? =
        capturingRequestHolder.getAndSet(null)?.responseBody

    internal fun onRequestStarted(initialRequestInfo: CronetHttpRequestInfo): RequestTracingState {
        requestInfoHolder.set(initialRequestInfo)
        val distributedTracingState = distributedTracingInstrumentation?.onRequest(initialRequestInfo)
            .also(distributedTracingStateHolder::set)

        val finalRequestInfo = distributedTracingState?.createRequestInfo() ?: initialRequestInfo

        rumNetworkInstrumentation?.apply {
            startResource(finalRequestInfo)
            sendWaitForResourceTimingEvent(finalRequestInfo)
        }

        apmNetworkInstrumentation?.onRequest(finalRequestInfo)
            .also(apmTracingStateHolder::set)

        // Fallback when no APM instrumentation is registered — no span is created so isDefaultTracer
        // is never consulted (finishRumAware is a no-op on a null span).
        return distributedTracingState ?: RequestTracingState(
            requestInfoBuilder = initialRequestInfo.newBuilder(),
            isDefaultTracer = false
        )
    }

    override fun onRedirectReceived(
        cronetRequest: UrlRequest,
        cronetResponse: UrlResponseInfo?,
        newLocationUrl: String?
    ) {
        if (apmNetworkInstrumentation?.networkTracingScope != ApmNetworkTracingScope.ALL) {
            // Redirects instrumented only with ApmNetworkTracingScope.ALL scope
            delegate.onRedirectReceived(cronetRequest, cronetResponse, newLocationUrl)
            return
        }

        val requestInfo = apmTracingStateHolder.get()?.createRequestInfo()

        finishSuccessRequestTracing(cronetResponse)

        val redirectRequestWrapper = CronetRedirectTracingRequestWrapper(
            cronetRequest,
            requestInfo,
            newLocationUrl,
            cronetResponse?.httpStatusCode,
            apmNetworkInstrumentation,
            apmTracingStateHolder
        )

        delegate.onRedirectReceived(redirectRequestWrapper, cronetResponse, newLocationUrl)
    }

    override fun onSucceeded(request: UrlRequest, info: UrlResponseInfo?) {
        finishSuccessRequestTracing(info)
        delegate.onSucceeded(capturingRequestHolder.get() ?: request, info)
    }

    override fun onCanceled(request: UrlRequest?, info: UrlResponseInfo?) {
        finishFailedRequestTracing(IOException("Response cancelled"))
        delegate.onCanceled(releaseCapturingRequest() ?: request, info)
    }

    override fun onFailed(
        request: UrlRequest?,
        info: UrlResponseInfo?,
        error: CronetException?
    ) {
        finishFailedRequestTracing(error ?: IOException("Response failed"))
        delegate.onFailed(releaseCapturingRequest() ?: request, info, error)
    }

    override fun onResponseStarted(
        request: UrlRequest?,
        info: UrlResponseInfo?
    ) {
        val capturingRequest = createCapturingRequest(request, info)
        capturingRequestHolder.set(capturingRequest)
        delegate.onResponseStarted(capturingRequest ?: request, info)
    }

    override fun onReadCompleted(
        request: UrlRequest?,
        info: UrlResponseInfo?,
        byteBuffer: ByteBuffer?
    ) {
        val capturingRequest = capturingRequestHolder.get()
        capturingRequest?.responseBody?.onReadCompleted(byteBuffer)
        delegate.onReadCompleted(capturingRequest ?: request, info, byteBuffer)
    }

    private fun releaseCapturingRequest(): CronetBodyCapturingRequestWrapper? =
        capturingRequestHolder.getAndSet(null)?.also { it.responseBody.release() }

    private fun createCapturingRequest(
        request: UrlRequest?,
        response: UrlResponseInfo?
    ): CronetBodyCapturingRequestWrapper? {
        val rumInstrumentation = rumNetworkInstrumentation
        val requestInfo = requestInfoHolder.get()
        if (rumInstrumentation == null || requestInfo == null || request == null) return null

        return if (rumInstrumentation.isResponseBodyNeeded(requestInfo, response?.contentType)) {
            CronetBodyCapturingRequestWrapper(
                delegate = request,
                responseBody = CronetResponseBodyCapture { rumInstrumentation.reportInstrumentationError(it) }
            )
        } else {
            null
        }
    }

    private fun finishSuccessRequestTracing(response: UrlResponseInfo?) {
        apmTracingStateHolder.getAndSet(null)?.let { apmTracingState ->
            if (response != null) {
                val requestInfo = apmTracingState.createRequestInfo() as? CronetHttpRequestInfo
                apmNetworkInstrumentation?.onResponseSucceeded(
                    apmTracingState,
                    CronetHttpResponseInfo(response, requestInfo, metricsReceivedByteCount = null)
                )
            }
        } ?: apmNetworkInstrumentation?.reportInstrumentationError {
            "Request tracing state not found for ${response?.url}. Instrumentation may be broken."
        }

        distributedTracingStateHolder.getAndSet(null)?.let { distributedTracingState ->
            if (response != null) {
                val requestInfo = distributedTracingState.createRequestInfo() as? CronetHttpRequestInfo
                distributedTracingInstrumentation?.onResponseSucceeded(
                    distributedTracingState,
                    CronetHttpResponseInfo(response, requestInfo, metricsReceivedByteCount = null)
                )
            }
        }
    }

    private fun finishFailedRequestTracing(exception: Exception) {
        apmTracingStateHolder.getAndSet(null)?.let { state ->
            apmNetworkInstrumentation?.onResponseFailed(
                requestTracingState = state,
                throwable = exception
            )
        }

        distributedTracingStateHolder.getAndSet(null)?.let { state ->
            distributedTracingInstrumentation?.onResponseFailed(
                requestTracingState = state,
                throwable = exception
            )
        }
    }
}
