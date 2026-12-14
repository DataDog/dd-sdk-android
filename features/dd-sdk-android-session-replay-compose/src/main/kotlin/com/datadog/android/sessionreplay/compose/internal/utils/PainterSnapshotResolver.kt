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
import androidx.compose.ui.layout.ModifierInfo
import androidx.compose.ui.layout.ScaleFactor
import androidx.compose.ui.platform.InspectableValue
import androidx.compose.ui.semantics.SemanticsNode
import com.datadog.android.api.InternalLogger

/**
 * Draws a painter the way its paint modifier does, so the snapshot keeps the modifier tint, alpha and draw size,
 * when its bitmap lacks the effects the user sees: an ALPHA_8 mask, an ARGB_8888 bitmap drawn with a color filter or
 * alpha, or a vector painter, which applies its tint, alpha and RTL mirroring only when drawing.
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
        if (!isSnapshotSupported(source)) {
            return null
        }
        // PainterElement exposes its tint through public inspector properties, independently of
        // debug inspector flags.
        val painterInfo = reflectionUtils.getPainterModifierInfo(semanticsNode)
        val properties = (painterInfo?.modifier as? InspectableValue)?.inspectableElements
        val colorFilter = properties?.firstOrNull { it.name == "colorFilter" }?.value as? ColorFilter
        val alpha = properties?.firstOrNull { it.name == "alpha" }?.value as? Float ?: 1f
        val drawSize = if (areEffectsMissingFromBitmap(source, painter, alpha, colorFilter)) {
            resolveDrawSize(
                semanticsNode,
                painterInfo,
                painter,
                contentScale ?: ContentScale.Fit,
                internalLogger
            )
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

    // Checked before reading the painter modifier, so that other configurations, such as hardware bitmaps, which
    // cannot be drawn on the snapshot canvas, skip the lookup.
    private fun isSnapshotSupported(source: Bitmap): Boolean {
        val config = source.config
        return config == Bitmap.Config.ALPHA_8 || config == Bitmap.Config.ARGB_8888
    }

    // An ARGB_8888 bitmap holds its colors without effects, so only a color filter or alpha changes what the user
    // sees. A vector painter caches its bitmap before drawing and applies its tint (before Compose 1.6), alpha and
    // RTL mirroring only when drawing, so it is always drawn again.
    private fun areEffectsMissingFromBitmap(
        source: Bitmap,
        painter: Painter,
        alpha: Float,
        colorFilter: ColorFilter?
    ): Boolean {
        val config = source.config
        return config == Bitmap.Config.ALPHA_8 ||
            (config == Bitmap.Config.ARGB_8888 && (colorFilter != null || alpha != 1f || painter is VectorPainter))
    }

    private fun resolveDrawSize(
        node: SemanticsNode,
        painterInfo: ModifierInfo?,
        painter: Painter,
        contentScale: ContentScale,
        internalLogger: InternalLogger
    ): Size? {
        val painterNodeSize = painterInfo?.attachedCoordinates?.size ?: node.size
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
