/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
package com.datadog.android.okhttp.internal

import androidx.annotation.WorkerThread
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.okhttp.internal.llm.OkHttpLlmAdapter
import com.datadog.android.rum.RumAttributes
import com.datadog.android.rum.internal.net.RumNetworkInstrumentation
import com.datadog.android.trace.internal.ApmNetworkInstrumentation
import com.datadog.android.trace.internal.net.toAttributesMap
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response

internal class RumInstrumentationOkHttpAdapter(
    private val registry: RequestTracingStateRegistry,
    private val rumNetworkInstrumentation: RumNetworkInstrumentation,
    internal val distributedTracingInstrumentation: ApmNetworkInstrumentation?
) : Interceptor {
    private val llmAdapter = OkHttpLlmAdapter()

    private val internalLogger: InternalLogger
        get() = (rumNetworkInstrumentation.sdkCore as? FeatureSdkCore)?.internalLogger
            ?: InternalLogger.UNBOUND

    @WorkerThread
    override fun intercept(chain: Interceptor.Chain): Response {
        val call = chain.call()
        val request = chain.request()
        // Request might be changed by customer's upstream interceptor(s)
        val okHttpRequest = registry.restoreUUIDTag(call, request)
        if (okHttpRequest == null) {
            rumNetworkInstrumentation.reportInstrumentationError { "OkHttp request wasn't instrumented" }
            @Suppress("UnsafeThirdPartyFunctionCall") // intercept() allows throwing IOException
            return chain.proceed(request)
        }

        val distributedTracingInstrumentation = distributedTracingInstrumentation
        val distributedTracingState =
            distributedTracingInstrumentation?.onRequest(okHttpRequest.toHttpRequestInfo(internalLogger))
        val finalOkHttpRequest = tagLlmRequest(
            distributedTracingState?.createRequestInfo()?.toOkHttpRequest() ?: okHttpRequest
        )
        val requestInfo = finalOkHttpRequest.toHttpRequestInfo(internalLogger)

        return try {
            rumNetworkInstrumentation.startResource(requestInfo)
            val okHttpResponse = chain.proceed(finalOkHttpRequest)
            val responseInfo = okHttpResponse.toHttpResponseInfo(internalLogger)

            if (distributedTracingState != null) {
                distributedTracingInstrumentation.onResponseSucceeded(
                    response = responseInfo,
                    requestTracingState = distributedTracingState
                )
            }

            val apmTracingState = registry.get(call)
            val tracingAttributes = (distributedTracingState ?: apmTracingState)
                .toAttributesMap(
                    RumAttributes.TRACE_ID,
                    RumAttributes.SPAN_ID,
                    RumAttributes.RULE_PSR
                )

            stopResource(requestInfo, responseInfo, tracingAttributes)
            llmAdapter.wrapResponse(finalOkHttpRequest, okHttpResponse)
        } catch (@Suppress("TooGenericExceptionCaught") e: Throwable) {
            if (distributedTracingState != null) {
                distributedTracingInstrumentation.onResponseFailed(
                    requestTracingState = distributedTracingState,
                    throwable = e
                )
            }

            rumNetworkInstrumentation.stopResourceWithError(
                requestInfo,
                e,
                llmAdapter.failureAttributes(finalOkHttpRequest),
                null
            )
            @Suppress("ThrowingInternalException")
            throw e
        }
    }

    @WorkerThread
    private fun tagLlmRequest(request: Request): Request {
        val sdkCore = rumNetworkInstrumentation.sdkCore as? FeatureSdkCore
        if (sdkCore?.getFeature(Feature.RUM_FEATURE_NAME) == null) return request
        @Suppress("UnsafeThirdPartyFunctionCall") // Copies a valid request; required fields are already set.
        return request.newBuilder().apply { llmAdapter.tagRequest(request, this, sdkCore) }.build()
    }

    @WorkerThread
    private fun stopResource(
        requestInfo: OkHttpRequestInfo,
        responseInfo: OkHttpResponseInfo,
        tracingAttributes: Map<String, Any?>
    ) {
        val sdkCore = rumNetworkInstrumentation.sdkCore as? FeatureSdkCore
        if (sdkCore == null) {
            rumNetworkInstrumentation.stopResource(requestInfo, responseInfo, tracingAttributes)
        } else {
            llmAdapter.onResponse(
                requestInfo.originalRequest,
                responseInfo.originalResponse,
                sdkCore,
                stopResource = { llmAttributes ->
                    rumNetworkInstrumentation.stopResource(requestInfo, responseInfo, llmAttributes + tracingAttributes)
                },
                stopResourceWithError = { error, llmAttributes ->
                    rumNetworkInstrumentation.stopResourceWithError(
                        requestInfo,
                        error,
                        llmAttributes + tracingAttributes,
                        responseInfo.statusCode
                    )
                }
            )
        }
    }
}
