/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sdk.integration.sessionreplay.fidelity

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Compares a screenshot with the render of its wireframes. Wireframes are lossy by design, so
 * instead of demanding pixel equality this reports how much of the screen is visibly different
 * (per block, in CIELAB) together with an SSIM score.
 *
 * The images are read one band of blocks at a time: full-resolution pixel arrays do not fit the
 * heap of an instrumented app.
 */
internal class FidelityComparator(
    private val blockSizePx: Int,
    private val deltaEThreshold: Double = DEFAULT_DELTA_E_THRESHOLD
) {

    internal class Result(
        val mismatchedBlockRatio: Double,
        val meanDeltaE: Double,
        val ssim: Double,
        val sideBySide: Bitmap
    )

    @Suppress("LongMethod")
    fun compare(screenshot: Bitmap, render: Bitmap, region: Rect): Result {
        val width = region.width()
        val height = region.height()
        val sideBySide = Bitmap.createBitmap(
            (width * PANEL_SCALE).toInt() * PANEL_COUNT,
            (height * PANEL_SCALE).toInt(),
            Bitmap.Config.ARGB_8888
        )
        val canvas = Canvas(sideBySide)
        canvas.drawColor(Color.WHITE)
        drawPanel(canvas, screenshot, region, panelIndex = 0)
        drawPanel(canvas, render, region, panelIndex = 1)
        val overlayPaint = Paint().apply { color = Color.RED }

        val screenshotBand = IntArray(width * blockSizePx)
        val renderBand = IntArray(width * blockSizePx)
        var blockCount = 0
        var mismatchedBlockCount = 0
        var deltaESum = 0.0
        val ssim = SsimAccumulator()
        for (top in 0 until height step blockSizePx) {
            val bandHeight = minOf(blockSizePx, height - top)
            screenshot.getPixels(screenshotBand, 0, width, region.left, region.top + top, width, bandHeight)
            render.getPixels(renderBand, 0, width, region.left, region.top + top, width, bandHeight)
            ssim.addBand(screenshotBand, renderBand, width, bandHeight)

            for (left in 0 until width step blockSizePx) {
                val right = minOf(left + blockSizePx, width)
                val deltaE = deltaE(
                    meanLab(screenshotBand, width, left, right, bandHeight),
                    meanLab(renderBand, width, left, right, bandHeight)
                )
                blockCount++
                deltaESum += deltaE
                if (deltaE > deltaEThreshold) {
                    mismatchedBlockCount++
                }
                overlayPaint.alpha = (deltaE / MAX_DISPLAYED_DELTA_E * MAX_ALPHA).coerceIn(0.0, MAX_ALPHA).toInt()
                canvas.drawRect(
                    panelRect(left, top, right, top + bandHeight, panelIndex = 2, width = width),
                    overlayPaint
                )
            }
        }

        return Result(
            mismatchedBlockRatio = mismatchedBlockCount.toDouble() / blockCount,
            meanDeltaE = deltaESum / blockCount,
            ssim = ssim.mean(),
            sideBySide = sideBySide
        )
    }

    // region Internal

    private fun drawPanel(canvas: Canvas, bitmap: Bitmap, region: Rect, panelIndex: Int) {
        canvas.drawBitmap(
            bitmap,
            region,
            panelRect(0, 0, region.width(), region.height(), panelIndex, region.width()),
            null
        )
    }

    private fun panelRect(left: Int, top: Int, right: Int, bottom: Int, panelIndex: Int, width: Int): RectF {
        val panelOffset = (width * PANEL_SCALE).toInt() * panelIndex
        return RectF(
            panelOffset + left * PANEL_SCALE,
            top * PANEL_SCALE,
            panelOffset + right * PANEL_SCALE,
            bottom * PANEL_SCALE
        )
    }

    private fun meanLab(band: IntArray, stride: Int, left: Int, right: Int, bandHeight: Int): DoubleArray {
        var red = 0L
        var green = 0L
        var blue = 0L
        for (y in 0 until bandHeight) {
            for (x in left until right) {
                val pixel = band[y * stride + x]
                red += Color.red(pixel)
                green += Color.green(pixel)
                blue += Color.blue(pixel)
            }
        }
        val count = (right - left) * bandHeight
        return toLab(red.toDouble() / count, green.toDouble() / count, blue.toDouble() / count)
    }

    private fun deltaE(first: DoubleArray, second: DoubleArray): Double {
        return sqrt((first[0] - second[0]).pow(2) + (first[1] - second[1]).pow(2) + (first[2] - second[2]).pow(2))
    }

    @Suppress("MagicNumber")
    private fun toLab(red: Double, green: Double, blue: Double): DoubleArray {
        fun linear(channel: Double): Double {
            val normalized = channel / 255.0
            return if (normalized <= 0.04045) normalized / 12.92 else ((normalized + 0.055) / 1.055).pow(2.4)
        }

        fun pivot(value: Double): Double {
            return if (value > 0.008856) Math.cbrt(value) else 7.787 * value + 16.0 / 116.0
        }

        val r = linear(red)
        val g = linear(green)
        val b = linear(blue)
        val x = pivot((0.4124564 * r + 0.3575761 * g + 0.1804375 * b) / 0.95047)
        val y = pivot(0.2126729 * r + 0.7151522 * g + 0.0721750 * b)
        val z = pivot((0.0193339 * r + 0.1191920 * g + 0.9503041 * b) / 1.08883)
        return doubleArrayOf(116.0 * y - 16.0, 500.0 * (x - y), 200.0 * (y - z))
    }

    /**
     * Mean SSIM over non-overlapping 8x8 windows, accumulated band by band.
     */
    private class SsimAccumulator {
        private var sum = 0.0
        private var windowCount = 0

        @Suppress("MagicNumber", "NestedBlockDepth")
        fun addBand(first: IntArray, second: IntArray, width: Int, bandHeight: Int) {
            val windowArea = (WINDOW * WINDOW).toDouble()
            for (top in 0..bandHeight - WINDOW step WINDOW) {
                for (left in 0..width - WINDOW step WINDOW) {
                    var sumFirst = 0.0
                    var sumSecond = 0.0
                    var sumFirstSquared = 0.0
                    var sumSecondSquared = 0.0
                    var sumProduct = 0.0
                    for (y in top until top + WINDOW) {
                        for (x in left until left + WINDOW) {
                            val a = luma(first[y * width + x])
                            val b = luma(second[y * width + x])
                            sumFirst += a
                            sumSecond += b
                            sumFirstSquared += a * a
                            sumSecondSquared += b * b
                            sumProduct += a * b
                        }
                    }
                    val meanFirst = sumFirst / windowArea
                    val meanSecond = sumSecond / windowArea
                    val varianceFirst = sumFirstSquared / windowArea - meanFirst * meanFirst
                    val varianceSecond = sumSecondSquared / windowArea - meanSecond * meanSecond
                    val covariance = sumProduct / windowArea - meanFirst * meanSecond
                    sum += ((2 * meanFirst * meanSecond + C1) * (2 * covariance + C2)) /
                        ((meanFirst * meanFirst + meanSecond * meanSecond + C1) * (varianceFirst + varianceSecond + C2))
                    windowCount++
                }
            }
        }

        fun mean(): Double = if (windowCount == 0) 1.0 else sum / windowCount

        @Suppress("MagicNumber")
        private fun luma(pixel: Int): Double {
            return 0.299 * Color.red(pixel) + 0.587 * Color.green(pixel) + 0.114 * Color.blue(pixel)
        }

        private companion object {
            const val WINDOW = 8
            val C1 = (0.01 * 255.0).pow(2)
            val C2 = (0.03 * 255.0).pow(2)
        }
    }

    // endregion

    companion object {
        const val DEFAULT_DELTA_E_THRESHOLD = 10.0
        private const val MAX_DISPLAYED_DELTA_E = 50.0
        private const val MAX_ALPHA = 255.0
        private const val PANEL_COUNT = 3
        private const val PANEL_SCALE = 0.5f
    }
}
