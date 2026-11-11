/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.benchmark.sample.macrobenchmark

import android.os.Trace
import com.datadog.android.internal.profiler.BenchmarkProfiler
import com.datadog.android.internal.profiler.GlobalBenchmark
import com.datadog.android.internal.profiler.withinBenchmarkSpan
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mockito.mockStatic

@Extensions(
    ExtendWith(ForgeExtension::class)
)
internal class TraceSectionBenchmarkProfilerTest {

    private lateinit var previousProfiler: BenchmarkProfiler

    @BeforeEach
    fun `set up`() {
        previousProfiler = GlobalBenchmark.getProfiler()
        GlobalBenchmark.register(TraceSectionBenchmarkProfiler())
    }

    @AfterEach
    fun `tear down`() {
        GlobalBenchmark.register(previousProfiler)
    }

    @Test
    fun `M wrap the capture in a trace section W withinBenchmarkSpan() { capture span }`() {
        mockStatic(Trace::class.java).use { trace ->
            // When
            withinBenchmarkSpan("SnapshotProducer") { }

            // Then
            trace.verify { Trace.beginSection("SnapshotProducer") }
            trace.verify { Trace.endSection() }
            trace.verifyNoMoreInteractions()
        }
    }

    @Test
    fun `M not trace W withinBenchmarkSpan() { per-view span }`(
        @StringForgery(regex = "[A-Z][a-zA-Z]{3,20}View") fakeSpanName: String
    ) {
        mockStatic(Trace::class.java).use { trace ->
            // When
            withinBenchmarkSpan(fakeSpanName) { }

            // Then
            trace.verifyNoInteractions()
        }
    }
}
