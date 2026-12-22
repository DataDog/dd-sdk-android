/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.textdetection.internal

import android.graphics.Bitmap

/**
 * Chooses contrasting backgrounds for a model without an alpha channel. Only visible pixels touching
 * transparency affect the choice, since text inside an opaque region keeps its own background.
 * Sparse colors count so a large translucent area cannot hide a thin stroke. Captures with little
 * transparency or no exposed color use [DbRegionFinder]'s default background.
 */
internal class TransparencyProfile(
    private val transparentPixels: Long,
    private val hasDark: Boolean,
    private val hasMid: Boolean,
    private val hasLight: Boolean
) {

    /** The backgrounds to read the capture over, one pass each. Null leaves the background to [DbRegionFinder]. */
    fun backgrounds(): List<Int?> {
        if (transparentPixels < MIN_TRANSPARENT_PIXELS) return AS_IS
        return when {
            hasMid || (hasDark && hasLight) -> OVER_WHITE_AND_BLACK
            hasDark -> OVER_WHITE
            hasLight -> OVER_BLACK
            else -> AS_IS
        }
    }

    // Counts the pixels of a capture one row at a time, with the rows above and below it.
    private class Counter {
        private var transparent = 0L
        private var hasDark = false
        private var hasMid = false
        private var hasLight = false

        fun addRow(above: IntArray, row: IntArray, below: IntArray) {
            for (x in row.indices) {
                val argb = row[x]
                val alpha = argb ushr ALPHA_SHIFT
                if (alpha < OPAQUE_ALPHA) transparent++
                if (alpha >= BACKGROUND_ALPHA_THRESHOLD && isExposed(above, row, below, x)) countColor(argb)
            }
        }

        fun profile(): TransparencyProfile = TransparencyProfile(transparent, hasDark, hasMid, hasLight)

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
                luma < DARK_LUMA_BELOW -> hasDark = true
                luma >= LIGHT_LUMA_FROM -> hasLight = true
                else -> hasMid = true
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
        private const val MIN_TRANSPARENT_PIXELS = 64L

        // Stronger pixels select backgrounds; the detector separately verifies that fainter pixels are masked.
        internal const val BACKGROUND_ALPHA_THRESHOLD = 32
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
            if (!bitmap.hasAlpha()) return TransparencyProfile(0L, hasDark = false, hasMid = false, hasLight = false)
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
