/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.recorder.resources

import android.graphics.Bitmap
import android.graphics.Picture
import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.system.BuildSdkVersionProvider
import com.datadog.android.sessionreplay.forge.ForgeConfigurator
import com.datadog.android.sessionreplay.internal.utils.DrawableUtils
import com.datadog.android.sessionreplay.recorder.wrappers.BitmapWrapper
import com.datadog.android.utils.verifyLog
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.BoolForgery
import fr.xgouchet.elmyr.annotation.IntForgery
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.never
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
internal class BitmapCopierTest {

    private lateinit var testedCopier: BitmapCopier

    @Mock
    lateinit var mockLogger: InternalLogger

    @Mock
    lateinit var mockDrawableUtils: DrawableUtils

    @Mock
    lateinit var mockBitmapWrapper: BitmapWrapper

    @Mock
    lateinit var mockReservationEstimator: ImageReservationEstimator

    @Mock
    lateinit var mockBuildSdkVersionProvider: BuildSdkVersionProvider

    @Mock
    lateinit var mockBitmap: Bitmap

    @Mock
    lateinit var mockCopiedBitmap: Bitmap

    @Mock
    lateinit var mockScaledBitmap: Bitmap

    @Mock
    lateinit var mockPicture: Picture

    @IntForgery(min = 1, max = 100_000)
    var fakeWidth: Int = 0

    @IntForgery(min = 1, max = 100_000)
    var fakeHeight: Int = 0

    @LongForgery(min = 1)
    var fakeArgbByteCount: Long = 0L

    @BeforeEach
    fun `set up`() {
        whenever(mockBitmap.width).thenReturn(fakeWidth)
        whenever(mockBitmap.height).thenReturn(fakeHeight)
        whenever(mockBitmap.copy(Bitmap.Config.ARGB_8888, false)).thenReturn(mockCopiedBitmap)

        testedCopier = BitmapCopier(
            mockLogger,
            mockDrawableUtils,
            mockBitmapWrapper,
            mockReservationEstimator,
            mockBuildSdkVersionProvider
        )
    }

    // region captureBitmap

    @Test
    fun `M record without drawing W captureBitmap() { hardware bitmap, API 28+ }`() {
        // Given
        useRecordedHardwareBitmap()

        // When
        val result = testedCopier.captureBitmap(mockBitmap, fakeArgbByteCount, isAlpha8 = false, isHardware = true)

        // Then
        assertThat(result).isInstanceOf(CapturedBitmap.Recording::class.java)
        verify(mockBitmapWrapper).recordBitmap(mockBitmap)
        verify(mockBitmap, never()).copy(any(), any())
        verifyNoInteractions(mockDrawableUtils, mockReservationEstimator)
    }

    @Test
    fun `M draw the recording at the captured size W captureBitmap() + prepare() { hardware bitmap, API 28+ }`() {
        // Given
        useRecordedHardwareBitmap()
        whenever(mockDrawableUtils.createScaledHardwareBitmap(mockPicture, fakeWidth, fakeHeight))
            .thenReturn(mockScaledBitmap)

        // When
        val result = testedCopier.captureBitmap(mockBitmap, fakeArgbByteCount, isAlpha8 = false, isHardware = true)
            ?.prepare()

        // Then
        assertThat(result).isSameAs(mockScaledBitmap)
        verify(mockBitmap, never()).copy(any(), any())
        verify(mockBitmap, never()).recycle()
    }

    @Test
    fun `M discard the recording W captureBitmap() + prepare() or release() { hardware bitmap, API 28+ }`(
        @BoolForgery fakeIsPrepared: Boolean
    ) {
        // Given
        useRecordedHardwareBitmap()
        val captured = testedCopier.captureBitmap(mockBitmap, fakeArgbByteCount, isAlpha8 = false, isHardware = true)

        // When
        if (fakeIsPrepared) captured?.prepare() else captured?.release()

        // Then
        verify(mockBitmapWrapper).discardRecording(mockPicture)
    }

