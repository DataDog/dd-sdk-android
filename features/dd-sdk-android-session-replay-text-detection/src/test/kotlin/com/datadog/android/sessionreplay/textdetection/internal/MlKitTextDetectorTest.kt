/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.textdetection.internal

import android.graphics.Bitmap
import android.graphics.Rect
import com.datadog.android.api.InternalLogger
import com.datadog.android.sessionreplay.recorder.privacy.TextDetectionOutcome
import com.datadog.android.utils.verifyLog
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognizer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
internal class MlKitTextDetectorTest {

    @Mock
    lateinit var mockExecutor: ScheduledExecutorService

    @Mock
    lateinit var mockTimeout: ScheduledFuture<*>

    @Mock
    lateinit var mockRecognizer: TextRecognizer

    @Mock
    lateinit var mockBitmap: Bitmap

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    private val outcomes = mutableListOf<TextDetectionOutcome>()

    @BeforeEach
    fun `set up`() {
        whenever(mockExecutor.execute(any())) doAnswer { (it.arguments[0] as Runnable).run() }
        whenever(mockExecutor.schedule(any<Runnable>(), any(), any())) doReturn mockTimeout
        givenBitmapSize(width = 100, height = 100)
    }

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
    fun `M report Unavailable W detectTextRegions() {recognition is cancelled}`() {
        // Given
        whenever(mockRecognizer.process(any<InputImage>())) doReturn Tasks.forCanceled<Text>()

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

    @Test
    fun `M report Unavailable W detectTextRegions() {recognition setup throws}`() {
        // Given
        val failingRecognizer = lazy<TextRecognizer> { throw IllegalStateException() }

        // When
        createDetector(failingRecognizer).detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
    }

    @Test
    fun `M report Unavailable W detectTextRegions() {recognition setup throws a LinkageError}`() {
        // Given
        val failingRecognizer = lazy<TextRecognizer> { throw NoClassDefFoundError() }

        // When
        createDetector(failingRecognizer).detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
    }

    @Test
    fun `M report Unavailable W detectTextRegions() {the executor rejects the timeout}`() {
        // Given
        whenever(mockExecutor.schedule(any<Runnable>(), any(), any())) doThrow RejectedExecutionException()

        // When
        createDetector().detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
        verifyNoInteractions(mockRecognizer)
    }

    @Test
    fun `M report Unavailable on the calling thread W detectTextRegions() {the executor rejects the work}`() {
        // Given
        whenever(mockExecutor.execute(any())) doThrow RejectedExecutionException()

        // When
        createDetector().detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
        verifyNoInteractions(mockRecognizer)
    }

    @Test
    fun `M log the exception W detectTextRegions() {recognition setup throws}`() {
        // Given
        val fakeException = IllegalStateException()
        val failingRecognizer = lazy<TextRecognizer> { throw fakeException }

        // When
        createDetector(failingRecognizer).detectTextRegions(mockBitmap, outcomes::add)

        // Then
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.MAINTAINER,
            MlKitTextDetector.RECOGNITION_FAILED_MESSAGE,
            throwable = fakeException,
            onlyOnce = true
        )
    }

