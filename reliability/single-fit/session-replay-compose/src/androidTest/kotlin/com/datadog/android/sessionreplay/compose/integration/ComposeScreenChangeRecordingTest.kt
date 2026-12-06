/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.integration

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.isDebugInspectorInfoEnabled
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.datadog.android.sessionreplay.compose.fixtures.ComposeRecordingTestFixture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import android.graphics.Color as AndroidColor

internal class ComposeScreenChangeRecordingTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    // The snapshot cache protects the values of the screen it was just filled by for a while, and the clock it uses
    // is the real one, so this test sleeps between captures like the recorder, which captures every 64 ms.
    @Test
    fun `M_serveNewScreenFromSnapshotCache_W_map_afterScreenChange`() {
        // Given
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val iconSize = (ICON_PX / context.resources.displayMetrics.density).dp
        val mask = Bitmap.createBitmap(32, 32, Bitmap.Config.ALPHA_8)
        Canvas(mask).drawRect(8f, 8f, 24f, 24f, Paint().apply { color = AndroidColor.WHITE })
        val image = mask.asImageBitmap()
        val oldScreenTints = List(OLD_SCREEN_ICONS) { Color(red = it / 255f, green = 0.2f, blue = 0.8f) }
        val newScreenTints = List(NEW_SCREEN_ICONS) { Color(red = it / 255f, green = 0.8f, blue = 0.2f) }
        var showNewScreen by mutableStateOf(false)
        val testedRecorder = ComposeRecordingTestFixture(context)
        val previousInspectorFlag = isDebugInspectorInfoEnabled
        isDebugInspectorInfoEnabled = false
        try {
            composeTestRule.setContent {
                val tints = if (showNewScreen) newScreenTints else oldScreenTints
                Column(Modifier.padding(16.dp).testTag("screen")) {
                    tints.chunked(ICONS_PER_ROW).forEachIndexed { row, rowTints ->
                        Row {
                            rowTints.forEachIndexed { column, tint ->
                                Image(
                                    image,
                                    "icon-$row-$column",
                                    Modifier.size(iconSize),
                                    colorFilter = ColorFilter.tint(tint)
                                )
                            }
                        }
                    }
                }
            }

            fun capture(expectedIcons: Int): List<Bitmap> {
                Thread.sleep(CAPTURE_INTERVAL_MS)
                val node = composeTestRule.onNodeWithTag("screen", useUnmergedTree = true).fetchSemanticsNode()
                val alreadyMapped = testedRecorder.bitmaps.size
                val wireframes = composeTestRule.runOnIdle { testedRecorder.map(node) }
                val bitmaps = testedRecorder.bitmaps.drop(alreadyMapped)
                assertEquals(expectedIcons, wireframes.size)
                assertEquals(expectedIcons, bitmaps.size)
                // A snapshot is a new bitmap, whereas the painter's own mask is handed over when there is none.
                assertTrue("Every icon must be recorded from a snapshot", bitmaps.none { it === mask })
                return bitmaps
            }

            // The old screen has more icons than the cache holds, so its values fill the cache.
            repeat(OLD_SCREEN_CAPTURES) { capture(OLD_SCREEN_ICONS) }
            composeTestRule.runOnIdle { showNewScreen = true }
            composeTestRule.waitForIdle()

            // When
            val start = System.nanoTime()
            var previous = capture(NEW_SCREEN_ICONS)
            var servedAfterNs: Long? = null
            while (servedAfterNs == null && System.nanoTime() - start < MAX_WAIT_NS) {
                val current = capture(NEW_SCREEN_ICONS)
                if (current.zip(previous).all { (now, before) -> now === before }) {
                    servedAfterNs = System.nanoTime() - start
                }
                previous = current
            }

            // Then
            assertNotNull("The new screen was never served from the snapshot cache", servedAfterNs)
        } finally {
            isDebugInspectorInfoEnabled = previousInspectorFlag
        }
    }

    private companion object {
        // Every icon takes about 25 KB as a snapshot, so the old screen needs more than the 1 MiB the cache holds.
        const val ICON_PX = 80
        const val ICONS_PER_ROW = 10
        const val OLD_SCREEN_ICONS = 60
        const val NEW_SCREEN_ICONS = 12
        const val OLD_SCREEN_CAPTURES = 3
        const val CAPTURE_INTERVAL_MS = 64L
        const val MAX_WAIT_NS = 3_000_000_000L
    }
}