    @Test
    fun `M return null without drawing W captureBitmap() { hardware bitmap, API 28+, recording fails }`() {
        // Given
        whenever(mockBuildSdkVersionProvider.isAtLeastP).thenReturn(true)
        whenever(mockBitmapWrapper.recordBitmap(mockBitmap)).thenReturn(null)

        // When
        val result = testedCopier.captureBitmap(mockBitmap, fakeArgbByteCount, isAlpha8 = false, isHardware = true)

        // Then
        assertThat(result).isNull()
        verify(mockBitmap, never()).copy(any(), any())
        verifyNoInteractions(mockDrawableUtils)
    }

    @Test
    fun `M copy as ALPHA_8 W captureBitmap() + prepare() { ALPHA_8 bitmap }`(
        @Mock mockAlpha8Copy: Bitmap,
        @BoolForgery fakeIsAtLeastP: Boolean,
        @BoolForgery fakeIsScaledDown: Boolean
    ) {
        // Given
        whenever(mockBuildSdkVersionProvider.isAtLeastP).thenReturn(fakeIsAtLeastP)
        whenever(mockReservationEstimator.isScaledDown(mockBitmap, fakeArgbByteCount)).thenReturn(fakeIsScaledDown)
        whenever(mockBitmap.copy(Bitmap.Config.ALPHA_8, false)).thenReturn(mockAlpha8Copy)

        // When
        val result = testedCopier.captureBitmap(mockBitmap, fakeArgbByteCount, isAlpha8 = true, isHardware = false)
            ?.prepare()

        // Then
        assertThat(result).isSameAs(mockAlpha8Copy)
        verifyNoInteractions(mockAlpha8Copy, mockDrawableUtils, mockBitmapWrapper)
    }

    @Test
    fun `M read back without scaling W captureBitmap() { large hardware bitmap, below API 28 }`() {
        // Given
        useScaledDownBitmap()

        // When
        val result = testedCopier.captureBitmap(mockBitmap, fakeArgbByteCount, isAlpha8 = false, isHardware = true)

        // Then
        assertThat(result).isInstanceOf(CapturedBitmap.Copy::class.java)
        verify(mockBitmap).copy(Bitmap.Config.ARGB_8888, false)
        verifyNoInteractions(mockDrawableUtils, mockBitmapWrapper, mockCopiedBitmap)
    }

    @Test
    fun `M scale the readback and recycle it W captureBitmap() + prepare() { large hardware bitmap, below API 28 }`() {
        // Given
        useScaledDownBitmap()
        whenever(mockDrawableUtils.createScaledArgb8888Bitmap(mockCopiedBitmap)).thenReturn(mockScaledBitmap)

        // When
        val result = testedCopier.captureBitmap(mockBitmap, fakeArgbByteCount, isAlpha8 = false, isHardware = true)
            ?.prepare()

        // Then
        assertThat(result).isSameAs(mockScaledBitmap)
        inOrder(mockDrawableUtils, mockCopiedBitmap) {
            verify(mockDrawableUtils).createScaledArgb8888Bitmap(mockCopiedBitmap)
            verify(mockCopiedBitmap).recycle()
        }
        verify(mockBitmap, never()).recycle()
    }

    @Test
    fun `M return the readback W captureBitmap() + prepare() { hardware bitmap not scaled down, below API 28 }`() {
        // When
        val result = testedCopier.captureBitmap(mockBitmap, fakeArgbByteCount, isAlpha8 = false, isHardware = true)
            ?.prepare()

        // Then
        assertThat(result).isSameAs(mockCopiedBitmap)
        verifyNoInteractions(mockDrawableUtils, mockBitmapWrapper, mockCopiedBitmap)
    }

    @Test
    fun `M copy W captureBitmap() + prepare() { software bitmap not scaled down }`(
        @BoolForgery fakeIsAtLeastP: Boolean,
        @BoolForgery fakeIsUnpremultiplied: Boolean
    ) {
        // Given
        whenever(mockBuildSdkVersionProvider.isAtLeastP).thenReturn(fakeIsAtLeastP)
        whenever(mockReservationEstimator.isUnpremultiplied(mockBitmap)).thenReturn(fakeIsUnpremultiplied)

        // When
        val result = testedCopier.captureBitmap(mockBitmap, fakeArgbByteCount, isAlpha8 = false, isHardware = false)
            ?.prepare()

        // Then
        assertThat(result).isSameAs(mockCopiedBitmap)
        verifyNoInteractions(mockDrawableUtils, mockBitmapWrapper, mockCopiedBitmap)
    }

