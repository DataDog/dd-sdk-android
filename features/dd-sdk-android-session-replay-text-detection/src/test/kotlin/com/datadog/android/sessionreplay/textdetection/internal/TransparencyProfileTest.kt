/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.textdetection.internal

import android.graphics.Bitmap
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
internal class TransparencyProfileTest {

    @Mock
    lateinit var mockBitmap: Bitmap

    private val reads = mutableListOf<Read>()

    @Test
    fun `M leave the background to the finder W backgrounds() {too few transparent pixels}`() {
        // When
        val backgrounds = backgroundsOf { x, y -> if (y == 0 && x < 63) TRANSPARENT else DARK }

        // Then
        assertThat(backgrounds).containsExactly(null)
    }

    @Test
    fun `M read over white W backgrounds() {dark pixels and 64 transparent ones}`() {
        // When
        val backgrounds = backgroundsOf { x, y -> if (y == 0 && x < 64) TRANSPARENT else DARK }

        // Then
        assertThat(backgrounds).containsExactly(TransparencyProfile.WHITE)
    }

    @Test
    fun `M leave the background to the finder W backgrounds() {no pixel is transparent}`() {
        // When
        val backgrounds = backgroundsOf { _, _ -> DARK }

        // Then
        assertThat(backgrounds).containsExactly(null)
    }

    @Test
    fun `M leave the background to the finder W backgrounds() {nothing is visible}`() {
        // When
        val backgrounds = backgroundsOf { _, _ -> argb(alpha = VISIBLE_ALPHA - 1, gray = 0) }

        // Then
        assertThat(backgrounds).containsExactly(null)
    }

    @ParameterizedTest
    @CsvSource("95,true,false", "96,true,true", "159,true,true", "160,false,true")
    fun `M choose the background W backgrounds() {gray at the luma boundaries}`(
        gray: Int,
        overWhite: Boolean,
        overBlack: Boolean
    ) {
        // When
        val backgrounds = backgroundsOf { _, y -> if (y == 0) TRANSPARENT else argb(alpha = OPAQUE, gray = gray) }

        // Then
        assertThat(backgrounds).isEqualTo(
            listOfNotNull(
                TransparencyProfile.WHITE.takeIf { overWhite },
                TransparencyProfile.BLACK.takeIf { overBlack }
            )
        )
    }

    @Test
    fun `M count a pixel W backgrounds() {alpha is the least that is visible}`() {
        // When
        val backgrounds = backgroundsOf { _, y -> if (y == 0) TRANSPARENT else argb(alpha = VISIBLE_ALPHA, gray = 0) }

        // Then
        assertThat(backgrounds).containsExactly(TransparencyProfile.WHITE)
    }

    @Test
    fun `M count a pixel as transparent W backgrounds() {alpha is just under opaque}`() {
        // When
        val backgrounds = backgroundsOf { _, _ -> argb(alpha = OPAQUE - 1, gray = 0) }

        // Then
        assertThat(backgrounds).containsExactly(TransparencyProfile.WHITE)
    }

    @ParameterizedTest
    @CsvSource("1004,false", "1005,true")
    fun `M count the other color W backgrounds() {it is 1 in 200 of the pixels that count, or just under}`(
        width: Int,
        countsOtherColor: Boolean
    ) {
        // When
        val backgrounds = backgroundsOf(width = width, height = 2) { x, y ->
            if (y == 0) {
                TRANSPARENT
            } else if (x < 1_000) {
                DARK
            } else {
                LIGHT
            }
        }

        // Then
        assertThat(backgrounds).isEqualTo(
            listOfNotNull(TransparencyProfile.WHITE, TransparencyProfile.BLACK.takeIf { countsOtherColor })
        )
    }

    @Test
    fun `M use both W backgrounds() {dark pixels enough for a character beside a large translucent light area}`() {
        // When
        val backgrounds =
            backgroundsOf(width = 1_000, height = 30) { x, y -> darkCharacterOverTranslucentLight(x, y, 64) }

        // Then
        assertThat(backgrounds).containsExactly(TransparencyProfile.WHITE, TransparencyProfile.BLACK)
    }

