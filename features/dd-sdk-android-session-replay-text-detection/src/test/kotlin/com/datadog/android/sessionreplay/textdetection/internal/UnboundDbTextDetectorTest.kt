/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.textdetection.internal

import android.content.res.AssetManager
import android.graphics.Bitmap
import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.time.TimeProvider
import com.datadog.android.sessionreplay.recorder.privacy.TextDetectionOutcome
import com.datadog.android.utils.verifyLog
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
import java.io.FileNotFoundException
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
    lateinit var mockInternalLogger: InternalLogger

    @Mock
    lateinit var mockTimeProvider: TimeProvider

    @Mock
    lateinit var mockAssetManager: AssetManager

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
        val result = testedDetector.withExecutor(mockExecutor, mockInternalLogger, mockTimeProvider, mockAssetManager)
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
        val first = testedDetector.withExecutor(mockExecutor, mockInternalLogger, mockTimeProvider, mockAssetManager)
        val second = testedDetector.withExecutor(
            mockOtherExecutor,
            mockInternalLogger,
            mockTimeProvider,
            mockAssetManager
        )
        second.detectTextRegions(mockBitmap) {}

        // Then
        assertThat(first).isNotSameAs(second)
        verify(mockOtherExecutor).execute(any())
        verifyNoInteractions(mockExecutor)
    }

    @Test
    fun `M log to the given logger W withExecutor() + detectTextRegions() {the model asset cannot open}`() {
        // Given
        whenever(mockBitmap.width) doReturn BITMAP_SIZE_PX
        whenever(mockBitmap.height) doReturn BITMAP_SIZE_PX
        whenever(mockExecutor.execute(any())) doAnswer { (it.arguments[0] as Runnable).run() }
        whenever(mockAssetManager.openFd(any())).thenThrow(FileNotFoundException())
        whenever(mockAssetManager.open(any())).thenThrow(FileNotFoundException())

        // When
        testedDetector.withExecutor(
            mockExecutor,
            mockInternalLogger,
            mockTimeProvider,
            mockAssetManager
        ).detectTextRegions(mockBitmap) {}

        // Then
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.MAINTAINER,
            DbTextDetector.DETECTION_FAILED_MESSAGE,
            throwableClass = FileNotFoundException::class.java,
            onlyOnce = true
        )
    }

    @Test
    fun `M answer as the detector that it binds W canDetect()`() {
        // Given
        val bound = testedDetector.withExecutor(mockExecutor, mockInternalLogger, mockTimeProvider, mockAssetManager)

        // When
        val answers = SIZES.map { (width, height) -> testedDetector.canDetect(width, height) }

        // Then
        assertThat(answers).isEqualTo(SIZES.map { (width, height) -> bound.canDetect(width, height) })
        assertThat(answers).containsExactly(true, true, false)
    }

    @Test
    fun `M use the supplied clock W withExecutor() + detectTextRegions() {plain executor}`() {
        // Given
        whenever(mockBitmap.width) doReturn BITMAP_SIZE_PX
        whenever(mockBitmap.height) doReturn BITMAP_SIZE_PX
        whenever(mockExecutor.execute(any())) doAnswer { it.getArgument<Runnable>(0).run() }
        whenever(mockTimeProvider.getDeviceElapsedTimeNanos()).thenReturn(0L, TimeUnit.SECONDS.toNanos(3))
        val outcomes = mutableListOf<TextDetectionOutcome>()

        // When
        val result = testedDetector.withExecutor(mockExecutor, mockInternalLogger, mockTimeProvider, mockAssetManager)
        result.detectTextRegions(mockBitmap, outcomes::add)

        // Then
        verify(mockTimeProvider, atLeastOnce()).getDeviceElapsedTimeNanos()
        verifyNoInteractions(mockAssetManager)
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
        verifyNoInteractions(mockInternalLogger)
    }

    private companion object {
        const val BITMAP_SIZE_PX = 100

        // A small capture, one at the default pixel limit, and one over it.
        val SIZES = listOf(100 to 100, 500 to 300, 400 to 400)
    }
}
