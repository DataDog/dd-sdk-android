/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.integration

import android.app.Application
import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Build
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.Icon
import androidx.compose.material.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.isDebugInspectorInfoEnabled
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.test.platform.app.InstrumentationRegistry
import com.datadog.android.sessionreplay.IMAGE_DIMEN_CONSIDERED_PII_IN_DP
import com.datadog.android.sessionreplay.ImagePrivacy
import com.datadog.android.sessionreplay.compose.fixtures.ComposeRecordingTestFixture
import com.datadog.android.sessionreplay.model.MobileSegment
import fr.xgouchet.elmyr.junit4.ForgeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import android.graphics.Color as AndroidColor

internal class ComposeImageRecordingTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @get:Rule
    val forge = ForgeRule()

    @Test
    fun `M_recordRootFillingPhotosAtScreenCoordinates_W_map_beforeAndAfterNativeScroll`() {
        // Given
        val fakePhotoColor = forge.anInt() or AndroidColor.BLACK
        val bitmap = forge.aSolidBitmap(fakePhotoColor).asImageBitmap()
        val cards = mutableListOf<ComposeView>()
        lateinit var scrollView: ScrollView
        val testedRecorder = ComposeRecordingTestFixture(InstrumentationRegistry.getInstrumentation().targetContext)
        composeTestRule.setContent {
            AndroidView(
                modifier = Modifier.fillMaxSize().padding(16.dp),
                factory = { context ->
                    ScrollView(context).apply {
                        scrollView = this
                        addView(
                            LinearLayout(context).apply {
                                orientation = LinearLayout.VERTICAL
                                repeat(10) { index ->
                                    val card = ComposeView(context).apply {
                                        setContent {
                                            Image(
                                                bitmap,
                                                "photo-$index",
                                                Modifier.fillMaxSize(),
                                                contentScale = ContentScale.FillBounds
                                            )
                                        }
                                    }
                                    cards.add(card)
                                    addView(
                                        card,
                                        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 400)
                                    )
                                }
                            }
                        )
                    }
                }
            )
        }
        composeTestRule.waitForIdle()
        val recordedPositions = mutableListOf<Long>()

        listOf(0, 120).forEach { scrollY ->
            composeTestRule.runOnUiThread { scrollView.scrollTo(0, scrollY) }
            composeTestRule.waitForIdle()
            composeTestRule.runOnIdle {
                assertEquals(scrollY, scrollView.scrollY)
                val card = cards[1]
                val location = IntArray(2).also { card.getLocationOnScreen(it) }
                val density = card.resources.displayMetrics.density

                // When
                val images = testedRecorder.map(card)

                // Then
                assertEquals("A photo filling its own ComposeView must be recorded", 1, images.size)
                val image = images.single()
                assertEquals((location[0] / density).toLong(), image.x)
                assertEquals((location[1] / density).toLong(), image.y)
                assertEquals((card.width / density).toLong(), image.width)
                assertEquals((card.height / density).toLong(), image.height)
                assertEquals(false, image.isEmpty)
                assertEquals(0, testedRecorder.pendingJobs)
                val recorded = testedRecorder.decode(image)
                val pixel = recorded.getPixel(recorded.width / 2, recorded.height / 2)
                assertSimilar(AndroidColor.red(fakePhotoColor), AndroidColor.red(pixel))
                assertSimilar(AndroidColor.green(fakePhotoColor), AndroidColor.green(pixel))
                assertSimilar(AndroidColor.blue(fakePhotoColor), AndroidColor.blue(pixel))
                assertEquals(255, AndroidColor.alpha(pixel))
                recordedPositions.add(image.y)
            }
        }
        assertTrue(recordedPositions[1] < recordedPositions[0])
    }

    @Test
    fun `M_maskRootFillingPhoto_W_map_imagePrivacyMaskAll`() {
        assertRootFillingPhotoIsMasked(ImagePrivacy.MASK_ALL, forge.aSolidBitmap(forge.anInt() or AndroidColor.BLACK))
    }

    @Test
    fun `M_maskLargeRootFillingPhoto_W_map_imagePrivacyMaskLargeOnly`() {
        val density = InstrumentationRegistry.getInstrumentation().targetContext.resources.displayMetrics.density
        val largePx = ((IMAGE_DIMEN_CONSIDERED_PII_IN_DP + 50) * density).toInt()

        assertRootFillingPhotoIsMasked(
            ImagePrivacy.MASK_LARGE_ONLY,
            forge.aSolidBitmap(forge.anInt() or AndroidColor.BLACK, largePx, largePx)
        )
    }

    @Test
    fun `M_keepTintAndTransparencyInDistinctResources_W_map_sharedAlpha8Bitmap`() {
        // Given
        val mask = Bitmap.createBitmap(32, 32, Bitmap.Config.ALPHA_8)
        Canvas(mask).drawRect(8f, 8f, 24f, 24f, Paint().apply { color = AndroidColor.WHITE })
        val image = mask.asImageBitmap()
        val tints = listOf(Color.Blue, Color.Green.copy(alpha = 0.5f))
        val testedRecorder = ComposeRecordingTestFixture(InstrumentationRegistry.getInstrumentation().targetContext)
        val previousInspectorFlag = isDebugInspectorInfoEnabled
        isDebugInspectorInfoEnabled = false
        try {
            composeTestRule.setContent {
                Row(Modifier.padding(16.dp).testTag("icons")) {
                    tints.forEachIndexed { index, tint ->
                        Image(image, "icon-$index", Modifier.size(32.dp), colorFilter = ColorFilter.tint(tint))
                    }
                }
            }
            val node = composeTestRule.onNodeWithTag("icons", useUnmergedTree = true).fetchSemanticsNode()

            // When
            val wireframes = composeTestRule.runOnIdle { testedRecorder.map(node) }

            // Then
            assertEquals(tints.size, wireframes.size)
            assertEquals(tints.size, wireframes.map { it.resourceId }.toSet().size)
            wireframes.zip(tints).forEach { (wireframe, tint) ->
                assertEquals(false, wireframe.isEmpty)
                val recorded = testedRecorder.decode(wireframe)
                val center = recorded.getPixel(recorded.width / 2, recorded.height / 2)
                assertSimilar((tint.red * 255).toInt(), AndroidColor.red(center))
                assertSimilar((tint.green * 255).toInt(), AndroidColor.green(center))
                assertSimilar((tint.blue * 255).toInt(), AndroidColor.blue(center))
                assertEquals((tint.alpha * 255).toDouble(), AndroidColor.alpha(center).toDouble(), 1.0)
                assertEquals(0, AndroidColor.alpha(recorded.getPixel(0, 0)))
            }
            assertEquals(Bitmap.Config.ALPHA_8, mask.config)
            assertEquals(0, testedRecorder.pendingJobs)
        } finally {
            isDebugInspectorInfoEnabled = previousInspectorFlag
        }
    }

    @Test
    fun `M_keepTintInDistinctResources_W_map_materialIconsOfSharedAlpha8Bitmap`() {
        val image = squareBitmap(Bitmap.Config.ALPHA_8).asImageBitmap()

        assertRecordedTints(composeTestRule, listOf(Color.Blue, Color.Red)) {
            Icon(image, "explicit", Modifier.size(32.dp), tint = Color.Blue)
            CompositionLocalProvider(LocalContentColor provides Color.Red) {
                Icon(image, "themed", Modifier.size(32.dp))
            }
        }
    }

    @Test
    fun `M_keepTintInDistinctResources_W_map_imageAndIconOfSharedArgbBitmap`() {
        val image = squareBitmap(Bitmap.Config.ARGB_8888).asImageBitmap()

        assertRecordedTints(composeTestRule, listOf(Color.Blue, Color.Red)) {
            Image(image, "image", Modifier.size(32.dp), colorFilter = ColorFilter.tint(Color.Blue))
            Icon(image, "icon", Modifier.size(32.dp), tint = Color.Red)
        }
    }

    @Test
    fun `M_keepTintInDistinctResources_W_map_imageAndIconOfVector`() {
        // No wireframe is recorded for a vector painter on API 23, whichever Compose version draws it.
        assumeTrue(Build.VERSION.SDK_INT > Build.VERSION_CODES.M)
        val vector = squareVector()
        val intrinsicTintVector = squareVector(Color.Green)

        assertRecordedTints(composeTestRule, listOf(Color.Blue, Color.Red, Color.Green)) {
            Image(
                rememberVectorPainter(vector),
                "image",
                Modifier.size(32.dp),
                colorFilter = ColorFilter.tint(Color.Blue)
            )
            Icon(vector, "icon", Modifier.size(32.dp), tint = Color.Red)
            Image(rememberVectorPainter(intrinsicTintVector), "intrinsic", Modifier.size(32.dp))
        }
    }

    @Test
    fun `M_keepAlpha_W_map_argbBitmapImage`() {
        val image = squareBitmap(Bitmap.Config.ARGB_8888).asImageBitmap()

        val recorded = recordBitmaps(composeTestRule) { Image(image, "image", Modifier.size(32.dp), alpha = 0.5f) }

        assertEquals(1, recorded.size)
        assertEquals(127.5, AndroidColor.alpha(recorded[0].centerPixel()).toDouble(), 2.0)
    }

    @Test
    fun `M_mirrorAutoMirroredVector_W_map_rtl`() {
        // No wireframe is recorded for a vector painter on API 23, whichever Compose version draws it.
        assumeTrue(Build.VERSION.SDK_INT > Build.VERSION_CODES.M)
        val vector = twoColorVector()

        val recorded = recordBitmaps(composeTestRule) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                Image(rememberVectorPainter(vector), "image", Modifier.size(32.dp))
            }
        }

        assertEquals(1, recorded.size)
        val left = recorded[0].getPixel(recorded[0].width / 4, recorded[0].height / 2)
        val right = recorded[0].getPixel(recorded[0].width * 3 / 4, recorded[0].height / 2)
        assertSimilar(0, AndroidColor.red(left))
        assertSimilar(255, AndroidColor.green(left))
        assertSimilar(255, AndroidColor.red(right))
        assertSimilar(0, AndroidColor.green(right))
    }

    @Test
    @Suppress("DEPRECATION")
    fun `M_keepRecordingTintedIcon_W_map_afterTrimMemory`() {
        // Given
        val mask = Bitmap.createBitmap(32, 32, Bitmap.Config.ALPHA_8)
        Canvas(mask).drawRect(8f, 8f, 24f, 24f, Paint().apply { color = AndroidColor.WHITE })
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val testedRecorder = ComposeRecordingTestFixture(context)
        lateinit var card: ComposeView
        val previousInspectorFlag = isDebugInspectorInfoEnabled
        isDebugInspectorInfoEnabled = false
        try {
            composeTestRule.setContent {
                AndroidView(
                    factory = { viewContext ->
                        ComposeView(viewContext).apply {
                            card = this
                            setContent {
                                Box(Modifier.padding(16.dp)) {
                                    Image(
                                        mask.asImageBitmap(),
                                        "icon",
                                        Modifier.size(32.dp),
                                        colorFilter = ColorFilter.tint(Color.Blue)
                                    )
                                }
                            }
                        }
                    }
                )
            }
            composeTestRule.waitForIdle()
            val before = composeTestRule.runOnIdle { testedRecorder.map(card) }

            // When
            composeTestRule.runOnUiThread {
                (context.applicationContext as Application).onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
            }
            val after = composeTestRule.runOnIdle { testedRecorder.map(card) }

            // Then
            assertEquals(1, before.size)
            assertEquals(1, after.size)
            val recorded = testedRecorder.decode(after.single())
            val center = recorded.getPixel(recorded.width / 2, recorded.height / 2)
            assertSimilar(0, AndroidColor.red(center))
            assertSimilar(0, AndroidColor.green(center))
            assertSimilar(255, AndroidColor.blue(center))
            assertEquals(0, testedRecorder.pendingJobs)
        } finally {
            isDebugInspectorInfoEnabled = previousInspectorFlag
        }
    }

    @Test
    fun `M_recordTintedIconAtPaintedBounds_W_map_paddingAfterClickable`() {
        val mask = Bitmap.createBitmap(32, 32, Bitmap.Config.ALPHA_8)
        Canvas(mask).drawRect(8f, 8f, 24f, 24f, Paint().apply { color = AndroidColor.WHITE })

        val recording = recordPaddedAfterClickable(mask, ColorFilter.tint(Color.Blue))

        assertBoundsMatchPaintedBounds(recording)
        // The snapshot is drawn at the painted size, not at the padded size.
        assertEquals(recording.painted.width.toDouble(), recording.recorded.width.toDouble(), 1.0)
        assertEquals(recording.painted.height.toDouble(), recording.recorded.height.toDouble(), 1.0)
    }

    @Test
    fun `M_recordPhotoAtPaintedBounds_W_map_paddingAfterClickable`() {
        val photo = forge.aSolidBitmap(forge.anInt() or AndroidColor.BLACK, 96, 96)

        val recording = recordPaddedAfterClickable(photo, null)

        assertBoundsMatchPaintedBounds(recording)
    }

    private fun recordPaddedAfterClickable(bitmap: Bitmap, colorFilter: ColorFilter?): PaddedImageRecording {
        // Given
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val testedRecorder = ComposeRecordingTestFixture(context)
        var painted: Rect? = null
        val previousInspectorFlag = isDebugInspectorInfoEnabled
        isDebugInspectorInfoEnabled = false
        try {
            composeTestRule.setContent {
                Box(Modifier.padding(top = 10.dp).testTag("padded")) {
                    Image(
                        bitmap.asImageBitmap(),
                        "padded",
                        Modifier.clickable { }
                            .padding(12.dp)
                            .size(24.dp)
                            .onGloballyPositioned { painted = it.boundsInRoot() },
                        colorFilter = colorFilter
                    )
                }
            }
            val node = composeTestRule.onNodeWithTag("padded", useUnmergedTree = true).fetchSemanticsNode()

            // When
            val wireframes = composeTestRule.runOnIdle { testedRecorder.map(node) }

            // Then
            assertEquals(1, wireframes.size)
            assertEquals(0, testedRecorder.pendingJobs)
            return PaddedImageRecording(
                painted = checkNotNull(painted) { "The image was not laid out" },
                density = context.resources.displayMetrics.density,
                wireframe = wireframes.single(),
                recorded = testedRecorder.decode(wireframes.single())
            )
        } finally {
            isDebugInspectorInfoEnabled = previousInspectorFlag
        }
    }

    private fun assertBoundsMatchPaintedBounds(recording: PaddedImageRecording) {
        val (painted, density, wireframe) = recording
        assertEquals((painted.left / density).toDouble(), wireframe.x.toDouble(), 1.0)
        assertEquals((painted.top / density).toDouble(), wireframe.y.toDouble(), 1.0)
        assertEquals((painted.width / density).toDouble(), wireframe.width.toDouble(), 1.0)
        assertEquals((painted.height / density).toDouble(), wireframe.height.toDouble(), 1.0)
    }

    private data class PaddedImageRecording(
        val painted: Rect,
        val density: Float,
        val wireframe: MobileSegment.Wireframe.ImageWireframe,
        val recorded: Bitmap
    )

    private fun assertRootFillingPhotoIsMasked(imagePrivacy: ImagePrivacy, bitmap: Bitmap) {
        // Given
        lateinit var card: ComposeView
        val testedRecorder = ComposeRecordingTestFixture(
            InstrumentationRegistry.getInstrumentation().targetContext,
            imagePrivacy
        )
        composeTestRule.setContent {
            AndroidView(
                factory = { context ->
                    ComposeView(context).apply {
                        card = this
                        setContent { Image(bitmap.asImageBitmap(), "photo", Modifier.fillMaxSize()) }
                    }
                }
            )
        }
        composeTestRule.waitForIdle()

        composeTestRule.runOnIdle {
            // When
            val wireframes = testedRecorder.mapWireframes(card)

            // Then
            assertTrue(wireframes.any { it is MobileSegment.Wireframe.PlaceholderWireframe })
            assertTrue(wireframes.none { it is MobileSegment.Wireframe.ImageWireframe })
            assertTrue(testedRecorder.resources.isEmpty())
        }
    }
}

