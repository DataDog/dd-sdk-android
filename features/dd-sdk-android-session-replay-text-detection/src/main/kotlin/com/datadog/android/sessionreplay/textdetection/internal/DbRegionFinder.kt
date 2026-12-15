/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.textdetection.internal

import android.graphics.Bitmap
import android.graphics.Rect
import java.nio.FloatBuffer
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Converts the model's connected text regions to bounding boxes using the growth it was trained for.
 * Overlapping tiles preserve the bitmap's original scale. Reused tile buffers limit a finder to one
 * detection at a time. Transparent captures can reserve a border so glyphs touching their edges
 * have room in the model input.
 */
internal class DbRegionFinder(private val inference: TileInference) : AutoCloseable {

    private val input = directBuffer(FLOAT_BYTES * CHANNELS * TILE_W * TILE_H)
    private val inputFloats: FloatBuffer = input.asFloatBuffer()
    private val output = directBuffer(FLOAT_BYTES * TILE_W * TILE_H)
    private val probabilities = FloatArray(TILE_W * TILE_H)
    private val pixels = IntArray(TILE_W * TILE_H)
    private val visited = BooleanArray(TILE_W * TILE_H)
    private val queue = IntArray(TILE_W * TILE_H)
    private val component = Component()

    /**
     * Composites transparent pixels over [background] or a color chosen from the bitmap.
     * [inverted] helps the model read light text on dark backgrounds.
     * Returns [FindResult.Cancelled] if [shouldStop] ends the pass.
     */
    fun findBoxes(
        bitmap: Bitmap,
        background: BackgroundPass,
        inverted: Boolean,
        padEdges: Boolean = false,
        shouldStop: () -> Boolean
    ): FindResult {
        val reading = readingOf(bitmap, background.color, inverted)
        val padding = if (padEdges) EDGE_PADDING_PX else 0
        val regions = ArrayList<Rect>()
        val horizontalStarts = tileStarts(bitmap.width + 2 * padding, TILE_W, STEP_X)
        val verticalStarts = tileStarts(bitmap.height + 2 * padding, TILE_H, STEP_Y)
        for (y in verticalStarts) {
            val top = y - padding
            for (x in horizontalStarts) {
                if (shouldStop()) return FindResult.Cancelled
                val left = x - padding
                // Padding can affect recognition at the edge, so only fully contained tiles may skip a reading.
                val fullTile = left >= 0 && top >= 0 && left + TILE_W <= bitmap.width && top + TILE_H <= bitmap.height
                if (!fullTile || background.readsTile(left, top)) {
                    fillInput(bitmap, left, top, padding, reading)
                    readProbabilities()
                    collectRegions(left, top, bitmap.width, bitmap.height, regions)
                }
            }
        }
        return FindResult.Completed(regions)
    }

    /** Whether masking one of [regions] leaves only a flat background, with no visible detail left to find. */
    fun hasUniformRemainder(bitmap: Bitmap, regions: List<Rect>): Boolean {
        val largest = regions.maxByOrNull { (it.right - it.left) * (it.bottom - it.top) } ?: return false
        val width = bitmap.width
        val height = bitmap.height
        val spansWidth = largest.left <= 0 && largest.right >= width
        return when {
            spansWidth && largest.top <= 0 && largest.bottom >= height -> true
            width > TILE_W || height > TILE_H -> false
            else -> hasUniformPixelsOutside(bitmap, largest, pixels)
        }
    }

    /** Faint pixels can remain visible to the host even when they are too weak for the model to recognize. */
    fun areFaintPixelsMasked(bitmap: Bitmap, regions: List<Rect>, shouldStop: () -> Boolean): Boolean {
        for (top in 0 until bitmap.height step TILE_H) {
            for (left in 0 until bitmap.width step TILE_W) {
                if (shouldStop() || !areFaintTilePixelsMasked(bitmap, left, top, regions, shouldStop, pixels)) {
                    return false
                }
            }
        }
        return true
    }

    override fun close() {
        inference.close()
    }

