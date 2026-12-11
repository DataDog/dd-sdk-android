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
import com.datadog.android.sdk.integration.sessionreplay.fidelity.FidelityComparator.Cell
import com.datadog.android.sdk.integration.sessionreplay.fidelity.FidelityComparator.ErrorClass
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.Test

/**
 * Checks the measuring instrument itself on synthetic images, so that a mismatch on a real screen
 * can be blamed on the SDK rather than on the comparator.
 */
internal class FidelityComparatorTest {

    private val region = Rect(0, 0, SIZE, SIZE)
    private val tested = FidelityComparator(blockSizePx = BLOCK)

    @Test
    fun reportsNothingWhenImagesAreIdentical() {
        // Given
        val screenshot = image { stripes(Rect(32, 32, 96, 96)) }
        val render = image { stripes(Rect(32, 32, 96, 96)) }

        // When
        val result = compare(screenshot, render)

        // Then
        assertThat(result.mismatchedBlockRatio).isEqualTo(0.0)
        assertThat(result.classCounts.values.sum()).isEqualTo(0)
    }

    @Test
    fun classifiesDisplacedLineAsOffsetWithItsDistance() {
        // Given
        val screenshot = image { line(y = 60) }
        val render = image { line(y = 68) }

        // When
        val result = compare(screenshot, render)

        // Then
        val displaced = result.cells.filter { it.errorClass != null }
        assertThat(displaced).isNotEmpty
        assertThat(displaced.map { it.errorClass }).containsOnly(ErrorClass.OFFSET)
        assertThat(displaced.map { it.offsetYPx }).containsOnly(DISPLACEMENT)
        assertThat(displaced.map { it.offsetXPx }).containsOnly(0)
    }

    @Test
    fun classifiesDetailOnlyOnTheScreenAsMissing() {
        // Given
        val screenshot = image { stripes(Rect(32, 32, 96, 96)) }
        val render = image { }

        // When
        val result = compare(screenshot, render)

        // Then
        assertThat(errorClassesOf(result)).contains(ErrorClass.MISSING).doesNotContain(ErrorClass.GHOST)
    }

    @Test
    fun classifiesDetailOnlyInTheRenderAsGhost() {
        // Given
        val screenshot = image { }
        val render = image { stripes(Rect(32, 32, 96, 96)) }

        // When
        val result = compare(screenshot, render)

        // Then
        assertThat(errorClassesOf(result)).contains(ErrorClass.GHOST).doesNotContain(ErrorClass.MISSING)
    }

    @Test
    fun classifiesFlatBlocksOfAnotherColorAsColor() {
        // Given
        val screenshot = image { }
        val render = image { fill(Rect(32, 32, 96, 96), Color.rgb(COLOR_RED, COLOR_GREEN, COLOR_BLUE)) }

        // When
        val result = compare(screenshot, render)

        // Then
        assertThat(errorClassesOf(result)).containsOnly(ErrorClass.COLOR)
    }

    @Test
    fun leavesOutBlocksThatChangedBetweenScreenshots() {
        // Given
        val first = image { }
        val second = image { fill(Rect(2 * BLOCK + 4, 3 * BLOCK + 4, 2 * BLOCK + 8, 3 * BLOCK + 8), Color.WHITE) }

        // When
        val unstable = tested.unstableBlocks(first, second, region)

        // Then
        assertThat(unstable.indices.filter { unstable[it] }).containsExactly(3 * COLUMNS + 2)
    }

    @Test
    fun measuresSsimOnRowsThatDoNotFillAWindow() {
        // Given
        val comparator = FidelityComparator(blockSizePx = ODD_BLOCK)
        val screenshot = image { fill(Rect(0, ODD_BLOCK - LINE_THICKNESS, SIZE, ODD_BLOCK), Color.WHITE) }
        val render = image { }

        // When
        val result = compare(
            screenshot,
            render,
            comparator = comparator,
            unstable = BooleanArray(ODD_COLUMNS * ODD_COLUMNS)
        )

        // Then
        assertThat(result.ssim).isLessThan(1.0)
    }

    @Test
    fun leavesUnstableBlocksOutOfSsim() {
        // Given
        val screenshot = image { stripes(blockRect(column = 2, row = 3)) }
        val render = image { }

        // When
        val withoutMask = compare(screenshot, render)
        val withMask = compare(screenshot, render, unstable = unstableBlock(column = 2, row = 3))

        // Then
        assertThat(withoutMask.ssim).isLessThan(1.0)
        assertThat(withMask.ssim).isCloseTo(1.0, within(SSIM_EPSILON))
    }

