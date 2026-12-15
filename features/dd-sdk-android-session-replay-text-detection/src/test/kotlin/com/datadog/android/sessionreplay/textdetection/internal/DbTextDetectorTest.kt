/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.textdetection.internal

import android.graphics.Bitmap
import android.graphics.Rect
import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.time.TimeProvider
import com.datadog.android.internal.utils.CancellationAwareCallback
import com.datadog.android.sessionreplay.recorder.privacy.TextDetectionOutcome
import com.datadog.android.sessionreplay.textdetection.internal.DbRegionFinder.FindResult.Cancelled
import com.datadog.android.sessionreplay.textdetection.internal.DbRegionFinder.FindResult.Completed
import com.datadog.android.utils.verifyLog
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
internal class DbTextDetectorTest {

    @Mock
    lateinit var mockExecutor: ScheduledExecutorService

    @Mock
    lateinit var mockFinder: DbRegionFinder

    @Mock
    lateinit var mockBitmap: Bitmap

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @Mock
    lateinit var mockTimeProvider: TimeProvider

    @Mock
    lateinit var stubOpaqueProfile: TransparencyProfile

    @Mock
    lateinit var stubTwoBackgroundProfile: TransparencyProfile

    private val outcomes = mutableListOf<TextDetectionOutcome>()
    private val queue = ArrayDeque<Runnable>()
    private val scheduled = mutableListOf<Runnable>()
    private val fakeRegions = listOf<Rect>(mock(), mock())
    private var fakeNowNs = 0L

    @BeforeEach
    fun `set up`() {
        whenever(stubOpaqueProfile.backgrounds()) doReturn listOf(BackgroundPass(null))
        whenever(stubTwoBackgroundProfile.backgrounds()) doReturn listOf(BackgroundPass(WHITE), BackgroundPass(BLACK))
        whenever(stubTwoBackgroundProfile.hasTransparency) doReturn true
        whenever(mockTimeProvider.getDeviceElapsedTimeNanos()) doAnswer { fakeNowNs }
        whenever(mockExecutor.execute(any())) doAnswer { (it.arguments[0] as Runnable).run() }
        whenever(mockExecutor.schedule(any<Runnable>(), any(), any())) doAnswer {
            scheduled += it.arguments[0] as Runnable
            null
        }
        whenever(mockFinder.findBoxes(any(), any(), any(), any(), any())) doReturn Completed(fakeRegions)
        whenever(mockFinder.areFaintPixelsMasked(any(), any(), any())) doReturn true
        givenBitmapSize(width = 100, height = 100)
    }

    @Test
    fun `M not make the finder W initialized`() {
        // Given
        var made = false

        // When
        createDetector(finderFactory = {
            made = true
            mockFinder
        })

        // Then
        assertThat(made).isFalse()
    }

    @Test
    fun `M report the regions W detectTextRegions()`() {
        // When
        createDetector().detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat((outcomes.single() as TextDetectionOutcome.Detected).regions).isEqualTo(fakeRegions)
    }

    @Test
    fun `M report Unverifiable W detectTextRegions() {no region in a capture with a side under 24 pixels}`() {
        // Given
        givenBitmapSize(width = 200, height = 23)
        whenever(mockFinder.findBoxes(any(), any(), any(), any(), any())) doReturn Completed(emptyList())

        // When
        createDetector().detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat(outcomes.single()).isInstanceOf(TextDetectionOutcome.Unverifiable::class.java)
    }

    @Test
    fun `M report no regions W detectTextRegions() {no region in a capture with a side of 24 pixels}`() {
        // Given
        givenBitmapSize(width = 200, height = 24)
        whenever(mockFinder.findBoxes(any(), any(), any(), any(), any())) doReturn Completed(emptyList())

        // When
        createDetector().detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat((outcomes.single() as TextDetectionOutcome.Detected).regions).isEmpty()
    }

