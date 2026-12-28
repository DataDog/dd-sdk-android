/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.recorder.resources

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.util.DisplayMetrics
import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.system.BuildSdkVersionProvider
import com.datadog.android.sessionreplay.forge.ForgeConfigurator
import com.datadog.android.sessionreplay.internal.recorder.resources.PendingImageRequests.Companion.HEAP_FRACTION
import com.datadog.android.sessionreplay.internal.recorder.resources.PendingImageRequests.Companion.MAX_HELD_DRAWABLES
import com.datadog.android.sessionreplay.internal.recorder.resources.PendingImageRequests.Companion.MAX_PENDING_BYTES
import com.datadog.android.sessionreplay.recorder.resources.DrawableCopier
import com.datadog.android.utils.verifyLog
import fr.xgouchet.elmyr.annotation.BoolForgery
import fr.xgouchet.elmyr.annotation.IntForgery
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(ForgeConfigurator::class)
internal class PendingImageRequestsTest {

    private lateinit var testedRequests: PendingImageRequests

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @Mock
    lateinit var mockBuildSdkVersionProvider: BuildSdkVersionProvider

    @Mock
    lateinit var mockCallback: ResourceResolverCallback

    @Mock
    lateinit var mockOtherCallback: ResourceResolverCallback

    @Mock
    lateinit var mockDrawable: Drawable

    @Mock
    lateinit var mockBitmap: Bitmap

    @Mock
    lateinit var mockOtherBitmap: Bitmap

    @Mock
    lateinit var mockDrawableCopier: DrawableCopier

    @Mock
    lateinit var mockResources: Resources

    @Mock
    lateinit var mockDisplayMetrics: DisplayMetrics

    @StringForgery
    lateinit var fakeKey: String

    @Mock
    lateinit var mockUnreservedCaptureKey: CaptureKey

    @StringForgery
    lateinit var fakeResourceId: String

    @LongForgery(min = 0, max = MAX_PENDING_BYTES)
    var fakeReservedBytes: Long = 0L

    @BeforeEach
    fun `set up`() {
        whenever(mockBuildSdkVersionProvider.isAtLeastO).thenReturn(true)
        testedRequests = PendingImageRequests(
            mockInternalLogger,
            mockBuildSdkVersionProvider,
            maxHeapBytes = Long.MAX_VALUE
        )
    }

    @Test
    fun `M notify after callback cleanup W onSuccess() { completion observer }`() {
        // Given
        val request =
            requireNotNull(testedRequests.start(CaptureKey.OfBitmap(fakeKey), 0L, emptySet(), mockCallback, { null }))
        val order = mutableListOf<String>()
        whenever(mockCallback.onSuccess(fakeResourceId)) doAnswer {
            order.add("receiver")
            Unit
        }
        request.whenComplete { order.add("released") }

        // When
        request.onSuccess(fakeResourceId)
        request.onSuccess(fakeResourceId)

        // Then
        assertThat(order).containsExactly("receiver", "released")
    }

    @Test
    fun `M notify a late observer W whenComplete() { delivery already finished }`(@Mock mockComplete: () -> Unit) {
        // Given
        val request =
            requireNotNull(testedRequests.start(CaptureKey.OfBitmap(fakeKey), 0L, emptySet(), mockCallback, { null }))
        request.onFailure()

        // When
        request.whenComplete(mockComplete)

        // Then
        verify(mockComplete).invoke()
    }

    @Test
    fun `M notify despite callback failure W onSuccess() { receiver throws }`(@Mock mockComplete: () -> Unit) {
        // Given
        val request =
            requireNotNull(testedRequests.start(CaptureKey.OfBitmap(fakeKey), 0L, emptySet(), mockCallback, { null }))
        whenever(mockCallback.onSuccess(fakeResourceId)) doThrow IllegalArgumentException()
        request.whenComplete(mockComplete)

        // When
        assertDoesNotThrow { request.onSuccess(fakeResourceId) }

        // Then
        verify(mockComplete).invoke()
    }

    @Test
    fun `M return a request W start() { nothing in flight }`() {
        // When
        val request = testedRequests.start(bitmapKey(fakeKey), fakeReservedBytes, emptySet(), mockCallback) { null }

        // Then
        assertThat(request).isNotNull
        verifyNoInteractions(mockCallback)
    }

    @Test
    fun `M complete every capture alike W start() + onSuccess() or onFailure() { same key in flight }`(
        @BoolForgery fakeSucceeded: Boolean
    ) {
        // Given
        val request = startRequest(bitmapKey(fakeKey), fakeReservedBytes, mockCallback)

        // When
        val joinedRequest = testedRequests.start(bitmapKey(fakeKey), fakeReservedBytes, emptySet(), mockOtherCallback) {
            null
        }
        if (fakeSucceeded) request.onSuccess(fakeResourceId) else request.onFailure()

        // Then
        assertThat(joinedRequest).isNull()
        if (fakeSucceeded) {
            verify(mockCallback).onSuccess(fakeResourceId)
            verify(mockOtherCallback).onSuccess(fakeResourceId)
        } else {
            verify(mockCallback).onFailure()
            verify(mockOtherCallback).onFailure()
        }
    }

