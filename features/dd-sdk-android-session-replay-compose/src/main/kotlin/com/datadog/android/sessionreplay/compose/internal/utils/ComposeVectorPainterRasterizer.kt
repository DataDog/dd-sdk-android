/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.internal.utils

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.vector.VectorPainter
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.ceil

/**
 * Paints the application's [VectorPainter] into recorder-owned pixels. Drawing at the size the
 * application last drew lets the painter reuse its cached image: any other size would re-render
 * that shared cache, at the wrong scale for the app's next frame.
 */
internal class ComposeVectorPainterRasterizer {
    @Suppress("UnsafeThirdPartyFunctionCall") // Fresh owned pixels; failed draws release only this output.
    fun render(
        painter: VectorPainter,
        drawSize: Size,
        alpha: Float,
        colorFilter: ColorFilter?,
        density: Density,
        direction: LayoutDirection
    ): Bitmap {
        val pixels = Bitmap.createBitmap(
            ceil(drawSize.width).toInt(),
            ceil(drawSize.height).toInt(),
            Bitmap.Config.ARGB_8888
        )
        var completed = false
        try {
            CanvasDrawScope().draw(density, direction, Canvas(pixels.asImageBitmap()), drawSize) {
                with(painter) { draw(size, alpha, colorFilter) }
            }
            completed = true
            return pixels
        } finally {
            if (!completed) pixels.recycle()
        }
    }

    internal companion object {
        /**
         * The painter's last draw size, unpacked from Compose's packed [Size] value, or the cached
         * image size when the painter has not recorded a usable one.
         */
        @Suppress("UnsafeThirdPartyFunctionCall") // Primitive bit unpacking and finite checks.
        fun drawSize(previousDrawSize: Long?, source: Bitmap): Size {
            if (previousDrawSize != null) {
                val width = Float.fromBits((previousDrawSize ushr Int.SIZE_BITS).toInt())
                val height = Float.fromBits(previousDrawSize.toInt())
                if (isDrawable(width) && isDrawable(height)) return Size(width, height)
            }
            return Size(source.width.toFloat(), source.height.toFloat())
        }

        @Suppress("UnsafeThirdPartyFunctionCall") // Primitive finite check.
        private fun isDrawable(dimension: Float): Boolean = dimension.isFinite() && dimension > 0f
    }
}