    @Test
    fun `M report the regions of both readings W detectTextRegions() {capture with a side under 64 pixels}`() {
        // Given
        val asIsRegions = listOf<Rect>(mock())
        val invertedRegions = listOf<Rect>(mock(), mock())
        givenBitmapSize(width = 200, height = 63)
        whenever(mockFinder.findBoxes(any(), any(), eq(false), any(), any())) doReturn Completed(asIsRegions)
        whenever(mockFinder.findBoxes(any(), any(), eq(true), any(), any())) doReturn Completed(invertedRegions)

        // When
        createDetector().detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat((outcomes.single() as TextDetectionOutcome.Detected).regions)
            .containsExactlyElementsOf(asIsRegions + invertedRegions)
    }

    @Test
    fun `M skip inversion W detectTextRegions() {a first-pass mask leaves only a flat background}`() {
        // Given
        givenBitmapSize(width = 200, height = 30)
        whenever(mockFinder.hasUniformRemainder(mockBitmap, fakeRegions)) doReturn true

        // When
        createDetector().detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat((outcomes.single() as TextDetectionOutcome.Detected).regions).isEqualTo(fakeRegions)
        verify(mockFinder, never()).findBoxes(eq(mockBitmap), any(), eq(true), any(), any())
    }

    @Test
    fun `M fail closed and admit a fresh request W detectTextRegions() {timeout during the remainder scan}`() {
        // Given
        givenBitmapSize(width = 200, height = 30)
        whenever(mockFinder.hasUniformRemainder(mockBitmap, fakeRegions)) doAnswer {
            fakeNowNs += TimeUnit.MILLISECONDS.toNanos(TIMEOUT_MS) + 1
            true
        }
        val testedDetector = createDetector(maxInFlight = 1)

        // When
        testedDetector.detectTextRegions(mockBitmap, outcomes::add)
        whenever(mockFinder.hasUniformRemainder(mockBitmap, fakeRegions)) doReturn true
        testedDetector.detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat(outcomes.first()).isSameAs(TextDetectionOutcome.Unavailable)
        assertThat((outcomes.last() as TextDetectionOutcome.Detected).regions).isEqualTo(fakeRegions)
        assertThat(outcomes).hasSize(2)
        verify(mockFinder, never()).findBoxes(eq(mockBitmap), any(), eq(true), any(), any())
    }

    @Test
    fun `M fail closed W detectTextRegions() {cancelled during the remainder scan}`() {
        // Given
        givenBitmapSize(width = 200, height = 30)
        var expired = false
        whenever(mockFinder.hasUniformRemainder(mockBitmap, fakeRegions)) doAnswer {
            expired = true
            true
        }

        // When
        createDetector().detectTextRegions(mockBitmap, detectionCallback { expired })

        // Then
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
        verify(mockFinder, never()).findBoxes(eq(mockBitmap), any(), eq(true), any(), any())
    }

    @Test
    fun `M report the regions of the inverted reading W detectTextRegions() {only it finds any}`() {
        // Given
        givenBitmapSize(width = 200, height = 30)
        whenever(mockFinder.findBoxes(any(), any(), eq(false), any(), any())) doReturn Completed(emptyList())
        whenever(mockFinder.findBoxes(any(), any(), eq(true), any(), any())) doReturn Completed(fakeRegions)

        // When
        createDetector().detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat((outcomes.single() as TextDetectionOutcome.Detected).regions).isEqualTo(fakeRegions)
    }

    @Test
    fun `M read the capture once W detectTextRegions() {capture with a side of 64 pixels}`() {
        // Given
        givenBitmapSize(width = 64, height = 64)

        // When
        createDetector().detectTextRegions(mockBitmap, outcomes::add)

        // Then
        verify(mockFinder).findBoxes(any(), any(), eq(false), eq(false), any())
        verify(mockFinder, never()).findBoxes(any(), any(), eq(true), any(), any())
    }

