/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.recorder.resources

import android.graphics.Bitmap
import com.datadog.android.internal.system.BuildSdkVersionProvider
import com.datadog.android.sessionreplay.forge.ForgeConfigurator
import com.datadog.android.sessionreplay.internal.utils.DrawableUtils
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
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(ForgeConfigurator::class)
internal class ImageReservationEstimatorTest {

    private lateinit var testedEstimator: ImageReservationEstimator

    @Mock
    lateinit var mockBuildSdkVersionProvider: BuildSdkVersionProvider

    @Mock
    lateinit var mockBitmap: Bitmap

    @LongForgery(min = MAX_COPY_SIZE_BYTES, max = PendingImageRequests.MAX_PENDING_BYTES + 1)
    var fakeMaxPendingBytes: Long = 0L

    @IntForgery(min = 1, max = 1000)
    var fakeBitmapWidth: Int = 0

    @IntForgery(min = 1, max = 1000)
    var fakeBitmapHeight: Int = 0

    @BeforeEach
    fun `set up`() {
        useBitmapSize(fakeBitmapWidth, fakeBitmapHeight)
        testedEstimator = ImageReservationEstimator(mockBuildSdkVersionProvider, fakeMaxPendingBytes)
    }

    // region isHardwareBitmap

    @Test
    fun `M return true W isHardwareBitmap() { HARDWARE bitmap, API 26+ }`() {
        // Given
        whenever(mockBuildSdkVersionProvider.isAtLeastO).thenReturn(true)
        whenever(mockBitmap.config).thenReturn(Bitmap.Config.HARDWARE)

        // When / Then
        assertThat(testedEstimator.isHardwareBitmap(mockBitmap)).isTrue()
    }

    @Test
    fun `M return false W isHardwareBitmap() { below API 26 }`() {
        // Given
        whenever(mockBuildSdkVersionProvider.isAtLeastO).thenReturn(false)
        whenever(mockBitmap.config).thenReturn(Bitmap.Config.HARDWARE)

        // When / Then
        assertThat(testedEstimator.isHardwareBitmap(mockBitmap)).isFalse()
    }

    @Test
    fun `M return false W isHardwareBitmap() { other config }`(forge: Forge) {
        // Given
        whenever(mockBuildSdkVersionProvider.isAtLeastO).thenReturn(true)
        whenever(mockBitmap.config).thenReturn(
            forge.anElementFrom(
                Bitmap.Config.ARGB_8888,
                Bitmap.Config.RGB_565,
                Bitmap.Config.RGBA_F16,
                Bitmap.Config.ALPHA_8
            )
        )

        // When / Then
        assertThat(testedEstimator.isHardwareBitmap(mockBitmap)).isFalse()
    }

    // endregion

    // region isUnpremultiplied

    @Test
    fun `M return true W isUnpremultiplied() { ARGB_8888 bitmap with unpremultiplied alpha }`() {
        // Given
        useUnpremultipliedBitmap()

        // When / Then
        assertThat(testedEstimator.isUnpremultiplied(mockBitmap)).isTrue()
    }

    @Test
    fun `M return false W isUnpremultiplied() { premultiplied bitmap }`() {
        // Given
        useUnpremultipliedBitmap()
        whenever(mockBitmap.isPremultiplied).thenReturn(true)

        // When / Then
        assertThat(testedEstimator.isUnpremultiplied(mockBitmap)).isFalse()
    }

    @Test
    fun `M return false W isUnpremultiplied() { opaque bitmap }`() {
        // Given
        useUnpremultipliedBitmap()
        whenever(mockBitmap.hasAlpha()).thenReturn(false)

        // When / Then
        assertThat(testedEstimator.isUnpremultiplied(mockBitmap)).isFalse()
    }

    @Test
    fun `M return false W isUnpremultiplied() { other config }`(forge: Forge) {
        // Given
        useUnpremultipliedBitmap()
        whenever(mockBitmap.config).thenReturn(
            forge.anElementFrom(
                Bitmap.Config.RGB_565,
                Bitmap.Config.RGBA_F16,
                Bitmap.Config.ALPHA_8,
                Bitmap.Config.HARDWARE
            )
        )

        // When / Then
        assertThat(testedEstimator.isUnpremultiplied(mockBitmap)).isFalse()
    }

