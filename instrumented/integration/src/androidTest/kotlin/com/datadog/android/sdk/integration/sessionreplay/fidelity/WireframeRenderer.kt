/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sdk.integration.sessionreplay.fidelity

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.datadog.android.sessionreplay.WIREFRAME_TYPE_IMAGE
import com.datadog.android.sessionreplay.WIREFRAME_TYPE_PLACEHOLDER
import com.datadog.android.sessionreplay.WIREFRAME_TYPE_SHAPE
import com.datadog.android.sessionreplay.WIREFRAME_TYPE_TEXT
import com.google.gson.JsonObject
import java.util.Locale

/**
 * Draws Session Replay wireframes onto a [Bitmap], the way a player would. Wireframe coordinates
 * and sizes are density-normalized, so everything is scaled by [density] on the way in.
 */
internal class WireframeRenderer(
    private val density: Float,
    private val resources: Map<String, ByteArray> = emptyMap()
) {

    internal class Result(val bitmap: Bitmap, val unresolvedImageCount: Int)

    private var unresolvedImageCount = 0

    fun render(wireframes: List<JsonObject>, widthPx: Int, heightPx: Int): Result {
        unresolvedImageCount = 0
        val bitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        wireframes.forEach { drawWireframe(canvas, it) }
        return Result(bitmap, unresolvedImageCount)
    }

    /**
     * The part of the wireframe that is actually shown, in the same pixel space as the render.
     */
    fun visibleBoundsOf(wireframe: JsonObject): RectF = wireframe.visibleBoundsPx(density)

    // region Internal

    private fun drawWireframe(canvas: Canvas, wireframe: JsonObject) {
        // webview and embedded content wireframes are hidden with an update rather than removed
        if (wireframe.get("isVisible")?.asBoolean == false) {
            return
        }
        val bounds = wireframe.boundsPx(density)
        val visibleBounds = wireframe.visibleBoundsPx(density)
        if (visibleBounds.isEmpty) {
            return
        }

        canvas.save()
        canvas.clipRect(visibleBounds)
        when (wireframe.get("type")?.asString) {
            WIREFRAME_TYPE_SHAPE -> drawShape(canvas, wireframe, bounds)
            WIREFRAME_TYPE_TEXT -> {
                drawShape(canvas, wireframe, bounds)
                drawText(canvas, wireframe, bounds)
            }
            WIREFRAME_TYPE_IMAGE -> {
                drawShape(canvas, wireframe, bounds)
                drawImage(canvas, wireframe, bounds)
            }
            WIREFRAME_TYPE_PLACEHOLDER -> drawPlaceholder(canvas, wireframe, bounds)
            WIREFRAME_TYPE_WEBVIEW -> {
                drawShape(canvas, wireframe, bounds)
                drawCenteredLabel(canvas, bounds, WEBVIEW_LABEL, DEFAULT_TEXT_SIZE_DP)
            }
            WIREFRAME_TYPE_EMBEDDED_CONTENT -> {
                drawShape(canvas, wireframe, bounds)
                drawCenteredLabel(canvas, bounds, EMBEDDED_CONTENT_LABEL, DEFAULT_TEXT_SIZE_DP)
            }
        }
        canvas.restore()
    }

    private fun drawShape(canvas: Canvas, wireframe: JsonObject, bounds: RectF) {
        val shapeStyle = wireframe.getAsJsonObject("shapeStyle")
        val border = wireframe.getAsJsonObject("border")
        val opacity = shapeStyle?.get("opacity")?.asFloat ?: 1f
        val cornerRadius = (shapeStyle?.get("cornerRadius")?.asFloat ?: 0f) * density

        val fillColor = parseColor(shapeStyle?.get("backgroundColor")?.asString)
        if (fillColor != null) {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = fillColor
                alpha = (Color.alpha(fillColor) * opacity).toInt()
            }
            canvas.drawRoundRect(bounds, cornerRadius, cornerRadius, paint)
        }

        val borderColor = parseColor(border?.get("color")?.asString)
        val borderWidth = (border?.get("width")?.asFloat ?: 0f) * density
        if (borderColor != null && borderWidth > 0f) {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = borderColor
                alpha = (Color.alpha(borderColor) * opacity).toInt()
                style = Paint.Style.STROKE
                strokeWidth = borderWidth
            }
            val halfBorderWidth = borderWidth / 2f
            val strokeBounds = RectF(bounds).apply { inset(halfBorderWidth, halfBorderWidth) }
            canvas.drawRoundRect(strokeBounds, cornerRadius, cornerRadius, paint)
        }
    }

    private fun drawText(canvas: Canvas, wireframe: JsonObject, bounds: RectF) {
        val text = wireframe.get("text")?.asString.orEmpty()
        if (text.isEmpty()) {
            return
        }
        val textStyle = wireframe.getAsJsonObject("textStyle")
        val padding = wireframe.getAsJsonObject("textPosition")?.getAsJsonObject("padding")
        val alignment = wireframe.getAsJsonObject("textPosition")?.getAsJsonObject("alignment")

        // TextPaint has its own `density` field, so the scale is captured before entering apply
        val textSizePx = (textStyle?.get("size")?.asFloat ?: DEFAULT_TEXT_SIZE_DP) * density
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = parseColor(textStyle?.get("color")?.asString) ?: Color.BLACK
            textSize = textSizePx
            typeface = resolveTypeface(textStyle?.get("family")?.asString)
        }

        val paddingLeft = (padding?.get("left")?.asFloat ?: 0f) * density
        val paddingTop = (padding?.get("top")?.asFloat ?: 0f) * density
        val paddingRight = (padding?.get("right")?.asFloat ?: 0f) * density
        val paddingBottom = (padding?.get("bottom")?.asFloat ?: 0f) * density

        val contentWidth = (bounds.width() - paddingLeft - paddingRight).toInt().coerceAtLeast(1)
        val layoutAlignment = when (alignment?.get("horizontal")?.asString) {
            "center" -> Layout.Alignment.ALIGN_CENTER
            "right" -> Layout.Alignment.ALIGN_OPPOSITE
            else -> Layout.Alignment.ALIGN_NORMAL
        }
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, contentWidth)
            .setAlignment(layoutAlignment)
            // TextView includes the font's top and bottom padding unless told otherwise, and wireframes cannot say so
            .setIncludePad(true)
            .build()

        val availableHeight = bounds.height() - paddingTop - paddingBottom
        val offsetY = when (alignment?.get("vertical")?.asString) {
            "center" -> (availableHeight - layout.height) / 2f
            "bottom" -> availableHeight - layout.height
            else -> 0f
        }

        canvas.save()
        canvas.translate(bounds.left + paddingLeft, bounds.top + paddingTop + offsetY)
        layout.draw(canvas)
        canvas.restore()
    }

    private fun drawImage(canvas: Canvas, wireframe: JsonObject, bounds: RectF) {
        if (wireframe.get("isEmpty")?.asBoolean == true) {
            canvas.drawRect(bounds, Paint().apply { color = EMPTY_IMAGE_COLOR })
            return
        }
        val bitmap = wireframe.imageBytes(resources)?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        if (bitmap == null) {
            unresolvedImageCount++
            return
        }
        canvas.drawBitmap(bitmap, null, bounds, Paint(Paint.FILTER_BITMAP_FLAG))
        bitmap.recycle()
    }

    // Same look as the dd-sdk-ios snapshot renderer, so both platforms' references read alike
    private fun drawPlaceholder(canvas: Canvas, wireframe: JsonObject, bounds: RectF) {
        canvas.drawRect(bounds, Paint().apply { color = PLACEHOLDER_COLOR })
        val borderWidth = PLACEHOLDER_BORDER_WIDTH_DP * density
        val borderPaint = Paint().apply {
            color = Color.BLACK
            style = Paint.Style.STROKE
            strokeWidth = borderWidth
        }
        val halfBorderWidth = borderWidth / 2f
        canvas.drawRect(RectF(bounds).apply { inset(halfBorderWidth, halfBorderWidth) }, borderPaint)
        val label = wireframe.get("label")?.asString ?: PLACEHOLDER_LABEL
        drawCenteredLabel(canvas, bounds, label, PLACEHOLDER_TEXT_SIZE_DP)
    }

    private fun drawCenteredLabel(canvas: Canvas, bounds: RectF, label: String, sizeDp: Float) {
        val sizePx = sizeDp * density
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = sizePx
            textAlign = Paint.Align.CENTER
        }
        val baseline = bounds.centerY() - (paint.ascent() + paint.descent()) / 2f
        canvas.drawText(label, bounds.centerX(), baseline, paint)
    }

    private fun resolveTypeface(family: String?): Typeface {
        val firstFamily = family?.split(',')?.firstOrNull()?.trim()?.lowercase(Locale.US)
        return if (firstFamily.isNullOrEmpty()) {
            Typeface.DEFAULT
        } else {
            Typeface.create(firstFamily, Typeface.NORMAL)
        }
    }

    // endregion

    companion object {
        private const val DEFAULT_TEXT_SIZE_DP = 14f
        private const val PLACEHOLDER_TEXT_SIZE_DP = 24f
        private const val PLACEHOLDER_BORDER_WIDTH_DP = 4f
        private const val PLACEHOLDER_LABEL = "Placeholder"
        private const val WEBVIEW_LABEL = "WebView"
        private const val EMBEDDED_CONTENT_LABEL = "Embedded Content"
        private const val WIREFRAME_TYPE_WEBVIEW = "webview"
        private const val WIREFRAME_TYPE_EMBEDDED_CONTENT = "embedded_content"
        private val PLACEHOLDER_COLOR = Color.parseColor("#A9A9A9")
        private val EMPTY_IMAGE_COLOR = Color.parseColor("#EEEEEE")
    }
}
