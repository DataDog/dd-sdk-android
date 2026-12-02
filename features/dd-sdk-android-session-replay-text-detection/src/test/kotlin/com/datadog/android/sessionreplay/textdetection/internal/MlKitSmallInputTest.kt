/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.textdetection.internal

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import com.datadog.android.api.InternalLogger
import com.datadog.android.sessionreplay.recorder.privacy.TextDetectionOutcome
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognizer
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.mockito.Mock
import org.mockito.MockedConstruction
import org.mockito.MockedStatic
import org.mockito.Mockito.mockConstruction
import org.mockito.Mockito.mockStatic
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
internal class MlKitSmallInputTest {

    @Mock
    lateinit var mockExecutor: ScheduledExecutorService

    @Mock
    lateinit var mockTimeout: ScheduledFuture<*>

    @Mock
    lateinit var mockRecognizer: TextRecognizer

    @Mock
    lateinit var mockSource: Bitmap

    @Mock
    lateinit var mockPadded: Bitmap

    @Mock
    lateinit var mockImage: InputImage

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    private val outcomes = mutableListOf<TextDetectionOutcome>()
    private val inputs = mutableListOf<Bitmap>()
    private val recognition = TaskCompletionSource<Text>()
    private var drawFailure: Throwable? = null
    private lateinit var bitmaps: MockedStatic<Bitmap>
    private lateinit var canvases: MockedConstruction<Canvas>

    @BeforeEach
    fun `set up`() {
        whenever(mockExecutor.execute(any())) doAnswer { (it.arguments[0] as Runnable).run() }
        whenever(mockExecutor.schedule(any<Runnable>(), any(), any())) doReturn mockTimeout
        whenever(mockRecognizer.process(any<InputImage>())) doReturn recognition.task
        bitmaps = mockStatic(Bitmap::class.java)
        bitmaps.`when`<Bitmap> {
            Bitmap.createBitmap(any<Int>(), any<Int>(), any<Bitmap.Config>())
        }.thenReturn(mockPadded)
        canvases = mockConstruction(Canvas::class.java) { canvas, _ ->
            drawFailure?.let {
                doThrow(it).whenever(canvas)
                    .drawBitmap(any<Bitmap>(), any<Float>(), any<Float>(), anyOrNull<Paint>())
            }
        }
    }

    @AfterEach
    fun `tear down`() {
        canvases.close()
        bitmaps.close()
    }

    @ParameterizedTest
    @CsvSource("100,5,100,32", "5,100,32,100", "16,16,32,32")
    fun `M recognize a padded copy W detectTextRegions() {a side under 32 px}`(
        width: Int,
        height: Int,
        paddedWidth: Int,
        paddedHeight: Int
    ) {
        // Given
        givenSourceSize(width, height)

        // When
        createDetector().detectTextRegions(mockSource, outcomes::add)

        // Then
        assertThat(inputs).containsExactly(mockPadded)
        bitmaps.verify { Bitmap.createBitmap(paddedWidth, paddedHeight, Bitmap.Config.ARGB_8888) }
        verify(canvases.constructed().single()).drawBitmap(mockSource, 0f, 0f, null)
    }

    @ParameterizedTest
    @CsvSource("32,32", "100,300", "32,1000", "1000,32")
    fun `M recognize the capture itself W detectTextRegions() {both sides at least 32 px}`(
        width: Int,
        height: Int
    ) {
        // Given
        givenSourceSize(width, height)

        // When
        createDetector().detectTextRegions(mockSource, outcomes::add)

        // Then
        assertThat(inputs).containsExactly(mockSource)
        bitmaps.verifyNoInteractions()
    }

    @Test
    fun `M recycle the padded copy only W ML Kit is done with it`() {
        // Given
        givenSourceSize(width = 100, height = 5)
        createDetector().detectTextRegions(mockSource, outcomes::add)
        verify(mockPadded, never()).recycle()

        // When
        recognition.setResult(textOf(box(0, 0, 10, 4)))

        // Then
        verify(mockPadded).recycle()
        verify(mockSource, never()).recycle()
    }