    @Test
    fun `M report Unavailable W detectTextRegions() {the finder stops during the inverted reading}`() {
        // Given
        givenBitmapSize(width = 200, height = 63)
        whenever(mockFinder.findBoxes(any(), any(), eq(true), any(), any())) doReturn Cancelled

        // When
        createDetector().detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
    }

    @Test
    fun `M report Unverifiable and admit fresh work W detectTextRegions() {unmasked faint pixels}`() {
        // Given
        val testedDetector = createDetector(maxInFlight = 1)
        whenever(mockFinder.areFaintPixelsMasked(any(), any(), any())) doReturn false

        // When
        testedDetector.detectTextRegions(mockBitmap, outcomes::add)
        whenever(mockFinder.areFaintPixelsMasked(any(), any(), any())) doReturn true
        testedDetector.detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat(outcomes).hasSize(2)
        assertThat(outcomes.first()).isInstanceOf(TextDetectionOutcome.Unverifiable::class.java)
        assertThat((outcomes.last() as TextDetectionOutcome.Detected).regions).isEqualTo(fakeRegions)
    }

    @Test
    fun `M fail closed W detectTextRegions() {cancelled during faint-pixel validation}`() {
        // Given
        var expired = false
        whenever(mockFinder.areFaintPixelsMasked(any(), any(), any())) doAnswer {
            expired = true
            false
        }

        // When
        createDetector().detectTextRegions(mockBitmap, detectionCallback { expired })

        // Then
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
    }

    @Test
    fun `M fail closed W detectTextRegions() {timeout during faint-pixel validation}`() {
        // Given
        whenever(mockFinder.areFaintPixelsMasked(any(), any(), any())) doAnswer {
            fakeNowNs += TimeUnit.MILLISECONDS.toNanos(TIMEOUT_MS) + 1
            false
        }

        // When
        createDetector().detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
    }

    @Test
    fun `M read every background both ways W detectTextRegions() {two backgrounds, small capture}`() {
        // Given
        givenBitmapSize(width = 200, height = 63)

        // When
        createDetector(transparencyOf = { stubTwoBackgroundProfile }).detectTextRegions(mockBitmap, outcomes::add)

        // Then
        verify(mockFinder, times(4)).findBoxes(any(), any(), any(), eq(true), any())
    }

    @Test
    fun `M report Unavailable W detectTextRegions() {the finder stops}`() {
        // Given
        whenever(mockFinder.findBoxes(any(), any(), any(), any(), any())) doReturn Cancelled

        // When
        createDetector().detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
    }

