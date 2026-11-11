/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.internal.utils

import android.graphics.Bitmap
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.VectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.ModifierInfo
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.unit.IntSize
import com.datadog.android.api.InternalLogger
import com.datadog.android.sessionreplay.compose.internal.data.BitmapInfo
import com.datadog.android.sessionreplay.internal.composition.CompositionSourceImageResources
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Resolves the composition pipeline's source images: painter output, including alpha and tint,
 * rather than the vector's internal ALPHA_8 coverage cache. Only this permitted source image is
 * drawn, never the host. Sources are kept at most at the displayed resolution (with headroom) and
 * [MAX_SOURCE_PIXELS], so large photos are captured scaled down instead of being replaced by a
 * placeholder. Called only on the UI thread.
 */
internal class ComposeSourceImageResolver(
    private val reflectionUtils: ReflectionUtils,
    private val bitmapOf: (Painter, InternalLogger) -> Bitmap?
) {
    private val sourceImageCapture = ComposeSourceImageCapture()
    private val vectorCache = ComposeVectorPainterBitmapCache(reflectionUtils)
    private val vectorRasterizer = ComposeVectorPainterRasterizer()

    /** [canCapture] decides privacy before any pixels are read. */
    @Suppress("ReturnCount", "LongParameterList")
    fun resolve(
        semanticsNode: SemanticsNode,
        modifiers: List<ModifierInfo>,
        displaySizePx: IntSize?,
        internalLogger: InternalLogger,
        sourceImageResources: CompositionSourceImageResources?,
        canCapture: (isContextualImage: Boolean) -> Boolean,
        canReuseSource: (isContextualImage: Boolean) -> Boolean
    ): BitmapInfo? {
        val (painter, contextual) = resolvePainter(semanticsNode, modifiers)
        if (painter == null || !canCapture(contextual)) return null
        val source = bitmapOf(painter, internalLogger) ?: return null
        if (source.width <= 0 || source.height <= 0) return null
        val paint = SourcePaint(
            reflectionUtils.getContentScale(modifiers),
            reflectionUtils.getAlignment(modifiers),
            reflectionUtils.getImageColorFilter(modifiers),
            reflectionUtils.getImageAlpha(modifiers).coerceIn(0f, 1f)
        )
        if (painter is VectorPainter) return captureVector(semanticsNode, painter, source, contextual, paint)
        val scale = captureScale(source, displaySizePx, paint.contentScale)
        if (scale == 1f && paint.isUnmodified && source.config != Bitmap.Config.ALPHA_8) {
            val resources = sourceImageResources?.takeIf { painter is BitmapPainter && canReuseSource(contextual) }
            return copySource(source, contextual, paint, resources)
        }
        // A scaled copy is never registered: its resolution belongs to this display size only.
        val pixels = sourceImageCapture.render(source, paint.alpha, paint.colorFilter, scale) ?: return null
        return BitmapInfo(pixels, contextual, paint.contentScale, paint.alignment)
    }

    private fun resolvePainter(semanticsNode: SemanticsNode, modifiers: List<ModifierInfo>): Pair<Painter?, Boolean> {
        var isContextualImage = false
        var painter = reflectionUtils.getLocalImagePainter(modifiers)
        if (painter == null) {
            isContextualImage = true
            painter = reflectionUtils.getAsyncImagePainter(modifiers)
        }
        if (painter != null && reflectionUtils.isAsyncImagePainter(painter)) {
            isContextualImage = true
            painter = reflectionUtils.getNestedPainter(painter)
        }
        if (painter == null) {
            painter = reflectionUtils.getCoil3AsyncImagePainter(semanticsNode)
        }
        return painter to isContextualImage
    }

    // Positive bounded dimensions; owned cache and rasterizer. Oversized and failed renders return null.
    @Suppress("UnsafeThirdPartyFunctionCall", "ReturnCount")
    private fun captureVector(
        semanticsNode: SemanticsNode,
        painter: VectorPainter,
        source: Bitmap,
        contextual: Boolean,
        paint: SourcePaint
    ): BitmapInfo? {
        if (source.width.toLong() * source.height > MAX_SOURCE_PIXELS) return null
        val density = semanticsNode.layoutInfo.density
        val direction = semanticsNode.layoutInfo.layoutDirection
        val drawSize = ComposeVectorPainterRasterizer.drawSize(
            reflectionUtils.getVectorPreviousDrawSize(painter),
            source
        )
        val captured = vectorCache.capture(painter, source, paint.alpha, paint.colorFilter, density, direction) {
            vectorRasterizer.render(painter, drawSize, paint.alpha, paint.colorFilter, density, direction)
        } ?: return null
        return BitmapInfo(
            captured.bitmap,
            contextual,
            paint.contentScale,
            paint.alignment,
            isShared = captured.isShared
        )
    }

    private fun copySource(
        source: Bitmap,
        contextual: Boolean,
        paint: SourcePaint,
        resources: CompositionSourceImageResources?
    ): BitmapInfo? {
        val resourceId = resources?.findResourceId(source)
        val bitmap = if (resourceId != null) source else sourceImageCapture.copy(source) ?: return null
        if (resourceId == null) resources?.registerSourceCopy(source, bitmap)
        return BitmapInfo(
            bitmap,
            contextual,
            paint.contentScale,
            paint.alignment,
            isShared = true,
            sourceResourceId = resourceId
        )
    }

    /**
     * The downscale applied to [source]: at most [MAX_DISPLAY_OVERSAMPLE] times the displayed
     * resolution on its larger axis, and at most [MAX_SOURCE_PIXELS]. [ContentScale.None] shows source
     * pixels unscaled, so only the pixel budget applies to it.
     */
    @Suppress("UnsafeThirdPartyFunctionCall") // Finite primitive arithmetic on positive dimensions.
    private fun captureScale(source: Bitmap, displaySizePx: IntSize?, contentScale: ContentScale?): Float {
        val area = source.width.toLong() * source.height
        val budgetScale = if (area > MAX_SOURCE_PIXELS) sqrt(MAX_SOURCE_PIXELS.toDouble() / area).toFloat() else 1f
        val hasDisplaySize = displaySizePx != null && displaySizePx.width > 0 && displaySizePx.height > 0
        val displayScale = if (hasDisplaySize && contentScale != ContentScale.None) {
            val widthRatio = displaySizePx.width.toFloat() / source.width
            val heightRatio = displaySizePx.height.toFloat() / source.height
            max(widthRatio, heightRatio) * MAX_DISPLAY_OVERSAMPLE
        } else {
            1f
        }
        return minOf(1f, budgetScale, displayScale)
    }

    private class SourcePaint(
        val contentScale: ContentScale?,
        val alignment: Alignment?,
        val colorFilter: ColorFilter?,
        val alpha: Float
    ) {
        val isUnmodified: Boolean get() = alpha == 1f && colorFilter == null
    }

    private companion object {
        const val MAX_SOURCE_PIXELS = 4_000_000L
        const val MAX_DISPLAY_OVERSAMPLE = 1.5f
    }
}