    @Test
    fun `M read over black W backgrounds() {dark pixels too few for a character beside a translucent area}`() {
        // When
        val backgrounds =
            backgroundsOf(width = 1_000, height = 30) { x, y -> darkCharacterOverTranslucentLight(x, y, 63) }

        // Then
        assertThat(backgrounds).containsExactly(TransparencyProfile.BLACK)
    }

    @Test
    fun `M ignore the pixels inside the capture W backgrounds() {a light block among opaque dark pixels}`() {
        // When
        val backgrounds = backgroundsOf { x, y ->
            when {
                y == 0 -> TRANSPARENT
                x in BLOCK_COLUMNS && y in 15..24 -> LIGHT
                else -> DARK
            }
        }

        // Then
        assertThat(backgrounds).containsExactly(TransparencyProfile.WHITE)
    }

    @Test
    fun `M read over both W backgrounds() {a light block touches the transparent pixels}`() {
        // When
        val backgrounds = backgroundsOf { x, y ->
            when {
                y == 0 -> TRANSPARENT
                x in BLOCK_COLUMNS && y in 1..10 -> LIGHT
                else -> DARK
            }
        }

        // Then
        assertThat(backgrounds).containsExactly(TransparencyProfile.WHITE, TransparencyProfile.BLACK)
    }

    @Test
    fun `M read over black W backgrounds() {light pixels beside transparent ones on one side}`(
        @Forgery fakeSide: Side
    ) {
        // When
        val backgrounds = backgroundsOf { x, y ->
            when {
                fakeSide.isTransparent(x, y) -> TRANSPARENT
                fakeSide.isBeside(x, y) -> LIGHT
                else -> DARK
            }
        }

        // Then
        assertThat(backgrounds).containsExactly(TransparencyProfile.BLACK)
    }

    @Test
    fun `M read over white W backgrounds() {one row}`() {
        // When
        val backgrounds = backgroundsOf(height = 1) { x, _ -> if (x < 64) TRANSPARENT else DARK }

        // Then
        assertThat(backgrounds).containsExactly(TransparencyProfile.WHITE)
    }

    @Test
    fun `M read the side below the last row as opaque W backgrounds() {a transparent row is two rows above}`() {
        // When
        val backgrounds = backgroundsOf(height = 5) { _, y ->
            when (y) {
                2 -> TRANSPARENT
                4 -> LIGHT
                else -> DARK
            }
        }

        // Then
        assertThat(backgrounds).containsExactly(TransparencyProfile.WHITE)
    }

    @Test
    fun `M hold only three rows W scan()`() {
        // When
        scanRecording(height = 500) { _, _ -> DARK }

        // Then
        assertThat(reads.map { it.rowIdentity }.distinct().size).isLessThanOrEqualTo(3)
    }

    @Test
    fun `M read no pixel W of() {the bitmap has no alpha}`() {
        // Given
        givenBitmap(width = WIDTH, height = HEIGHT, hasAlpha = false) { _, _ -> TRANSPARENT }

        // When
        val backgrounds = TransparencyProfile.of(mockBitmap).backgrounds()

        // Then
        assertThat(backgrounds).containsExactly(null)
        verify(mockBitmap, never()).getPixels(any(), any(), any(), any(), any(), any(), any())
    }

    @Test
    fun `M read every row W of() {the only visible pixel is in the last row}`() {
        // Given
        givenBitmap(width = WIDTH, height = 400, hasAlpha = true) { x, y ->
            if (x == WIDTH - 1 && y == 399) DARK else TRANSPARENT
        }

        // When
        val backgrounds = TransparencyProfile.of(mockBitmap).backgrounds()

        // Then
        assertThat(backgrounds).containsExactly(TransparencyProfile.WHITE)
        assertThat(reads.map { it.y }).isEqualTo((0 until 400).toList())
    }

