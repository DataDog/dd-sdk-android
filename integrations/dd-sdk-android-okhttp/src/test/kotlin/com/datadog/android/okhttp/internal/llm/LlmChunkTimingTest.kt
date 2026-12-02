/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.okhttp.internal.llm

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.concurrent.TimeUnit

internal class LlmChunkTimingTest {

    @Test
    fun `M record first and last chunk and longest gap W register()`() {
        // Given
        val testedTiming = LlmChunkTiming()
        val startNs = 1_000_000L

        // When
        listOf(500L, 600L, 1_600L, 1_700L).forEach {
            testedTiming.register(startNs + TimeUnit.MILLISECONDS.toNanos(it))
        }

        // Then
        assertThat(testedTiming.firstChunkTimeNs).isEqualTo(startNs + TimeUnit.MILLISECONDS.toNanos(500))
        assertThat(testedTiming.lastChunkTimeNs).isEqualTo(startNs + TimeUnit.MILLISECONDS.toNanos(1_700))
        assertThat(testedTiming.longestChunkGapNs).isEqualTo(TimeUnit.SECONDS.toNanos(1))
    }
}
