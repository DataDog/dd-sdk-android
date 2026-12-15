/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.textdetection.internal

import android.graphics.Bitmap
import android.graphics.Rect
import com.datadog.android.sessionreplay.textdetection.internal.DbRegionFinder.FindResult
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.offset
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.MockedConstruction
import org.mockito.Mockito.mockConstruction
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.nio.ByteBuffer
import java.nio.FloatBuffer

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
internal class DbRegionFinderTest {

    @Mock
    lateinit var mockBitmap: Bitmap

    @Mock
    lateinit var mockBackgroundPass: BackgroundPass

    private lateinit var mockRects: MockedConstruction<Rect>

    private val fakeInference = FakeInference()
    private val testedFinder = DbRegionFinder(fakeInference)

    @BeforeEach
    fun `set up`() {
        mockRects = mockRectCoordinates()
        givenBitmap(width = TILE_W, height = TILE_H, pixel = 0)
    }

    @AfterEach
    fun `tear down`() {
        mockRects.close()
    }

    @Test
    fun `M find the box grown by the unclip distance W findBoxes() {one likely block}`() {
        // Given
        fakeInference.fill { block(100, 50, 140, 70, 0.9f) }

        // When
        val result = testedFinder.findBoxes(mockBitmap, BackgroundPass(null), inverted = false) { false }

        // Then
        assertThat(regions(result).map { it.coordinates() }).containsExactly(listOf(86, 36, 155, 85))
    }

    @Test
    fun `M keep the box inside the bitmap W findBoxes() {block at the corner}`() {
        // Given
        fakeInference.fill { block(0, 0, 30, 20, 0.9f) }

        // When
        val result = testedFinder.findBoxes(mockBitmap, BackgroundPass(null), inverted = false) { false }

        // Then
        assertThat(regions(result).map { it.coordinates() }).containsExactly(listOf(0, 0, 44, 34))
    }

    @Test
    fun `M translate a region out of the detector border W findBoxes()`() {
        // Given
        givenBitmap(width = 100, height = 50, pixel = 0)
        fakeInference.fill { block(4, 4, 34, 24, 0.9f) }

        // When
        val result = testedFinder.findBoxes(mockBitmap, BackgroundPass(WHITE), inverted = false, padEdges = true) {
            false
        }

        // Then
        assertThat(regions(result).map { it.coordinates() }).containsExactly(listOf(0, 0, 44, 34))
    }

    @Test
    fun `M cover both edges W findBoxes() {padding needs a second tile}`() {
        // Given
        givenBitmap(width = TILE_W, height = 50, pixel = 0)

        // When
        testedFinder.findBoxes(mockBitmap, BackgroundPass(WHITE), inverted = false, padEdges = true) { false }

        // Then
        assertThat(fakeInference.runs).isEqualTo(2)
        verify(mockBitmap).getPixels(any(), eq(4 * TILE_W + 4), eq(TILE_W), eq(0), eq(0), eq(TILE_W - 4), eq(50))
        verify(mockBitmap).getPixels(any(), eq(4 * TILE_W), eq(TILE_W), eq(4), eq(0), eq(TILE_W - 4), eq(50))
    }

    @Test
    fun `M find nothing W findBoxes() {nothing is likely}`() {
        // Given
        fakeInference.fill { }

        // When
        val result = testedFinder.findBoxes(mockBitmap, BackgroundPass(null), inverted = false) { false }

        // Then
        assertThat(regions(result)).isEmpty()
    }

    @Test
    fun `M ignore the group W findBoxes() {thinner than the minimum side}`() {
        // Given
        fakeInference.fill { block(100, 50, 101, 80, 0.9f) }

        // When
        val result = testedFinder.findBoxes(mockBitmap, BackgroundPass(null), inverted = false) { false }

        // Then
        assertThat(regions(result)).isEmpty()
    }

    @Test
    fun `M ignore the group W findBoxes() {less likely than the score threshold on average}`() {
        // Given
        fakeInference.fill { block(100, 50, 140, 70, 0.4f) }

        // When
        val result = testedFinder.findBoxes(mockBitmap, BackgroundPass(null), inverted = false) { false }

        // Then
        assertThat(regions(result)).isEmpty()
    }

