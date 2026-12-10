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
 * Finds the regions of a bitmap that show text, whatever the script, with a Differentiable Binarization network:
 * the network gives each pixel of a [TILE_W] x [TILE_H] tile a probability of being text, and the connected groups
 * of likely pixels become boxes, grown a little as the network was trained to expect. A bitmap is covered by
 * overlapping tiles, so any size is read at the size it has.
 *
 * Pixels that are not opaque are composited over the background that the caller gives, so that text without a
 * background of its own contrasts with what it is drawn on. What a tile reaches beyond the bitmap is the opposite
 * color, black for a white background and white for a black one, so that a small bitmap stands out from it. Without
 * a background, the opaque pixels of the bitmap decide: white when they are dark and black when they are light, for
 * its transparent pixels and for what is beyond it. Holds buffers for one tile, so it serves one detection at a
 * time, and none of what it reads from the bitmap leaves it but the boxes.
 */
internal class DbRegionFinder(private val inference: TileInference) {

    private val input = directBuffer(FLOAT_BYTES * CHANNELS * TILE_W * TILE_H)
    private val inputFloats: FloatBuffer = input.asFloatBuffer()
    private val output = directBuffer(FLOAT_BYTES * TILE_W * TILE_H)
    private val probabilities = FloatArray(TILE_W * TILE_H)
    private val pixels = IntArray(TILE_W * TILE_H)
    private val visited = BooleanArray(TILE_W * TILE_H)
    private val queue = IntArray(TILE_W * TILE_H)
    private val component = Component()

    /**
     * The text regions of [bitmap] with its transparent pixels over [background], an opaque color, or the one that
     * the bitmap itself calls for when it is null, or null when [shouldStop] asked for the work to end between two
     * tiles. With [inverted] the network is shown the colors inverted, which it reads as dark text on a light
     * background when the bitmap shows light text on a dark one.
     */
    fun find(bitmap: Bitmap, background: Int?, inverted: Boolean, shouldStop: () -> Boolean): List<Rect>? =
        findBoxes(bitmap, background, inverted, shouldStop)?.map { Rect(it.left, it.top, it.right, it.bottom) }

    internal fun findBoxes(bitmap: Bitmap, background: Int?, inverted: Boolean, shouldStop: () -> Boolean): List<Box>? {
        val reading = readingOf(bitmap, background, inverted)
        val regions = ArrayList<Box>()
        for (top in tileStarts(bitmap.height, TILE_H, STEP_Y)) {
            for (left in tileStarts(bitmap.width, TILE_W, STEP_X)) {
                if (shouldStop()) return null
                fillInput(bitmap, left, top, reading)
                readProbabilities()
                collectRegions(left, top, bitmap.width, bitmap.height, regions)
            }
        }
        return regions
    }

    fun close() {
        inference.close()
    }

    // What a tile does not cover of the bitmap is the pad.
    @Suppress("UnsafeThirdPartyFunctionCall") // The tile lies inside the bitmap.
    private fun fillInput(bitmap: Bitmap, left: Int, top: Int, reading: Reading) {
        val width = minOf(TILE_W, bitmap.width - left)
        val height = minOf(TILE_H, bitmap.height - top)
        bitmap.getPixels(pixels, 0, TILE_W, left, top, width, height)
        val pad = reading.pad
        val outside = OPAQUE_BLACK or (pad shl RED_SHIFT) or (pad shl GREEN_SHIFT) or pad
        var offset = 0
        for (y in 0 until TILE_H) {
            for (x in 0 until TILE_W) {
                putPixel(offset, if (x < width && y < height) pixels[y * TILE_W + x] else outside, reading)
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
        inputFloats.put(offset, normalized(shown(red, alpha, reading), MEAN_R, STD_R))
        inputFloats.put(offset + 1, normalized(shown(green, alpha, reading), MEAN_G, STD_G))
        inputFloats.put(offset + 2, normalized(shown(blue, alpha, reading), MEAN_B, STD_B))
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

    private fun collectRegions(tileLeft: Int, tileTop: Int, width: Int, height: Int, regions: MutableList<Box>) {
        visited.fill(false)
        for (start in probabilities.indices) {
            if (visited[start] || probabilities[start] <= BINARY_THRESHOLD) continue
            explore(start)
            component.toBox(tileLeft, tileTop, width, height)?.let { regions.add(it) }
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
        fun toBox(tileLeft: Int, tileTop: Int, width: Int, height: Int): Box? {
            val boxWidth = maxX - minX + 1
            val boxHeight = maxY - minY + 1
            if (minOf(boxWidth, boxHeight) < MIN_BOX_SIDE || sum / count < SCORE_THRESHOLD) return null
            val growth = boxWidth * boxHeight * UNCLIP_RATIO / (2f * (boxWidth + boxHeight))
            val left = (tileLeft + floor(minX - growth).toInt()).coerceIn(0, width)
            val top = (tileTop + floor(minY - growth).toInt()).coerceIn(0, height)
            val right = (tileLeft + ceil(maxX + 1 + growth).toInt()).coerceIn(0, width)
            val bottom = (tileTop + ceil(maxY + 1 + growth).toInt()).coerceIn(0, height)
            return if (left < right && top < bottom) Box(left, top, right, bottom) else null
        }
    }

    // How one detection reads a bitmap: the gray that its transparent pixels are composited over, the gray that a tile
    // is filled with beyond it, and whether the network is shown the colors inverted.
    private class Reading(val background: Int, val pad: Int, val inverted: Boolean)

    /** A region of the bitmap, in its pixels. */
    internal data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int)

    internal companion object {
        private const val STEP_X = 256
        private const val STEP_Y = 96
        private const val MIN_BOX_SIDE = 3
        private const val BINARY_THRESHOLD = 0.3f
        private const val SCORE_THRESHOLD = 0.5
        private const val UNCLIP_RATIO = 2.0f
        private const val MEAN_R = 0.485f
        private const val MEAN_G = 0.456f
        private const val MEAN_B = 0.406f
        private const val STD_R = 0.229f
        private const val STD_G = 0.224f
        private const val STD_B = 0.225f
        private const val ALPHA_SHIFT = 24
        private const val RED_SHIFT = 16
        private const val GREEN_SHIFT = 8
        private const val CHANNEL_MASK = 0xFF
        private const val OPAQUE_BLACK = 0xFF shl ALPHA_SHIFT
        private const val MAX_CHANNEL = 255f
        private const val SAMPLES = 24
        private const val OPAQUE_ALPHA = 128
        private const val DARK_LUMA = 128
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

        // The pad is the opposite of the background, or, without one, the background that the bitmap calls for.
        private fun readingOf(bitmap: Bitmap, background: Int?, inverted: Boolean): Reading {
            if (background == null) {
                val gray = backgroundOf(bitmap)
                return Reading(background = gray, pad = gray, inverted = inverted)
            }
            val gray = background and CHANNEL_MASK
            return Reading(background = gray, pad = CHANNEL_MASK - gray, inverted = inverted)
        }

        // White when the opaque pixels that a sample of the bitmap finds are dark, or there are none, black otherwise.
        @Suppress("UnsafeThirdPartyFunctionCall") // The samples lie inside the bitmap.
        fun backgroundOf(bitmap: Bitmap): Int {
            val stepX = maxOf(1, bitmap.width / SAMPLES)
            val stepY = maxOf(1, bitmap.height / SAMPLES)
            var sum = 0L
            var count = 0
            for (y in 0 until bitmap.height step stepY) {
                for (x in 0 until bitmap.width step stepX) {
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
