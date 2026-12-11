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
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * Checks the property checker on hand-made views and wireframes, so that an issue it reports can be
 * blamed on the wireframe and a missing one cannot hide behind a checker that never fires.
 */
internal class ViewPropertyCheckerTest {

    // density is 2, so a dp is two pixels: the view is 100x30dp at (10, 20)dp
    private val frame = Rect(20, 40, 220, 100)
    private val tested = ViewPropertyChecker(density = DENSITY, resources = emptyMap())

    @Test
    fun reportsNothingWhenWireframeMatchesView() {
        // When
        val issues = tested.check(textView(), listOf(textWireframe()))

        // Then
        assertThat(issues).isEmpty()
    }

    @Test
    fun reportsBoundsThatAreOff() {
        // When
        val issues = tested.check(textView(), listOf(textWireframe(x = 14)))

        // Then
        assertThat(propertiesOf(issues)).contains("bounds")
    }

    @Test
    fun reportsDifferentText() {
        // When
        val issues = tested.check(textView(), listOf(textWireframe(text = "Other")))

        // Then
        assertThat(propertiesOf(issues)).containsOnly("text")
    }

    @Test
    fun reportsDifferentColor() {
        // When
        val issues = tested.check(textView(), listOf(textWireframe(color = "#00ff00ff")))

        // Then
        assertThat(propertiesOf(issues)).containsOnly("textColor")
    }

    @Test
    fun reportsDifferentTextSize() {
        // When
        val issues = tested.check(textView(), listOf(textWireframe(size = 18)))

        // Then
        assertThat(propertiesOf(issues)).containsOnly("textSize")
    }

    @Test
    fun reportsPaddingThatPutsTheTextBlockElsewhere() {
        // When
        val issues = tested.check(textView(), listOf(textWireframe(paddingLeft = 5)))

        // Then
        assertThat(propertiesOf(issues)).containsOnly("textHorizontalAnchor")
    }

    @Test
    fun reportsBoxNarrowerThanTheTextItHolds() {
        // When
        val issues = tested.check(textView(), listOf(textWireframe(width = 19)))

        // Then
        assertThat(propertiesOf(issues)).contains("textBoxTooNarrow")
    }

    @Test
    fun reportsTextThatIsNotWhereTheWireframeCentersItVertically() {
        // When
        val issues = tested.check(textView(), listOf(textWireframe(vertical = "center")))

        // Then
        assertThat(propertiesOf(issues)).containsOnly("textVerticalAnchor")
    }

    @Test
    fun reportsRightAlignedTextThatSitsOnTheLeft() {
        // When
        val issues = tested.check(textView(), listOf(textWireframe(horizontal = "right")))

        // Then
        assertThat(propertiesOf(issues)).containsOnly("textHorizontalAnchor")
    }

    @Test
    fun acceptsTextThatIsCenteredAsTheWireframeSays() {
        // Given
        val centered = textView(block = RectF(CENTERED_LEFT, CENTERED_TOP, CENTERED_RIGHT, CENTERED_BOTTOM))

        // When
        val issues = tested.check(centered, listOf(textWireframe(horizontal = "center", vertical = "center")))

        // Then
        assertThat(issues).isEmpty()
    }

    @Test
    fun skipsTheBoundsOfATransformedView() {
        // Given
        val transformed = textView(isTransformed = true)

        // When
        val issues = tested.check(transformed, listOf(textWireframe(width = 150)))

        // Then
        assertThat(issues).isEmpty()
    }

    @Test
    fun reportsBackgroundOfAViewWithNoWireframeOfItsOwn() {
        // When
        val issues = tested.check(textView(backgroundInk = frame), emptyList())

        // Then
        assertThat(propertiesOf(issues)).containsOnly("backgroundInk")
    }

    @Test
    fun acceptsBackgroundOfAViewWithNoWireframeOfItsOwn() {
        // Given
        val inset = Rect(20, 52, 220, 88)
        val background = JsonParser.parseString(
            """{"id":2,"type":"shape","x":10,"y":26,"width":100,"height":18,"shapeStyle":{"backgroundColor":"#ff0000ff"}}"""
        ).asJsonObject

        // When
        val issues = tested.check(textView(backgroundInk = inset), listOf(background))

        // Then
        assertThat(issues).isEmpty()
    }

