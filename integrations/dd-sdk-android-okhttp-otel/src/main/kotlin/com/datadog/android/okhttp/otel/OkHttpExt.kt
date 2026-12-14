/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.okhttp.otel

import com.datadog.android.api.InternalLogger
import com.datadog.android.okhttp.internal.OkHttpRequestInfoBuilder
import com.datadog.android.trace.api.DatadogTracingConstants
import com.datadog.android.trace.internal._TraceInternalProxy
import com.datadog.opentelemetry.trace.OtelSpan
import io.opentelemetry.api.trace.Span
import okhttp3.Request

/**
 * Add the current span context as the parent span for the distributed trace created around the Request.
 * @param span the parent span to add to the request.
 * @return the modified Request.Builder instance
 */
fun Request.Builder.addParentSpan(span: Span): Request.Builder = apply {
    // very fragile and assumes that Datadog Tracer is used
    // we need to trigger sampling decision at this point, because we are doing context propagation out of OpenTelemetry
    val builder = OkHttpRequestInfoBuilder(this, InternalLogger.UNBOUND)
    val spanContext = span.spanContext
    if (span is OtelSpan) {
        _TraceInternalProxy.setTracingSamplingPriorityIfNecessary(span.datadogSpanContext)
        _TraceInternalProxy.propagationHelper.setTraceContext(
            builder,
            spanContext.traceId,
            spanContext.spanId,
            span.datadogSpanContext.samplingPriority
        )
    } else {
        _TraceInternalProxy.propagationHelper.setTraceContext(
            builder,
            spanContext.traceId,
            spanContext.spanId,
            if (spanContext.isSampled) {
                DatadogTracingConstants.PrioritySampling.USER_KEEP
            } else {
                DatadogTracingConstants.PrioritySampling.UNSET
            }
        )
    }
}
