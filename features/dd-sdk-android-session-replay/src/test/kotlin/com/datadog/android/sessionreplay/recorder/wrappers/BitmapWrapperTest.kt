/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.recorder.wrappers

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Picture
import android.graphics.Rect
import com.datadog.android.api.InternalLogger
import com.datadog.android.sessionreplay.forge.ForgeConfigurator
import com.datadog.android.utils.verifyLog
import fr.xgouchet.elmyr.annotation.IntForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.isNull
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(ForgeConfigurator::class)
internal class BitmapWrapperTest {

    private lateinit var testedWrapper: BitmapWrapper

    @Mock
    lateinit var mockLogger: InternalLogger

    @Mock
    lateinit var mockBitmap: Bitmap

    @Mock
    lateinit var mockCanvas: Canvas

    @IntForgery(min = 1, max = 5000)
    var fakeWidth: Int = 0

    @IntForgery(min = 1, max = 5000)
    var fakeHeight: Int = 0

    @BeforeEach
    fun `set up`() {
        whenever(mockBitmap.width) doReturn fakeWidth
        whenever(mockBitmap.height) doReturn fakeHeight
        testedWrapper = BitmapWrapper(mockLogger)
    }

    // region recordBitmap

    @Test
    fun `M return the recorded picture W recordBitmap()`() {
        // Given
        Mockito.mockConstruction(Picture::class.java) { mockPicture, _ ->
            whenever(mockPicture.beginRecording(fakeWidth, fakeHeight)) doReturn mockCanvas
        }.use { mockedConstruction ->
            // When
            val result = testedWrapper.recordBitmap(mockBitmap)

            // Then
            val recordedPicture = mockedConstruction.constructed().single()
            assertThat(result).isSameAs(recordedPicture)
            inOrder(mockCanvas, recordedPicture) {
                verify(mockCanvas).drawBitmap(any<Bitmap>(), isNull<Rect>(), any<Rect>(), isNull<Paint>())
                verify(recordedPicture).endRecording()
            }
        }
    }

    @Test
    fun `M return null and log W recordBitmap() { recycled bitmap }`() {
        // Given
        val fakeError = RuntimeException("Canvas: trying to use a recycled bitmap")
        doThrow(fakeError).whenever(mockCanvas).drawBitmap(any<Bitmap>(), isNull<Rect>(), any<Rect>(), isNull<Paint>())

        Mockito.mockConstruction(Picture::class.java) { mockPicture, _ ->
            whenever(mockPicture.beginRecording(fakeWidth, fakeHeight)) doReturn mockCanvas
        }.use {
            // When
            val result = testedWrapper.recordBitmap(mockBitmap)

            // Then
            assertThat(result).isNull()
            mockLogger.verifyLog(
                InternalLogger.Level.ERROR,
                InternalLogger.Target.MAINTAINER,
                "Failed to record a hardware bitmap",
                throwable = fakeError,
                onlyOnce = true
            )
        }
    }

    // endregion

    // region discardRecording

    @Test
    fun `M record an empty picture over it W discardRecording()`(
        @Mock mockPicture: Picture
    ) {
        // When
        testedWrapper.discardRecording(mockPicture)

        // Then
        inOrder(mockPicture) {
            verify(mockPicture).beginRecording(1, 1)
            verify(mockPicture).endRecording()
        }
    }

    @Test
    fun `M log W discardRecording() { picture cannot record }`(
        @Mock mockPicture: Picture
    ) {
        // Given
        val fakeError = IllegalStateException("Picture is destroyed")
        doThrow(fakeError).whenever(mockPicture).beginRecording(1, 1)

        // When
        testedWrapper.discardRecording(mockPicture)

        // Then
        mockLogger.verifyLog(
            InternalLogger.Level.ERROR,
            InternalLogger.Target.MAINTAINER,
            "Failed to discard the recording of a hardware bitmap",
            throwable = fakeError,
            onlyOnce = true
        )
    }

    // endregion

    // region createBitmap(Picture)

    @Test
    fun `M return the hardware bitmap W createBitmap(picture)`(
        @Mock mockPicture: Picture
    ) {
        // Given
        Mockito.mockStatic(Bitmap::class.java).use { mockedBitmap ->
            mockedBitmap.`when`<Bitmap> {
                Bitmap.createBitmap(mockPicture, fakeWidth, fakeHeight, Bitmap.Config.HARDWARE)
            }.thenReturn(mockBitmap)

            // When
            val result = testedWrapper.createBitmap(mockPicture, fakeWidth, fakeHeight)

            // Then
            assertThat(result).isSameAs(mockBitmap)
            verifyNoInteractions(mockLogger)
        }
    }

    @Test
    fun `M return null and report it W createBitmap(picture) { invalid size }`(
        @Mock mockPicture: Picture
    ) {
        // Given
        val fakeError = IllegalArgumentException("width & height must be > 0")
        Mockito.mockStatic(Bitmap::class.java).use { mockedBitmap ->
            mockedBitmap.`when`<Bitmap> {
                Bitmap.createBitmap(mockPicture, fakeWidth, fakeHeight, Bitmap.Config.HARDWARE)
            }.thenThrow(fakeError)

            // When
            val result = testedWrapper.createBitmap(mockPicture, fakeWidth, fakeHeight)

            // Then
            assertThat(result).isNull()
            mockLogger.verifyLog(
                InternalLogger.Level.ERROR,
                listOf(InternalLogger.Target.USER, InternalLogger.Target.TELEMETRY),
                "Session Replay failed to draw a hardware bitmap, so the image is missing from the replay",
                throwable = fakeError,
                onlyOnce = true
            )
        }
    }

    @Test
    fun `M return null and report it W createBitmap(picture) { no bitmap allocated }`(
        @Mock mockPicture: Picture
    ) {
        // Given
        Mockito.mockStatic(Bitmap::class.java).use { mockedBitmap ->
            mockedBitmap.`when`<Bitmap?> {
                Bitmap.createBitmap(mockPicture, fakeWidth, fakeHeight, Bitmap.Config.HARDWARE)
            }.thenReturn(null)

            // When
            val result = testedWrapper.createBitmap(mockPicture, fakeWidth, fakeHeight)

            // Then
            assertThat(result).isNull()
            mockLogger.verifyLog(
                InternalLogger.Level.ERROR,
                listOf(InternalLogger.Target.USER, InternalLogger.Target.TELEMETRY),
                "Session Replay got no hardware bitmap to draw an image into, so the image is missing from the replay",
                onlyOnce = true
            )
        }
    }

    // endregion
}
