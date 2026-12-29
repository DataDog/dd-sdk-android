/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.recorder

import com.datadog.android.internal.profiler.BenchmarkSpan
import com.datadog.android.internal.profiler.withinBenchmarkSpan

private const val ATTRIBUTE_CONTAINER = "attribute.container"

// Precomputed to avoid allocating a map for every recorded view.
internal val CONTAINER_SPAN_ATTRIBUTES: Map<String, String> = mapOf(ATTRIBUTE_CONTAINER to "true")
internal val NON_CONTAINER_SPAN_ATTRIBUTES: Map<String, String> = mapOf(ATTRIBUTE_CONTAINER to "false")

/**
 * A wrap function of [withinSRBenchmarkSpan] dedicated to session replay span recording.
 */
internal inline fun <T> withinSRBenchmarkSpan(
    spanName: String,
    isContainer: Boolean = false,
    block: BenchmarkSpan.() -> T
): T {
    return withinBenchmarkSpan(
        spanName,
        if (isContainer) CONTAINER_SPAN_ATTRIBUTES else NON_CONTAINER_SPAN_ATTRIBUTES,
        block
    )
}