    @Test
    fun reportsBackgroundImageThatPaintsLessThanTheViewDoes() {
        // Given
        val checker = ViewPropertyChecker(DENSITY, mapOf(IMAGE_ID to png(opaque = Rect(10, 10, 30, 30))))

        // When
        val issues = checker.check(textView(backgroundInk = frame), listOf(textWireframe(), imageWireframe()))

        // Then
        assertThat(propertiesOf(issues)).containsOnly("backgroundInk")
    }

    @Test
    fun acceptsBackgroundImageThatPaintsWhereTheViewPaintsIt() {
        // Given
        val checker = ViewPropertyChecker(DENSITY, mapOf(IMAGE_ID to png(opaque = Rect(0, 0, 40, 40))))

        // When
        val issues = checker.check(textView(backgroundInk = frame), listOf(textWireframe(), imageWireframe()))

        // Then
        assertThat(issues).isEmpty()
    }

    @Test
    fun reportsBackgroundThatPaintsOutsideWhereTheViewPaintsIt() {
        // Given
        val inset = Rect(20, 52, 220, 88)
        val view = textView(backgroundInk = inset)

        // When
        val issues = tested.check(view, listOf(textWireframe(backgroundColor = "#ff0000ff")))

        // Then
        assertThat(propertiesOf(issues)).containsOnly("backgroundInk")
    }

    @Test
    fun acceptsBackgroundThatPaintsWhereTheViewPaintsIt() {
        // Given
        val inset = Rect(20, 52, 220, 88)
        val view = textView(backgroundInk = inset)
        val background = JsonParser.parseString(
            """{"id":2,"type":"shape","x":10,"y":26,"width":100,"height":18,"shapeStyle":{"backgroundColor":"#ff0000ff"}}"""
        ).asJsonObject

        // When
        val issues = tested.check(view, listOf(background, textWireframe()))

        // Then
        assertThat(issues).isEmpty()
    }

    // region Internal

    private fun propertiesOf(issues: List<PropertyIssue>): List<String> = issues.map { it.property }

    private fun textView(
        backgroundInk: Rect? = null,
        block: RectF = RectF(frame.left.toFloat(), frame.top.toFloat(), frame.left + 40f, frame.top + 30f),
        isTransformed: Boolean = false
    ): ViewInfo {
        val text = TextProperties(
            text = TEXT,
            color = Color.rgb(RED, 0, 0),
            sizePx = SIZE_DP * DENSITY,
            block = block
        )
        return ViewInfo(
            className = "TextView",
            wireframeId = ID,
            bounds = frame,
            properties = ViewProperties(
                frame,
                isTransformed = isTransformed,
                text = text,
                backgroundInk = backgroundInk
            )
        )
    }

    @Suppress("LongParameterList")
    private fun textWireframe(
        x: Int = 10,
        width: Int = 100,
        text: String = TEXT,
        color: String = "#ff0000ff",
        size: Int = SIZE_DP.toInt(),
        paddingLeft: Int = 0,
        horizontal: String = "left",
        vertical: String = "top",
        backgroundColor: String? = null
    ): JsonObject {
        val shapeStyle = backgroundColor?.let { ""","shapeStyle":{"backgroundColor":"$it"}""" }.orEmpty()
        return JsonParser.parseString(
            """{"id":$ID,"type":"text","x":$x,"y":20,"width":$width,"height":30,"text":"$text",""" +
                """"textStyle":{"color":"$color","size":$size},""" +
                """"textPosition":{"padding":{"left":$paddingLeft},"alignment":{"horizontal":"$horizontal","vertical":"$vertical"}}$shapeStyle}"""
        ).asJsonObject
    }

    private fun imageWireframe(): JsonObject {
        return JsonParser.parseString(
            """{"id":2,"type":"image","x":10,"y":20,"width":100,"height":30,"resourceId":"$IMAGE_ID"}"""
        ).asJsonObject
    }

    private fun png(opaque: Rect): ByteArray {
        val bitmap = Bitmap.createBitmap(IMAGE_SIZE, IMAGE_SIZE, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).drawRect(opaque, Paint().apply { color = Color.BLACK })
        return ByteArrayOutputStream().use {
            bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it)
            it.toByteArray()
        }
    }

    // endregion

    private companion object {
        const val DENSITY = 2f
        const val ID = 1L
        const val TEXT = "Hello"
        const val SIZE_DP = 14f
        const val RED = 255
        const val IMAGE_ID = "image"
        const val IMAGE_SIZE = 40
        const val PNG_QUALITY = 100
        const val CENTERED_LEFT = 100f
        const val CENTERED_TOP = 55f
        const val CENTERED_RIGHT = 140f
        const val CENTERED_BOTTOM = 85f
    }
}
