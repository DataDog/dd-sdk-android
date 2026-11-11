/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.benchmark.sample.macrobenchmark

import android.annotation.SuppressLint
import android.os.Trace
import com.datadog.android.internal.profiler.BenchmarkProfiler
import com.datadog.android.internal.profiler.BenchmarkSpan
import com.datadog.android.internal.profiler.BenchmarkSpanBuilder
import com.datadog.android.internal.profiler.BenchmarkTracer

/**
 * Turns the SDK's main-thread Session Replay capture span into a system trace section, so a
 * Macrobenchmark `TraceSectionMetric` can measure it for both recording pipelines.
 *
 * Only [CAPTURE_SPAN_NAME] is traced. The legacy recorder also opens a span for every view, and
 * tracing those would inflate its capture time compared with the composition pipeline.
 */
internal class TraceSectionBenchmarkProfiler : BenchmarkProfiler {
    private val tracer = TraceSectionTracer()

    override fun getTracer(operation: String): BenchmarkTracer = tracer

    internal companion object {
        /** The span both pipelines open around their main-thread capture. */
        internal const val CAPTURE_SPAN_NAME = "SnapshotProducer"
    }
}

private class TraceSectionTracer : BenchmarkTracer {
    private val captureSection = TraceSection(TraceSectionBenchmarkProfiler.CAPTURE_SPAN_NAME)
    private val untraced = UntracedSpan()

    override fun spanBuilder(spanName: String, additionalProperties: Map<String, String>): BenchmarkSpanBuilder =
        if (spanName == TraceSectionBenchmarkProfiler.CAPTURE_SPAN_NAME) captureSection else untraced
}

private class TraceSection(private val name: String) : BenchmarkSpanBuilder, BenchmarkSpan {
    // stop() closes the section: the SDK calls it from a finally block on the same thread.
    @SuppressLint("UnclosedTrace")
    override fun startSpan(): BenchmarkSpan {
        Trace.beginSection(name)
        return this
    }

    override fun stop() {
        Trace.endSection()
    }
}

private class UntracedSpan : BenchmarkSpanBuilder, BenchmarkSpan {
    override fun startSpan(): BenchmarkSpan = this

    override fun stop() = Unit
}