    @Test
    fun `M find each group W findBoxes() {two separate blocks}`() {
        // Given
        fakeInference.fill {
            block(20, 10, 60, 30, 0.9f)
            block(200, 100, 260, 120, 0.9f)
        }

        // When
        val result = testedFinder.findBoxes(mockBitmap, BackgroundPass(null), inverted = false) { false }

        // Then
        val found = regions(result)
        assertThat(found).hasSize(2)
        assertThat(found[0].left).isLessThan(60)
        assertThat(found[1].left).isGreaterThan(150)
    }

    @Test
    fun `M run the network once per tile and offset the boxes by the tile W findBoxes() {wider than a tile}`() {
        // Given
        givenBitmap(width = 700, height = TILE_H, pixel = 0)
        fakeInference.fill { block(100, 50, 140, 70, 0.9f) }

        // When
        val result = testedFinder.findBoxes(mockBitmap, BackgroundPass(null), inverted = false) { false }

        // Then
        assertThat(fakeInference.runs).isEqualTo(3)
        assertThat(regions(result).map { it.left }).containsExactly(86, 342, 402)
    }

    @Test
    fun `M run the network once per tile W findBoxes() {taller than a tile}`() {
        // Given
        givenBitmap(width = TILE_W, height = 320, pixel = 0)

        // When
        testedFinder.findBoxes(mockBitmap, BackgroundPass(null), inverted = false) { false }

        // Then
        assertThat(fakeInference.runs).isEqualTo(3)
    }

    @Test
    fun `M read only selected full tiles W findBoxes()`() {
        // Given
        val height = 384
        val selectedTop = height - TILE_H
        givenBitmap(width = TILE_W, height = height, pixel = 0)
        whenever(mockBackgroundPass.color) doReturn WHITE
        whenever(mockBackgroundPass.readsTile(0, selectedTop)) doReturn true

        // When
        testedFinder.findBoxes(mockBitmap, mockBackgroundPass, inverted = false) { false }

        // Then
        assertThat(fakeInference.runs).isEqualTo(1)
        verify(mockBitmap).getPixels(any(), eq(0), eq(TILE_W), eq(0), eq(selectedTop), eq(TILE_W), eq(TILE_H))
    }

    @Test
    fun `M read every tile regardless of selection W findBoxes() {the tiles have padding}`() {
        // Given
        val width = TILE_W - 1
        val height = TILE_H * 2
        givenBitmap(width = width, height = height, pixel = 0)
        whenever(mockBackgroundPass.color) doReturn WHITE

        // When
        testedFinder.findBoxes(mockBitmap, mockBackgroundPass, inverted = false) { false }

        // Then
        assertThat(fakeInference.runs).isEqualTo(3)
        verify(mockBackgroundPass, never()).readsTile(any(), any())
    }

    @Test
    fun `M retain edge tiles W findBoxes() {full-size padded capture}`() {
        // Given
        val height = TILE_H * 2
        givenBitmap(width = TILE_W, height = height, pixel = 0)
        whenever(mockBackgroundPass.color) doReturn WHITE

        // When
        testedFinder.findBoxes(mockBitmap, mockBackgroundPass, inverted = false, padEdges = true) { false }

        // Then
        assertThat(fakeInference.runs).isEqualTo(6)
        verify(mockBackgroundPass, never()).readsTile(any(), any())
    }

    @Test
    fun `M report cancellation without running the network W findBoxes() {asked to stop before the first tile}`() {
        // When
        val result = testedFinder.findBoxes(mockBitmap, BackgroundPass(null), inverted = false) { true }

        // Then
        assertThat(result).isSameAs(FindResult.Cancelled)
        assertThat(fakeInference.runs).isEqualTo(0)
    }

    @Test
    fun `M report cancellation W findBoxes() {asked to stop between two tiles}`() {
        // Given
        givenBitmap(width = 700, height = TILE_H, pixel = 0)
        fakeInference.fill { block(100, 50, 140, 70, 0.9f) }
        var asked = 0

        // When
        val result = testedFinder.findBoxes(mockBitmap, BackgroundPass(null), inverted = false) { ++asked > 1 }

        // Then
        assertThat(result).isSameAs(FindResult.Cancelled)
        assertThat(fakeInference.runs).isEqualTo(1)
    }

    @Test
    fun `M close the network W close()`() {
        // When
        testedFinder.close()

        // Then
        assertThat(fakeInference.closed).isTrue()
    }

    @Test
    fun `M start tiles a step apart and the last one against the end W tileStarts() {side over the tile}`() {
        // When
        val result = DbRegionFinder.tileStarts(size = 1000, tile = 384, step = 256)

        // Then
        assertThat(result).containsExactly(0, 256, 512, 616)
    }