    // endregion

    // region isDrawableBitmapTooLargeToCapture

    @Test
    fun `M return false W isDrawableBitmapTooLargeToCapture() { ALPHA_8 bitmap over the budget }`() {
        // Given
        useAlpha8Bitmap()
        useBudget(argbBytesOf(fakeBitmapWidth, fakeBitmapHeight) - 1)

        // When / Then
        assertThat(testedEstimator.isDrawableBitmapTooLargeToCapture(mockBitmap)).isFalse()
    }

    @Test
    fun `M return true W isDrawableBitmapTooLargeToCapture() { unpremultiplied or hardware bitmap over the budget }`(
        @BoolForgery fakeIsHardware: Boolean
    ) {
        // Given
        if (fakeIsHardware) useHardwareBitmap(isAtLeastP = false) else useUnpremultipliedBitmap()
        useBudget(argbBytesOf(fakeBitmapWidth, fakeBitmapHeight) - 1)

        // When / Then
        assertThat(testedEstimator.isDrawableBitmapTooLargeToCapture(mockBitmap)).isTrue()
    }

    @Test
    fun `M return false W isDrawableBitmapTooLargeToCapture() { unpremultiplied bitmap at the budget }`() {
        // Given
        useUnpremultipliedBitmap()
        useBudget(argbBytesOf(fakeBitmapWidth, fakeBitmapHeight))

        // When / Then
        assertThat(testedEstimator.isDrawableBitmapTooLargeToCapture(mockBitmap)).isFalse()
    }

    // endregion

    // region argbBytes

    @Test
    fun `M return four bytes per pixel W argbBytes(bitmap) { more pixels than Int MAX_VALUE }`(
        @IntForgery(min = 46_341, max = 1_000_000) fakeWidth: Int,
        @IntForgery(min = 46_341, max = 1_000_000) fakeHeight: Int
    ) {
        // Given
        useBitmapSize(fakeWidth, fakeHeight)

        // When
        val result = testedEstimator.argbBytes(mockBitmap)

        // Then
        assertThat(result).isEqualTo(fakeWidth.toLong() * fakeHeight * 4)
    }

    @Test
    fun `M return four bytes per pixel W argbBytes(width, height) { more pixels than Int MAX_VALUE }`(
        @IntForgery(min = 46_341, max = 1_000_000) fakeWidth: Int,
        @IntForgery(min = 46_341, max = 1_000_000) fakeHeight: Int
    ) {
        // When
        val result = argbBytes(fakeWidth, fakeHeight)

        // Then
        assertThat(result).isEqualTo(fakeWidth.toLong() * fakeHeight * 4)
    }

    // endregion

    // region isScaledDown

    @Test
    fun `M return false W isScaledDown() { copy at the copy limit, long edge at the WebP limit }`(
        @IntForgery(min = 1, max = DrawableUtils.MAX_WEBP_DIMENSION + 1) fakeShortEdge: Int,
        @BoolForgery fakeIsPortrait: Boolean
    ) {
        // Given
        useLongBitmapSize(DrawableUtils.MAX_WEBP_DIMENSION, fakeShortEdge, fakeIsPortrait)

        // When / Then
        assertThat(testedEstimator.isScaledDown(mockBitmap, argbByteCount = MAX_COPY_SIZE_BYTES)).isFalse()
    }

    @Test
    fun `M return true W isScaledDown() { copy over the copy limit }`() {
        // When / Then
        assertThat(testedEstimator.isScaledDown(mockBitmap, argbByteCount = MAX_COPY_SIZE_BYTES + 1)).isTrue()
    }

    @Test
    fun `M return true W isScaledDown() { long edge over the WebP limit }`(
        @IntForgery(min = 1, max = DrawableUtils.MAX_WEBP_DIMENSION + 2) fakeShortEdge: Int,
        @BoolForgery fakeIsPortrait: Boolean
    ) {
        // Given
        useLongBitmapSize(DrawableUtils.MAX_WEBP_DIMENSION + 1, fakeShortEdge, fakeIsPortrait)

        // When / Then
        assertThat(testedEstimator.isScaledDown(mockBitmap, argbByteCount = MAX_COPY_SIZE_BYTES)).isTrue()
    }