    @Test
    fun `M keep the padded copy W detectTextRegions() {timeout expires before recognition ends}`() {
        // Given
        givenSourceSize(width = 100, height = 5)
        val timeoutTask = argumentCaptor<Runnable>()
        whenever(mockExecutor.schedule(timeoutTask.capture(), any(), any())) doReturn mockTimeout
        createDetector().detectTextRegions(mockSource, outcomes::add)

        // When
        timeoutTask.firstValue.run()

        // Then
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
        verify(mockPadded, never()).recycle()
        recognition.setResult(textOf(box(0, 0, 10, 4)))
        verify(mockPadded).recycle()
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
    }

    @Test
    fun `M recycle the padded copy W detectTextRegions() {the image is rejected}`() {
        // Given
        givenSourceSize(width = 100, height = 5)
        val detector = createDetector(imageFactory = { throw IllegalArgumentException() })

        // When
        detector.detectTextRegions(mockSource, outcomes::add)

        // Then
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
        verify(mockPadded).recycle()
    }

    @Test
    fun `M recycle the padded copy W detectTextRegions() {recognition cannot start}`() {
        // Given
        givenSourceSize(width = 100, height = 5)
        whenever(mockRecognizer.process(any<InputImage>())) doThrow IllegalStateException()

        // When
        createDetector().detectTextRegions(mockSource, outcomes::add)

        // Then
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
        verify(mockPadded).recycle()
    }

    @Test
    fun `M recycle the padded copy W detectTextRegions() {the capture cannot be drawn}`() {
        // Given
        givenSourceSize(width = 100, height = 5)
        drawFailure = IllegalStateException()

        // When
        createDetector().detectTextRegions(mockSource, outcomes::add)

        // Then
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
        verify(mockPadded).recycle()
        assertThat(inputs).isEmpty()
    }

    @Test
    fun `M propagate the error and free the slot W detectTextRegions() {the copy runs out of memory}`() {
        // Given
        givenSourceSize(width = 100, height = 5)
        val outOfMemory = OutOfMemoryError()
        bitmaps.`when`<Bitmap> { Bitmap.createBitmap(100, 32, Bitmap.Config.ARGB_8888) }.thenThrow(outOfMemory)
        val detector = createDetector(maxInFlight = 1)

        // When
        assertThatThrownBy { detector.detectTextRegions(mockSource, outcomes::add) }.isSameAs(outOfMemory)
        givenSourceSize(width = 100, height = 100)
        detector.detectTextRegions(mockSource, outcomes::add)

        // Then
        assertThat(inputs).containsExactly(mockSource)
        verify(mockSource, never()).recycle()
    }

    @Test
    fun `M clip the boxes to the capture W detectTextRegions() {the padded copy has text in the padding}`() {
        // Given
        givenSourceSize(width = 100, height = 5)
        val inside = box(10, 1, 20, 4)
        val overlapping = box(90, 0, 110, 10)
        val inPadding = box(0, 8, 50, 20)
        createDetector().detectTextRegions(mockSource, outcomes::add)

        // When
        withRectConstruction { recognition.setResult(textOf(inside, overlapping, inPadding)) }

        // Then
        val regions = (outcomes.single() as TextDetectionOutcome.Detected).regions
        assertThat(regions.map { listOf(it.left, it.top, it.right, it.bottom) })
            .containsExactly(listOf(10, 1, 20, 4), listOf(90, 0, 100, 5))
    }

    @Test
    fun `M report the boxes as they are W detectTextRegions() {the capture is large enough}`() {
        // Given
        givenSourceSize(width = 100, height = 100)
        val reachingOut = box(90, 0, 110, 10)
        createDetector().detectTextRegions(mockSource, outcomes::add)

        // When
        recognition.setResult(textOf(reachingOut))

        // Then
        val regions = (outcomes.single() as TextDetectionOutcome.Detected).regions
        assertThat(regions.single()).isSameAs(reachingOut)
    }