    @Test
    fun `M use a single tile W tileStarts() {side within the tile}`() {
        // When / Then
        assertThat(DbRegionFinder.tileStarts(size = 100, tile = 384, step = 256)).containsExactly(0)
        assertThat(DbRegionFinder.tileStarts(size = 384, tile = 384, step = 256)).containsExactly(0)
    }

    @Test
    fun `M give a transparent pixel the background W findBoxes() {black background}`() {
        // When
        testedFinder.findBoxes(mockBitmap, BackgroundPass(BLACK), inverted = false) { false }

        // Then
        assertThat(fakeInference.firstInput).isCloseTo((0f - 0.485f) / 0.229f, offset(0.001f))
    }

    @Test
    fun `M pad with white W findBoxes() {black background, bitmap narrower than a tile}`() {
        // Given
        givenBitmap(width = 100, height = 50, pixel = 0xFFFFFFFF.toInt())

        // When
        testedFinder.findBoxes(mockBitmap, BackgroundPass(BLACK), inverted = false) { false }

        // Then
        assertThat(fakeInference.rowEndInput).isCloseTo((1f - 0.485f) / 0.229f, offset(0.001f))
    }

    @Test
    fun `M pad with black W findBoxes() {white background, bitmap narrower than a tile}`() {
        // Given
        givenBitmap(width = 100, height = 50, pixel = 0xFF000000.toInt())

        // When
        testedFinder.findBoxes(mockBitmap, BackgroundPass(WHITE), inverted = false) { false }

        // Then
        assertThat(fakeInference.rowEndInput).isCloseTo((0f - 0.485f) / 0.229f, offset(0.001f))
    }

    @Test
    fun `M give transparent pixels white W findBoxes() {no background given}`() {
        // When
        testedFinder.findBoxes(mockBitmap, BackgroundPass(null), inverted = false) { false }

        // Then
        assertThat(fakeInference.firstInput).isCloseTo((1f - 0.485f) / 0.229f, offset(0.001f))
    }

    @Test
    fun `M give the area that the bitmap does not cover black W findBoxes() {no background given, light bitmap}`() {
        // Given
        givenBitmap(width = 100, height = 50, pixel = 0xFFE0E0E0.toInt())

        // When
        testedFinder.findBoxes(mockBitmap, BackgroundPass(null), inverted = false) { false }

        // Then
        assertThat(fakeInference.rowEndInput).isCloseTo((0f - 0.485f) / 0.229f, offset(0.001f))
    }

    @Test
    fun `M give the area that the bitmap does not cover white W findBoxes() {no background given, dark bitmap}`() {
        // Given
        givenBitmap(width = 100, height = 50, pixel = 0xFF202020.toInt())

        // When
        testedFinder.findBoxes(mockBitmap, BackgroundPass(null), inverted = false) { false }

        // Then
        assertThat(fakeInference.rowEndInput).isCloseTo((1f - 0.485f) / 0.229f, offset(0.001f))
    }

    @Test
    fun `M keep an opaque pixel as it is W findBoxes() {background black}`() {
        // Given
        whenever(mockBitmap.getPixels(any(), any(), any(), any(), any(), any(), any())) doAnswer {
            (it.arguments[0] as IntArray).fill(0xFF336699.toInt())
            Unit
        }

        // When
        testedFinder.findBoxes(mockBitmap, BackgroundPass(BLACK), inverted = false) { false }

        // Then
        assertThat(fakeInference.firstPixel).containsExactly(
            (0x99 / 255f - 0.485f) / 0.229f,
            (0x66 / 255f - 0.456f) / 0.224f,
            (0x33 / 255f - 0.406f) / 0.225f
        )
    }

    @Test
    fun `M show the network the inverted color W findBoxes() {inverted}`() {
        // Given
        whenever(mockBitmap.getPixels(any(), any(), any(), any(), any(), any(), any())) doAnswer {
            (it.arguments[0] as IntArray).fill(0xFF336699.toInt())
            Unit
        }

        // When
        testedFinder.findBoxes(mockBitmap, BackgroundPass(BLACK), inverted = true) { false }

        // Then
        assertThat(fakeInference.firstPixel).containsExactly(
            ((255 - 0x99) / 255f - 0.485f) / 0.229f,
            ((255 - 0x66) / 255f - 0.456f) / 0.224f,
            ((255 - 0x33) / 255f - 0.406f) / 0.225f
        )
    }