// The helpers below are top level on purpose: Elmyr reflects over the members of the test class with kotlin-reflect,
// which fails to read the annotations of a @Composable function type on API 23.

private fun squareBitmap(config: Bitmap.Config): Bitmap =
    Bitmap.createBitmap(32, 32, config).also {
        Canvas(it).drawRect(8f, 8f, 24f, 24f, Paint().apply { color = AndroidColor.WHITE })
    }

private fun squareVector(intrinsicTint: Color = Color.Unspecified): ImageVector = ImageVector.Builder(
    defaultWidth = 32.dp,
    defaultHeight = 32.dp,
    viewportWidth = 32f,
    viewportHeight = 32f,
    tintColor = intrinsicTint
).addPath(addPathNodes("M8,8 L24,8 L24,24 L8,24 Z"), fill = SolidColor(Color.White)).build()

// Records one wireframe per tint, in order, and checks that each shows its own tint.
private fun assertRecordedTints(
    composeTestRule: ComposeContentTestRule,
    tints: List<Color>,
    content: @Composable () -> Unit
) {
    // Given
    val testedRecorder = ComposeRecordingTestFixture(InstrumentationRegistry.getInstrumentation().targetContext)
    val previousInspectorFlag = isDebugInspectorInfoEnabled
    isDebugInspectorInfoEnabled = false
    try {
        composeTestRule.setContent { Row(Modifier.padding(16.dp).testTag("icons")) { content() } }
        val node = composeTestRule.onNodeWithTag("icons", useUnmergedTree = true).fetchSemanticsNode()

        // When
        val wireframes = composeTestRule.runOnIdle { testedRecorder.map(node) }

        // Then
        assertEquals(tints.size, wireframes.size)
        assertEquals(tints.size, wireframes.map { it.resourceId }.toSet().size)
        wireframes.zip(tints).forEach { (wireframe, tint) ->
            assertEquals(false, wireframe.isEmpty)
            val recorded = testedRecorder.decode(wireframe)
            val center = recorded.getPixel(recorded.width / 2, recorded.height / 2)
            assertSimilar((tint.red * 255).toInt(), AndroidColor.red(center))
            assertSimilar((tint.green * 255).toInt(), AndroidColor.green(center))
            assertSimilar((tint.blue * 255).toInt(), AndroidColor.blue(center))
            assertEquals(255, AndroidColor.alpha(center))
            assertEquals(0, AndroidColor.alpha(recorded.getPixel(0, 0)))
        }
        assertEquals(0, testedRecorder.pendingJobs)
    } finally {
        isDebugInspectorInfoEnabled = previousInspectorFlag
    }
}