    @Test
    fun `M copy at full size W captureBitmap() + prepare() { large unpremultiplied bitmap }`() {
        // Given
        useScaledDownBitmap()
        whenever(mockReservationEstimator.isUnpremultiplied(mockBitmap)).thenReturn(true)

        // When
        val result = testedCopier.captureBitmap(mockBitmap, fakeArgbByteCount, isAlpha8 = false, isHardware = false)
            ?.prepare()

        // Then
        assertThat(result).isSameAs(mockCopiedBitmap)
        verifyNoInteractions(mockDrawableUtils, mockCopiedBitmap)
    }

    @Test
    fun `M scale on the calling thread without copying W captureBitmap() { large software bitmap }`() {
        // Given
        useScaledDownBitmap()
        whenever(mockDrawableUtils.createScaledArgb8888Bitmap(mockBitmap)).thenReturn(mockScaledBitmap)

        // When
        val result = testedCopier.captureBitmap(mockBitmap, fakeArgbByteCount, isAlpha8 = false, isHardware = false)

        // Then
        assertThat(result).isInstanceOf(CapturedBitmap.Copy::class.java)
        verify(mockDrawableUtils).createScaledArgb8888Bitmap(mockBitmap)
        verify(mockBitmap, never()).copy(any(), any())
    }

    @Test
    fun `M return the scaled bitmap as it is W captureBitmap() + prepare() { large software bitmap }`() {
        // Given
        useScaledDownBitmap()
        whenever(mockDrawableUtils.createScaledArgb8888Bitmap(mockBitmap)).thenReturn(mockScaledBitmap)

        // When
        val result = testedCopier.captureBitmap(mockBitmap, fakeArgbByteCount, isAlpha8 = false, isHardware = false)
            ?.prepare()

        // Then
        assertThat(result).isSameAs(mockScaledBitmap)
        verifyNoInteractions(mockScaledBitmap)
    }

    @Test
    fun `M return null W captureBitmap() { large software bitmap, scaling fails }`() {
        // Given
        useScaledDownBitmap()
        whenever(mockDrawableUtils.createScaledArgb8888Bitmap(mockBitmap)).thenReturn(null)

        // When
        val result = testedCopier.captureBitmap(mockBitmap, fakeArgbByteCount, isAlpha8 = false, isHardware = false)

        // Then
        assertThat(result).isNull()
        verify(mockBitmap, never()).copy(any(), any())
    }

    @Test
    fun `M return null W captureBitmap() { copy returns null }`(
        @BoolForgery fakeIsAlpha8: Boolean,
        @BoolForgery fakeIsHardware: Boolean
    ) {
        // Given
        whenever(mockBitmap.copy(any(), any())).thenReturn(null)

        // When
        val result = testedCopier.captureBitmap(
            mockBitmap,
            fakeArgbByteCount,
            isAlpha8 = fakeIsAlpha8,
            isHardware = fakeIsHardware && !fakeIsAlpha8
        )

        // Then
        assertThat(result).isNull()
        verifyNoInteractions(mockDrawableUtils)
    }

    @Test
    fun `M return null and log W captureBitmap() { copy throws }`(
        @BoolForgery fakeIsAlpha8: Boolean,
        @BoolForgery fakeIsHardware: Boolean,
        forge: Forge
    ) {
        // Given
        val fakeError = forge.anElementFrom(IllegalArgumentException(), IllegalStateException())
        whenever(mockBitmap.copy(any(), any())).thenThrow(fakeError)

        // When
        val result = testedCopier.captureBitmap(
            mockBitmap,
            fakeArgbByteCount,
            isAlpha8 = fakeIsAlpha8,
            isHardware = fakeIsHardware && !fakeIsAlpha8
        )

        // Then
        assertThat(result).isNull()
        mockLogger.verifyLog(
            InternalLogger.Level.ERROR,
            InternalLogger.Target.MAINTAINER,
            "Unable to copy a bitmap for Session Replay",
            throwable = fakeError,
            onlyOnce = true
        )
    }

    // endregion

    // region scaleDrawableBitmap