    @Test
    fun `M pad with the inverted color W findBoxes() {inverted, black background, narrow bitmap}`() {
        // Given
        givenBitmap(width = 100, height = 50, pixel = 0xFFFFFFFF.toInt())

        // When
        testedFinder.findBoxes(mockBitmap, BackgroundPass(BLACK), inverted = true) { false }

        // Then
        assertThat(fakeInference.rowEndInput).isCloseTo((0f - 0.485f) / 0.229f, offset(0.001f))
    }

    @Test
    fun `M confirm a flat remainder W hasUniformRemainder() {all variation inside one mask}`() {
        // Given
        givenPixels(width = 24, height = 24) { x, y ->
            if (x in 8 until 16 && y in 8 until 16) 0xFF123456.toInt() else 0xFFFFFFFF.toInt()
        }
        val fakeMask = Rect(8, 8, 16, 16)

        // When / Then
        assertThat(testedFinder.hasUniformRemainder(mockBitmap, listOf(fakeMask))).isTrue()
    }

    @Test
    fun `M reject visible variation W hasUniformRemainder() {faint pixel at the last corner}`() {
        // Given
        givenPixels(width = 24, height = 24) { x, y -> if (x == 23 && y == 23) 0x01000000 else 0 }
        val fakeMask = Rect(8, 8, 16, 16)

        // When / Then
        assertThat(testedFinder.hasUniformRemainder(mockBitmap, listOf(fakeMask))).isFalse()
    }

    @Test
    fun `M inspect the right edge W hasUniformRemainder() {pixel just outside the mask}`() {
        // Given
        givenPixels(width = 24, height = 24) { x, y -> if (x == 16 && y == 15) 0xFF000000.toInt() else 0 }
        val fakeMask = Rect(8, 8, 16, 16)

        // When / Then
        assertThat(testedFinder.hasUniformRemainder(mockBitmap, listOf(fakeMask))).isFalse()
    }

    @Test
    fun `M ignore hidden RGB W hasUniformRemainder() {transparent remainder}`() {
        // Given
        givenPixels(width = 24, height = 24) { x, y -> x * 24 + y }
        val fakeMask = Rect(8, 8, 16, 16)

        // When / Then
        assertThat(testedFinder.hasUniformRemainder(mockBitmap, listOf(fakeMask))).isTrue()
    }

    @Test
    fun `M reject an empty result W hasUniformRemainder()`() {
        // When / Then
        assertThat(testedFinder.hasUniformRemainder(mockBitmap, emptyList())).isFalse()
    }

    @Test
    fun `M confirm a complete mask W hasUniformRemainder() {bitmap larger than a tile}`() {
        // Given
        givenBitmap(width = 700, height = 32, pixel = 0)
        val fakeMask = Rect(0, 0, 700, 32)

        // When / Then
        assertThat(testedFinder.hasUniformRemainder(mockBitmap, listOf(fakeMask))).isTrue()
    }

    @Test
    fun `M keep both readings W hasUniformRemainder() {partial mask on a bitmap larger than a tile}`() {
        // Given
        givenBitmap(width = TILE_W + 1, height = 32, pixel = 0)
        val fakeMask = Rect(0, 0, 24, 24)

        // When / Then
        assertThat(testedFinder.hasUniformRemainder(mockBitmap, listOf(fakeMask))).isFalse()
    }

    @Test
    fun `M reject unmasked faint pixels W areFaintPixelsMasked()`() {
        // Given
        givenPixels(width = 24, height = 24) { x, y -> if (x == 2 && y == 2) 0x1FFFFFFF else 0 }

        // When / Then
        assertThat(testedFinder.areFaintPixelsMasked(mockBitmap, emptyList()) { false }).isFalse()
    }

    @Test
    fun `M accept masked faint pixels W areFaintPixelsMasked()`() {
        // Given
        givenPixels(width = 24, height = 24) { x, y -> if (x == 2 && y == 2) 0x01FFFFFF else 0 }
        val fakeMask = Rect(2, 2, 3, 3)

        // When / Then
        assertThat(testedFinder.areFaintPixelsMasked(mockBitmap, listOf(fakeMask)) { false }).isTrue()
    }

    @Test
    fun `M ignore invisible and stronger pixels W areFaintPixelsMasked()`() {
        // Given
        givenPixels(width = 24, height = 24) { x, _ -> if (x == 0) 0x00FFFFFF else 0x20FFFFFF }

        // When / Then
        assertThat(testedFinder.areFaintPixelsMasked(mockBitmap, emptyList()) { false }).isTrue()
    }