    @Test
    fun `M report Unavailable W detectTextRegions() {the padded copy finds no text}`() {
        // Given
        givenSourceSize(width = 100, height = 5)
        createDetector().detectTextRegions(mockSource, outcomes::add)

        // When
        recognition.setResult(textOf())

        // Then
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
    }

    @Test
    fun `M report Unavailable W detectTextRegions() {the padded copy finds text only in the padding}`() {
        // Given
        givenSourceSize(width = 100, height = 5)
        val inPadding = box(0, 8, 50, 20)
        createDetector().detectTextRegions(mockSource, outcomes::add)

        // When
        withRectConstruction { recognition.setResult(textOf(inPadding)) }

        // Then
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
    }

    @Test
    fun `M report Unavailable W detectTextRegions() {a block of the padded copy has no box}`() {
        // Given
        givenSourceSize(width = 100, height = 5)
        createDetector().detectTextRegions(mockSource, outcomes::add)

        // When
        recognition.setResult(textOf(box(0, 0, 10, 4), null))

        // Then
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
    }

    @Test
    fun `M report Detected without regions W detectTextRegions() {the capture is large enough and has no text}`() {
        // Given
        givenSourceSize(width = 100, height = 100)
        createDetector().detectTextRegions(mockSource, outcomes::add)

        // When
        recognition.setResult(textOf())

        // Then
        assertThat((outcomes.single() as TextDetectionOutcome.Detected).regions).isEmpty()
    }

    @Test
    fun `M report Unavailable without allocating W detectTextRegions() {padded copy over the pixel limit}`() {
        // Given
        givenSourceSize(width = 1, height = 600_000)
        val detector = createDetector(maxPixels = 600_000L)

        // When
        detector.detectTextRegions(mockSource, outcomes::add)

        // Then
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
        bitmaps.verifyNoInteractions()
        assertThat(inputs).isEmpty()
    }

    @ParameterizedTest
    @CsvSource("10,1000,true", "1000,10,true", "10,1001,false", "1001,10,false")
    fun `M admit the capture only W detectTextRegions() {padded copy within the pixel limit}`(
        width: Int,
        height: Int,
        admitted: Boolean
    ) {
        // Given
        givenSourceSize(width, height)
        val detector = createDetector(maxPixels = 32_000L)

        // When
        detector.detectTextRegions(mockSource, outcomes::add)

        // Then
        if (admitted) {
            assertThat(inputs).containsExactly(mockPadded)
        } else {
            assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
            bitmaps.verifyNoInteractions()
        }
    }

    private fun createDetector(
        maxInFlight: Int = Int.MAX_VALUE,
        maxPixels: Long = Long.MAX_VALUE,
        imageFactory: (Bitmap) -> InputImage = {
            inputs.add(it)
            mockImage
        }
    ) = MlKitTextDetector(
        executor = mockExecutor,
        maxInFlight = maxInFlight,
        maxPixels = maxPixels,
        recognizer = lazyOf(mockRecognizer),
        imageFactory = imageFactory,
        internalLogger = mockInternalLogger
    )

    private fun givenSourceSize(width: Int, height: Int) {
        whenever(mockSource.width) doReturn width
        whenever(mockSource.height) doReturn height
    }

    // The mockable android.jar has no working Rect constructors: keep their field semantics.
    private fun withRectConstruction(block: () -> Unit) {
        mockConstruction(Rect::class.java) { rect, context ->
            rect.left = context.arguments()[0] as Int
            rect.top = context.arguments()[1] as Int
            rect.right = context.arguments()[2] as Int
            rect.bottom = context.arguments()[3] as Int
        }.use { block() }
    }

    private fun box(left: Int, top: Int, right: Int, bottom: Int): Rect = Rect().also {
        it.left = left
        it.top = top
        it.right = right
        it.bottom = bottom
    }

    private fun textOf(vararg boxes: Rect?): Text {
        val text: Text = mock()
        val blocks = boxes.map { box ->
            val block: Text.TextBlock = mock()
            whenever(block.boundingBox) doReturn box
            block
        }
        whenever(text.textBlocks) doReturn blocks
        return text
    }
}