    @Test
    fun `M reserve joined source rasters W start { content shared across bitmaps }`() {
        // Given
        val fakeContentKey = CaptureKey.OfBitmapContent(fakeKey)
        val fakeRasterBytes = MAX_PENDING_BYTES / 8
        val request = startRequest(fakeContentKey, fakeRasterBytes, mockCallback)
        repeat(7) { testedRequests.start(fakeContentKey, fakeRasterBytes, emptySet(), mockCallback, { null }) }

        // When
        testedRequests.start(fakeContentKey, fakeRasterBytes, emptySet(), mockOtherCallback, { null })
        request.onSuccess(fakeResourceId)

        // Then
        verify(mockOtherCallback).onFailure()
        verify(mockCallback, times(8)).onSuccess(fakeResourceId)
    }

    @Test
    fun `M hold joined rasters through delivery W onSuccess { callback starts more work }`(
        @StringForgery fakeOtherKey: String,
        @Mock mockDuringCallback: ResourceResolverCallback
    ) {
        // Given
        val fakeContentKey = CaptureKey.OfBitmapContent(fakeKey)
        val fakeRasterBytes = MAX_PENDING_BYTES / 8
        val request = startRequest(fakeContentKey, fakeRasterBytes, mockCallback)
        repeat(7) { testedRequests.start(fakeContentKey, fakeRasterBytes, emptySet(), mockOtherCallback, { null }) }
        doAnswer {
            request.onFailure()
            testedRequests.start(bitmapKey(fakeOtherKey), fakeRasterBytes * 2, emptySet(), mockDuringCallback, { null })
            null
        }.whenever(mockCallback).onSuccess(fakeResourceId)

        // When
        request.onSuccess(fakeResourceId)
        val next =
            testedRequests.start(bitmapKey(fakeOtherKey), MAX_PENDING_BYTES, emptySet(), mockOtherCallback, { null })

        // Then
        verify(mockDuringCallback).onFailure()
        verify(mockOtherCallback, times(7)).onSuccess(fakeResourceId)
        assertThat(next).isNotNull
    }

    @Test
    fun `M release joined reservations once W onSuccess + onFailure`(
        @BoolForgery fakeSucceeded: Boolean,
        @StringForgery fakeOtherKey: String,
        @Mock mockExcessCallback: ResourceResolverCallback
    ) {
        // Given
        val fakeContentKey = CaptureKey.OfBitmapContent(fakeKey)
        val request = startRequest(fakeContentKey, MAX_PENDING_BYTES / 8, mockCallback)
        repeat(7) { testedRequests.start(fakeContentKey, MAX_PENDING_BYTES / 8, emptySet(), mockCallback, { null }) }

        // When
        if (fakeSucceeded) request.onSuccess(fakeResourceId) else request.onFailure()
        request.onFailure()
        request.onSuccess(fakeResourceId)
        val next =
            testedRequests.start(bitmapKey(fakeOtherKey), MAX_PENDING_BYTES, emptySet(), mockOtherCallback, { null })
        testedRequests.start(bitmapKey(fakeKey), 1L, emptySet(), mockExcessCallback, { null })

        // Then
        assertThat(next).isNotNull
        verify(mockExcessCallback).onFailure()
        if (fakeSucceeded) {
            verify(mockCallback, times(8)).onSuccess(fakeResourceId)
            verify(mockCallback, never()).onFailure()
        } else {
            verify(mockCallback, times(8)).onFailure()
            verify(mockCallback, never()).onSuccess(fakeResourceId)
        }
    }

    @Test
    fun `M start a request per image W start() { different keys }`(
        @StringForgery fakeOtherKey: String
    ) {
        // Given
        startRequest(bitmapKey(fakeKey), fakeReservedBytes, mockCallback)

        // When
        val otherRequest = testedRequests.start(
            bitmapKey("$fakeKey-$fakeOtherKey"),
            0L,
            emptySet(),
            mockOtherCallback
        ) {
            null
        }

        // Then
        assertThat(otherRequest).isNotNull
    }

    @Test
    fun `M refuse and fail the capture W start() { budget exceeded }`(
        @StringForgery fakeOtherKey: String,
        @LongForgery(min = 1, max = MAX_PENDING_BYTES) fakeOtherByteCount: Long
    ) {
        // Given
        startRequest(bitmapKey(fakeKey), MAX_PENDING_BYTES, mockCallback)

        // When
        val otherRequest = testedRequests.start(
            bitmapKey("$fakeKey-$fakeOtherKey"),
            fakeOtherByteCount,
            emptySet(),
            mockOtherCallback
        ) { null }

        // Then
        assertThat(otherRequest).isNull()
        verify(mockOtherCallback).onFailure()
        verifyNoInteractions(mockCallback)
    }