    @Test
    fun `M check exclusive mask edges W areFaintPixelsMasked()`() {
        // Given
        givenPixels(width = 24, height = 24) { x, y -> if (x == 2 && y == 1) 0x10FFFFFF else 0 }
        val fakeMask = Rect(0, 0, 2, 2)

        // When / Then
        assertThat(testedFinder.areFaintPixelsMasked(mockBitmap, listOf(fakeMask)) { false }).isFalse()
    }

    @Test
    fun `M offset partial tiles W areFaintPixelsMasked()`() {
        // Given
        givenPixels(width = TILE_W + 2, height = TILE_H + 2) { x, y ->
            if (x == TILE_W + 1 && y == TILE_H + 1) 0x10FFFFFF else 0
        }
        val fakeMask = Rect(TILE_W, TILE_H, TILE_W + 2, TILE_H + 2)

        // When
        val covered = testedFinder.areFaintPixelsMasked(mockBitmap, listOf(fakeMask)) { false }
        val uncovered = testedFinder.areFaintPixelsMasked(mockBitmap, emptyList()) { false }

        // Then
        assertThat(covered).isTrue()
        assertThat(uncovered).isFalse()
    }

    @Test
    fun `M stop between rows W areFaintPixelsMasked()`() {
        // Given
        givenPixels(width = TILE_W, height = TILE_H) { _, _ -> 0 }
        var checks = 0

        // When
        val result = testedFinder.areFaintPixelsMasked(mockBitmap, emptyList()) { ++checks > 3 }

        // Then
        assertThat(result).isFalse()
    }

    private fun givenPixels(width: Int, height: Int, pixelAt: (Int, Int) -> Int) {
        givenBitmap(width, height, pixel = 0)
        whenever(mockBitmap.getPixels(any(), any(), any(), any(), any(), any(), any())) doAnswer {
            val buffer = it.arguments[0] as IntArray
            val stride = it.arguments[2] as Int
            val left = it.arguments[3] as Int
            val top = it.arguments[4] as Int
            val tileWidth = it.arguments[5] as Int
            val tileHeight = it.arguments[6] as Int
            for (y in 0 until tileHeight) {
                for (x in 0 until tileWidth) buffer[y * stride + x] = pixelAt(left + x, top + y)
            }
            Unit
        }
    }

    private fun regions(result: FindResult): List<Rect> = (result as FindResult.Completed).regions

    private fun Rect.coordinates(): List<Int> = listOf(left, top, right, bottom)

    private fun givenBitmap(width: Int, height: Int, pixel: Int) {
        whenever(mockBitmap.width) doReturn width
        whenever(mockBitmap.height) doReturn height
        whenever(mockBitmap.getPixel(any(), any())) doReturn pixel
    }

    // A network that writes what [fill] puts in the tile, and counts what it is asked.
    private class FakeInference : TileInference {
        var runs = 0
        var closed = false

        // All channels of the first pixel supplied to the network.
        val firstPixel = FloatArray(CHANNELS) { Float.NaN }
        val firstInput: Float get() = firstPixel[0]

        // The blue channel of the last pixel of the first row of the first tile.
        var rowEndInput = Float.NaN
        private var fill: TileWriter.() -> Unit = {}

        fun fill(block: TileWriter.() -> Unit) {
            fill = block
        }

        override fun run(input: ByteBuffer, output: ByteBuffer) {
            if (runs == 0) {
                input.asFloatBuffer().get(firstPixel)
                rowEndInput = input.asFloatBuffer().get(CHANNELS * (TILE_W - 1))
            }
            runs++
            val probabilities = output.asFloatBuffer()
            for (i in 0 until TILE_W * TILE_H) probabilities.put(i, 0f)
            TileWriter(probabilities).fill()
        }

        override fun close() {
            closed = true
        }
    }

    private class TileWriter(private val probabilities: FloatBuffer) {

        fun block(left: Int, top: Int, right: Int, bottom: Int, probability: Float) {
            for (y in top..bottom) {
                for (x in left..right) probabilities.put(y * TILE_W + x, probability)
            }
        }
    }

    private companion object {
        const val BLACK = -0x1000000
        const val WHITE = -0x1
    }
}

internal fun mockRectCoordinates() = mockConstruction(Rect::class.java) { rect, construction ->
    rect.left = construction.arguments()[0] as Int
    rect.top = construction.arguments()[1] as Int
    rect.right = construction.arguments()[2] as Int
    rect.bottom = construction.arguments()[3] as Int
}
