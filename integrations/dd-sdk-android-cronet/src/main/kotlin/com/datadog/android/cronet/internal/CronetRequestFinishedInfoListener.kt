/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
package com.datadog.android.cronet.internal

import androidx.annotation.WorkerThread
import com.datadog.android.rum.RumAttributes
import com.datadog.android.rum.internal.domain.event.ResourceTiming
import com.datadog.android.rum.internal.net.RumNetworkInstrumentation
import com.datadog.android.trace.internal.net.RequestTracingState
import com.datadog.android.trace.internal.net.toAttributesMap
import org.chromium.net.RequestFinishedInfo
import java.io.IOException
import java.util.Date
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

internal class CronetRequestFinishedInfoListener(
    executor: Executor,
    internal val rumNetworkInstrumentation: RumNetworkInstrumentation
) : RequestFinishedInfo.Listener(executor) {

    @WorkerThread
    override fun onRequestFinished(finishedInfo: RequestFinishedInfo) {
        val requestInfo = finishedInfo.annotations?.filterIsInstance<CronetHttpRequestInfo>()?.firstOrNull()
        val distributingTracingState = finishedInfo.annotations?.filterIsInstance<RequestTracingState>()?.firstOrNull()
        if (requestInfo == null) {
            rumNetworkInstrumentation.reportInstrumentationError {
                "Unable to instrument RUM resource without the request info"
            }
            return
        }

        val resourceTiming = buildTiming(finishedInfo.metrics)
        rumNetworkInstrumentation.sendTiming(requestInfo, resourceTiming)

        when (finishedInfo.finishedReason) {
            RequestFinishedInfo.FAILED -> {
                rumNetworkInstrumentation.stopResourceWithError(
                    requestInfo = requestInfo,
                    throwable = finishedInfo.exception ?: IOException("Request failed")
                )
            }

            RequestFinishedInfo.CANCELED -> {
                rumNetworkInstrumentation.stopResourceWithError(
                    requestInfo = requestInfo,
                    throwable = IOException("Request was cancelled")
                )
            }

            RequestFinishedInfo.SUCCEEDED -> {
                val responseBody = requestInfo.takeResponseBody()
                try {
                    stopResource(finishedInfo, requestInfo, distributingTracingState, responseBody)
                } finally {
                    responseBody?.release()
                }
            }
        }
    }

    @WorkerThread
    private fun stopResource(
        finishedInfo: RequestFinishedInfo,
        requestInfo: CronetHttpRequestInfo,
        distributingTracingState: RequestTracingState?,
        responseBody: CronetResponseBodyCapture?
    ) {
        val responseInfo = finishedInfo.responseInfo?.let {
            CronetHttpResponseInfo(
                response = it,
                request = requestInfo,
                metricsReceivedByteCount = finishedInfo.metrics.receivedByteCount,
                responseBody = responseBody
            )
        }

        if (responseInfo == null) {
            rumNetworkInstrumentation.stopResourceWithError(
                requestInfo = requestInfo,
                throwable = IllegalStateException("Received null response")
            )
        } else {
            rumNetworkInstrumentation.stopResource(
                requestInfo = requestInfo,
                responseInfo = responseInfo,
                attributes = distributingTracingState.toAttributesMap(
                    RumAttributes.TRACE_ID,
                    RumAttributes.SPAN_ID,
                    RumAttributes.RULE_PSR
                )
            )
        }
    }

    private fun buildTiming(metrics: RequestFinishedInfo.Metrics): ResourceTiming {
        val connectStartMs = metrics.connectStart - metrics.requestStart
        val connectDurationMs = metrics.connectEnd - metrics.connectStart

        val dnsStartMs = metrics.dnsStart - metrics.requestStart
        val dnsDurationMs = metrics.dnsEnd - metrics.dnsStart

        val sslStartMs = metrics.sslStart - metrics.requestStart
        val sslDurationMs = metrics.sslEnd - metrics.sslStart

        val timeToFirstHeaderByteMs = metrics.ttfbMs ?: 0L
        val responseStartMs = metrics.responseStart?.time ?: 0L
        val requestStartMs = metrics.requestStart?.time ?: 0L
        val headersFetchingStartedMs = if (timeToFirstHeaderByteMs > 0) timeToFirstHeaderByteMs else 0
        val headersFetchDurationMs = if (headersFetchingStartedMs > 0 && requestStartMs > 0 && responseStartMs > 0) {
            /*
             The Cronet engine provides [metrics.ttfbMs] as the  ([metrics.responseStart] - [metrics.requestStart])
             so the following line will always be equal to 0. But let's keep it in case this issue is fixed in a future
             version of Cronet.
             */
            responseStartMs - (requestStartMs + timeToFirstHeaderByteMs)
        } else {
            0
        }

        val downloadStartMs = metrics.responseStart - metrics.requestStart
        val downloadDurationMs = metrics.requestEnd - metrics.responseStart

        return ResourceTiming(
            connectStart = connectStartMs.millisToNanos(),
            connectDuration = connectDurationMs.millisToNanos(),

            dnsStart = dnsStartMs.millisToNanos(),
            dnsDuration = dnsDurationMs.millisToNanos(),

            sslStart = sslStartMs.millisToNanos(),
            sslDuration = sslDurationMs.millisToNanos(),

            firstByteStart = headersFetchingStartedMs.millisToNanos(),
            firstByteDuration = headersFetchDurationMs.millisToNanos(),

            downloadStart = downloadStartMs.millisToNanos(),
            downloadDuration = downloadDurationMs.millisToNanos()
        )
    }

    companion object {

        internal operator fun Long?.plus(other: Long?) = if (this == null || other == null) null else this + other

        internal operator fun Long?.minus(other: Long?) = if (this == null || other == null) 0L else this - other

        internal operator fun Date?.minus(other: Date?): Long {
            val thisTime = this?.time
            val otherTime = other?.time
            return if (thisTime == null || otherTime == null) 0L else thisTime - otherTime
        }

        private fun Long.millisToNanos(): Long = TimeUnit.MILLISECONDS.toNanos(this)
    }
}
