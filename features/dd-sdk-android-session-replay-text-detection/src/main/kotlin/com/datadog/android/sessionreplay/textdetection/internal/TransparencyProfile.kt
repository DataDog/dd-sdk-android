/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.textdetection.internal

import android.graphics.Bitmap

/**
 * What a capture shows next to its transparent pixels, which decides the backgrounds that the network reads it over.
 *
 * The network has no alpha channel, so [DbRegionFinder] composites the pixels that are not opaque over a background.
 * Left to the finder, that background comes from the opaque pixels of the whole capture: white when they are dark,
 * black otherwise. A single background hides the text of the other color that is drawn without a background of its
 * own: dark strokes beside transparent pixels vanish over black and light ones over white, and the capture would be
 * taken for one without text. A capture with transparent pixels is therefore read over the opaque backgrounds that
 * the colors beside the transparent pixels contrast with: white for dark colors, black for light ones, and both,
 * with the regions of both kept, for a capture that shows both or colors in between. Only the visible pixels that
 * touch a pixel that is not opaque count, as no other pixel is read against the background, so the text inside a
 * dark button does not call for a second background. A color counts once enough of those pixels have it to form a
 * character, however many others there are: every pixel of a translucent area is read against the background, so a
 * large one would otherwise outnumber the text beside it, and that text would be read only over the background it
 * does not contrast with. A capture with too few transparent pixels to hide any text, or none that shows anything,
 * is left to the background that the finder picks.
 */
internal class TransparencyProfile(
    private val transparentPixels: Long,
    private val darkPixels: Long,
    private val midPixels: Long,
    private val lightPixels: Long
) {

    /** The backgrounds to read the capture over, one pass each. Null leaves the background to [DbRegionFinder]. */
    fun backgrounds(): List<Int?> {
        val exposed = darkPixels + midPixels + lightPixels
        if (transparentPixels < CHARACTER_PIXELS || exposed == 0L) return AS_IS
        val significant = (exposed / SIGNIFICANT_SHARE).coerceAtLeast(1L).coerceAtMost(CHARACTER_PIXELS)
        val dark = darkPixels >= significant
        val mid = midPixels >= significant
        val light = lightPixels >= significant
        return when {
            dark && !mid && !light -> OVER_WHITE
            light && !mid && !dark -> OVER_BLACK
            else -> OVER_WHITE_AND_BLACK
        }
    }

    // Counts the pixels of a capture one row at a time, with the rows above and below it.
    private class Counter {
        private var transparent = 0L
        private var dark = 0L
        private var mid = 0L
        private var light = 0L

        fun addRow(above: IntArray, row: IntArray, below: IntArray) {
            for (x in row.indices) {
                val argb = row[x]
                val alpha = argb ushr ALPHA_SHIFT
                if (alpha < OPAQUE_ALPHA) transparent++
                if (alpha >= VISIBLE_ALPHA && isExposed(above, row, below, x)) countColor(argb)
            }
        }

        fun profile(): TransparencyProfile = TransparencyProfile(transparent, dark, mid, light)

        // The alpha of the bitwise AND of pixels is opaque only when each of them is, and a side with no neighbor
        // is read as opaque.
        private fun isExposed(above: IntArray, row: IntArray, below: IntArray, x: Int): Boolean {
            val left = if (x > 0) row[x - 1] else OPAQUE_PIXEL
            val right = if (x < row.size - 1) row[x + 1] else OPAQUE_PIXEL
            val allOpaque = row[x] and above[x] and below[x] and left and right
            return (allOpaque ushr ALPHA_SHIFT) != OPAQUE_ALPHA
        }

        private fun countColor(argb: Int) {
            val luma = (
                RED_WEIGHT * ((argb shr RED_SHIFT) and CHANNEL_MASK) +
                    GREEN_WEIGHT * ((argb shr GREEN_SHIFT) and CHANNEL_MASK) +
                    BLUE_WEIGHT * (argb and CHANNEL_MASK)
                ) / LUMA_DIVISOR
            when {
                luma < DARK_LUMA_BELOW -> dark++
                luma >= LIGHT_LUMA_FROM -> light++
                else -> mid++
            }
        }
    }

    internal companion object {
        internal const val WHITE = -0x1
        internal const val BLACK = -0x1000000

        private val AS_IS: List<Int?> = listOf(null)
        private val OVER_WHITE: List<Int?> = listOf(WHITE)
        private val OVER_BLACK: List<Int?> = listOf(BLACK)
        private val OVER_WHITE_AND_BLACK: List<Int?> = listOf(WHITE, BLACK)

        // Enough to hold a character that the network could read.
        private const val CHARACTER_PIXELS = 64L

        // A color with fewer than CHARACTER_PIXELS pixels counts when at least this share of the pixels that count has
        // it, so that the edge pixels of anti-aliasing do not add a second background.
        private const val SIGNIFICANT_SHARE = 200L

        // A pixel that is barely there shows nothing, so it does not tell which colors to contrast with.
        private const val VISIBLE_ALPHA = 32
        private const val OPAQUE_ALPHA = 255
        private const val OPAQUE_PIXEL = -0x1
        private const val DARK_LUMA_BELOW = 96
        private const val LIGHT_LUMA_FROM = 160
        private const val ALPHA_SHIFT = 24
        private const val RED_SHIFT = 16
        private const val GREEN_SHIFT = 8
        private const val CHANNEL_MASK = 0xFF
        private const val RED_WEIGHT = 299
        private const val GREEN_WEIGHT = 587
        private const val BLUE_WEIGHT = 114
        private const val LUMA_DIVISOR = 1000

        /** Profiles [bitmap], which reads its pixels, so it throws for one that cannot be read. */
        @Suppress("UnsafeThirdPartyFunctionCall") // The bitmap is valid and the row is as wide as the bitmap.
        internal fun of(bitmap: Bitmap): TransparencyProfile {
            if (!bitmap.hasAlpha()) return TransparencyProfile(0L, 0L, 0L, 0L)
            val width = bitmap.width
            return scan(width, bitmap.height) { y, row -> bitmap.getPixels(row, 0, width, 0, y, width, 1) }
        }

        /**
         * Profiles a capture of [width] by [height] pixels, whose rows [readRow] reads one at a time into the array
         * it is given. At most four rows are held, whatever the height.
         */
        internal fun scan(width: Int, height: Int, readRow: (y: Int, row: IntArray) -> Unit): TransparencyProfile {
            val counter = Counter()
            val opaque = IntArray(width) { OPAQUE_PIXEL }
            var above = opaque
            var row = IntArray(width)
            var below = IntArray(width)
            val spare = IntArray(width)
            if (height > 0) readRow(0, row)
            for (y in 0 until height) {
                val next = if (y + 1 < height) below.also { readRow(y + 1, it) } else opaque
                counter.addRow(above, row, next)
                val free = if (above === opaque) spare else above
                above = row
                row = below
                below = free
            }
            return counter.profile()
        }
    }
}