    @Test
    fun `M read a row at a time W of() {the bitmap is large}`() {
        // Given
        givenBitmap(width = 1_000, height = 2_000, hasAlpha = true) { x, y ->
            if (x == 999 && y == 1_999) LIGHT else TRANSPARENT
        }

        // When
        val backgrounds = TransparencyProfile.of(mockBitmap).backgrounds()

        // Then
        assertThat(backgrounds).containsExactly(TransparencyProfile.BLACK)
        assertThat(reads).allSatisfy {
            assertThat(it.bufferSize).isEqualTo(1_000)
            assertThat(it.rows).isEqualTo(1)
        }
    }

    private fun backgroundsOf(
        width: Int = WIDTH,
        height: Int = HEIGHT,
        pixelAt: (x: Int, y: Int) -> Int
    ): List<Int?> = TransparencyProfile.scan(width, height) { y, row ->
        for (x in row.indices) row[x] = pixelAt(x, y)
    }.backgrounds()

    // A transparent first row, then a translucent light area with the first darkPixels of the second row dark.
    private fun darkCharacterOverTranslucentLight(x: Int, y: Int, darkPixels: Int): Int = when {
        y == 0 -> TRANSPARENT
        y == 1 && x < darkPixels -> DARK
        else -> argb(alpha = TRANSLUCENT_ALPHA, gray = 255)
    }

    private fun scanRecording(height: Int, pixelAt: (x: Int, y: Int) -> Int) {
        TransparencyProfile.scan(WIDTH, height) { y, row ->
            record(y, row, rows = 1)
            for (x in row.indices) row[x] = pixelAt(x, y)
        }
    }

    private fun argb(alpha: Int, gray: Int): Int =
        (alpha shl ALPHA_SHIFT) or (gray shl RED_SHIFT) or (gray shl GREEN_SHIFT) or gray

    private fun givenBitmap(width: Int, height: Int, hasAlpha: Boolean, pixelAt: (x: Int, y: Int) -> Int) {
        whenever(mockBitmap.width) doReturn width
        whenever(mockBitmap.height) doReturn height
        whenever(mockBitmap.hasAlpha()) doReturn hasAlpha
        doAnswer {
            val buffer = it.arguments[0] as IntArray
            val offset = it.arguments[1] as Int
            val stride = it.arguments[2] as Int
            val x = it.arguments[3] as Int
            val y = it.arguments[4] as Int
            val readWidth = it.arguments[5] as Int
            val readHeight = it.arguments[6] as Int
            record(y, buffer, readHeight)
            for (row in 0 until readHeight) {
                for (column in 0 until readWidth) {
                    buffer[offset + row * stride + column] = pixelAt(x + column, y + row)
                }
            }
        }.whenever(mockBitmap).getPixels(any(), any(), any(), any(), any(), any(), any())
    }

    private fun record(y: Int, buffer: IntArray, rows: Int) {
        reads.add(Read(y = y, rowIdentity = System.identityHashCode(buffer), bufferSize = buffer.size, rows = rows))
    }

    private class Read(val y: Int, val rowIdentity: Int, val bufferSize: Int, val rows: Int)

    // A line of transparent pixels along one side of the capture, and the line of pixels beside it.
    enum class Side {
        TOP,
        BOTTOM,
        LEFT,
        RIGHT;

        fun isTransparent(x: Int, y: Int): Boolean = when (this) {
            TOP -> y == 0
            BOTTOM -> y == HEIGHT - 1
            LEFT -> x == 0
            RIGHT -> x == WIDTH - 1
        }

        fun isBeside(x: Int, y: Int): Boolean = when (this) {
            TOP -> y == 1
            BOTTOM -> y == HEIGHT - 2
            LEFT -> x == 1
            RIGHT -> x == WIDTH - 2
        }
    }

    private companion object {
        const val WIDTH = 100
        const val HEIGHT = 100
        const val OPAQUE = 255
        const val VISIBLE_ALPHA = 32
        const val TRANSLUCENT_ALPHA = 85
        const val ALPHA_SHIFT = 24
        const val RED_SHIFT = 16
        const val GREEN_SHIFT = 8
        const val TRANSPARENT = 0
        const val DARK = -0x1000000
        const val LIGHT = -0x1
        val BLOCK_COLUMNS = 40..59
    }
}
