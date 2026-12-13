/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition.mapper

import android.graphics.Bitmap
import android.graphics.Canvas
import android.text.Spanned
import android.text.style.CharacterStyle
import android.text.style.DrawableMarginSpan
import android.text.style.IconMarginSpan
import android.text.style.ParagraphStyle
import android.text.style.ReplacementSpan
import android.widget.TextView
import com.datadog.android.api.InternalLogger
import com.datadog.android.sessionreplay.internal.composition.callApplication

internal fun interface TextViewTextRasterizer {
    fun rasterize(view: TextView): Bitmap?
}

/** Draw the text layout alone; compound drawables and the View hierarchy are never included. */
internal class DefaultTextViewTextRasterizer(
    private val internalLogger: InternalLogger = InternalLogger.UNBOUND
) : TextViewTextRasterizer {
    @Suppress("ReturnCount", "UnsafeThirdPartyFunctionCall")
    override fun rasterize(view: TextView): Bitmap? {
        val layout = view.layout ?: return null
        if (!drawsOnlyGlyphs(layout.text)) return null
        val width = view.width
        val height = view.height
        if (width <= 0 || height <= 0 || width.toLong() * height > MAX_TEXT_PIXELS) return null
        val pixels = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        var completed = false
        return try {
            val canvas = Canvas(pixels)
            canvas.translate(
                (view.totalPaddingLeft - view.scrollX).toFloat(),
                (view.totalPaddingTop - view.scrollY).toFloat()
            )
            // Layout.draw runs application span callbacks.
            internalLogger.callApplication({ "Failed to rasterize TextView text" }) {
                layout.draw(canvas)
                pixels
            }.also { completed = it != null }
        } finally {
            if (!completed) pixels.recycle()
        }
    }

    /**
     * Text-only pixels skip text detection and image privacy, so every drawing span must be a framework span
     * that cannot paint images. Application and library spans can set shaders or draw bitmaps.
     */
    @Suppress("UnsafeThirdPartyFunctionCall") // The range covers the spanned text.
    private fun drawsOnlyGlyphs(text: CharSequence): Boolean {
        if (text !is Spanned) return true
        val characterSpans = text.getSpans(0, text.length, CharacterStyle::class.java)
        val paragraphSpans = text.getSpans(0, text.length, ParagraphStyle::class.java)
        return characterSpans.all { it !is ReplacementSpan && it.isFrameworkSpan() } &&
            paragraphSpans.all { it !is IconMarginSpan && it !is DrawableMarginSpan && it.isFrameworkSpan() }
    }

    private fun Any.isFrameworkSpan(): Boolean = javaClass.name.startsWith(FRAMEWORK_SPAN_PACKAGE)

    private companion object {
        const val MAX_TEXT_PIXELS = 4_000_000L
        const val FRAMEWORK_SPAN_PACKAGE = "android."
    }
}