    @Test
    fun `M admit the request W start() { larger than the budget, nothing pending }`(
        @LongForgery(min = MAX_PENDING_BYTES + 1, max = Long.MAX_VALUE / 2) fakeLargeByteCount: Long
    ) {
        // When
        val request = testedRequests.start(bitmapKey(fakeKey), fakeLargeByteCount, emptySet(), mockCallback) { null }

        // Then
        assertThat(request).isNotNull
        verifyNoInteractions(mockCallback)
    }

    @Test
    fun `M release the budget W onSuccess() or onFailure() + start()`(
        @BoolForgery fakeSucceeded: Boolean,
        @StringForgery fakeOtherKey: String
    ) {
        // Given
        val request = startRequest(bitmapKey(fakeKey), MAX_PENDING_BYTES, mockCallback)

        // When
        if (fakeSucceeded) request.onSuccess(fakeResourceId) else request.onFailure()
        val otherRequest = testedRequests.start(
            bitmapKey("$fakeKey-$fakeOtherKey"),
            MAX_PENDING_BYTES,
            emptySet(),
            mockOtherCallback
        ) {
            null
        }

        // Then
        assertThat(otherRequest).isNotNull
        verifyNoInteractions(mockOtherCallback)
    }

    @Test
    fun `M complete every capture and log W onSuccess() or onFailure() { a callback throws }`(
        @BoolForgery fakeSucceeded: Boolean
    ) {
        // Given
        val fakeError = IllegalStateException()
        doThrow(fakeError).whenever(mockCallback).onSuccess(fakeResourceId)
        doThrow(fakeError).whenever(mockCallback).onFailure()
        val request = startRequest(bitmapKey(fakeKey), fakeReservedBytes, mockCallback)
        testedRequests.start(bitmapKey(fakeKey), fakeReservedBytes, emptySet(), mockOtherCallback) { null }

        // When
        if (fakeSucceeded) request.onSuccess(fakeResourceId) else request.onFailure()

        // Then
        if (fakeSucceeded) {
            verify(mockOtherCallback).onSuccess(fakeResourceId)
        } else {
            verify(mockOtherCallback).onFailure()
        }
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            InternalLogger.Target.USER,
            PendingImageRequests.CAPTURE_CALLBACK_FAILED,
            fakeError,
            onlyOnce = true
        )
    }

    @Test
    fun `M use the published resource and release the budget W start() { resolved before admission }`(
        @StringForgery fakeOtherKey: String
    ) {
        // When
        val request = testedRequests.start(bitmapKey(fakeKey), MAX_PENDING_BYTES, emptySet(), mockCallback) {
            fakeResourceId
        }
        val otherRequest = testedRequests.start(
            bitmapKey("$fakeKey-$fakeOtherKey"),
            MAX_PENDING_BYTES,
            emptySet(),
            mockOtherCallback
        ) {
            null
        }

        // Then
        assertThat(request).isNull()
        verify(mockCallback).onSuccess(fakeResourceId)
        assertThat(otherRequest).isNotNull
    }

    @Test
    fun `M use the published resource W start() { refused, resolved meanwhile }`(
        @StringForgery fakeOtherKey: String
    ) {
        // Given
        startRequest(bitmapKey(fakeKey), MAX_PENDING_BYTES, mockCallback)

        // When
        val otherRequest = testedRequests.start(
            bitmapKey("$fakeKey-$fakeOtherKey"),
            1L,
            emptySet(),
            mockOtherCallback
        ) {
            fakeResourceId
        }

        // Then
        assertThat(otherRequest).isNull()
        verify(mockOtherCallback).onSuccess(fakeResourceId)
        verify(mockOtherCallback, never()).onFailure()
    }

    @Test
    fun `M log W start() { refused, callback throws }`(
        @StringForgery fakeOtherKey: String
    ) {
        // Given
        val fakeError = IllegalStateException()
        doThrow(fakeError).whenever(mockOtherCallback).onFailure()
        startRequest(bitmapKey(fakeKey), MAX_PENDING_BYTES, mockCallback)

        // When
        assertDoesNotThrow {
            testedRequests.start(bitmapKey("$fakeKey-$fakeOtherKey"), 1L, emptySet(), mockOtherCallback) { null }
        }

        // Then
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            InternalLogger.Target.USER,
            PendingImageRequests.CAPTURE_CALLBACK_FAILED,
            fakeError,
            onlyOnce = true
        )
    }

    @Test
    fun `M complete the captures once W onSuccess() + onFailure()`() {
        // Given
        val request = startRequest(bitmapKey(fakeKey), fakeReservedBytes, mockCallback)

        // When
        request.onSuccess(fakeResourceId)
        request.onFailure()

        // Then
        verify(mockCallback).onSuccess(fakeResourceId)
        verify(mockCallback, never()).onFailure()
    }

    @Test
    fun `M keep the newer request W onFailure() + start() + onSuccess() { late completion of a finished request }`(
        @Mock mockThirdCallback: ResourceResolverCallback
    ) {
        // Given
        val request = startRequest(bitmapKey(fakeKey), fakeReservedBytes, mockCallback)
        request.onSuccess(fakeResourceId)
        val newerRequest = startRequest(bitmapKey(fakeKey), fakeReservedBytes, mockOtherCallback)

        // When
        request.onFailure()
        val joinedRequest = testedRequests.start(bitmapKey(fakeKey), fakeReservedBytes, emptySet(), mockThirdCallback) {
            null
        }
        newerRequest.onSuccess(fakeResourceId)

        // Then
        assertThat(joinedRequest).isNull()
        verify(mockOtherCallback).onSuccess(fakeResourceId)
        verify(mockThirdCallback).onSuccess(fakeResourceId)
    }

    @Test
    fun `M let a completed capture start new work W onSuccess() { callback captures the same image }`() {
        // Given
        var restartedRequest: PendingImageRequests.Request? = null
        doAnswer {
            restartedRequest =
                testedRequests.start(bitmapKey(fakeKey), fakeReservedBytes, emptySet(), mockOtherCallback) { null }
        }.whenever(mockCallback).onSuccess(fakeResourceId)
        val request = startRequest(bitmapKey(fakeKey), fakeReservedBytes, mockCallback)

        // When
        request.onSuccess(fakeResourceId)

        // Then
        assertThat(restartedRequest).isNotNull
        verifyNoInteractions(mockOtherCallback)
    }

    @Test
    fun `M limit the budget to part of the heap W start() { before API 26 }`(
        @LongForgery(min = HEAP_FRACTION.toLong(), max = HEAP_FRACTION * MAX_PENDING_BYTES) fakeMaxHeapBytes: Long,
        @StringForgery fakeOtherKey: String
    ) {
        // Given
        whenever(mockBuildSdkVersionProvider.isAtLeastO).thenReturn(false)
        testedRequests = PendingImageRequests(mockInternalLogger, mockBuildSdkVersionProvider, fakeMaxHeapBytes)
        startRequest(bitmapKey(fakeKey), fakeMaxHeapBytes / HEAP_FRACTION, mockCallback)

        // When
        val otherRequest = testedRequests.start(
            bitmapKey("$fakeKey-$fakeOtherKey"),
            1L,
            emptySet(),
            mockOtherCallback
        ) {
            null
        }

        // Then
        assertThat(otherRequest).isNull()
        verify(mockOtherCallback).onFailure()
    }

    @Test
    fun `M keep the full budget W start() { API 26+, small heap }`(
        @LongForgery(min = 1, max = MAX_PENDING_BYTES) fakeMaxHeapBytes: Long,
        @StringForgery fakeOtherKey: String
    ) {
        // Given
        testedRequests = PendingImageRequests(mockInternalLogger, mockBuildSdkVersionProvider, fakeMaxHeapBytes)
        startRequest(bitmapKey(fakeKey), MAX_PENDING_BYTES - 1, mockCallback)

        // When
        val otherRequest = testedRequests.start(
            bitmapKey("$fakeKey-$fakeOtherKey"),
            1L,
            emptySet(),
            mockOtherCallback
        ) {
            null
        }

        // Then
        assertThat(otherRequest).isNotNull
        verifyNoInteractions(mockOtherCallback)
    }

    @Test
    fun `M complete both captures W start() + onSuccess() { drawable, worker not started }`() {
        // Given
        val request = startRequest(drawableKey(), 0L, mockCallback)

        // When
        val joinedRequest = testedRequests.start(drawableKey(), 0L, emptySet(), mockOtherCallback) { null }
        request.begin()
        request.onSuccess(fakeResourceId)

        // Then
        assertThat(joinedRequest).isNull()
        verify(mockCallback).onSuccess(fakeResourceId)
        verify(mockOtherCallback).onSuccess(fakeResourceId)
    }

    @Test
    fun `M start new work W start() { drawable, worker started }`() {
        // Given
        val request = startRequest(drawableKey(), 0L, mockCallback)
        request.begin()

        // When
        val otherRequest = testedRequests.start(drawableKey(), 0L, emptySet(), mockOtherCallback) { null }

        // Then
        assertThat(otherRequest).isNotNull
        verifyNoInteractions(mockCallback)
        verifyNoInteractions(mockOtherCallback)
    }

    @Test
    fun `M keep the newer request W onFailure() { started request finishes after a newer one was started }`(
        @Mock mockThirdCallback: ResourceResolverCallback
    ) {
        // Given
        val request = startRequest(drawableKey(), 0L, mockCallback)
        request.begin()
        val newerRequest = startRequest(drawableKey(), 0L, mockOtherCallback)

        // When
        request.onFailure()
        val joinedRequest = testedRequests.start(drawableKey(), 0L, emptySet(), mockThirdCallback) { null }
        newerRequest.onSuccess(fakeResourceId)

        // Then
        assertThat(joinedRequest).isNull()
        verify(mockCallback).onFailure()
        verify(mockOtherCallback).onSuccess(fakeResourceId)
        verify(mockThirdCallback).onSuccess(fakeResourceId)
    }

    @Test
    fun `M refuse and fail the capture W start() { too many drawables held }`() {
        // Given
        repeat(MAX_HELD_DRAWABLES) {
            startRequest(drawableKey(drawable = mock()), 0L, mockCallback)
        }

        // When
        val otherRequest = testedRequests.start(drawableKey(drawable = mock()), 0L, emptySet(), mockOtherCallback) {
            null
        }

        // Then
        assertThat(otherRequest).isNull()
        verify(mockOtherCallback).onFailure()
        verifyNoInteractions(mockCallback)
    }

    @Test
    fun `M admit the capture W start() { too many drawables held, drawable not held }`() {
        // Given
        repeat(MAX_HELD_DRAWABLES) {
            startRequest(drawableKey(drawable = mock()), 0L, mockCallback)
        }

        // When
        val otherRequest = testedRequests.start(drawableKey(isHolding = false), 0L, emptySet(), mockOtherCallback) {
            null
        }

        // Then
        assertThat(otherRequest).isNotNull
        verifyNoInteractions(mockOtherCallback)
    }

    @Test
    fun `M release the held slot W start() { held drawable, resource published meanwhile }`() {
        // Given
        val publishedRequest = testedRequests.start(drawableKey(drawable = mock()), 0L, emptySet(), mockCallback) {
            fakeResourceId
        }

        // When
        repeat(MAX_HELD_DRAWABLES) {
            startRequest(drawableKey(drawable = mock()), 0L, mockOtherCallback)
        }

        // Then
        assertThat(publishedRequest).isNull()
        verify(mockCallback).onSuccess(fakeResourceId)
        verifyNoInteractions(mockOtherCallback)
    }

    @Test
    fun `M admit the capture W start() { held drawables reached the limit, one completes }`(
        @BoolForgery fakeSucceeded: Boolean
    ) {
        // Given
        val request = startRequest(drawableKey(drawable = mock()), 0L, mockCallback)
        repeat(MAX_HELD_DRAWABLES - 1) {
            startRequest(drawableKey(drawable = mock()), 0L, mockCallback)
        }

        // When
        if (fakeSucceeded) request.onSuccess(fakeResourceId) else request.onFailure()
        val otherRequest = testedRequests.start(drawableKey(drawable = mock()), 0L, emptySet(), mockOtherCallback) {
            null
        }

        // Then
        assertThat(otherRequest).isNotNull
        verifyNoInteractions(mockOtherCallback)
    }

    @Test
    fun `M admit the capture W start() { reserves nothing, a larger capture than the budget pending }`(
        @LongForgery(min = MAX_PENDING_BYTES + 1, max = Long.MAX_VALUE / 2) fakeLargeByteCount: Long
    ) {
        // Given
        startRequest(bitmapKey(fakeKey), fakeLargeByteCount, mockCallback)

        // When
        val otherRequest = testedRequests.start(drawableKey(), 0L, emptySet(), mockOtherCallback) { null }

        // Then
        assertThat(otherRequest).isNotNull
        verifyNoInteractions(mockOtherCallback)
    }

    @Test
    fun `M admit the capture W start() { its bitmap already held by pending work }`() {
        // Given
        whenever(mockBitmap.allocationByteCount).thenReturn(MAX_PENDING_BYTES.toInt())
        startRequest(drawableKey(), 0L, mockCallback, setOf(mockBitmap))

        // When
        val otherRequest = testedRequests.start(
            drawableKey(drawable = mock()),
            0L,
            setOf(mockBitmap),
            mockOtherCallback
        ) { null }

        // Then
        assertThat(otherRequest).isNotNull
        verifyNoInteractions(mockOtherCallback)
    }

    @Test
    fun `M refuse and fail the capture W start() { held bitmaps over the budget }`(
        @IntForgery(min = 1) fakeAllocationByteCount: Int
    ) {
        // Given
        whenever(mockBitmap.allocationByteCount).thenReturn(MAX_PENDING_BYTES.toInt())
        whenever(mockOtherBitmap.allocationByteCount).thenReturn(fakeAllocationByteCount)
        startRequest(drawableKey(), 0L, mockCallback, setOf(mockBitmap))

        // When
        val otherRequest = testedRequests.start(
            drawableKey(drawable = mock()),
            0L,
            setOf(mockOtherBitmap),
            mockOtherCallback
        ) { null }

        // Then
        assertThat(otherRequest).isNull()
        verify(mockOtherCallback).onFailure()
        verifyNoInteractions(mockCallback)
    }

    @Test
    fun `M keep the bitmap reserved W onSuccess() or onFailure() + start() { another request holds it }`(
        @BoolForgery fakeSucceeded: Boolean,
        @IntForgery(min = 1) fakeAllocationByteCount: Int
    ) {
        // Given
        whenever(mockBitmap.allocationByteCount).thenReturn(MAX_PENDING_BYTES.toInt())
        whenever(mockOtherBitmap.allocationByteCount).thenReturn(fakeAllocationByteCount)
        val request = startRequest(drawableKey(), 0L, mockCallback, setOf(mockBitmap))
        startRequest(drawableKey(drawable = mock()), 0L, mockCallback, setOf(mockBitmap))

        // When
        if (fakeSucceeded) request.onSuccess(fakeResourceId) else request.onFailure()
        val otherRequest = testedRequests.start(
            drawableKey(drawable = mock()),
            0L,
            setOf(mockOtherBitmap),
            mockOtherCallback
        ) { null }

        // Then
        assertThat(otherRequest).isNull()
        verify(mockOtherCallback).onFailure()
    }

    @Test
    fun `M release the bitmap W onSuccess() or onFailure() + start() { last request holding it }`(
        @BoolForgery fakeSucceeded: Boolean
    ) {
        // Given
        whenever(mockBitmap.allocationByteCount).thenReturn(MAX_PENDING_BYTES.toInt())
        whenever(mockOtherBitmap.allocationByteCount).thenReturn(MAX_PENDING_BYTES.toInt())
        val requests = listOf(
            startRequest(drawableKey(), 0L, mockCallback, setOf(mockBitmap)),
            startRequest(drawableKey(drawable = mock()), 0L, mockCallback, setOf(mockBitmap))
        )

        // When
        requests.forEach { request -> if (fakeSucceeded) request.onSuccess(fakeResourceId) else request.onFailure() }
        val otherRequest = testedRequests.start(
            drawableKey(drawable = mock()),
            0L,
            setOf(mockOtherBitmap),
            mockOtherCallback
        ) { null }

        // Then
        assertThat(otherRequest).isNotNull
        verifyNoInteractions(mockOtherCallback)
    }

    @Test
    fun `M reserve the bitmap again W onSuccess() or onFailure() + start() { every request holding it completed }`(
        @BoolForgery fakeSucceeded: Boolean
    ) {
        // Given
        whenever(mockBitmap.allocationByteCount).thenReturn(MAX_PENDING_BYTES.toInt())
        whenever(mockOtherBitmap.allocationByteCount).thenReturn(MAX_PENDING_BYTES.toInt())
        val request = startRequest(drawableKey(), 0L, mockCallback, setOf(mockBitmap))
        if (fakeSucceeded) request.onSuccess(fakeResourceId) else request.onFailure()
        startRequest(drawableKey(drawable = mock()), 0L, mockCallback, setOf(mockOtherBitmap))

        // When
        val otherRequest = testedRequests.start(
            drawableKey(drawable = mock()),
            0L,
            setOf(mockBitmap),
            mockOtherCallback
        ) { null }

        // Then
        assertThat(otherRequest).isNull()
        verify(mockOtherCallback).onFailure()
    }

    @Test
    fun `M release the reserved pixels W onSuccess() or onFailure() + start() { bitmap recycled while pending }`(
        @BoolForgery fakeSucceeded: Boolean
    ) {
        // Given
        whenever(mockBitmap.allocationByteCount).thenReturn(MAX_PENDING_BYTES.toInt())
        whenever(mockOtherBitmap.allocationByteCount).thenReturn(MAX_PENDING_BYTES.toInt())
        val request = startRequest(drawableKey(), 0L, mockCallback, setOf(mockBitmap))
        whenever(mockBitmap.allocationByteCount).thenReturn(0)

        // When
        if (fakeSucceeded) request.onSuccess(fakeResourceId) else request.onFailure()
        val otherRequest = testedRequests.start(
            drawableKey(drawable = mock()),
            0L,
            setOf(mockOtherBitmap),
            mockOtherCallback
        ) { null }

        // Then
        assertThat(otherRequest).isNotNull
        verifyNoInteractions(mockOtherCallback)
    }

    @Test
    fun `M release the bitmap W start() { held drawable, resource published meanwhile }`() {
        // Given
        whenever(mockBitmap.allocationByteCount).thenReturn(MAX_PENDING_BYTES.toInt())
        whenever(mockOtherBitmap.allocationByteCount).thenReturn(MAX_PENDING_BYTES.toInt())
        testedRequests.start(drawableKey(), 0L, setOf(mockBitmap), mockCallback) { fakeResourceId }

        // When
        val otherRequest = testedRequests.start(
            drawableKey(drawable = mock()),
            0L,
            setOf(mockOtherBitmap),
            mockOtherCallback
        ) { null }

        // Then
        assertThat(otherRequest).isNotNull
        verifyNoInteractions(mockOtherCallback)
    }

    @Test
    fun `M refuse and fail the capture W start() { bitmaps with the same identity hash both held }`(
        @IntForgery fakeIdentityHash: Int
    ) {
        // Given
        testedRequests = createRequestsWithIdentityHash(fakeIdentityHash)
        whenever(mockBitmap.allocationByteCount).thenReturn(MAX_PENDING_BYTES.toInt() / 2)
        whenever(mockOtherBitmap.allocationByteCount).thenReturn(MAX_PENDING_BYTES.toInt() / 2)
        startRequest(drawableKey(), 0L, mockCallback, setOf(mockBitmap))
        startRequest(drawableKey(drawable = mock()), 0L, mockCallback, setOf(mockOtherBitmap))

        // When
        val otherRequest = testedRequests.start(bitmapKey(fakeKey), 1L, emptySet(), mockOtherCallback) { null }

        // Then
        assertThat(otherRequest).isNull()
        verify(mockOtherCallback).onFailure()
    }

    @Test
    fun `M admit the capture W start() { its bitmap already held, another bitmap with the same identity hash held }`(
        @IntForgery fakeIdentityHash: Int
    ) {
        // Given
        testedRequests = createRequestsWithIdentityHash(fakeIdentityHash)
        whenever(mockBitmap.allocationByteCount).thenReturn(MAX_PENDING_BYTES.toInt() / 2)
        whenever(mockOtherBitmap.allocationByteCount).thenReturn(MAX_PENDING_BYTES.toInt() / 2)
        startRequest(drawableKey(), 0L, mockCallback, setOf(mockBitmap))
        startRequest(drawableKey(drawable = mock()), 0L, mockCallback, setOf(mockOtherBitmap))

        // When
        val otherRequest = testedRequests.start(
            drawableKey(drawable = mock()),
            0L,
            setOf(mockBitmap),
            mockOtherCallback
        ) { null }

        // Then
        assertThat(otherRequest).isNotNull
        verifyNoInteractions(mockOtherCallback)
    }

    @Test
    fun `M release each bitmap W onSuccess() or onFailure() + start() { bitmaps with the same identity hash }`(
        @BoolForgery fakeSucceeded: Boolean,
        @BoolForgery fakeReversed: Boolean,
        @IntForgery fakeIdentityHash: Int,
        @StringForgery fakeOtherKey: String
    ) {
        // Given
        testedRequests = createRequestsWithIdentityHash(fakeIdentityHash)
        whenever(mockBitmap.allocationByteCount).thenReturn(MAX_PENDING_BYTES.toInt() / 4)
        whenever(mockOtherBitmap.allocationByteCount).thenReturn(MAX_PENDING_BYTES.toInt() / 4)
        val requests = listOf(
            startRequest(drawableKey(), 0L, mockCallback, setOf(mockBitmap)),
            startRequest(drawableKey(drawable = mock()), 0L, mockCallback, setOf(mockOtherBitmap))
        )
        startRequest(bitmapKey(fakeKey), MAX_PENDING_BYTES / 2, mockCallback)

        // When
        val ordered = if (fakeReversed) requests.reversed() else requests
        ordered.forEach { request -> if (fakeSucceeded) request.onSuccess(fakeResourceId) else request.onFailure() }
        val otherRequest = testedRequests.start(
            bitmapKey(fakeOtherKey),
            MAX_PENDING_BYTES / 2,
            emptySet(),
            mockOtherCallback
        ) { null }

        // Then
        assertThat(otherRequest).isNotNull
        verifyNoInteractions(mockOtherCallback)
    }

    private fun createRequestsWithIdentityHash(identityHash: Int): PendingImageRequests = PendingImageRequests(
        mockInternalLogger,
        mockBuildSdkVersionProvider,
        maxHeapBytes = Long.MAX_VALUE,
        identityHashOf = { identityHash }
    )

    @Test
    fun `M bound callback joins W start() { worker does not progress }`() {
        // Given
        val request = startRequest(mockUnreservedCaptureKey, 0L, mockCallback)
        val fakeCount = PendingImageRequests.MAX_PENDING_CALLBACKS

        // When
        repeat(fakeCount * 10) {
            testedRequests.start(mockUnreservedCaptureKey, 0L, emptySet(), mockOtherCallback, { null })
        }
        request.onSuccess(fakeResourceId)
        request.onFailure()

        // Then
        verify(mockOtherCallback, times(fakeCount * 9 + 1)).onFailure()
        verify(mockOtherCallback, times(fakeCount - 1)).onSuccess(fakeResourceId)
        verify(mockCallback).onSuccess(fakeResourceId)
        verify(mockCallback, never()).onFailure()
        assertThat(testedRequests.start(mockUnreservedCaptureKey, 0L, emptySet(), mockCallback, { null })).isNotNull()
    }

    @Test
    fun `M make progress W start() + onSuccess() { fixed order N plus one zero byte requests }`() {
        // Given
        val fakeCapacity = PendingImageRequests.MAX_PENDING_CALLBACKS
        var fakeCompleted = 0
        var fakeRefused = 0
        val fakeCallback = object : ResourceResolverCallback {
            override fun onSuccess(resourceId: String) { fakeCompleted++ }
            override fun onFailure() { fakeRefused++ }
        }

        // When
        repeat(3) { _ ->
            val requests = (0..fakeCapacity).mapNotNull {
                testedRequests.start(bitmapKey("$fakeKey-$it"), 0L, emptySet(), fakeCallback, { null })
            }
            requests.forEach { it.onSuccess(fakeResourceId) }
            testedRequests.start(bitmapKey("$fakeKey-$fakeCapacity"), 0L, emptySet(), fakeCallback, {
                null
            })?.onSuccess(fakeResourceId)
        }

        // Then
        assertThat(fakeCompleted).isEqualTo(3 * (fakeCapacity + 1))
        assertThat(fakeRefused).isEqualTo(3)
    }

    @Test
    fun `M enforce callback admission atomically W start() + onSuccess() { concurrent joins }`() {
        // Given
        val fakeSuccesses = AtomicInteger()
        val fakeFailures = AtomicInteger()
        val fakeCallback = object : ResourceResolverCallback {
            override fun onSuccess(resourceId: String) { fakeSuccesses.incrementAndGet() }
            override fun onFailure() { fakeFailures.incrementAndGet() }
        }
        val fakeCaptureKey = mockUnreservedCaptureKey
        val request = startRequest(fakeCaptureKey, 0L, fakeCallback)
        val executor = Executors.newFixedThreadPool(4)
        val fakeStart = CountDownLatch(1)
        try {
            val work = (0 until 4).map { _ ->
                executor.submit {
                    check(fakeStart.await(5, TimeUnit.SECONDS))
                    repeat(1024) { testedRequests.start(fakeCaptureKey, 0L, emptySet(), fakeCallback, { null }) }
                }
            }

            // When
            fakeStart.countDown()
            work.forEach { it.get(5, TimeUnit.SECONDS) }
            request.onSuccess(fakeResourceId)
            request.onFailure()

            // Then
            assertThat(fakeSuccesses.get()).isEqualTo(PendingImageRequests.MAX_PENDING_CALLBACKS)
            assertThat(fakeFailures.get()).isEqualTo(4097 - PendingImageRequests.MAX_PENDING_CALLBACKS)
        } finally {
            fakeStart.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun `M keep work useful for an unfiltered join W stopJoiningIfObsolete()`(
        @Mock mockConsumer: ConsumerCallback
    ) {
        // Given
        val request = startRequest(bitmapKey(fakeKey), fakeReservedBytes, mockConsumer)

        // When
        testedRequests.start(bitmapKey(fakeKey), fakeReservedBytes, emptySet(), mockCallback, { null })
        val joined = request.stopJoiningIfObsolete()
        request.onFailure()

        // Then
        assertThat(joined).isFalse()
        assertThat(request.stopJoiningIfObsolete()).isTrue()
        verify(mockConsumer).onFailure()
        verify(mockCallback).onFailure()
    }

    @Test
    fun `M close joining before cancellation W stopJoiningIfObsolete and start`(
        @Mock mockConsumer: ConsumerCallback
    ) {
        // Given
        val key = bitmapKey(fakeKey)
        val obsolete = startRequest(key, 16L, mockConsumer)

        // When
        val cancelled = obsolete.stopJoiningIfObsolete()
        val fresh = testedRequests.start(key, 16L, emptySet(), mockCallback, { null })
        obsolete.onFailure()
        val joined = testedRequests.start(key, 16L, emptySet(), mockOtherCallback, { null })
        fresh?.onSuccess(fakeResourceId)

        // Then
        assertThat(cancelled).isTrue()
        assertThat(fresh).isNotNull().isNotSameAs(obsolete)
        assertThat(joined).isNull()
        verify(mockConsumer).onFailure()
        verify(mockCallback).onSuccess(fakeResourceId)
        verify(mockOtherCallback).onSuccess(fakeResourceId)
    }

    internal interface ConsumerCallback : ResourceResolverCallback, ImageWorkConsumer

    private fun drawableKey(
        drawable: Drawable = mockDrawable,
        isHolding: Boolean = true
    ): CaptureKey = CaptureKey.OfDrawable(
        drawable = drawable,
        copier = mockDrawableCopier,
        resources = mockResources,
        displayMetrics = mockDisplayMetrics,
        width = 0,
        height = 0,
        customResourceIdCacheKey = null,
        holdsDrawableStrongly = isHolding
    )

    private fun bitmapKey(signature: String): CaptureKey = CaptureKey.OfBitmap(signature)

    private fun startRequest(
        key: CaptureKey,
        reservedBytes: Long,
        callback: ResourceResolverCallback,
        bitmaps: Set<Bitmap> = emptySet()
    ): PendingImageRequests.Request {
        return checkNotNull(
            testedRequests.start(key, reservedBytes, bitmaps, callback) { null }
        ) { "Expected the capture to start work" }
    }
}