    // Read into the same tile coordinates used by the model, leaving room for the border without a second bitmap.
    @Suppress("UnsafeThirdPartyFunctionCall") // Only read the intersection of the tile and the bitmap.
    private fun fillInput(bitmap: Bitmap, left: Int, top: Int, padding: Int, reading: Reading) {
        val inputLeft = maxOf(0, -left)
        val inputTop = maxOf(0, -top)
        val inputRight = minOf(TILE_W, bitmap.width - left)
        val inputBottom = minOf(TILE_H, bitmap.height - top)
        bitmap.getPixels(
            pixels,
            inputTop * TILE_W + inputLeft,
            TILE_W,
            left + inputLeft,
            top + inputTop,
            inputRight - inputLeft,
            inputBottom - inputTop
        )

        val paddedRight = bitmap.width + padding - left
        val paddedBottom = bitmap.height + padding - top
        val pad = reading.pad
        val outside = OPAQUE_BLACK or (pad shl RED_SHIFT) or (pad shl GREEN_SHIFT) or pad
        var offset = 0
        for (y in 0 until TILE_H) {
            val sourceRow = y in inputTop until inputBottom
            for (x in 0 until TILE_W) {
                val pixel = when {
                    sourceRow && x in inputLeft until inputRight -> pixels[y * TILE_W + x]
                    y < paddedBottom && x < paddedRight -> TRANSPARENT_BORDER_PIXEL
                    else -> outside
                }
                putPixel(offset, pixel, reading)
                offset += CHANNELS
            }
        }
    }

    @Suppress("UnsafeThirdPartyFunctionCall") // The offsets lie inside the input buffer.
    private fun putPixel(offset: Int, pixel: Int, reading: Reading) {
        val alpha = (pixel ushr ALPHA_SHIFT) / MAX_CHANNEL
        val red = (pixel shr RED_SHIFT) and CHANNEL_MASK
        val green = (pixel shr GREEN_SHIFT) and CHANNEL_MASK
        val blue = pixel and CHANNEL_MASK
        inputFloats.put(offset, normalized(shown(blue, alpha, reading), MEAN_B, STD_B))
        inputFloats.put(offset + 1, normalized(shown(green, alpha, reading), MEAN_G, STD_G))
        inputFloats.put(offset + 2, normalized(shown(red, alpha, reading), MEAN_R, STD_R))
    }

    // A channel over the background by its alpha, inverted when asked: what the network is shown of it.
    private fun shown(channel: Int, alpha: Float, reading: Reading): Float {
        val value = channel * alpha + reading.background * (1f - alpha)
        return if (reading.inverted) MAX_CHANNEL - value else value
    }

    // As the network expects it: scaled to 0..1, then standardized.
    private fun normalized(value: Float, mean: Float, std: Float): Float = (value / MAX_CHANNEL - mean) / std

    @Suppress("UnsafeThirdPartyFunctionCall") // The output buffer holds exactly the probabilities of a tile.
    private fun readProbabilities() {
        input.rewind()
        output.rewind()
        inference.run(input, output)
        output.rewind()
        output.asFloatBuffer().get(probabilities)
    }

    private fun collectRegions(tileLeft: Int, tileTop: Int, width: Int, height: Int, regions: ArrayList<Rect>) {
        visited.fill(false)
        for (start in probabilities.indices) {
            if (visited[start] || probabilities[start] <= BINARY_THRESHOLD) continue
            explore(start)
            component.toRect(tileLeft, tileTop, width, height)?.let { regions.add(it) }
        }
    }

    // Breadth first over the 8 neighbours that are likely text: the group of pixels that start belongs to.
    private fun explore(start: Int) {
        component.reset()
        var head = 0
        var tail = 0
        queue[tail++] = start
        visited[start] = true
        while (head < tail) {
            val index = queue[head++]
            val x = index % TILE_W
            val y = index / TILE_W
            component.add(x, y, probabilities[index])
            tail = enqueueNeighbours(x, y, tail)
        }
    }

    private fun enqueueNeighbours(x: Int, y: Int, start: Int): Int {
        var tail = start
        for (ny in (y - 1).coerceAtLeast(0)..(y + 1).coerceAtMost(TILE_H - 1)) {
            for (nx in (x - 1).coerceAtLeast(0)..(x + 1).coerceAtMost(TILE_W - 1)) {
                val neighbour = ny * TILE_W + nx
                if (!visited[neighbour] && probabilities[neighbour] > BINARY_THRESHOLD) {
                    visited[neighbour] = true
                    queue[tail++] = neighbour
                }
            }
        }
        return tail
    }