    // endregion

    // region isTooLargeToCapture

    @Test
    fun `M return false W isTooLargeToCapture() { ALPHA_8 or unpremultiplied bitmap at both limits }`(
        @IntForgery(min = 1, max = 1000) fakeShortEdge: Int,
        @BoolForgery fakeIsPortrait: Boolean,
        @BoolForgery fakeIsAlpha8: Boolean
    ) {
        // Given
        useUnscaledBitmap(fakeIsAlpha8)
        useLongBitmapSize(DrawableUtils.MAX_WEBP_DIMENSION, fakeShortEdge, fakeIsPortrait)
        useBudget(heldBytesOf(DrawableUtils.MAX_WEBP_DIMENSION, fakeShortEdge, fakeIsAlpha8))

        // When / Then
        assertThat(testedEstimator.isTooLargeToCapture(mockBitmap)).isFalse()
    }

    @Test
    fun `M return true W isTooLargeToCapture() { ALPHA_8 or unpremultiplied bitmap over the budget }`(
        @BoolForgery fakeIsAlpha8: Boolean
    ) {
        // Given
        useUnscaledBitmap(fakeIsAlpha8)
        useBudget(heldBytesOf(fakeBitmapWidth, fakeBitmapHeight, fakeIsAlpha8) - 1)

        // When / Then
        assertThat(testedEstimator.isTooLargeToCapture(mockBitmap)).isTrue()
    }

    @Test
    fun `M return true W isTooLargeToCapture() { ALPHA_8 bitmap, conversion at the budget, copy over it }`() {
        // Given
        useAlpha8Bitmap()
        useBudget(argbBytesOf(fakeBitmapWidth, fakeBitmapHeight))

        // When / Then
        assertThat(testedEstimator.isTooLargeToCapture(mockBitmap)).isTrue()
    }

    @Test
    fun `M return true W isTooLargeToCapture() { ALPHA_8 or unpremultiplied bitmap over the WebP limit }`(
        @IntForgery(min = 1, max = 1000) fakeShortEdge: Int,
        @BoolForgery fakeIsPortrait: Boolean,
        @BoolForgery fakeIsAlpha8: Boolean
    ) {
        // Given
        useUnscaledBitmap(fakeIsAlpha8)
        useLongBitmapSize(DrawableUtils.MAX_WEBP_DIMENSION + 1, fakeShortEdge, fakeIsPortrait)
        useBudget(heldBytesOf(DrawableUtils.MAX_WEBP_DIMENSION + 1, fakeShortEdge, fakeIsAlpha8))

        // When / Then
        assertThat(testedEstimator.isTooLargeToCapture(mockBitmap)).isTrue()
    }

    @Test
    fun `M return false W isTooLargeToCapture() { hardware bitmap, readback at the budget }`() {
        // Given
        useHardwareBitmap(isAtLeastP = false)
        val fakeAllocationByteCount = fakeMaxPendingBytes - argbBytesOf(fakeBitmapWidth, fakeBitmapHeight)
        whenever(mockBitmap.allocationByteCount).thenReturn(fakeAllocationByteCount.toInt())

        // When / Then
        assertThat(testedEstimator.isTooLargeToCapture(mockBitmap)).isFalse()
    }

    @Test
    fun `M return true W isTooLargeToCapture() { hardware bitmap, readback over the budget }`() {
        // Given
        useHardwareBitmap(isAtLeastP = false)
        val fakeAllocationByteCount = fakeMaxPendingBytes - argbBytesOf(fakeBitmapWidth, fakeBitmapHeight) + 1
        whenever(mockBitmap.allocationByteCount).thenReturn(fakeAllocationByteCount.toInt())

        // When / Then
        assertThat(testedEstimator.isTooLargeToCapture(mockBitmap)).isTrue()
    }

    @Test
    fun `M return false W isTooLargeToCapture() { hardware bitmap, API 28+, readback over the budget }`(
        @IntForgery(min = 1, max = 64_000_000) fakeAllocationByteCount: Int
    ) {
        // Given
        useHardwareBitmap(isAtLeastP = true)
        whenever(mockBitmap.allocationByteCount).thenReturn(fakeAllocationByteCount)
        useBudget(argbBytesOf(fakeBitmapWidth, fakeBitmapHeight) + fakeAllocationByteCount - 1)

        // When / Then
        assertThat(testedEstimator.isTooLargeToCapture(mockBitmap)).isFalse()
    }