    @Test
    fun `M report Unavailable and log it W detectTextRegions() {the finder throws}`() {
        // Given
        val fakeError = IllegalStateException()
        whenever(mockFinder.findBoxes(any(), any(), any(), any(), any())) doThrow fakeError

        // When
        createDetector().detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.MAINTAINER,
            DbTextDetector.DETECTION_FAILED_MESSAGE,
            throwable = fakeError,
            onlyOnce = true
        )
    }

    @Test
    fun `M report Unavailable and log it W detectTextRegions() {the finder throws an AssertionError}`() {
        // Given
        val fakeError = AssertionError()
        whenever(mockFinder.findBoxes(any(), any(), any(), any(), any())) doThrow fakeError

        // When
        createDetector().detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.MAINTAINER,
            DbTextDetector.DETECTION_FAILED_MESSAGE,
            throwable = fakeError,
            onlyOnce = true
        )
    }

    @Test
    fun `M report Unavailable and log it W detectTextRegions() {the finder cannot be made}`() {
        // Given
        val fakeError = IllegalStateException()

        // When
        createDetector(finderFactory = { throw fakeError }).detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.MAINTAINER,
            DbTextDetector.DETECTION_FAILED_MESSAGE,
            throwable = fakeError,
            onlyOnce = true
        )
    }

    @Test
    fun `M not try again W detectTextRegions() {the native library cannot be loaded}`() {
        // Given
        val fakeError = UnsatisfiedLinkError()
        var attempts = 0
        val testedDetector = createDetector(finderFactory = {
            attempts++
            throw fakeError
        })

        // When
        testedDetector.detectTextRegions(mockBitmap, outcomes::add)
        testedDetector.detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable, TextDetectionOutcome.Unavailable)
        assertThat(attempts).isEqualTo(1)
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.MAINTAINER,
            DbTextDetector.NATIVE_LIBRARY_FAILED_MESSAGE,
            throwable = fakeError,
            onlyOnce = true
        )
    }

    @Test
    fun `M not make the finder again W detectTextRegions() {an earlier attempt to make it failed}`() {
        // Given
        val fakeError = IllegalStateException()
        var attempts = 0
        val testedDetector = createDetector(finderFactory = {
            attempts++
            throw fakeError
        })

        // When
        testedDetector.detectTextRegions(mockBitmap, outcomes::add)
        testedDetector.detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable, TextDetectionOutcome.Unavailable)
        assertThat(attempts).isEqualTo(1)
    }

    @Test
    fun `M read the next capture W detectTextRegions() {an earlier capture failed while being read}`() {
        // Given
        whenever(mockFinder.findBoxes(any(), any(), any(), any(), any()))
            .thenThrow(IllegalStateException())
            .thenReturn(Completed(fakeRegions))
        val testedDetector = createDetector()

        // When
        testedDetector.detectTextRegions(mockBitmap) {}
        testedDetector.detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat((outcomes.single() as TextDetectionOutcome.Detected).regions).isEqualTo(fakeRegions)
    }

    @Test
    fun `M admit a new request W detectTextRegions() {an earlier detection ended with an Error}`() {
        // Given
        whenever(mockFinder.findBoxes(any(), any(), any(), any(), any()))
            .thenThrow(OutOfMemoryError())
            .thenReturn(Completed(fakeRegions))
        val testedDetector = createDetector(maxInFlight = 1)
        assertThrows<OutOfMemoryError> { testedDetector.detectTextRegions(mockBitmap) {} }

        // When
        testedDetector.detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat((outcomes.single() as TextDetectionOutcome.Detected).regions).isEqualTo(fakeRegions)
    }

    @Test
    fun `M report Unavailable on the calling thread W detectTextRegions() {the executor has shut down}`() {
        // Given
        whenever(mockExecutor.isShutdown) doReturn true

        // When
        createDetector().detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
        verify(mockExecutor, never()).execute(any())
        verifyNoInteractions(mockFinder)
    }

    @Test
    fun `M report Unavailable and queue nothing W detectTextRegions() {a shut down executor drops its tasks}`() {
        // Given
        val dropped = mutableListOf<Runnable>()
        val shutDownExecutor = ScheduledThreadPoolExecutor(1) { task, _ -> dropped += task }
        shutDownExecutor.shutdown()

        // When
        createDetector(executor = shutDownExecutor).detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
        assertThat(dropped).isEmpty()
    }

    @Test
    fun `M not touch the finder W detectTextRegions() {the executor has not run the work}`() {
        // Given
        givenExecutorQueues()

        // When
        createDetector().detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat(outcomes).isEmpty()
        verifyNoInteractions(mockFinder)
    }

    @Test
    fun `M make the finder and report the result on the executor W detectTextRegions()`() {
        // Given
        givenExecutorQueues()
        val steps = mutableListOf<String>()
        val testedDetector = createDetector(finderFactory = {
            steps += "made, queued: ${queue.size}"
            mockFinder
        })

        // When
        testedDetector.detectTextRegions(mockBitmap) { steps += "reported" }
        steps += "returned"
        runQueued()

        // Then
        assertThat(steps).containsExactly("returned", "made, queued: 0", "reported")
    }

    @Test
    fun `M report Unavailable without queueing anything W detectTextRegions() {in-flight limit reached}`() {
        // Given
        givenExecutorQueues()
        val testedDetector = createDetector(maxInFlight = 1)
        testedDetector.detectTextRegions(mockBitmap) {}

        // When
        testedDetector.detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
        assertThat(queue).hasSize(1)
    }

    @Test
    fun `M admit a new request W detectTextRegions() {an earlier detection finished}`() {
        // Given
        givenExecutorQueues()
        val testedDetector = createDetector(maxInFlight = 1)
        testedDetector.detectTextRegions(mockBitmap) {}
        runQueued()

        // When
        testedDetector.detectTextRegions(mockBitmap, outcomes::add)
        runQueued()

        // Then
        assertThat(outcomes.single()).isInstanceOf(TextDetectionOutcome.Detected::class.java)
    }

    @Test
    fun `M admit a new request W detectTextRegions() {the callback starts another detection}`() {
        // Given
        val testedDetector = createDetector(maxInFlight = 1)

        // When
        testedDetector.detectTextRegions(mockBitmap) { testedDetector.detectTextRegions(mockBitmap, outcomes::add) }

        // Then
        assertThat(outcomes.single()).isInstanceOf(TextDetectionOutcome.Detected::class.java)
    }

    @Test
    fun `M report Unavailable without queueing anything W detectTextRegions() {capture over the pixel limit}`() {
        // Given
        givenBitmapSize(width = 101, height = 100)

        // When
        createDetector(maxPixels = 10_000L).detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
        verify(mockExecutor, times(0)).execute(any())
    }

    @Test
    fun `M detect W detectTextRegions() {capture at the pixel limit}`() {
        // Given
        givenBitmapSize(width = 100, height = 100)

        // When
        createDetector(maxPixels = 10_000L).detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat(outcomes.single()).isInstanceOf(TextDetectionOutcome.Detected::class.java)
    }

    @Test
    fun `M report Unavailable W detectTextRegions() {pixel count does not fit an Int}`() {
        // Given
        givenBitmapSize(width = 65_536, height = 65_536)

        // When
        createDetector().detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
    }

    @Test
    fun `M accept the size W canDetect() {at the pixel limit}`() {
        // Given
        val testedDetector = createDetector(maxPixels = 10_000L)

        // When / Then
        assertThat(testedDetector.canDetect(widthPx = 100, heightPx = 100)).isTrue()
    }

    @Test
    fun `M refuse the size W canDetect() {over the pixel limit}`() {
        // Given
        val testedDetector = createDetector(maxPixels = 10_000L)

        // When / Then
        assertThat(testedDetector.canDetect(widthPx = 100, heightPx = 101)).isFalse()
    }

    @Test
    fun `M tell the finder to stop W detectTextRegions() {the timeout passes during the detection}`() {
        // Given
        var stopsBefore: Boolean? = null
        var stopsAfter: Boolean? = null
        whenever(mockFinder.findBoxes(any(), any(), any(), any(), any())) doAnswer {
            @Suppress("UNCHECKED_CAST")
            val shouldStop = it.arguments[4] as () -> Boolean
            stopsBefore = shouldStop()
            fakeNowNs += TimeUnit.MILLISECONDS.toNanos(TIMEOUT_MS) + 1
            stopsAfter = shouldStop()
            Completed(fakeRegions)
        }

        // When
        createDetector().detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat(stopsBefore).isFalse()
        assertThat(stopsAfter).isTrue()
    }

    @Test
    fun `M skip expired queued requests and admit fresh ones W detectTextRegions()`() {
        // Given
        givenExecutorQueues()
        val maxInFlight = 8
        val testedDetector = createDetector(maxInFlight = maxInFlight)
        var expired = false
        repeat(maxInFlight) {
            testedDetector.detectTextRegions(mockBitmap, detectionCallback { expired })
        }

        // When
        expired = true
        runQueued()
        testedDetector.detectTextRegions(mockBitmap, outcomes::add)
        runQueued()

        // Then
        verify(mockFinder).findBoxes(eq(mockBitmap), any(), eq(false), any(), any())
        assertThat(outcomes.dropLast(1)).containsExactlyElementsOf(
            List(maxInFlight) { TextDetectionOutcome.Unavailable }
        )
        assertThat(outcomes.last()).isInstanceOf(TextDetectionOutcome.Detected::class.java)
    }

    @Test
    fun `M report Unavailable W detectTextRegions() {capture expires during the final tile}`() {
        // Given
        var expired = false
        whenever(mockFinder.findBoxes(eq(mockBitmap), any(), eq(false), any(), any())) doAnswer {
            expired = true
            Completed(fakeRegions)
        }

        // When
        createDetector().detectTextRegions(mockBitmap, detectionCallback { expired })

        // Then
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
    }

    @Test
    fun `M choose backgrounds once and report their regions W detectTextRegions() {two backgrounds}`() {
        // Given
        val whiteRegions = listOf<Rect>(mock())
        val blackRegions = listOf<Rect>(mock(), mock())
        whenever(mockFinder.findBoxes(any(), eq(BackgroundPass(WHITE)), any(), any(), any())) doReturn
            Completed(whiteRegions)
        whenever(mockFinder.findBoxes(any(), eq(BackgroundPass(BLACK)), any(), any(), any())) doReturn
            Completed(blackRegions)
        var chosen = 0
        val testedDetector = createDetector(transparencyOf = {
            chosen++
            stubTwoBackgroundProfile
        })

        // When
        testedDetector.detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat(chosen).isEqualTo(1)
        verify(mockFinder, times(2)).findBoxes(any(), any(), any(), any(), any())
        assertThat((outcomes.single() as TextDetectionOutcome.Detected).regions)
            .containsExactlyElementsOf(whiteRegions + blackRegions)
    }

    @Test
    fun `M report Unavailable W detectTextRegions() {the finder stops during the second background}`() {
        // Given
        whenever(mockFinder.findBoxes(any(), eq(BackgroundPass(WHITE)), any(), any(), any())) doReturn
            Completed(fakeRegions)
        whenever(mockFinder.findBoxes(any(), eq(BackgroundPass(BLACK)), any(), any(), any())) doReturn Cancelled

        // When
        createDetector(transparencyOf = { stubTwoBackgroundProfile }).detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
    }

    @Test
    fun `M close the finder W the idle time has passed since a detection`() {
        // Given
        createDetector().detectTextRegions(mockBitmap) {}

        // When
        scheduled.single().run()

        // Then
        verify(mockFinder).close()
        verify(mockExecutor).schedule(any<Runnable>(), eq(IDLE_RELEASE_MS), eq(TimeUnit.MILLISECONDS))
    }

    @Test
    fun `M queue one idle check W several detections end`() {
        // Given
        val testedDetector = createDetector()

        // When
        repeat(3) { testedDetector.detectTextRegions(mockBitmap) {} }

        // Then
        assertThat(scheduled).hasSize(1)
    }

    @Test
    fun `M start the time again W the idle check runs and a detection ended after it was queued`() {
        // Given
        val testedDetector = createDetector()
        testedDetector.detectTextRegions(mockBitmap) {}
        testedDetector.detectTextRegions(mockBitmap) {}

        // When
        scheduled.first().run()

        // Then
        verify(mockFinder, never()).close()
        assertThat(scheduled).hasSize(2)
    }

    @Test
    fun `M not close the finder W the idle check runs while a detection is unfinished`() {
        // Given
        val testedDetector = createDetector()
        testedDetector.detectTextRegions(mockBitmap) {}
        givenExecutorQueues()
        testedDetector.detectTextRegions(mockBitmap) {}

        // When
        scheduled.single().run()

        // Then
        verify(mockFinder, never()).close()
    }

    @Test
    fun `M queue idle cleanup W detectTextRegions() {the next request is rejected as a detection ends}`() {
        // Given
        givenExecutorQueues()
        val testedDetector = createDetector()
        testedDetector.detectTextRegions(mockBitmap) {}
        whenever(mockExecutor.execute(any())) doAnswer {
            runQueued()
            throw RejectedExecutionException()
        }

        // When
        testedDetector.detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
        assertThat(scheduled).hasSize(1)
    }

    @Test
    fun `M retry idle cleanup W detectTextRegions() {a request is rejected as the idle check runs}`() {
        // Given
        val testedDetector = createDetector()
        testedDetector.detectTextRegions(mockBitmap) {}
        whenever(mockExecutor.execute(any())) doAnswer {
            scheduled.removeAt(0).run()
            throw RejectedExecutionException()
        }

        // When
        testedDetector.detectTextRegions(mockBitmap, outcomes::add)
        scheduled.single().run()

        // Then
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
        verify(mockFinder).close()
    }

    @Test
    fun `M make a new finder W detectTextRegions() {after the idle close}`() {
        // Given
        var made = 0
        val testedDetector = createDetector(finderFactory = {
            made++
            mockFinder
        })
        testedDetector.detectTextRegions(mockBitmap) {}
        scheduled.single().run()

        // When
        testedDetector.detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat(made).isEqualTo(2)
        assertThat(outcomes.single()).isInstanceOf(TextDetectionOutcome.Detected::class.java)
    }

    @Test
    fun `M not queue an idle check W the finder cannot be made`() {
        // When
        createDetector(finderFactory = { throw UnsatisfiedLinkError() }).detectTextRegions(mockBitmap) {}

        // Then
        assertThat(scheduled).isEmpty()
    }

    @Test
    fun `M not queue an idle check W a detection ends {the executor has shut down}`() {
        // Given
        givenExecutorQueues()
        createDetector().detectTextRegions(mockBitmap) {}
        whenever(mockExecutor.isShutdown) doReturn true

        // When
        runQueued()

        // Then
        assertThat(scheduled).isEmpty()
    }

    @Test
    fun `M not throw W detectTextRegions() {the executor rejects the idle check}`() {
        // Given
        whenever(mockExecutor.schedule(any<Runnable>(), any(), any())) doThrow RejectedExecutionException()

        // When / Then
        assertDoesNotThrow { createDetector().detectTextRegions(mockBitmap, outcomes::add) }
        assertThat(outcomes.single()).isInstanceOf(TextDetectionOutcome.Detected::class.java)
    }

    @Test
    fun `M close the finder once W the idle check runs after a release`() {
        // Given
        val testedDetector = createDetector()
        testedDetector.detectTextRegions(mockBitmap) {}
        testedDetector.release()

        // When
        scheduled.single().run()

        // Then
        verify(mockFinder).close()
    }

    @Test
    fun `M not make the finder W release() {no detection before}`() {
        // Given
        var made = false
        val testedDetector = createDetector(finderFactory = {
            made = true
            mockFinder
        })

        // When
        testedDetector.release()

        // Then
        assertThat(made).isFalse()
    }

    @Test
    fun `M close the finder once W release() {repeated}`() {
        // Given
        val testedDetector = createDetector()
        testedDetector.detectTextRegions(mockBitmap) {}

        // When
        testedDetector.release()
        testedDetector.release()

        // Then
        verify(mockFinder).close()
    }

    @Test
    fun `M report Unavailable and not make the finder W detectTextRegions() {after release}`() {
        // Given
        var made = false
        val testedDetector = createDetector(finderFactory = {
            made = true
            mockFinder
        })
        testedDetector.release()

        // When
        testedDetector.detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
        assertThat(made).isFalse()
    }

    @Test
    fun `M drain queued detections without inference and close the finder W release()`() {
        // Given
        val testedDetector = createDetector()
        testedDetector.detectTextRegions(mockBitmap) {}
        givenExecutorQueues()
        testedDetector.detectTextRegions(mockBitmap, outcomes::add)

        // When
        testedDetector.release()
        runQueued()

        // Then
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
        verify(mockFinder).findBoxes(eq(mockBitmap), any(), eq(false), any(), any())
        verify(mockFinder).close()
    }

    @Test
    fun `M refuse detections before the cleanup task runs W release()`() {
        // Given
        givenExecutorQueues()
        val testedDetector = createDetector()

        // When
        testedDetector.release()
        testedDetector.detectTextRegions(mockBitmap, outcomes::add)

        // Then
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
        assertThat(queue).hasSize(1)
        verifyNoInteractions(mockFinder)
    }

    @Test
    fun `M not throw and log it W release() {closing the finder throws}`() {
        // Given
        val fakeError = IllegalStateException()
        whenever(mockFinder.close()) doThrow fakeError
        val testedDetector = createDetector()
        testedDetector.detectTextRegions(mockBitmap) {}

        // When
        assertDoesNotThrow { testedDetector.release() }

        // Then
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.MAINTAINER,
            DbTextDetector.CLOSE_FAILED_MESSAGE,
            throwable = fakeError,
            onlyOnce = true
        )
    }

    @Test
    fun `M not throw and log it W release() {closing the finder throws a LinkageError}`() {
        // Given
        val fakeError = NoClassDefFoundError()
        whenever(mockFinder.close()) doThrow fakeError
        val testedDetector = createDetector()
        testedDetector.detectTextRegions(mockBitmap) {}

        // When
        assertDoesNotThrow { testedDetector.release() }

        // Then
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.MAINTAINER,
            DbTextDetector.CLOSE_FAILED_MESSAGE,
            throwable = fakeError,
            onlyOnce = true
        )
    }

    @Test
    fun `M not submit cleanup W release() {the executor has shut down}`() {
        // Given
        whenever(mockExecutor.isShutdown) doReturn true
        val testedDetector = createDetector()

        // When
        testedDetector.release()
        testedDetector.detectTextRegions(mockBitmap, outcomes::add)

        // Then
        verify(mockExecutor, never()).execute(any())
        verifyNoInteractions(mockFinder)
        assertThat(outcomes).containsExactly(TextDetectionOutcome.Unavailable)
    }

    private fun detectionCallback(isExpired: () -> Boolean): CancellationAwareCallback<TextDetectionOutcome> =
        object : CancellationAwareCallback<TextDetectionOutcome> {
            override fun shouldStop(): Boolean = isExpired()

            override fun invoke(result: TextDetectionOutcome) {
                outcomes.add(result)
            }
        }

    private fun createDetector(
        executor: ScheduledExecutorService = mockExecutor,
        maxInFlight: Int = 8,
        maxPixels: Long = DbTextDetector.DEFAULT_MAX_PIXELS,
        timeoutMs: Long = TIMEOUT_MS,
        idleReleaseMs: Long = IDLE_RELEASE_MS,
        transparencyOf: (Bitmap) -> TransparencyProfile = { stubOpaqueProfile },
        finderFactory: () -> DbRegionFinder = { mockFinder }
    ) = DbTextDetector(
        executor = executor,
        timeoutMs = timeoutMs,
        maxInFlight = maxInFlight,
        maxPixels = maxPixels,
        idleReleaseMs = idleReleaseMs,
        transparencyOf = transparencyOf,
        finderFactory = finderFactory,
        internalLogger = mockInternalLogger,
        timeProvider = mockTimeProvider
    )

    private fun givenBitmapSize(width: Int, height: Int) {
        whenever(mockBitmap.width) doReturn width
        whenever(mockBitmap.height) doReturn height
    }

    private fun givenExecutorQueues() {
        whenever(mockExecutor.execute(any())) doAnswer {
            queue.add(it.arguments[0] as Runnable)
            Unit
        }
    }

    private fun runQueued() {
        while (queue.isNotEmpty()) queue.removeFirst().run()
    }

    private companion object {
        const val TIMEOUT_MS = 2_000L
        const val IDLE_RELEASE_MS = 10_000L
        const val WHITE = -0x1
        const val BLACK = -0x1000000
    }
}
