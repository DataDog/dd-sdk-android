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
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Compares a screenshot with the render of its wireframes, block by block. Wireframes are lossy by
 * design, so instead of demanding pixel equality this measures how far each block is from the
 * screen (in CIELAB) and, for the blocks that visibly differ, classifies why (see [ErrorClass]).
 *
 * Images are read one band of blocks at a time: full-resolution pixel arrays do not fit the heap
 * of an instrumented app.
 */
internal class FidelityComparator(
    private val blockSizePx: Int,
    private val deltaEThreshold: Double = DEFAULT_DELTA_E_THRESHOLD,
    private val offsetSearchRadiusPx: Int = blockSizePx
) {

    /**
     * Why a block of the render differs from the screen.
     */
    internal enum class ErrorClass(val color: Int, val description: String) {
        MISSING(Color.RED, "the screen has detail where the render is flat"),
        GHOST(Color.BLUE, "the render has detail where the screen is flat"),
        OFFSET(Color.rgb(OFFSET_RED, OFFSET_GREEN, 0), "the render matches the screen once shifted"),
        COLOR(Color.MAGENTA, "both are flat but the colors differ"),
        TEXT(Color.rgb(TEXT_RED, TEXT_GREEN, 0), "detail differs inside a text wireframe"),
        STRUCTURE(Color.DKGRAY, "detail differs and no shift explains it")
    }

    /**
     * One block of the compared region. [rect] is in screenshot coordinates. When [errorClass] is
     * [ErrorClass.OFFSET], [offsetXPx] and [offsetYPx] say where the render's content sits relative
     * to the screen's (positive is right and down).
     */
    internal class Cell(
        val rect: Rect,
        val deltaE: Double,
        val isUnstable: Boolean,
        val errorClass: ErrorClass?,
        val offsetXPx: Int,
        val offsetYPx: Int,
        val isCovered: Boolean
    )

    internal class Result(
        val cells: List<Cell>,
        val mismatchedBlockRatio: Double,
        val meanDeltaE: Double,
        val unstableBlockRatio: Double,
        val classCounts: Map<ErrorClass, Int>,
        val uncoveredMissingCount: Int,
        val ssim: Double,
        val sideBySide: Bitmap
    )

    private class BlockStats(val lab: DoubleArray, val lumaStdDev: Double)

    private class Shift(val dx: Int, val dy: Int, val sad: Double, val baselineSad: Double)

    /**
     * Marks the blocks whose pixels differ between two screenshots of the same screen taken apart
     * in time (blinking carets, ripples, progress indicators, ...). They cannot be compared with a
     * still render, so they are left out of the scores.
     */
    fun unstableBlocks(first: Bitmap, second: Bitmap, region: Rect): BooleanArray {
        val width = region.width()
        val height = region.height()
        val columns = columnCount(width)
        val rows = rowCount(height)
        val unstable = BooleanArray(columns * rows)
        val firstBand = IntArray(width * blockSizePx)
        val secondBand = IntArray(width * blockSizePx)
        for (row in 0 until rows) {
            val top = row * blockSizePx
            val bandHeight = minOf(blockSizePx, height - top)
            first.getPixels(firstBand, 0, width, region.left, region.top + top, width, bandHeight)
            second.getPixels(secondBand, 0, width, region.left, region.top + top, width, bandHeight)
            for (column in 0 until columns) {
                val left = column * blockSizePx
                val right = minOf(left + blockSizePx, width)
                var changedPixels = 0
                for (y in 0 until bandHeight) {
                    for (x in left until right) {
                        if (isChanged(firstBand[y * width + x], secondBand[y * width + x])) {
                            changedPixels++
                        }
                    }
                }
                unstable[row * columns + column] = changedPixels >= UNSTABLE_MIN_CHANGED_PIXELS
            }
        }
        return unstable
    }

    /**
     * @param unstable the blocks to leave out, from [unstableBlocks]
     * @param textRects the visible bounds of text wireframes, in screenshot coordinates
     * @param coverRects the visible bounds of the wireframes that are not the page background
     */
    @Suppress("LongMethod", "LongParameterList")
    fun compare(
        screenshot: Bitmap,
        render: Bitmap,
        region: Rect,
        unstable: BooleanArray,
        textRects: List<RectF>,
        coverRects: List<RectF>
    ): Result {
        val width = region.width()
        val height = region.height()
        val columns = columnCount(width)
        val rows = rowCount(height)
        check(unstable.size == columns * rows) { "Unstable mask does not match the compared region" }

        val deltaEs = DoubleArray(columns * rows)
        val screenshotFlat = BooleanArray(columns * rows)
        val renderFlat = BooleanArray(columns * rows)
        val ssim = SsimAccumulator(blockSizePx)
        val comparedWidth = minOf(width, columns * blockSizePx)
        val screenshotBand = IntArray(width * blockSizePx)
        val renderBand = IntArray(width * blockSizePx)
        for (row in 0 until rows) {
            val top = row * blockSizePx
            val bandHeight = minOf(blockSizePx, height - top)
            screenshot.getPixels(screenshotBand, 0, width, region.left, region.top + top, width, bandHeight)
            render.getPixels(renderBand, 0, width, region.left, region.top + top, width, bandHeight)
            ssim.addBand(screenshotBand, renderBand, width, bandHeight, comparedWidth) { column ->
                unstable[row * columns + column]
            }
            for (column in 0 until columns) {
                val left = column * blockSizePx
                val right = minOf(left + blockSizePx, width)
                val screenshotStats = blockStats(screenshotBand, width, left, right, bandHeight)
                val renderStats = blockStats(renderBand, width, left, right, bandHeight)
                val index = row * columns + column
                deltaEs[index] = deltaE(screenshotStats.lab, renderStats.lab)
                screenshotFlat[index] = screenshotStats.lumaStdDev < FLAT_LUMA_STD_DEV
                renderFlat[index] = renderStats.lumaStdDev < FLAT_LUMA_STD_DEV
            }
        }

        val cells = ArrayList<Cell>(columns * rows)
        val classCounts = ErrorClass.entries.associateWith { 0 }.toMutableMap()
        var uncoveredMissingCount = 0
        var stableCount = 0
        var mismatchedCount = 0
        var deltaESum = 0.0
        var unstableCount = 0
        for (row in 0 until rows) {
            for (column in 0 until columns) {
                val index = row * columns + column
                val rect = Rect(
                    region.left + column * blockSizePx,
                    region.top + row * blockSizePx,
                    minOf(region.left + (column + 1) * blockSizePx, region.right),
                    minOf(region.top + (row + 1) * blockSizePx, region.bottom)
                )
                val isCovered = coverRects.any { it.contains(rect.exactCenterX(), rect.exactCenterY()) }
                if (unstable[index]) {
                    unstableCount++
                    cells.add(
                        Cell(
                            rect = rect,
                            deltaE = deltaEs[index],
                            isUnstable = true,
                            errorClass = null,
                            offsetXPx = 0,
                            offsetYPx = 0,
                            isCovered = isCovered
                        )
                    )
                    continue
                }
                stableCount++
                deltaESum += deltaEs[index]
                if (deltaEs[index] <= deltaEThreshold) {
                    cells.add(
                        Cell(
                            rect = rect,
                            deltaE = deltaEs[index],
                            isUnstable = false,
                            errorClass = null,
                            offsetXPx = 0,
                            offsetYPx = 0,
                            isCovered = isCovered
                        )
                    )
                    continue
                }
                mismatchedCount++
                val shift = when {
                    screenshotFlat[index] && renderFlat[index] -> null
                    // the render's content is in a neighbouring block, so look for it there
                    screenshotFlat[index] -> bestShift(reference = render, candidate = screenshot, rect, direction = -1)
                    else -> bestShift(reference = screenshot, candidate = render, rect, direction = 1)
                }
                val errorClass = classify(
                    isScreenshotFlat = screenshotFlat[index],
                    isRenderFlat = renderFlat[index],
                    shift = shift,
                    isInText = textRects.any { it.contains(rect.exactCenterX(), rect.exactCenterY()) }
                )
                classCounts[errorClass] = classCounts.getValue(errorClass) + 1
                if (errorClass == ErrorClass.MISSING && !isCovered) {
                    uncoveredMissingCount++
                }
                val isOffset = errorClass == ErrorClass.OFFSET
                cells.add(
                    Cell(
                        rect = rect,
                        deltaE = deltaEs[index],
                        isUnstable = false,
                        errorClass = errorClass,
                        offsetXPx = if (isOffset) checkNotNull(shift).dx else 0,
                        offsetYPx = if (isOffset) checkNotNull(shift).dy else 0,
                        isCovered = isCovered
                    )
                )
            }
        }

        return Result(
            cells = cells,
            mismatchedBlockRatio = if (stableCount == 0) 0.0 else mismatchedCount.toDouble() / stableCount,
            meanDeltaE = if (stableCount == 0) 0.0 else deltaESum / stableCount,
            unstableBlockRatio = unstableCount.toDouble() / cells.size,
            classCounts = classCounts,
            uncoveredMissingCount = uncoveredMissingCount,
            ssim = ssim.mean(),
            sideBySide = sideBySide(screenshot, render, region, cells)
        )
    }

    // region Internal

    // Wireframes are in whole dp, so the last few pixels of the screen cannot be matched: a leftover
    // strip narrower than half a block is not compared.
    private fun columnCount(width: Int) = (width + blockSizePx / 2) / blockSizePx

    private fun rowCount(height: Int) = (height + blockSizePx / 2) / blockSizePx

    private fun isChanged(first: Int, second: Int): Boolean {
        return maxOf(
            abs(Color.red(first) - Color.red(second)),
            abs(Color.green(first) - Color.green(second)),
            abs(Color.blue(first) - Color.blue(second))
        ) > UNSTABLE_CHANNEL_DIFF
    }

    private fun classify(
        isScreenshotFlat: Boolean,
        isRenderFlat: Boolean,
        shift: Shift?,
        isInText: Boolean
    ): ErrorClass {
        return when {
            isScreenshotFlat && isRenderFlat -> ErrorClass.COLOR
            shift != null && isExplainedByShift(shift) -> ErrorClass.OFFSET
            isRenderFlat -> ErrorClass.MISSING
            isScreenshotFlat -> ErrorClass.GHOST
            isInText -> ErrorClass.TEXT
            else -> ErrorClass.STRUCTURE
        }
    }

    private fun isExplainedByShift(shift: Shift): Boolean {
        return (shift.dx != 0 || shift.dy != 0) &&
            shift.sad <= shift.baselineSad * OFFSET_MAX_SAD_RATIO &&
            shift.sad < OFFSET_MAX_SAD
    }

    /**
     * Finds where, within the search radius, [candidate] shows what [reference] shows in [rect].
     * The result is expressed as the displacement of the render's content relative to the screen's:
     * [direction] is 1 when [candidate] is the render and -1 when it is the screenshot. When several
     * displacements fit equally well (a line has no defined position along itself) the smallest wins.
     * The search is coarse first, on every other pixel, then refined.
     */
    private fun bestShift(reference: Bitmap, candidate: Bitmap, rect: Rect, direction: Int): Shift? {
        val window = Rect(
            rect.left - offsetSearchRadiusPx,
            rect.top - offsetSearchRadiusPx,
            rect.right + offsetSearchRadiusPx,
            rect.bottom + offsetSearchRadiusPx
        )
        if (!window.intersect(0, 0, candidate.width, candidate.height)) {
            return null
        }
        val screenshotLuma = lumaOf(reference, rect)
        val renderLuma = lumaOf(candidate, window)

        fun sad(dx: Int, dy: Int, step: Int): Double? {
            val originX = rect.left - window.left + dx
            val originY = rect.top - window.top + dy
            if (originX < 0 || originY < 0 ||
                originX + rect.width() > window.width() || originY + rect.height() > window.height()
            ) {
                return null
            }
            var sum = 0L
            var count = 0
            for (y in 0 until rect.height() step step) {
                for (x in 0 until rect.width() step step) {
                    sum +=
                        abs(
                            screenshotLuma[y * rect.width() + x] -
                                renderLuma[(originY + y) * window.width() + originX + x]
                        )
                    count++
                }
            }
            return sum.toDouble() / count
        }

        fun isBetter(candidateSad: Double, dx: Int, dy: Int, than: Triple<Int, Int, Double>): Boolean {
            return candidateSad < than.third - SAD_TIE_EPSILON ||
                (
                    candidateSad <= than.third + SAD_TIE_EPSILON &&
                        abs(dx) + abs(dy) < abs(than.first) + abs(than.second)
                    )
        }

        val baseline = sad(0, 0, 1) ?: return null
        var best = Triple(0, 0, sad(0, 0, COARSE_STEP) ?: return null)
        for (dy in -offsetSearchRadiusPx..offsetSearchRadiusPx step COARSE_STEP) {
            for (dx in -offsetSearchRadiusPx..offsetSearchRadiusPx step COARSE_STEP) {
                val candidateSad = sad(dx, dy, COARSE_STEP) ?: continue
                if (isBetter(candidateSad, dx, dy, best)) {
                    best = Triple(dx, dy, candidateSad)
                }
            }
        }
        var refined = Triple(best.first, best.second, sad(best.first, best.second, 1) ?: return null)
        for (dy in best.second - 1..best.second + 1) {
            for (dx in best.first - 1..best.first + 1) {
                val candidateSad = sad(dx, dy, 1) ?: continue
                if (isBetter(candidateSad, dx, dy, refined)) {
                    refined = Triple(dx, dy, candidateSad)
                }
            }
        }
        return Shift(refined.first * direction, refined.second * direction, refined.third, baseline)
    }

    private fun lumaOf(bitmap: Bitmap, rect: Rect): IntArray {
        val pixels = IntArray(rect.width() * rect.height())
        bitmap.getPixels(pixels, 0, rect.width(), rect.left, rect.top, rect.width(), rect.height())
        for (i in pixels.indices) {
            pixels[i] =
                luma(pixels[i]).toInt()
        }
        return pixels
    }

    private fun sideBySide(screenshot: Bitmap, render: Bitmap, region: Rect, cells: List<Cell>): Bitmap {
        val panelWidth = (region.width() * PANEL_SCALE).toInt()
        val panelHeight = (region.height() * PANEL_SCALE).toInt()
        val result = Bitmap.createBitmap(panelWidth * PANEL_COUNT, panelHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(screenshot, region, Rect(0, 0, panelWidth, panelHeight), null)
        canvas.drawBitmap(render, region, Rect(panelWidth, 0, panelWidth * 2, panelHeight), null)

        val paint = Paint()
        cells.forEach { cell ->
            val errorClass = cell.errorClass
            when {
                cell.isUnstable -> {
                    paint.color = Color.LTGRAY
                    paint.alpha = UNSTABLE_ALPHA
                }
                errorClass != null -> {
                    paint.color = errorClass.color
                    paint.alpha =
                        (cell.deltaE / MAX_DISPLAYED_DELTA_E * MAX_ALPHA).coerceIn(
                            MIN_MISMATCH_ALPHA,
                            MAX_ALPHA
                        ).toInt()
                }
                else -> {
                    paint.color = Color.BLACK
                    paint.alpha = (cell.deltaE / MAX_DISPLAYED_DELTA_E * FAINT_ALPHA).coerceIn(0.0, FAINT_ALPHA).toInt()
                }
            }
            canvas.drawRect(
                (panelWidth * 2 + (cell.rect.left - region.left) * PANEL_SCALE),
                (cell.rect.top - region.top) * PANEL_SCALE,
                (panelWidth * 2 + (cell.rect.right - region.left) * PANEL_SCALE),
                (cell.rect.bottom - region.top) * PANEL_SCALE,
                paint
            )
        }
        return result
    }

    private fun blockStats(band: IntArray, stride: Int, left: Int, right: Int, bandHeight: Int): BlockStats {
        var red = 0L
        var green = 0L
        var blue = 0L
        var lumaSum = 0.0
        var lumaSquaredSum = 0.0
        for (y in 0 until bandHeight) {
            for (x in left until right) {
                val pixel = band[y * stride + x]
                red += Color.red(pixel)
                green += Color.green(pixel)
                blue += Color.blue(pixel)
                val luma = luma(pixel)
                lumaSum += luma
                lumaSquaredSum += luma * luma
            }
        }
        val count = ((right - left) * bandHeight).toDouble()
        val lumaMean = lumaSum / count
        return BlockStats(
            lab = toLab(red / count, green / count, blue / count),
            lumaStdDev = sqrt(maxOf(0.0, lumaSquaredSum / count - lumaMean * lumaMean))
        )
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
     * Mean SSIM over non-overlapping 8x8 windows, accumulated band by band. The windows tile the whole
     * compared area, the last ones of a band or a row being smaller, and a window that touches an
     * unstable block is left out, like the block is from the other scores.
     */
    private class SsimAccumulator(private val blockSizePx: Int) {
        private var sum = 0.0
        private var windowCount = 0

        @Suppress("MagicNumber", "NestedBlockDepth", "LongParameterList")
        fun addBand(
            first: IntArray,
            second: IntArray,
            width: Int,
            bandHeight: Int,
            comparedWidth: Int,
            isUnstable: (column: Int) -> Boolean
        ) {
            for (top in 0 until bandHeight step WINDOW) {
                val windowHeight = minOf(WINDOW, bandHeight - top)
                for (left in 0 until comparedWidth step WINDOW) {
                    val windowWidth = minOf(WINDOW, comparedWidth - left)
                    if ((left / blockSizePx..(left + windowWidth - 1) / blockSizePx).any { isUnstable(it) }) {
                        continue
                    }
                    val windowArea = (windowWidth * windowHeight).toDouble()
                    var sumFirst = 0.0
                    var sumSecond = 0.0
                    var sumFirstSquared = 0.0
                    var sumSecondSquared = 0.0
                    var sumProduct = 0.0
                    for (y in top until top + windowHeight) {
                        for (x in left until left + windowWidth) {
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

        private companion object {
            const val WINDOW = 8
            val C1 = (0.01 * 255.0).pow(2)
            val C2 = (0.03 * 255.0).pow(2)
        }
    }

    // endregion

    companion object {
        const val DEFAULT_DELTA_E_THRESHOLD = 10.0
        private const val FLAT_LUMA_STD_DEV = 8.0
        private const val UNSTABLE_CHANNEL_DIFF = 32
        private const val UNSTABLE_MIN_CHANGED_PIXELS = 4
        private const val OFFSET_MAX_SAD_RATIO = 0.5
        private const val OFFSET_MAX_SAD = 20.0
        private const val COARSE_STEP = 2
        private const val SAD_TIE_EPSILON = 0.01
        private const val OFFSET_RED = 255
        private const val OFFSET_GREEN = 136
        private const val TEXT_RED = 204
        private const val TEXT_GREEN = 170
        private const val MAX_DISPLAYED_DELTA_E = 50.0
        private const val MAX_ALPHA = 255.0
        private const val MIN_MISMATCH_ALPHA = 110.0
        private const val FAINT_ALPHA = 90.0
        private const val UNSTABLE_ALPHA = 140
        private const val PANEL_COUNT = 3
        private const val PANEL_SCALE = 0.5f
    }
}

@Suppress("MagicNumber")
private fun luma(pixel: Int): Double {
    return 0.299 * Color.red(pixel) + 0.587 * Color.green(pixel) + 0.114 * Color.blue(pixel)
}