    @Test
    fun `M log the error W detectTextRegions() {recognition setup throws a LinkageError}`() {
        // Given
        val fakeError = NoClassDefFoundError()
        val failingRecognizer = lazy<TextRecognizer> { throw fakeError }

        // When
        createDetector(failingRecognizer).detectTextRegions(mockBitmap, outcomes::add)

        // Then
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.MAINTAINER,
            MlKitTextDetector.RECOGNITION_FAILED_MESSAGE,
            throwable = fakeError,
            onlyOnce = true
        )
    }

    @Test
    fun `M log the error W detectTextRegions() {recognition setup throws an AssertionError}`() {
        // Given
        val fakeError = AssertionError()
        val failingRecognizer = lazy<TextRecognizer> { throw fakeError }

        // When
        createDetector(failingRecognizer).detectTextRegions(mockBitmap, outcomes::add)

        // Then
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.MAINTAINER,
            MlKitTextDetector.RECOGNITION_FAILED_MESSAGE,
            throwable = fakeError,
            onlyOnce = true
        )
    }

    @Test
    fun `M log the exception W detectTextRegions() {recognition fails}`() {
        // Given
        val fakeException = IllegalStateException()
        whenever(mockRecognizer.process(any<InputImage>())) doReturn Tasks.forException(fakeException)

        // When
        createDetector().detectTextRegions(mockBitmap, outcomes::add)

        // Then
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.MAINTAINER,
            MlKitTextDetector.RECOGNITION_FAILED_MESSAGE,
            throwable = fakeException,
            onlyOnce = true
        )
    }

    @Test
    fun `M not log W detectTextRegions() {recognition is cancelled}`() {
        // Given
        whenever(mockRecognizer.process(any<InputImage>())) doReturn Tasks.forCanceled<Text>()

        // When
        createDetector().detectTextRegions(mockBitmap, outcomes::add)

        // Then
        verifyNoInteractions(mockInternalLogger)
    }

    @Test
    fun `M not log W detectTextRegions() {recognition succeeds}`() {
        // Given
        givenRecognized(block(mock()))

        // When
        createDetector().detectTextRegions(mockBitmap, outcomes::add)

        // Then
        verifyNoInteractions(mockInternalLogger)
    }

    @Test
    fun `M not touch the recognizer W detectTextRegions() {the executor has not run the work}`() {
        // Given
        givenQueuedExecutor()

        // When
        createDetector().detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat(outcomes).isEmpty()
        verifyNoInteractions(mockRecognizer)
    }

    @Test
    fun `M construct the recognizer on the executor W detectTextRegions()`() {
        // Given
        val queued = givenQueuedExecutor()
        var recognizerConstructed = false
        val lazyRecognizer = lazy {
            recognizerConstructed = true
            mockRecognizer
        }
        givenRecognized(block(mock()))
        createDetector(lazyRecognizer).detectTextRegions(mockBitmap, outcomes::add)
        val constructedBeforeTheExecutorRan = recognizerConstructed

        // When
        queued.runAll()

        // Then
        assertThat(constructedBeforeTheExecutorRan).isFalse()
        assertThat(recognizerConstructed).isTrue()
    }

    @Test
    fun `M report the result on the executor W detectTextRegions()`() {
        // Given
        val queued = givenQueuedExecutor()
        givenRecognized(block(mock()))
        createDetector().detectTextRegions(mockBitmap, outcomes::add)

        // When
        queued.runAll()

        // Then
        assertThat(outcomes.single()).isInstanceOf(TextDetectionOutcome.Detected::class.java)
    }

    @Test
    fun `M report Unavailable without queueing anything W detectTextRegions() {in-flight limit reached}`() {
        // Given
        val queued = givenQueuedExecutor()
        val pending = TaskCompletionSource<Text>()
        whenever(mockRecognizer.process(any<InputImage>())) doReturn pending.task
        val detector = createDetector(maxInFlight = 1)
        detector.detectTextRegions(mockBitmap, {})
        queued.runAll()

        // When
        detector.detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
        assertThat(queued).isEmpty()
    }

    @Test
    fun `M report Unavailable without queueing anything W detectTextRegions() {capture over the pixel limit}`() {
        // Given
        val queued = givenQueuedExecutor()
        givenBitmapSize(width = 1_000, height = 1_001)
        val detector = createDetector(maxPixels = 1_000_000L)

        // When
        detector.detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
        assertThat(queued).isEmpty()
        verifyNoInteractions(mockRecognizer)
    }

    @Test
    fun `M recognize the capture W detectTextRegions() {capture at the pixel limit}`() {
        // Given
        givenBitmapSize(width = 1_000, height = 1_000)
        givenRecognized(block(mock()))
        val detector = createDetector(maxPixels = 1_000_000L)

        // When
        detector.detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat(outcomes.single()).isInstanceOf(TextDetectionOutcome.Detected::class.java)
    }

    @Test
    fun `M report Unavailable W detectTextRegions() {pixel count does not fit an Int}`() {
        // Given
        givenBitmapSize(width = 65_536, height = 65_536)
        val detector = createDetector(maxPixels = 1_000_000L)

        // When
        detector.detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
        verifyNoInteractions(mockRecognizer)
    }

    @Test
    fun `M admit a new request W detectTextRegions() {an earlier capture was over the pixel limit}`() {
        // Given
        givenRecognized(block(mock()))
        val detector = createDetector(maxInFlight = 1, maxPixels = 1_000_000L)
        givenBitmapSize(width = 2_000, height = 2_000)
        detector.detectTextRegions(mockBitmap, {})
        givenBitmapSize(width = 100, height = 100)

        // When
        detector.detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat(outcomes.single()).isInstanceOf(TextDetectionOutcome.Detected::class.java)
    }

    @Test
    fun `M admit a new request W detectTextRegions() {an earlier request was rejected by the executor}`() {
        // Given
        whenever(mockExecutor.execute(any()))
            .doThrow(RejectedExecutionException())
            .doAnswer { (it.arguments[0] as Runnable).run() }
        givenRecognized(block(mock()))
        val detector = createDetector(maxInFlight = 1)
        detector.detectTextRegions(mockBitmap, {})

        // When
        detector.detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat(outcomes.single()).isInstanceOf(TextDetectionOutcome.Detected::class.java)
    }

    @Test
    fun `M ignore a late result W detectTextRegions() {timeout expires before recognition ends}`() {
        // Given
        val timeoutTask = argumentCaptor<Runnable>()
        whenever(mockExecutor.schedule(timeoutTask.capture(), any(), any())) doReturn mockTimeout
        val pending = TaskCompletionSource<Text>()
        whenever(mockRecognizer.process(any<InputImage>())) doReturn pending.task
        val text: Text = mock()
        val lateBlock = block(mock())
        whenever(text.textBlocks) doReturn listOf(lateBlock)

        // When
        createDetector().detectTextRegions(mockBitmap, outcomes::add)
        timeoutTask.firstValue.run()
        pending.setResult(text)

        // Then
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
    }

    @Test
    fun `M cancel the timeout W detectTextRegions() {recognition succeeds}`() {
        // Given
        givenRecognized(block(mock()))

        // When
        createDetector().detectTextRegions(mockBitmap, outcomes::add)

        // Then
        verify(mockTimeout).cancel(false)
    }

    @Test
    fun `M report Unavailable and skip recognition W detectTextRegions() {in-flight limit reached}`() {
        // Given
        val pending = TaskCompletionSource<Text>()
        whenever(mockRecognizer.process(any<InputImage>())) doReturn pending.task
        val detector = createDetector(maxInFlight = 1)
        detector.detectTextRegions(mockBitmap, {})

        // When
        detector.detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
        verify(mockRecognizer).process(any<InputImage>())
    }

    @Test
    fun `M admit a new request W detectTextRegions() {an earlier recognition succeeded}`() {
        // Given
        val pending = TaskCompletionSource<Text>()
        whenever(mockRecognizer.process(any<InputImage>())) doReturn pending.task
        val text: Text = mock()
        whenever(text.textBlocks) doReturn emptyList()
        val detector = createDetector(maxInFlight = 1)
        detector.detectTextRegions(mockBitmap, {})
        pending.setResult(text)

        // When
        detector.detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat((outcomes.single() as TextDetectionOutcome.Detected).regions).isEmpty()
        verify(mockRecognizer, times(2)).process(any<InputImage>())
    }

    @Test
    fun `M admit a new request W detectTextRegions() {an earlier recognition failed}`() {
        // Given
        val text: Text = mock()
        whenever(text.textBlocks) doReturn emptyList()
        whenever(mockRecognizer.process(any<InputImage>()))
            .doReturn(Tasks.forException<Text>(IllegalStateException()))
            .doReturn(Tasks.forResult(text))
        val detector = createDetector(maxInFlight = 1)
        detector.detectTextRegions(mockBitmap, {})

        // When
        detector.detectTextRegions(mockBitmap, outcomes::add)

        // Then
        verify(mockRecognizer, times(2)).process(any<InputImage>())
    }

    @Test
    fun `M admit a new request W detectTextRegions() {an earlier recognition was cancelled}`() {
        // Given
        val text: Text = mock()
        whenever(text.textBlocks) doReturn emptyList()
        whenever(mockRecognizer.process(any<InputImage>()))
            .doReturn(Tasks.forCanceled<Text>())
            .doReturn(Tasks.forResult(text))
        val detector = createDetector(maxInFlight = 1)
        detector.detectTextRegions(mockBitmap, {})

        // When
        detector.detectTextRegions(mockBitmap, outcomes::add)

        // Then
        verify(mockRecognizer, times(2)).process(any<InputImage>())
    }

    @Test
    fun `M admit a new request W detectTextRegions() {an earlier request failed to start}`() {
        // Given
        var calls = 0
        val imageFactory: (Bitmap) -> InputImage = {
            require(calls++ > 0)
            mock()
        }
        givenRecognized(block(mock()))
        val detector = createDetector(maxInFlight = 1, imageFactory = imageFactory)
        detector.detectTextRegions(mockBitmap, {})

        // When
        detector.detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat(outcomes.single()).isInstanceOf(TextDetectionOutcome.Detected::class.java)
    }

    @Test
    fun `M keep counting the request W detectTextRegions() {timeout expired, recognition unfinished}`() {
        // Given
        val timeoutTask = argumentCaptor<Runnable>()
        whenever(mockExecutor.schedule(timeoutTask.capture(), any(), any())) doReturn mockTimeout
        val pending = TaskCompletionSource<Text>()
        whenever(mockRecognizer.process(any<InputImage>())) doReturn pending.task
        val detector = createDetector(maxInFlight = 1)
        detector.detectTextRegions(mockBitmap, {})
        timeoutTask.firstValue.run()

        // When
        detector.detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
        verify(mockRecognizer).process(any<InputImage>())
    }

    private fun createDetector(
        recognizer: Lazy<TextRecognizer> = lazyOf(mockRecognizer),
        imageFactory: (Bitmap) -> InputImage = { mock() },
        maxInFlight: Int = Int.MAX_VALUE,
        maxPixels: Long = Long.MAX_VALUE
    ) = MlKitTextDetector(
        executor = mockExecutor,
        maxInFlight = maxInFlight,
        maxPixels = maxPixels,
        recognizer = recognizer,
        imageFactory = imageFactory,
        internalLogger = mockInternalLogger
    )

    private fun givenBitmapSize(width: Int, height: Int) {
        whenever(mockBitmap.width) doReturn width
        whenever(mockBitmap.height) doReturn height
    }

    private fun givenQueuedExecutor(): ArrayDeque<Runnable> {
        val queued = ArrayDeque<Runnable>()
        whenever(mockExecutor.execute(any())) doAnswer { queued.addLast(it.arguments[0] as Runnable) }
        return queued
    }

    private fun ArrayDeque<Runnable>.runAll() {
        while (isNotEmpty()) removeFirst().run()
    }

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
