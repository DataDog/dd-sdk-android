/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.textdetection.internal

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.datadog.android.sessionreplay.textdetection.internal.DbRegionFinder.FindResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 24)
internal class DbRegionFinderGlyphCoverageTest {

    @Test
    fun coversGlyphsTouchingTheEdges() {
        // Given
        val assets = InstrumentationRegistry.getInstrumentation().targetContext.assets
        val testedFinder = DbRegionFinder(LiteRtTileInference.load(assets))
        try {
            verifyCoverage(testedFinder, atLeadingEdges = true)
            verifyCoverage(testedFinder, atLeadingEdges = false)
        } finally {
            testedFinder.close()
        }
    }

    private fun verifyCoverage(finder: DbRegionFinder, atLeadingEdges: Boolean) {
        // Given
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 56f
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        }
        val bounds = Rect().also { paint.getTextBounds("V", 0, 1, it) }
        val bitmap = Bitmap.createBitmap(bounds.width() + 8, bounds.height() + 8, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            val x = if (atLeadingEdges) -bounds.left else bitmap.width - bounds.right
            val y = if (atLeadingEdges) -bounds.top else bitmap.height - bounds.bottom
            canvas.drawText("V", x.toFloat(), y.toFloat(), paint)
            val transparency = TransparencyProfile.of(bitmap)
            val visibleGlyphPixels = countVisibleGlyphPixels(bitmap)

            // When
            val regions = transparency.backgrounds().flatMap { background ->
                listOf(false, true).flatMap { inverted ->
                    val result = finder.findBoxes(
                        bitmap,
                        background,
                        inverted,
                        padEdges = transparency.hasTransparency
                    ) { false }
                    check(result is FindResult.Completed)
                    result.regions
                }
            }
            paint.color = Color.BLACK
            paint.isAntiAlias = false
            regions.forEach { canvas.drawRect(it, paint) }

            // Then
            assertTrue("The fixture contains visible glyph pixels", visibleGlyphPixels > 0)
            assertEquals("Visible glyph pixels at the capture edges", 0, countVisibleGlyphPixels(bitmap))
        } finally {
            bitmap.recycle()
        }
    }

    private fun countVisibleGlyphPixels(bitmap: Bitmap): Int {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return pixels.count { Color.alpha(it) >= 128 && Color.red(it) > 0 }
    }
}
