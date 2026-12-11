/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sdk.integration.sessionreplay.fidelity

import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import com.datadog.android.sessionreplay.WIREFRAME_TYPE_IMAGE
import com.datadog.android.sessionreplay.WIREFRAME_TYPE_TEXT
import com.google.gson.JsonObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

/**
 * Compares what a view really is with what its wireframes say, with no pixels involved: bounds,
 * text, color, size, where the text block sits, and where the background paints. Nothing is
 * checked against the SDK's own arithmetic, so a mismatch is a wireframe that misrepresents the
 * view. It assumes nothing is masked.
 */
internal class ViewPropertyChecker(
    private val density: Float,
    private val resources: Map<String, ByteArray>
) {

    fun check(view: ViewInfo, wireframes: List<JsonObject>): List<PropertyIssue> {
        val own = wireframes.firstOrNull { it.get("id")?.asLong == view.wireframeId }
        val issues = mutableListOf<PropertyIssue>()
        val properties = view.properties
        if (own != null) {
            if (!properties.isTransformed) {
                checkBounds(view, own, issues)
            }
            val text = properties.text
            if (text != null && own.get("type")?.asString == WIREFRAME_TYPE_TEXT) {
                checkText(view, own, text, issues)
            }
        }
        if (properties.backgroundInk != null) {
            checkBackgroundInk(view, wireframes, issues)
        }
        return issues
    }

    // region Internal

    private fun checkBounds(view: ViewInfo, own: JsonObject, issues: MutableList<PropertyIssue>) {
        val frame = view.properties.frame
        val expected = floatArrayOf(
            frame.left / density,
            frame.top / density,
            frame.width() / density,
            frame.height() / density
        )
        val actual = floatArrayOf(
            own.get("x").asFloat,
            own.get("y").asFloat,
            own.get("width").asFloat,
            own.get("height").asFloat
        )
        if (expected.indices.any { abs(expected[it] - actual[it]) > BOUNDS_TOLERANCE_DP }) {
            issues.add(PropertyIssue(view, "bounds", expected.format(), actual.format()))
        }
    }

    private fun checkText(view: ViewInfo, own: JsonObject, text: TextProperties, issues: MutableList<PropertyIssue>) {
        val wireframeText = own.get("text")?.asString.orEmpty()
        if (text.text.isNotEmpty() && wireframeText != text.text) {
            issues.add(PropertyIssue(view, "text", text.text, wireframeText))
        }

        val textStyle = own.getAsJsonObject("textStyle")
        val wireframeColor = parseRgb(textStyle?.get("color")?.asString)
        if (wireframeColor == null || !isSameColor(wireframeColor, text.color)) {
            issues.add(
                PropertyIssue(view, "textColor", rgbString(text.color), textStyle?.get("color")?.asString ?: "none")
            )
        }

        val expectedSize = text.sizePx / density
        val wireframeSize = textStyle?.get("size")?.asFloat
        if (wireframeSize == null || abs(wireframeSize - expectedSize) > SIZE_TOLERANCE_DP) {
            issues.add(PropertyIssue(view, "textSize", "%.1f".format(Locale.US, expectedSize), "$wireframeSize"))
        }

        text.block?.let { checkTextBlock(view, own, it, issues) }
    }

    // Where the text block sits is compared on the anchor the wireframe's alignment names (an edge or
    // the middle), because that is the only position the player can derive from padding and alignment.
    private fun checkTextBlock(view: ViewInfo, own: JsonObject, block: RectF, issues: MutableList<PropertyIssue>) {
        val position = own.getAsJsonObject("textPosition")
        val padding = position?.getAsJsonObject("padding")
        val alignment = position?.getAsJsonObject("alignment")
        fun padding(side: String) = padding?.get(side)?.asFloat ?: 0f

        val contentLeft = own.get("x").asFloat + padding("left")
        val contentRight = own.get("x").asFloat + own.get("width").asFloat - padding("right")
        val contentTop = own.get("y").asFloat + padding("top")
        val contentBottom = own.get("y").asFloat + own.get("height").asFloat - padding("bottom")

        val blockWidth = block.width() / density
        val blockHeight = block.height() / density
        // wireframes are in whole dp, so a wrap_content text can get a box a fraction of a dp too narrow
        if (blockWidth > contentRight - contentLeft + FIT_TOLERANCE_DP) {
            issues.add(
                PropertyIssue(
                    view,
                    "textBoxTooNarrow",
                    "text ${"%.1f".format(Locale.US, blockWidth)}dp wide",
                    "box content ${"%.1f".format(Locale.US, contentRight - contentLeft)}dp wide"
                )
            )
        }
        if (blockWidth <= contentRight - contentLeft + ANCHOR_TOLERANCE_DP) {
            val horizontal = alignment?.get("horizontal")?.asString
            val (implied, real) = when (horizontal) {
                "center" -> (contentLeft + contentRight) / 2 to block.centerX() / density
                "right" -> contentRight to block.right / density
                else -> contentLeft to block.left / density
            }
            if (abs(implied - real) > ANCHOR_TOLERANCE_DP) {
                issues.add(
                    PropertyIssue(view, "textHorizontalAnchor", anchor(horizontal ?: "left", real), anchor("", implied))
                )
            }
        }
        if (blockHeight <= contentBottom - contentTop + ANCHOR_TOLERANCE_DP) {
            val vertical = alignment?.get("vertical")?.asString
            val (implied, real) = when (vertical) {
                "center" -> (contentTop + contentBottom) / 2 to block.centerY() / density
                "bottom" -> contentBottom to block.bottom / density
                else -> contentTop to block.top / density
            }
            if (abs(implied - real) > ANCHOR_TOLERANCE_DP) {
                issues.add(
                    PropertyIssue(view, "textVerticalAnchor", anchor(vertical ?: "top", real), anchor("", implied))
                )
            }
        }
    }

    private fun checkBackgroundInk(view: ViewInfo, wireframes: List<JsonObject>, issues: MutableList<PropertyIssue>) {
        val frame = view.properties.frame
        val expected = checkNotNull(view.properties.backgroundInk)
        val actual = wireframes
            .filter { overlapRatio(RectF(frame), it.boundsPx(density)) >= BACKGROUND_MIN_OVERLAP }
            .mapNotNull { inkOf(it) }
            .reduceOrNull { accumulated, ink -> RectF(accumulated).apply { union(ink) } }
        if (actual == null) {
            issues.add(PropertyIssue(view, "backgroundInk", expected.toDpString(), "none"))
            return
        }
        val edges = listOf(
            expected.left - actual.left,
            expected.top - actual.top,
            expected.right - actual.right,
            expected.bottom - actual.bottom
        )
        if (edges.any { abs(it) / density > INK_TOLERANCE_DP }) {
            issues.add(PropertyIssue(view, "backgroundInk", expected.toDpString(), actual.toDpString()))
        }
    }

    // The part of a wireframe that paints a background: its fill or border, or what its image draws.
    private fun inkOf(wireframe: JsonObject): RectF? {
        val bounds = wireframe.boundsPx(density)
        val hasFill = wireframe.getAsJsonObject("shapeStyle")?.let {
            Color.alpha(parseColor(it.get("backgroundColor")?.asString) ?: 0) > 0 &&
                (it.get("opacity")?.asFloat ?: 1f) > 0
        } ?: false
        val hasBorder = (wireframe.getAsJsonObject("border")?.get("width")?.asFloat ?: 0f) > 0f
        if (wireframe.get("type")?.asString == WIREFRAME_TYPE_IMAGE) {
            return imageInk(wireframe, bounds) ?: bounds.takeIf { hasFill || hasBorder }
        }
        return bounds.takeIf { hasFill || hasBorder }
    }

    private fun imageInk(wireframe: JsonObject, bounds: RectF): RectF? {
        val bytes = wireframe.imageBytes(resources) ?: return null
        val sampling = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, this)
            inSampleSize = max(1, max(outWidth, outHeight) / MAX_IMAGE_SIDE_PX)
            inJustDecodeBounds = false
        }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, sampling) ?: return null
        val ink = inkBoundsOf(bitmap)
        val width = bitmap.width.toFloat()
        val height = bitmap.height.toFloat()
        bitmap.recycle()
        return ink?.let {
            RectF(
                bounds.left + bounds.width() * it.left / width,
                bounds.top + bounds.height() * it.top / height,
                bounds.left + bounds.width() * it.right / width,
                bounds.top + bounds.height() * it.bottom / height
            )
        }
    }

    private fun parseRgb(hex: String?): Int? = parseColor(hex)?.let {
        Color.rgb(Color.red(it), Color.green(it), Color.blue(it))
    }

    private fun isSameColor(first: Int, second: Int): Boolean {
        return abs(Color.red(first) - Color.red(second)) <= COLOR_TOLERANCE &&
            abs(Color.green(first) - Color.green(second)) <= COLOR_TOLERANCE &&
            abs(Color.blue(first) - Color.blue(second)) <= COLOR_TOLERANCE
    }

    private fun rgbString(color: Int): String {
        return "#%02x%02x%02x".format(Locale.US, Color.red(color), Color.green(color), Color.blue(color))
    }

    private fun anchor(name: String, dp: Float): String = "$name ${"%.1f".format(Locale.US, dp)}dp".trim()

    private fun FloatArray.format(): String = joinToString(prefix = "[", postfix = "]") { "%.1f".format(Locale.US, it) }

    private fun Rect.toDpString(): String = RectF(this).toDpString()

    private fun RectF.toDpString(): String {
        return listOf(left, top, right, bottom).joinToString(prefix = "[", postfix = "]dp") {
            "%.1f".format(Locale.US, it / density)
        }
    }

    // endregion

    private companion object {
        const val BOUNDS_TOLERANCE_DP = 1f
        const val SIZE_TOLERANCE_DP = 0.5f
        const val ANCHOR_TOLERANCE_DP = 1.5f
        const val INK_TOLERANCE_DP = 1.5f
        const val FIT_TOLERANCE_DP = 0.05f
        const val COLOR_TOLERANCE = 1
        const val BACKGROUND_MIN_OVERLAP = 0.5f
        const val MAX_IMAGE_SIDE_PX = 512
    }
}