    @Test
    fun `M return false W isTooLargeToCapture() { other bitmap over the budget and the WebP limit }`(
        @IntForgery(min = DrawableUtils.MAX_WEBP_DIMENSION + 1, max = 100_000) fakeLongEdge: Int,
        @IntForgery(min = 1, max = 1000) fakeShortEdge: Int,
        @BoolForgery fakeIsPortrait: Boolean,
        forge: Forge
    ) {
        // Given
        useOrdinaryBitmap(forge)
        useLongBitmapSize(fakeLongEdge, fakeShortEdge, fakeIsPortrait)
        useBudget(argbBytesOf(fakeLongEdge, fakeShortEdge) - 1)

        // When / Then
        assertThat(testedEstimator.isTooLargeToCapture(mockBitmap)).isFalse()
    }

    // endregion

    // region estimateBitmapBytes

    @Test
    fun `M return the copy W estimateBitmapBytes() { ALPHA_8 bitmap }`(
        @IntForgery(min = 2000, max = 4097) fakeWidth: Int,
        @IntForgery(min = 2000, max = 4097) fakeHeight: Int
    ) {
        // Given
        useAlpha8Bitmap()
        useBitmapSize(fakeWidth, fakeHeight)

        // When
        val result = testedEstimator.estimateBitmapBytes(
            mockBitmap,
            argbByteCount = argbBytesOf(fakeWidth, fakeHeight),
            isAlpha8 = true,
            isHardware = false
        )

        // Then
        assertThat(result).isEqualTo(fakeWidth.toLong() * fakeHeight)
    }

    @Test
    fun `M return its buffer W estimateBitmapBytes() { hardware bitmap, API 28+ }`(
        @IntForgery(min = 1, max = 10_000) fakeWidth: Int,
        @IntForgery(min = 1, max = 10_000) fakeHeight: Int,
        @IntForgery(min = 1, max = 64_000_000) fakeAllocationByteCount: Int
    ) {
        // Given
        useHardwareBitmap(isAtLeastP = true)
        useBitmapSize(fakeWidth, fakeHeight)
        whenever(mockBitmap.allocationByteCount).thenReturn(fakeAllocationByteCount)

        // When
        val result = testedEstimator.estimateBitmapBytes(
            mockBitmap,
            argbByteCount = argbBytesOf(fakeWidth, fakeHeight),
            isAlpha8 = false,
            isHardware = true
        )

        // Then
        assertThat(result).isEqualTo(fakeAllocationByteCount.toLong())
    }

    @Test
    fun `M return the full readback W estimateBitmapBytes() { hardware bitmap below API 28 }`(
        @IntForgery(min = 2000, max = 10_000) fakeWidth: Int,
        @IntForgery(min = 2000, max = 10_000) fakeHeight: Int,
        @IntForgery(min = 1, max = 64_000_000) fakeAllocationByteCount: Int
    ) {
        // Given
        useHardwareBitmap(isAtLeastP = false)
        useBitmapSize(fakeWidth, fakeHeight)
        whenever(mockBitmap.allocationByteCount).thenReturn(fakeAllocationByteCount)
        val fakeArgbByteCount = argbBytesOf(fakeWidth, fakeHeight)

        // When
        val result = testedEstimator.estimateBitmapBytes(
            mockBitmap,
            argbByteCount = fakeArgbByteCount,
            isAlpha8 = false,
            isHardware = true
        )

        // Then
        assertThat(result).isEqualTo(fakeArgbByteCount)
    }

    @Test
    fun `M return the full copy W estimateBitmapBytes() { large unpremultiplied bitmap }`(
        @IntForgery(min = 2000, max = 4097) fakeWidth: Int,
        @IntForgery(min = 2000, max = 4097) fakeHeight: Int
    ) {
        // Given
        useUnpremultipliedBitmap()
        useBitmapSize(fakeWidth, fakeHeight)
        val fakeArgbByteCount = argbBytesOf(fakeWidth, fakeHeight)

        // When
        val result = testedEstimator.estimateBitmapBytes(
            mockBitmap,
            argbByteCount = fakeArgbByteCount,
            isAlpha8 = false,
            isHardware = false
        )

        // Then
        assertThat(result).isEqualTo(fakeArgbByteCount)
    }