    @Test
    fun `M record and draw on the GPU W scaleDrawableBitmap() { scaled hardware bitmap, API 28+ }`() {
        // Given
        useRecordedHardwareBitmap()
        whenever(mockDrawableUtils.createScaledHardwareBitmap(mockPicture, fakeWidth, fakeHeight))
            .thenReturn(mockScaledBitmap)

        // When
        val result = testedCopier.scaleDrawableBitmap(mockBitmap, isScaledHardware = true)

        // Then
        assertThat(result).isSameAs(mockScaledBitmap)
        verify(mockBitmapWrapper).recordBitmap(mockBitmap)
        verify(mockBitmap, never()).copy(any(), any())
        verify(mockBitmap, never()).recycle()
    }

    @Test
    fun `M return null without drawing W scaleDrawableBitmap() { scaled hardware bitmap, API 28+, recording fails }`() {
        // Given
        whenever(mockBuildSdkVersionProvider.isAtLeastP).thenReturn(true)
        whenever(mockBitmapWrapper.recordBitmap(mockBitmap)).thenReturn(null)

        // When
        val result = testedCopier.scaleDrawableBitmap(mockBitmap, isScaledHardware = true)

        // Then
        assertThat(result).isNull()
        verify(mockBitmap, never()).copy(any(), any())
        verifyNoInteractions(mockDrawableUtils)
    }

    @Test
    fun `M scale a readback and recycle it W scaleDrawableBitmap() { scaled hardware bitmap, below API 28 }`() {
        // Given
        useScaledDownDrawableBitmap()
        whenever(mockDrawableUtils.createScaledArgb8888Bitmap(mockCopiedBitmap)).thenReturn(mockScaledBitmap)

        // When
        val result = testedCopier.scaleDrawableBitmap(mockBitmap, isScaledHardware = true)

        // Then
        assertThat(result).isSameAs(mockScaledBitmap)
        inOrder(mockBitmap, mockDrawableUtils, mockCopiedBitmap) {
            verify(mockBitmap).copy(Bitmap.Config.ARGB_8888, false)
            verify(mockDrawableUtils).createScaledArgb8888Bitmap(mockCopiedBitmap)
            verify(mockCopiedBitmap).recycle()
        }
        verify(mockBitmap, never()).recycle()
        verifyNoInteractions(mockBitmapWrapper)
    }

    @Test
    fun `M recycle the readback W scaleDrawableBitmap() { scaled hardware bitmap, below API 28, scaling fails }`() {
        // Given
        useScaledDownDrawableBitmap()
        whenever(mockDrawableUtils.createScaledArgb8888Bitmap(mockCopiedBitmap)).thenReturn(null)

        // When
        val result = testedCopier.scaleDrawableBitmap(mockBitmap, isScaledHardware = true)

        // Then
        assertThat(result).isNull()
        verify(mockCopiedBitmap).recycle()
    }

    @Test
    fun `M return null W scaleDrawableBitmap() { scaled hardware bitmap, below API 28, readback fails }`() {
        // Given
        useScaledDownDrawableBitmap()
        whenever(mockBitmap.copy(Bitmap.Config.ARGB_8888, false)).thenReturn(null)

        // When
        val result = testedCopier.scaleDrawableBitmap(mockBitmap, isScaledHardware = true)

        // Then
        assertThat(result).isNull()
        verifyNoInteractions(mockDrawableUtils)
    }

    @Test
    fun `M return the bitmap as it is W scaleDrawableBitmap() { hardware bitmap not scaled down }`(
        @BoolForgery fakeIsAtLeastP: Boolean
    ) {
        // Given
        whenever(mockBuildSdkVersionProvider.isAtLeastP).thenReturn(fakeIsAtLeastP)
        whenever(mockReservationEstimator.isHardwareBitmap(mockBitmap)).thenReturn(true)

        // When
        val result = testedCopier.scaleDrawableBitmap(mockBitmap, isScaledHardware = false)

        // Then
        assertThat(result).isSameAs(mockBitmap)
        verify(mockBitmap, never()).copy(any(), any())
        verifyNoInteractions(mockDrawableUtils, mockBitmapWrapper)
    }

    @Test
    fun `M copy at full size W scaleDrawableBitmap() { unpremultiplied bitmap }`() {
        // Given
        whenever(mockReservationEstimator.isUnpremultiplied(mockBitmap)).thenReturn(true)

        // When
        val result = testedCopier.scaleDrawableBitmap(mockBitmap, isScaledHardware = false)

        // Then
        assertThat(result).isSameAs(mockCopiedBitmap)
        verifyNoInteractions(mockDrawableUtils, mockCopiedBitmap)
    }

