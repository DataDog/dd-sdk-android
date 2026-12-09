/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.recorder.resources

import android.graphics.Bitmap
import com.datadog.android.sessionreplay.forge.ForgeConfigurator
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.Mockito.mockingDetails
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(ForgeConfigurator::class)
internal class CapturedBitmapTest {

    @Mock
    lateinit var mockCopy: Bitmap

    @Mock
    lateinit var mockBitmap: Bitmap

    @Mock
    lateinit var mockScale: (Bitmap) -> Bitmap?

    @Mock
    lateinit var mockDraw: () -> Bitmap?

    @Mock
    lateinit var mockDiscard: () -> Unit

    // region Copy

    @Test
    fun `M return the copy W prepare() { Copy without scale }`() {
        // Given
        val testedCapture = CapturedBitmap.Copy(mockCopy, scale = null)

        // When
        val result = testedCapture.prepare()

        // Then
        assertThat(result).isSameAs(mockCopy)
        verifyNoInteractions(mockCopy)
    }

    @Test
    fun `M return the scaled bitmap and recycle the copy W prepare() { Copy with scale }`() {
        // Given
        whenever(mockScale.invoke(mockCopy)).thenReturn(mockBitmap)
        val testedCapture = CapturedBitmap.Copy(mockCopy, mockScale)

        // When
        val result = testedCapture.prepare()

        // Then
        assertThat(result).isSameAs(mockBitmap)
        inOrder(mockScale, mockCopy) {
            verify(mockScale).invoke(mockCopy)
            verify(mockCopy).recycle()
        }
        verifyNoInteractions(mockBitmap)
    }

    @Test
    fun `M return the copy and not recycle it W prepare() { Copy, scale returns the copy }`() {
        // Given
        whenever(mockScale.invoke(mockCopy)).thenReturn(mockCopy)
        val testedCapture = CapturedBitmap.Copy(mockCopy, mockScale)

        // When
        val result = testedCapture.prepare()

        // Then
        assertThat(result).isSameAs(mockCopy)
        verifyNoInteractions(mockCopy)
    }

    @Test
    fun `M recycle the copy W prepare() { Copy, scale returns null }`() {
        // Given
        whenever(mockScale.invoke(mockCopy)).thenReturn(null)
        val testedCapture = CapturedBitmap.Copy(mockCopy, mockScale)

        // When
        val result = testedCapture.prepare()

        // Then
        assertThat(result).isNull()
        verify(mockCopy).recycle()
    }

    @Test
    fun `M recycle the copy and rethrow W prepare() { Copy, scale throws }`(
        @StringForgery fakeMessage: String,
        forge: Forge
    ) {
        // Given
        val fakeError = forge.anElementFrom(IllegalStateException(fakeMessage), OutOfMemoryError(fakeMessage))
        whenever(mockScale.invoke(mockCopy)).thenThrow(fakeError)
        val testedCapture = CapturedBitmap.Copy(mockCopy, mockScale)

        // When
        val error = assertThrows<Throwable> { testedCapture.prepare() }

        // Then
        assertThat(error).isSameAs(fakeError)
        verify(mockCopy).recycle()
    }

    @Test
    fun `M recycle the copy W release() { Copy }`(forge: Forge) {
        // Given
        val testedCapture = CapturedBitmap.Copy(mockCopy, forge.aNullable { mockScale })

        // When
        testedCapture.release()

        // Then
        verify(mockCopy).recycle()
        verifyNoInteractions(mockScale)
    }

    @Test
    fun `M not recycle the returned copy W prepare() + release() { Copy without scale }`() {
        // Given
        val testedCapture = CapturedBitmap.Copy(mockCopy, scale = null)

        // When
        val result = testedCapture.prepare()
        testedCapture.release()

        // Then
        assertThat(result).isSameAs(mockCopy)
        verifyNoInteractions(mockCopy)
    }

    @Test
    fun `M recycle the copy once scaled W prepare() { Copy, released while scaling }`() {
        // Given
        val testedCapture = CapturedBitmap.Copy(mockCopy, mockScale)
        var recyclesWhileScaling = 0
        whenever(mockScale.invoke(mockCopy)).thenAnswer {
            testedCapture.release()
            recyclesWhileScaling = mockingDetails(mockCopy).invocations.size
            mockBitmap
        }

        // When
        val result = testedCapture.prepare()

        // Then
        assertThat(result).isSameAs(mockBitmap)
        assertThat(recyclesWhileScaling).isZero()
        verify(mockCopy).recycle()
    }

    @Test
    fun `M return null and recycle the copy once W release() + prepare() + release() { Copy }`(forge: Forge) {
        // Given
        val testedCapture = CapturedBitmap.Copy(mockCopy, forge.aNullable { mockScale })

        // When
        testedCapture.release()
        val result = testedCapture.prepare()
        testedCapture.release()

        // Then
        assertThat(result).isNull()
        verify(mockCopy).recycle()
        verifyNoInteractions(mockScale)
    }

    // endregion

    // region Recording

    @Test
    fun `M return the drawn bitmap and discard the recording W prepare() { Recording }`(forge: Forge) {
        // Given
        val fakeDrawnBitmap = forge.aNullable { mockBitmap }
        whenever(mockDraw.invoke()).thenReturn(fakeDrawnBitmap)
        val testedCapture = CapturedBitmap.Recording(mockDraw, mockDiscard)

        // When
        val result = testedCapture.prepare()

        // Then
        assertThat(result).isSameAs(fakeDrawnBitmap)
        inOrder(mockDraw, mockDiscard) {
            verify(mockDraw).invoke()
            verify(mockDiscard).invoke()
        }
        verifyNoInteractions(mockBitmap)
    }

    @Test
    fun `M discard the recording and rethrow W prepare() { Recording, draw throws }`(
        @StringForgery fakeMessage: String
    ) {
        // Given
        val fakeError = IllegalStateException(fakeMessage)
        whenever(mockDraw.invoke()).thenThrow(fakeError)
        val testedCapture = CapturedBitmap.Recording(mockDraw, mockDiscard)

        // When
        val error = assertThrows<IllegalStateException> { testedCapture.prepare() }

        // Then
        assertThat(error).isSameAs(fakeError)
        verify(mockDiscard).invoke()
    }

    @Test
    fun `M not draw and discard once W release() + prepare() + release() { Recording }`() {
        // Given
        val testedCapture = CapturedBitmap.Recording(mockDraw, mockDiscard)

        // When
        testedCapture.release()
        val result = testedCapture.prepare()
        testedCapture.release()

        // Then
        assertThat(result).isNull()
        verify(mockDiscard).invoke()
        verifyNoInteractions(mockDraw)
    }

    @Test
    fun `M discard the recording without drawing W release() { Recording }`() {
        // Given
        val testedCapture = CapturedBitmap.Recording(mockDraw, mockDiscard)

        // When
        testedCapture.release()

        // Then
        verify(mockDiscard).invoke()
        verifyNoInteractions(mockDraw)
    }

    @Test
    fun `M discard the recording once drawn W prepare() { Recording, released while drawing }`() {
        // Given
        val testedCapture = CapturedBitmap.Recording(mockDraw, mockDiscard)
        var discardsWhileDrawing = 0
        whenever(mockDraw.invoke()).thenAnswer {
            testedCapture.release()
            discardsWhileDrawing = mockingDetails(mockDiscard).invocations.size
            mockBitmap
        }

        // When
        val result = testedCapture.prepare()

        // Then
        assertThat(result).isSameAs(mockBitmap)
        assertThat(discardsWhileDrawing).isZero()
        verify(mockDiscard).invoke()
    }

    // endregion
}