private fun twoColorVector(): ImageVector = ImageVector.Builder(
    defaultWidth = 32.dp,
    defaultHeight = 32.dp,
    viewportWidth = 32f,
    viewportHeight = 32f,
    autoMirror = true
).addPath(addPathNodes("M0,0 L16,0 L16,32 L0,32 Z"), fill = SolidColor(Color.Red))
    .addPath(addPathNodes("M16,0 L32,0 L32,32 L16,32 Z"), fill = SolidColor(Color.Green))
    .build()

private fun Bitmap.centerPixel(): Int = getPixel(width / 2, height / 2)

// Records the images under the content and returns what each recorded resource shows.
private fun recordBitmaps(composeTestRule: ComposeContentTestRule, content: @Composable () -> Unit): List<Bitmap> {
    val testedRecorder = ComposeRecordingTestFixture(InstrumentationRegistry.getInstrumentation().targetContext)
    val previousInspectorFlag = isDebugInspectorInfoEnabled
    isDebugInspectorInfoEnabled = false
    try {
        composeTestRule.setContent { Row(Modifier.padding(16.dp).testTag("icons")) { content() } }
        val node = composeTestRule.onNodeWithTag("icons", useUnmergedTree = true).fetchSemanticsNode()
        val wireframes = composeTestRule.runOnIdle { testedRecorder.map(node) }
        return wireframes.map { testedRecorder.decode(it) }
    } finally {
        isDebugInspectorInfoEnabled = previousInspectorFlag
    }
}

// Lossy WebP shifts a solid colour by up to 5 per channel, so keep a margin.
private fun assertSimilar(expectedChannel: Int, actualChannel: Int) =
    assertEquals(expectedChannel.toDouble(), actualChannel.toDouble(), 10.0)
