/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.textdetection.internal

import android.graphics.Bitmap
import com.datadog.android.internal.time.TimeProvider
import com.datadog.android.sessionreplay.recorder.privacy.TextDetectionOutcome
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
internal class UnboundDbTextDetectorTest {

    @Mock
    lateinit var mockBitmap: Bitmap

    @Mock
    lateinit var mockExecutor: ScheduledExecutorService

    @Mock
    lateinit var mockOtherExecutor: ScheduledExecutorService

    @Mock
    lateinit var mockTimeProvider: TimeProvider

    private val testedDetector = UnboundDbTextDetector()

    @Test
    fun `M report Unavailable W detectTextRegions() {no executor was given}`() {
        // Given
        val outcomes = mutableListOf<TextDetectionOutcome>()

        // When
        testedDetector.detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
        verifyNoInteractions(mockBitmap)
    }

    @Test
    fun `M return a detector that runs on the executor W withExecutor()`() {
        // Given
        whenever(mockBitmap.width) doReturn BITMAP_SIZE_PX
        whenever(mockBitmap.height) doReturn BITMAP_SIZE_PX

        // When
        val result = testedDetector.withExecutor(mockExecutor)
        result.detectTextRegions(mockBitmap) {}

        // Then
        assertThat(result).isInstanceOf(DbTextDetector::class.java)
        verify(mockExecutor).execute(any())
    }

    @Test
    fun `M return a detector of its own each time W withExecutor() {called twice}`() {
        // Given
        whenever(mockBitmap.width) doReturn BITMAP_SIZE_PX
        whenever(mockBitmap.height) doReturn BITMAP_SIZE_PX

        // When
        val first = testedDetector.withExecutor(mockExecutor)
        val second = testedDetector.withExecutor(mockOtherExecutor)
        second.detectTextRegions(mockBitmap) {}

        // Then
        assertThat(first).isNotSameAs(second)
        verify(mockOtherExecutor).execute(any())
        verifyNoInteractions(mockExecutor)
    }

    @Test
    fun `M use the core clock W withExecutor() {bound executor}`() {
        // Given
        whenever(mockBitmap.width) doReturn BITMAP_SIZE_PX
        whenever(mockBitmap.height) doReturn BITMAP_SIZE_PX
        whenever(mockExecutor.execute(any())) doAnswer { it.getArgument<Runnable>(0).run() }
        whenever(mockTimeProvider.getDeviceElapsedTimeNanos()).thenReturn(0L, TimeUnit.SECONDS.toNanos(3))
        val executor = object : ScheduledExecutorService by mockExecutor, TimeProvider by mockTimeProvider {}
        val outcomes = mutableListOf<TextDetectionOutcome>()

        // When
        val result = testedDetector.withExecutor(executor)
        result.detectTextRegions(mockBitmap, outcomes::add)

        // Then
        verify(mockTimeProvider, atLeastOnce()).getDeviceElapsedTimeNanos()
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
    }

    private companion object {
        const val BITMAP_SIZE_PX = 100
    }
}
