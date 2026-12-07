/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.internal.utils

import android.content.Context
import android.graphics.Bitmap
import androidx.annotation.UiThread
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.VectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.ScaleFactor
import androidx.compose.ui.platform.InspectableValue
import androidx.compose.ui.semantics.SemanticsNode
import com.datadog.android.api.InternalLogger

/**
 * Draws a painter the way its paint modifier does, so the snapshot keeps the modifier tint, alpha and draw size,
 * when its bitmap does not show the color the user sees: an ALPHA_8 mask, an ARGB_8888 bitmap drawn with a color
 * filter, or a vector painter, whose own tint Compose may apply only when drawing.
 */
internal class PainterSnapshotResolver(
    private val reflectionUtils: ReflectionUtils,
    private val painterBitmapSnapshotter: PainterBitmapSnapshotter = PainterBitmapSnapshotter()
) {

    @UiThread
    fun registerMemoryCallbacks(applicationContext: Context, internalLogger: InternalLogger) {
        painterBitmapSnapshotter.registerMemoryCallbacks(applicationContext, internalLogger)
    }

    @UiThread
    fun resolveSnapshot(
        source: Bitmap,
        painter: Painter,
        semanticsNode: SemanticsNode,
        contentScale: ContentScale?,
        internalLogger: InternalLogger
    ): Bitmap? {
        // PainterElement exposes its tint through public inspector properties, independently of
        // debug inspector flags.
        val modifier = reflectionUtils.getPainterModifierInfo(semanticsNode)?.modifier as? InspectableValue
        val properties = modifier?.inspectableElements
        val colorFilter = properties?.firstOrNull { it.name == "colorFilter" }?.value as? ColorFilter
        val alpha = properties?.firstOrNull { it.name == "alpha" }?.value as? Float ?: 1f
        val drawSize = if (isColorMissingFromBitmap(source, painter, colorFilter)) {
            resolveDrawSize(semanticsNode, painter, contentScale ?: ContentScale.Fit, internalLogger)
        } else {
            null
        }
        return drawSize?.let { size ->
            painterBitmapSnapshotter.snapshot(
                source,
                painter,
                semanticsNode.layoutInfo,
                size,
                alpha,
                colorFilter,
                internalLogger
            )
        }
    }

    // An ARGB_8888 bitmap already holds its colors, so only a color filter changes it. Compose before 1.6 caches a
    // vector as ARGB_8888 and applies its tint when drawing, so a vector painter is always drawn again. Other
    // configurations, such as hardware bitmaps, cannot be drawn on the snapshot canvas.
    private fun isColorMissingFromBitmap(source: Bitmap, painter: Painter, colorFilter: ColorFilter?): Boolean {
        val config = source.config
        return config == Bitmap.Config.ALPHA_8 ||
            (config == Bitmap.Config.ARGB_8888 && (colorFilter != null || painter is VectorPainter))
    }

    private fun resolveDrawSize(
        node: SemanticsNode,
        painter: Painter,
        contentScale: ContentScale,
        internalLogger: InternalLogger
    ): Size? {
        val painterNodeSize = reflectionUtils.getPainterCoordinates(node)?.size ?: node.size
        val nodeSize = Size(painterNodeSize.width.toFloat(), painterNodeSize.height.toFloat())
        val intrinsic = painter.intrinsicSize
        val specified = intrinsic != Size.Unspecified
        val sourceSize = Size(
            if (specified && intrinsic.width.isFinite()) intrinsic.width else nodeSize.width,
            if (specified && intrinsic.height.isFinite()) intrinsic.height else nodeSize.height
        )

        val scale = computeScale(contentScale, sourceSize, nodeSize, internalLogger) ?: return null
        return Size(sourceSize.width * scale.scaleX, sourceSize.height * scale.scaleY)
    }

    // ContentScale may be implemented by the host application. Fatal errors such as OutOfMemoryError propagate.
    @Suppress("TooGenericExceptionCaught")
    private fun computeScale(
        contentScale: ContentScale,
        sourceSize: Size,
        nodeSize: Size,
        internalLogger: InternalLogger
    ): ScaleFactor? {
        return try {
            contentScale.computeScaleFactor(sourceSize, nodeSize)
        } catch (error: Exception) {
            onScaleFailure(error, internalLogger)
        } catch (error: AssertionError) {
            onScaleFailure(error, internalLogger)
        } catch (error: LinkageError) {
            onScaleFailure(error, internalLogger)
        }
    }

    private fun onScaleFailure(error: Throwable, internalLogger: InternalLogger): ScaleFactor? {
        internalLogger.log(
            InternalLogger.Level.ERROR,
            InternalLogger.Target.MAINTAINER,
            { "Failed to resolve Compose painter size" },
            error,
            onlyOnce = true
        )
        return null
    }
}
