/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition.mapper

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.widget.ListView
import androidx.annotation.UiThread
import com.datadog.android.api.InternalLogger
import com.datadog.android.sessionreplay.internal.composition.PixelRasterBudget
import com.datadog.android.sessionreplay.internal.composition.callApplication

internal data class RasterizedListSelector(val bitmap: Bitmap, val bounds: Rect)

internal fun interface ListSelectorRasterizer {
    /** Nothing is drawn for a selector whose size in pixels [canRasterize] refuses. */
    @UiThread
    fun rasterize(
        view: ListView,
        rasterBudget: PixelRasterBudget,
        canRasterize: (widthPx: Int, heightPx: Int) -> Boolean
    ): RasterizedListSelector?
}

/** Draws only selection chrome; no row or other child content is read or drawn. */
internal class DefaultListSelectorRasterizer(
    private val internalLogger: InternalLogger = InternalLogger.UNBOUND
) : ListSelectorRasterizer {
    // A selector already laid out by ListView.
    @UiThread
    @Suppress("ReturnCount", "UnsafeThirdPartyFunctionCall")
    override fun rasterize(
        view: ListView,
        rasterBudget: PixelRasterBudget,
        canRasterize: (widthPx: Int, heightPx: Int) -> Boolean
    ): RasterizedListSelector? {
        if (!view.isPressed && (!view.hasFocus() || view.isInTouchMode)) return null
        val selector = view.selector ?: return null
        val bounds = Rect(selector.bounds)
        if (bounds.isEmpty || bounds.width().toLong() * bounds.height() > MAX_SELECTOR_PIXELS) return null
        if (!canRasterize(bounds.width(), bounds.height())) return null
        return rasterBudget.reserveAndRasterize(PixelCaptureEligibility.rasterBytes(bounds.width(), bounds.height())) {
            draw(selector, bounds)
        }
    }

    // Owned bitmap and a selector already laid out by ListView.
    @UiThread
    @Suppress("UnsafeThirdPartyFunctionCall")
    private fun draw(selector: Drawable, bounds: Rect): RasterizedListSelector? {
        val bitmap = Bitmap.createBitmap(bounds.width(), bounds.height(), Bitmap.Config.ARGB_8888)
        var completed = false
        return try {
            val canvas = Canvas(bitmap)
            canvas.translate(-bounds.left.toFloat(), -bounds.top.toFloat())
            // The selector is an application drawable.
            internalLogger.callApplication({ "Failed to rasterize a list selector" }) {
                selector.draw(canvas)
                RasterizedListSelector(bitmap, bounds)
            }.also { completed = it != null }
        } finally {
            if (!completed) bitmap.recycle()
        }
    }

    private companion object {
        const val MAX_SELECTOR_PIXELS = 4_000_000L
    }
}
