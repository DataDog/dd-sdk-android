/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import android.graphics.Bitmap
import com.datadog.android.internal.system.BuildSdkVersionProvider
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.RepeatedTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
internal class FullBitmapSignatureGeneratorTest {

    @Mock
    lateinit var mockBuildSdkVersionProvider: BuildSdkVersionProvider

    private lateinit var testedGenerator: FullBitmapSignatureGenerator

    @BeforeEach
    fun `set up`() {
        testedGenerator = FullBitmapSignatureGenerator(mockBuildSdkVersionProvider)
    }

    @Test
    fun `M return null W generateSignature() { bitmap is recycled }`(forge: Forge) {
        // Given
        val fakeBitmap = fakeBitmap(forge.anInt(1, MAX_SIDE), forge.anInt(1, MAX_SIDE), recycled = true)

        // When / Then
        assertThat(testedGenerator.generateSignature(fakeBitmap)).isNull()
    }

    @Test
    fun `M return null W generateSignature() { bitmap has no pixels }`(forge: Forge) {
        // Given
        val fakeBitmap = fakeBitmap(width = 0, height = forge.anInt(1, MAX_SIDE))

        // When / Then
        assertThat(testedGenerator.generateSignature(fakeBitmap)).isNull()
    }

    @Test
    fun `M return null W generateSignature() { bitmap lives in GPU memory }`(forge: Forge) {
        // Given
        whenever(mockBuildSdkVersionProvider.isAtLeastO) doReturn true
        val fakeBitmap = fakeBitmap(forge.anInt(1, MAX_SIDE), forge.anInt(1, MAX_SIDE), config = Bitmap.Config.HARDWARE)

        // When / Then
        assertThat(testedGenerator.generateSignature(fakeBitmap)).isNull()
    }

    @RepeatedTest(8)
    fun `M return the same signature W generateSignature() { same pixels }`(forge: Forge) {
        // Given
        val fakeWidth = forge.anInt(1, MAX_SIDE)
        val fakeHeight = forge.anInt(1, MAX_SIDE)
        val fakePixels = IntArray(fakeWidth * fakeHeight) { forge.anInt() }

        // When
        val first = testedGenerator.generateSignature(fakeBitmap(fakeWidth, fakeHeight, fakePixels))
        val second = testedGenerator.generateSignature(fakeBitmap(fakeWidth, fakeHeight, fakePixels.copyOf()))

        // Then
        assertThat(first).isNotNull()
        assertThat(second).isEqualTo(first)
    }

    @RepeatedTest(16)
    fun `M return another signature W generateSignature() { a single pixel differs }`(forge: Forge) {
        // Given
        val fakeWidth = forge.anInt(1, MAX_SIDE)
        val fakeHeight = forge.anInt(1, MAX_SIDE)
        val fakePixels = IntArray(fakeWidth * fakeHeight) { forge.anInt() }
        val changedPixels = fakePixels.copyOf()
        val fakeIndex = forge.anInt(0, fakePixels.size)
        changedPixels[fakeIndex] = fakePixels[fakeIndex] xor 1

        // When
        val original = testedGenerator.generateSignature(fakeBitmap(fakeWidth, fakeHeight, fakePixels))
        val changed = testedGenerator.generateSignature(fakeBitmap(fakeWidth, fakeHeight, changedPixels))

        // Then
        assertThat(changed).isNotEqualTo(original)
    }

    @Test
    fun `M return another signature W generateSignature() { same pixels in another shape }`(forge: Forge) {
        // Given
        val fakeWidth = forge.anInt(1, MAX_SIDE)
        val fakeHeight = forge.anInt(1, MAX_SIDE).let { if (it == fakeWidth) it + 1 else it }
        val fakePixels = IntArray(fakeWidth * fakeHeight) { forge.anInt() }

        // When
        val tall = testedGenerator.generateSignature(fakeBitmap(fakeWidth, fakeHeight, fakePixels))
        val wide = testedGenerator.generateSignature(fakeBitmap(fakeHeight, fakeWidth, fakePixels))

        // Then
        assertThat(wide).isNotEqualTo(tall)
    }

    private fun fakeBitmap(
        width: Int,
        height: Int,
        pixels: IntArray = IntArray(width * height),
        recycled: Boolean = false,
        config: Bitmap.Config? = Bitmap.Config.ARGB_8888
    ): Bitmap = mock {
        on { getWidth() } doReturn width
        on { getHeight() } doReturn height
        on { isRecycled } doReturn recycled
        on { getConfig() } doReturn config
        on { getPixels(any(), any(), any(), any(), any(), any(), any()) } doAnswer { invocation ->
            val target = invocation.getArgument<IntArray>(0)
            val offset = invocation.getArgument<Int>(1)
            val stride = invocation.getArgument<Int>(2)
            val left = invocation.getArgument<Int>(3)
            val top = invocation.getArgument<Int>(4)
            val readWidth = invocation.getArgument<Int>(5)
            val readHeight = invocation.getArgument<Int>(6)
            for (row in 0 until readHeight) {
                for (column in 0 until readWidth) {
                    target[offset + row * stride + column] = pixels[(top + row) * width + left + column]
                }
            }
            null
        }
    }

    private companion object {
        // Large enough for a bitmap to need more than one read.
        const val MAX_SIDE = 200
    }
}
