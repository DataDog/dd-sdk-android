/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
package com.datadog.android.trace.internal

import com.datadog.android.lint.InternalApi
import com.datadog.android.trace.ApmNetworkInstrumentationConfiguration
import com.datadog.android.trace.ApmNetworkInstrumentationConfiguration.Companion.createInstrumentation
import com.datadog.android.trace.api.scope.DatadogScope
import com.datadog.android.trace.api.span.DatadogSpan
import com.datadog.android.trace.api.span.DatadogSpanContext
import com.datadog.android.trace.api.tracer.DatadogTracer
import com.datadog.android.trace.api.tracer.DatadogTracerBuilder
import com.datadog.trace.core.propagation.Baggage
import com.datadog.trace.core.propagation.PropagationTags
import com.datadog.trace.core.propagation.W3CHttpCodec

/**
 * For library usage only.
 * Provides implementation for specific interfaces to dependent modules
 */
@InternalApi
@Suppress("ClassName", "ClassNaming")
object _TraceInternalProxy {
    /**
     * Provides a mechanism for converting Datadog span IDs between decimal and hexadecimal representations.
     *
     * This converter is utilized to ensure span ID consistency and proper formatting for distributed tracing
     * when working with the Datadog SDK.
     */
    @JvmField
    val spanIdConverter: DatadogSpanIdConverter = DatadogSpanIdConverter()

    /**
     * Providing helper function to extract [DatadogSpanContext] from tracing context added by addParentSpan method.

     * This property is intended for internal usage only and should not
     * be altered externally.
     */
    var propagationHelper: DatadogPropagationHelper = DatadogPropagationHelper()
        internal set

    internal var testBuilderProvider: DatadogTracerBuilder? = null

    /**
     * Sets the tracing sampling priority if it is necessary.
     */
    fun setTracingSamplingPriorityIfNecessary(context: DatadogSpanContext) {
        (context as? DatadogSpanContextAdapter)?.setTracingSamplingPriorityIfNecessary()
    }

    /**
     * Enables 128-bit trace ID generation for the provided Datadog tracer builder.
     */
    fun setTraceId128BitGenerationEnabled(builder: DatadogTracerBuilder): DatadogTracerBuilder {
        (builder as? DatadogTracerBuilderAdapter)?.setTraceId128BitGenerationEnabled(true)
        return builder
    }

    /**
     * Enables compatibility mode with SDK v2 for sampling factory strategy.
     */
    fun setSdkV2Compatible(builder: DatadogTracerBuilder): DatadogTracerBuilder {
        (builder as? DatadogTracerBuilderAdapter)?.setSdkV2Compatible()
        return builder
    }

    /**
     * Associates a throwable with the current span, marking it as an error.
     * Note that error flag will be set only if priority is higher than the current one.
     *
     * @param span The span to associate the throwable with.
     * @param throwable The throwable to associate with the current span.
     * @param errorPriority The priority level of the error, represented as a byte.
     */
    @JvmStatic // this method is called from OTel code, written in java
    fun addThrowable(span: DatadogSpan, throwable: Throwable, errorPriority: Byte) {
        (span as? DatadogSpanAdapter)?.addThrowable(throwable, errorPriority)
    }

    /**
     * Activates the provided span within the current context of the tracer.
     * If `asyncPropagating` is set to true, the span is propagated asynchronously.
     * Once activated, the span becomes the currently active span until it is explicitly deactivated.
     *
     * @param tracer The tracer instance to be used for activation.
     * @param span The span to be activated. Represents the logical unit of work being traced.
     * @param asyncPropagating If true, this context will propagate across async boundaries.
     * @return An instance of [DatadogScope] representing the activated scope.
     */
    @JvmStatic // this method is called from OTel code, written in java
    fun activateSpan(tracer: DatadogTracer, span: DatadogSpan, asyncPropagating: Boolean): DatadogScope? {
        return (tracer as? DatadogTracerAdapter)?.activateSpan(span, asyncPropagating)
    }

