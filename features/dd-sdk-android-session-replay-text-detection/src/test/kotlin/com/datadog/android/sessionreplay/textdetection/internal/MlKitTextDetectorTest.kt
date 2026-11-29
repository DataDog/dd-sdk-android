/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.textdetection.internal

import android.graphics.Bitmap
import android.graphics.Rect
import com.datadog.android.sessionreplay.recorder.privacy.TextDetectionOutcome
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognizer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.concurrent.Executor
import java.util.concurrent.ScheduledExecutorService

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
internal class MlKitTextDetectorTest {

    @Mock
    lateinit var mockTimeoutScheduler: ScheduledExecutorService

    @Mock
    lateinit var mockRecognizer: TextRecognizer

    @Mock
    lateinit var mockBitmap: Bitmap

    private val directExecutor: Executor = Executor { it.run() }
    private val outcomes = mutableListOf<TextDetectionOutcome>()

    @Test
    fun `M not construct the recognizer W initialized`() {
        // Given
        var recognizerConstructed = false
        val lazyRecognizer = lazy {
            recognizerConstructed = true
            mockRecognizer
        }

        // When
        createDetector(lazyRecognizer)

        // Then
        assertThat(recognizerConstructed).isFalse()
    }

    @Test
    fun `M report the block boxes W detectTextRegions() {every block has a box}`() {
        // Given
        val first: Rect = mock()
        val second: Rect = mock()
        givenRecognized(block(first), block(second))

        // When
        createDetector().detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat(outcomes).hasSize(1)
        assertThat((outcomes.single() as TextDetectionOutcome.Detected).regions)
            .containsExactly(first, second)
    }

    @Test
    fun `M report Unavailable W detectTextRegions() {a block has no box}`() {
        // Given
        givenRecognized(block(mock()), block(null))

        // When
        createDetector().detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
    }

    @Test
    fun `M report Unavailable W detectTextRegions() {recognition fails}`() {
        // Given
        whenever(mockRecognizer.process(any<InputImage>())) doReturn Tasks.forException(IllegalStateException())

        // When
        createDetector().detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
    }

    @Test
    fun `M report Unavailable W detectTextRegions() {bitmap is rejected}`() {
        // When
        createDetector(imageFactory = { throw IllegalArgumentException() })
            .detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
    }

    private fun createDetector(
        recognizer: Lazy<TextRecognizer> = lazyOf(mockRecognizer),
        imageFactory: (Bitmap) -> InputImage = { mock() }
    ) = MlKitTextDetector(
        callbackExecutor = directExecutor,
        timeoutScheduler = mockTimeoutScheduler,
        recognizer = recognizer,
        imageFactory = imageFactory
    )

    private fun givenRecognized(vararg blocks: Text.TextBlock) {
        val text: Text = mock()
        whenever(text.textBlocks) doReturn blocks.toList()
        whenever(mockRecognizer.process(any<InputImage>())) doReturn Tasks.forResult(text)
    }

    private fun block(box: Rect?): Text.TextBlock {
        val block: Text.TextBlock = mock()
        whenever(block.boundingBox) doReturn box
        return block
    }
}