    // The extent of the group of pixels that is being explored, and how likely they are text on average.
    private class Component {
        private var minX = 0
        private var minY = 0
        private var maxX = 0
        private var maxY = 0
        private var count = 0
        private var sum = 0.0

        fun reset() {
            minX = TILE_W
            minY = TILE_H
            maxX = -1
            maxY = -1
            count = 0
            sum = 0.0
        }

        fun add(x: Int, y: Int, probability: Float) {
            minX = minOf(minX, x)
            minY = minOf(minY, y)
            maxX = maxOf(maxX, x)
            maxY = maxOf(maxY, y)
            count++
            sum += probability
        }

        // Too thin or too unlikely a group is not text. The box is grown by the distance that the network was
        // trained with, in the coordinates of the bitmap, and kept inside it.
        fun toRect(tileLeft: Int, tileTop: Int, width: Int, height: Int): Rect? {
            val boxWidth = maxX - minX + 1
            val boxHeight = maxY - minY + 1
            if (minOf(boxWidth, boxHeight) < MIN_BOX_SIDE || sum / count < SCORE_THRESHOLD) return null
            val growth = boxWidth * boxHeight * UNCLIP_RATIO / (2f * (boxWidth + boxHeight))
            val left = (tileLeft + floor(minX - growth).toInt()).coerceIn(0, width)
            val top = (tileTop + floor(minY - growth).toInt()).coerceIn(0, height)
            val right = (tileLeft + ceil(maxX + 1 + growth).toInt()).coerceIn(0, width)
            val bottom = (tileTop + ceil(maxY + 1 + growth).toInt()).coerceIn(0, height)
            return if (left < right && top < bottom) Rect(left, top, right, bottom) else null
        }
    }

    private class Reading(val background: Int, val pad: Int, val inverted: Boolean)

    internal sealed interface FindResult {
        class Completed(val regions: List<Rect>) : FindResult

        object Cancelled : FindResult
    }

    internal companion object {
        // How far apart the tiles start. Their size is the network's, in TileInference.
        private const val STEP_X = 256
        private const val STEP_Y = 96

        private const val EDGE_PADDING_PX = 4
        private const val TRANSPARENT_BORDER_PIXEL = 0

        // A group of likely pixels thinner than this is a speck, not text.
        private const val MIN_BOX_SIDE = 3

        // The usual settings of the post-processing of Differentiable Binarization, which the network is read with:
        // where a pixel counts as text, how likely a group must be on average, and how far a box is grown.
        private const val BINARY_THRESHOLD = 0.3f
        private const val SCORE_THRESHOLD = 0.5
        private const val UNCLIP_RATIO = 2.0f

        // The ImageNet mean and standard deviation of each channel, which PP-OCRv3 standardizes its input by. The
        // network is fed blue, green, red, as PaddleOCR feeds it, so the first constants are those of blue.
        private const val MEAN_B = 0.485f
        private const val MEAN_G = 0.456f
        private const val MEAN_R = 0.406f
        private const val STD_B = 0.229f
        private const val STD_G = 0.224f
        private const val STD_R = 0.225f

        // The packing of android.graphics.Color, written out: the unit tests run against a stubbed android.jar, where
        // its functions return zero.
        private const val RED_SHIFT = 16
        private const val GREEN_SHIFT = 8
        private const val CHANNEL_MASK = 0xFF
        private const val OPAQUE_BLACK = 0xFF shl ALPHA_SHIFT
        private const val MAX_CHANNEL = 255f

        private const val SAMPLES = 24
        private const val OPAQUE_ALPHA = 128
        private const val DARK_LUMA = 128

        // The BT.601 weights of luma, in thousandths.
        private const val LUMA_RED = 299
        private const val LUMA_GREEN = 587
        private const val LUMA_BLUE = 114
        private const val LUMA_SCALE = 1000

        // Where the tiles of a side of [size] pixels start: [step] apart, and the last one against the end.
        fun tileStarts(size: Int, tile: Int, step: Int): List<Int> {
            if (size <= tile) return listOf(0)
            val count = (size - tile + step - 1) / step + 1
            return (0 until count).map { minOf(it * step, size - tile) }.distinct()
        }

        // Pad explicit backgrounds with the opposite color so small captures retain a visible edge.
        private fun readingOf(bitmap: Bitmap, background: Int?, inverted: Boolean): Reading {
            if (background == null) {
                val gray = backgroundOf(bitmap)
                return Reading(background = gray, pad = gray, inverted = inverted)
            }
            val gray = background and CHANNEL_MASK
            return Reading(background = gray, pad = CHANNEL_MASK - gray, inverted = inverted)
        }

        // White when the opaque pixels that a sample of the bitmap finds are dark, or there are none, black otherwise.
        fun backgroundOf(bitmap: Bitmap): Int {
            val stepX = maxOf(1, bitmap.width / SAMPLES)
            val stepY = maxOf(1, bitmap.height / SAMPLES)
            var sum = 0L
            var count = 0
            for (y in 0 until bitmap.height step stepY) {
                for (x in 0 until bitmap.width step stepX) {
                    @Suppress("UnsafeThirdPartyFunctionCall") // The samples lie inside the bitmap.
                    val pixel = bitmap.getPixel(x, y)
                    if ((pixel ushr ALPHA_SHIFT) >= OPAQUE_ALPHA) {
                        sum += luma(pixel)
                        count++
                    }
                }
            }
            return if (count == 0 || sum / count < DARK_LUMA) CHANNEL_MASK else 0
        }

        private fun luma(pixel: Int): Int = (
            ((pixel shr RED_SHIFT) and CHANNEL_MASK) * LUMA_RED +
                ((pixel shr GREEN_SHIFT) and CHANNEL_MASK) * LUMA_GREEN +
                (pixel and CHANNEL_MASK) * LUMA_BLUE
            ) / LUMA_SCALE
    }
}