    @Test
    fun leavesUnstableBlocksOutOfTheMismatchRatio() {
        // Given
        val screenshot = image { stripes(blockRect(column = 2, row = 3)) }
        val render = image { }

        // When
        val result = compare(screenshot, render, unstable = unstableBlock(column = 2, row = 3))

        // Then
        assertThat(result.mismatchedBlockRatio).isEqualTo(0.0)
        assertThat(result.unstableBlockRatio).isGreaterThan(0.0)
    }

    @Test
    fun countsMissingDetailOnlyWhereNoWireframeCoversTheBlock() {
        // Given
        val area = blockRect(column = 2, row = 3)
        val screenshot = image { stripes(area) }
        val render = image { }

        // When
        val covered = compare(screenshot, render, coverRects = listOf(RectF(area)))
        val uncovered = compare(screenshot, render)

        // Then
        assertThat(covered.uncoveredMissingCount).isEqualTo(0)
        assertThat(uncovered.uncoveredMissingCount).isGreaterThan(0)
    }

    @Test
    fun classifiesDetailThatDiffersInsideATextWireframeAsText() {
        // Given
        val area = blockRect(column = 2, row = 3)
        val screenshot = image { stripes(area) }
        val render = image { thinStripes(area) }

        // When
        val result = compare(screenshot, render, textRects = listOf(RectF(area)))

        // Then
        assertThat(errorClassesOf(result)).containsOnly(ErrorClass.TEXT)
    }

    @Test
    fun classifiesDetailThatDiffersOutsideTextAsStructure() {
        // Given
        val area = blockRect(column = 2, row = 3)
        val screenshot = image { stripes(area) }
        val render = image { thinStripes(area) }

        // When
        val result = compare(screenshot, render)

        // Then
        assertThat(errorClassesOf(result)).containsOnly(ErrorClass.STRUCTURE)
    }

    // region Internal

    private fun compare(
        screenshot: Bitmap,
        render: Bitmap,
        comparator: FidelityComparator = tested,
        unstable: BooleanArray = BooleanArray(COLUMNS * COLUMNS),
        textRects: List<RectF> = emptyList(),
        coverRects: List<RectF> = emptyList()
    ): FidelityComparator.Result {
        return comparator.compare(
            screenshot = screenshot,
            render = render,
            region = region,
            unstable = unstable,
            textRects = textRects,
            coverRects = coverRects
        )
    }

    private fun blockRect(column: Int, row: Int): Rect {
        return Rect(column * BLOCK, row * BLOCK, (column + 1) * BLOCK, (row + 1) * BLOCK)
    }

    private fun unstableBlock(column: Int, row: Int): BooleanArray {
        return BooleanArray(COLUMNS * COLUMNS).apply { this[row * COLUMNS + column] = true }
    }

    private fun errorClassesOf(result: FidelityComparator.Result): Set<ErrorClass> {
        return result.cells.mapNotNullTo(mutableSetOf()) { it.errorClass }
    }

    private fun image(draw: Canvas.() -> Unit): Bitmap {
        val bitmap = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(BACKGROUND)
        canvas.draw()
        return bitmap
    }

    private fun Canvas.fill(rect: Rect, color: Int) {
        drawRect(rect, Paint().apply { this.color = color })
    }

    private fun Canvas.line(y: Int) {
        fill(Rect(0, y, SIZE, y + LINE_THICKNESS), Color.WHITE)
    }

    private fun Canvas.thinStripes(area: Rect) {
        var x = area.left
        while (x < area.right) {
            fill(Rect(x, area.top, x + 1, area.bottom), Color.WHITE)
            x += 4
        }
    }

    private fun Canvas.stripes(area: Rect) {
        var x = area.left
        while (x < area.right) {
            fill(Rect(x, area.top, x + 2, area.bottom), Color.WHITE)
            x += 4
        }
    }

    // endregion

    private companion object {
        const val SIZE = 128
        const val BLOCK = 16
        const val ODD_BLOCK = 20
        const val ODD_COLUMNS = 6
        const val SSIM_EPSILON = 1e-9
        const val COLUMNS = SIZE / BLOCK
        const val DISPLACEMENT = 8
        const val LINE_THICKNESS = 4
        const val COLOR_RED = 80
        const val COLOR_GREEN = 80
        const val COLOR_BLUE = 160
        val BACKGROUND = Color.rgb(48, 48, 48)
    }
}