    @Test
    fun `M draw into ARGB_8888 W scaleDrawableBitmap() { RGBA_F16 bitmap }`() {
        // Given
        whenever(mockBuildSdkVersionProvider.isAtLeastO).thenReturn(true)
        whenever(mockBitmap.config).thenReturn(Bitmap.Config.RGBA_F16)
        whenever(mockDrawableUtils.createScaledArgb8888Bitmap(mockBitmap)).thenReturn(mockScaledBitmap)

        // When
        val result = testedCopier.scaleDrawableBitmap(mockBitmap, isScaledHardware = false)

        // Then
        assertThat(result).isSameAs(mockScaledBitmap)
        verify(mockDrawableUtils, never()).createScaledBitmap(any(), any())
        verify(mockBitmap, never()).copy(any(), any())
    }

    @Test
    fun `M scale in its own format W scaleDrawableBitmap() { other bitmap }`(
        @BoolForgery fakeIsAtLeastO: Boolean,
        forge: Forge
    ) {
        // Given
        whenever(mockBuildSdkVersionProvider.isAtLeastO).thenReturn(fakeIsAtLeastO)
        whenever(mockBitmap.config).thenReturn(
            forge.anElementFrom(Bitmap.Config.ALPHA_8, Bitmap.Config.RGB_565, Bitmap.Config.ARGB_8888)
        )
        whenever(mockDrawableUtils.createScaledBitmap(mockBitmap)).thenReturn(mockScaledBitmap)

        // When
        val result = testedCopier.scaleDrawableBitmap(mockBitmap, isScaledHardware = false)

        // Then
        assertThat(result).isSameAs(mockScaledBitmap)
        verify(mockDrawableUtils, never()).createScaledArgb8888Bitmap(any())
        verify(mockBitmap, never()).copy(any(), any())
    }

    // endregion

    // region isRgbaF16Bitmap

    @Test
    fun `M return true W isRgbaF16Bitmap() { RGBA_F16 bitmap }`() {
        // Given
        whenever(mockBuildSdkVersionProvider.isAtLeastO).thenReturn(true)
        whenever(mockBitmap.config).thenReturn(Bitmap.Config.RGBA_F16)

        // When
        val result = testedCopier.isRgbaF16Bitmap(mockBitmap)

        // Then
        assertThat(result).isTrue()
    }

    @Test
    fun `M return false W isRgbaF16Bitmap() { RGBA_F16 bitmap, below API 26 }`() {
        // Given
        whenever(mockBuildSdkVersionProvider.isAtLeastO).thenReturn(false)
        whenever(mockBitmap.config).thenReturn(Bitmap.Config.RGBA_F16)

        // When
        val result = testedCopier.isRgbaF16Bitmap(mockBitmap)

        // Then
        assertThat(result).isFalse()
    }

    @Test
    fun `M return false W isRgbaF16Bitmap() { other config }`(forge: Forge) {
        // Given
        whenever(mockBuildSdkVersionProvider.isAtLeastO).thenReturn(true)
        whenever(mockBitmap.config).thenReturn(
            forge.anElementFrom(
                Bitmap.Config.ALPHA_8,
                Bitmap.Config.RGB_565,
                Bitmap.Config.ARGB_8888,
                Bitmap.Config.HARDWARE,
                null
            )
        )

        // When
        val result = testedCopier.isRgbaF16Bitmap(mockBitmap)

        // Then
        assertThat(result).isFalse()
    }

    // endregion

    private fun useRecordedHardwareBitmap() {
        whenever(mockBuildSdkVersionProvider.isAtLeastP).thenReturn(true)
        whenever(mockBitmapWrapper.recordBitmap(mockBitmap)).thenReturn(mockPicture)
    }

    private fun useScaledDownBitmap() {
        whenever(mockReservationEstimator.isScaledDown(mockBitmap, fakeArgbByteCount)).thenReturn(true)
    }

    private fun useScaledDownDrawableBitmap() {
        whenever(mockReservationEstimator.argbBytes(mockBitmap)).thenReturn(fakeArgbByteCount)
        useScaledDownBitmap()
    }
}