private const val ALPHA_SHIFT = 24

private fun hasUniformPixelsOutside(bitmap: Bitmap, mask: Rect, pixels: IntArray): Boolean {
    val width = bitmap.width
    val height = bitmap.height
    @Suppress("UnsafeThirdPartyFunctionCall") // The bounds and stride fit the bitmap and the reused tile buffer.
    bitmap.getPixels(pixels, 0, TILE_W, 0, 0, width, height)
    var background = 0
    var hasBackground = false
    for (y in 0 until height) {
        val maskedRow = y >= mask.top && y < mask.bottom
        for (x in 0 until width) {
            if (maskedRow && x >= mask.left && x < mask.right) continue
            val pixel = pixels[y * TILE_W + x]
            val visible = if (pixel ushr ALPHA_SHIFT == 0) 0 else pixel
            if (!hasBackground) {
                background = visible
                hasBackground = true
            } else if (visible != background) {
                return false
            }
        }
    }
    return true
}

private fun areFaintTilePixelsMasked(
    bitmap: Bitmap,
    left: Int,
    top: Int,
    regions: List<Rect>,
    shouldStop: () -> Boolean,
    pixels: IntArray
): Boolean {
    val width = minOf(TILE_W, bitmap.width - left)
    val height = minOf(TILE_H, bitmap.height - top)
    @Suppress("UnsafeThirdPartyFunctionCall") // This tile fits the bitmap and the reused pixel buffer.
    bitmap.getPixels(pixels, 0, TILE_W, left, top, width, height)
    for (y in 0 until height) {
        for (x in 0 until width) {
            val alpha = pixels[y * TILE_W + x] ushr ALPHA_SHIFT
            val masked = alpha !in 1 until TransparencyProfile.BACKGROUND_ALPHA_THRESHOLD ||
                regions.coversPixel(left + x, top + y)
            if ((x == 0 && shouldStop()) || !masked) return false
        }
    }
    return true
}

// Called for each faint pixel; indexing avoids an iterator allocation for each lookup.
private fun List<Rect>.coversPixel(x: Int, y: Int): Boolean {
    for (index in indices) {
        val region = this[index]
        if (x in region.left until region.right && y in region.top until region.bottom) return true
    }
    return false
}