    @Test
    fun `M return the copy W estimateBitmapBytes() { bitmap within the copy limit }`(forge: Forge) {
        // Given
        useOrdinaryBitmap(forge)
        val fakeArgbByteCount = argbBytesOf(fakeBitmapWidth, fakeBitmapHeight)

        // When
        val result = testedEstimator.estimateBitmapBytes(
            mockBitmap,
            argbByteCount = fakeArgbByteCount,
            isAlpha8 = false,
            isHardware = false
        )

        // Then
        assertThat(result).isEqualTo(fakeArgbByteCount)
    }

    @Test
    fun `M return the copy limit W estimateBitmapBytes() { bitmap over the copy limit }`(
        @IntForgery(min = 2000, max = 4097) fakeWidth: Int,
        @IntForgery(min = 2000, max = 4097) fakeHeight: Int,
        forge: Forge
    ) {
        // Given
        useOrdinaryBitmap(forge)
        useBitmapSize(fakeWidth, fakeHeight)

        // When
        val result = testedEstimator.estimateBitmapBytes(
            mockBitmap,
            argbByteCount = argbBytesOf(fakeWidth, fakeHeight),
            isAlpha8 = false,
            isHardware = false
        )

        // Then
        assertThat(result).isEqualTo(MAX_COPY_SIZE_BYTES)
    }

    // endregion

    private fun useBudget(maxPendingBytes: Long) {
        testedEstimator = ImageReservationEstimator(mockBuildSdkVersionProvider, maxPendingBytes)
    }

    private fun useBitmapSize(width: Int, height: Int) {
        whenever(mockBitmap.width).thenReturn(width)
        whenever(mockBitmap.height).thenReturn(height)
    }

    private fun useLongBitmapSize(longEdge: Int, shortEdge: Int, isPortrait: Boolean) {
        if (isPortrait) {
            useBitmapSize(width = shortEdge, height = longEdge)
        } else {
            useBitmapSize(width = longEdge, height = shortEdge)
        }
    }

    private fun useOrdinaryBitmap(forge: Forge) {
        whenever(mockBitmap.config).thenReturn(
            forge.anElementFrom(Bitmap.Config.ARGB_8888, Bitmap.Config.RGB_565, Bitmap.Config.RGBA_F16)
        )
        whenever(mockBitmap.isPremultiplied).thenReturn(true)
    }

    private fun useAlpha8Bitmap() {
        whenever(mockBitmap.config).thenReturn(Bitmap.Config.ALPHA_8)
    }

    private fun useUnpremultipliedBitmap() {
        whenever(mockBitmap.config).thenReturn(Bitmap.Config.ARGB_8888)
        whenever(mockBitmap.isPremultiplied).thenReturn(false)
        whenever(mockBitmap.hasAlpha()).thenReturn(true)
    }

    private fun useUnscaledBitmap(isAlpha8: Boolean) {
        if (isAlpha8) useAlpha8Bitmap() else useUnpremultipliedBitmap()
    }

    private fun useHardwareBitmap(isAtLeastP: Boolean) {
        whenever(mockBuildSdkVersionProvider.isAtLeastO).thenReturn(true)
        whenever(mockBuildSdkVersionProvider.isAtLeastP).thenReturn(isAtLeastP)
        whenever(mockBitmap.config).thenReturn(Bitmap.Config.HARDWARE)
    }

    private fun argbBytesOf(width: Int, height: Int): Long = width.toLong() * height * 4

    // An ALPHA_8 bitmap's copy is held while it is converted to ARGB_8888.
    private fun heldBytesOf(width: Int, height: Int, isAlpha8: Boolean): Long =
        argbBytesOf(width, height) + if (isAlpha8) width.toLong() * height else 0L

    private companion object {
        private const val MAX_COPY_SIZE_BYTES = DrawableUtils.MAX_BITMAP_SIZE_BYTES_WITH_RESOURCE_ENDPOINT.toLong()
    }
}