    /**
     * Returns true if [tracer] is the SDK's built-in tracer, meaning it routes spans through
     * CoreTraceWriter which honors the FORCE_DROP_SPAN tag. Custom tracer implementations
     * do not honor that tag, so callers must call drop() instead of setTag+finish() for them.
     */
    fun isDefaultTracer(tracer: DatadogTracer): Boolean = tracer is DatadogTracerAdapter

    /**
     * Merges two baggage headers into a single string representation. The [oldHeader] represents the
     * previously existing baggage header, and the [newHeader] represents the new baggage information
     * to be merged with the old one.
     *
     * @param oldHeader The existing baggage header, which may be null.
     * @param newHeader The new baggage header to be merged, must not be null.
     * @return A string representation of the merged baggage.
     */
    fun mergeBaggage(oldHeader: String?, newHeader: String): String {
        return Baggage.from(oldHeader)
            .mergeWith(Baggage.from(newHeader))
            .toString()
    }

    /**
     * Joins the values of each header into a single string. Values of the W3C tracestate header are
     * separated by a comma, as its list-members are, values of other headers by a semicolon.
     *
     * @param headers The headers with all their values.
     * @return The headers with a single value each.
     */
    fun joinHeaderValues(headers: Map<String, List<String>>): Map<String, String> =
        headers.mapValues { (name, values) ->
            val isTraceState = name.equals(W3CHttpCodec.TRACE_STATE_KEY, ignoreCase = true)
            values.joinToString(if (isTraceState) "," else ";")
        }

    /**
     * Builds the W3C tracestate header value from the Datadog list-member and the list-members of other
     * vendors found in the request headers. The other list-members are kept only if the tracestate
     * header is valid and the request has a single traceparent header with the same trace ID.
     *
     * @param datadogMember The Datadog list-member, including the `dd=` key.
     * @param requestHeaders The request headers before any modification made by the SDK.
     * @param traceId The trace ID of the current span, as a 32 characters hexadecimal string.
     * @return The tracestate header value, starting with the Datadog list-member.
     */
    fun mergeTraceState(
        datadogMember: String,
        requestHeaders: Map<String, List<String>>,
        traceId: String
    ): String {
        val requestTraceId = requestHeaders.valuesOf(W3CHttpCodec.TRACE_PARENT_KEY)
            .singleOrNull()
            ?.split("-")
            ?.getOrNull(W3C_TRACE_ID_INDEX)
        val vendorMembers = if (requestTraceId == traceId) {
            val traceState = requestHeaders.valuesOf(W3CHttpCodec.TRACE_STATE_KEY).joinToString(",")
            // the codec returns no tracestate if any of the list-members is invalid
            PropagationTags.factory()
                .fromHeaderValue(PropagationTags.HeaderType.W3C, traceState)
                .w3CTracestate
                .orEmpty()
                .split(",")
                .asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith(DATADOG_TRACE_STATE_PREFIX) }
                .toList()
        } else {
            emptyList()
        }
        return (listOf(datadogMember) + vendorMembers)
            .take(W3C_TRACE_STATE_MAX_MEMBERS)
            .joinToString(",")
    }

    /**
     * Creates an [ApmNetworkInstrumentation] instance from the provided configuration.
     *
     * @param name the name identifying the network instrumentation (e.g., "OkHttp", "Cronet").
     * @param configuration the configuration containing tracing settings such as traced hosts,
     *        sample rate, trace context injection behavior, and tracing scope.
     * @return a new [ApmNetworkInstrumentation] instance configured with the provided settings.
     */
    fun createApmNetworkInstrumentation(
        name: String,
        configuration: ApmNetworkInstrumentationConfiguration
    ) = configuration.createInstrumentation(name)

    private fun Map<String, List<String>>.valuesOf(headerName: String): List<String> =
        filterKeys { it.equals(headerName, ignoreCase = true) }.values.flatten()

    private const val W3C_TRACE_ID_INDEX = 1
    private const val DATADOG_TRACE_STATE_PREFIX = "dd="

    // https://www.w3.org/TR/trace-context/#tracestate-header-field-values
    internal const val W3C_TRACE_STATE_MAX_MEMBERS = 32
}
