/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

// CacheDrawScope's constructor, DrawResult.block and CanvasDrawScope.drawParams are Compose internals.
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package com.datadog.android.sessionreplay.compose.internal.granular

import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BuildDrawCacheParams
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.draw.DrawModifier
import androidx.compose.ui.draw.DrawResult
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.DrawStyle
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ModifierInfo
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.sessionreplay.composition.CapturedBackgroundGradient
import com.datadog.android.internal.sessionreplay.composition.CapturedGradientStop
import com.datadog.android.internal.sessionreplay.composition.CapturedPoint
import com.datadog.android.internal.sessionreplay.composition.CapturedShapeBorder
import com.datadog.android.internal.sessionreplay.composition.CapturedShapeStyle
import com.datadog.android.sessionreplay.compose.internal.reflection.ComposeReflection
import com.datadog.android.sessionreplay.compose.internal.reflection.getSafe
import com.datadog.android.sessionreplay.compose.internal.utils.ReflectionUtils
import com.datadog.android.sessionreplay.utils.DefaultColorStringFormatter
import java.lang.reflect.Field
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

internal data class ComposeDrawingRect(
    val position: Offset,
    val size: Size,
    val style: CapturedShapeStyle,
    val border: CapturedShapeBorder? = null
)
internal data class ResolvedComposeDrawing(val before: List<ComposeDrawingRect>, val after: List<ComposeDrawingRect>)

internal interface ComposeDrawingResolver {
    fun canResolve(modifier: Modifier): Boolean
    fun resolve(node: SemanticsNode, modifier: ModifierInfo, internalLogger: InternalLogger): ResolvedComposeDrawing?
}

/**
 * Records supported drawing commands without reading pixels, drawing content, or allocating a bitmap.
 * An unsupported command stops recording through a preallocated, stackless signal; the rest of
 * CanvasDrawScope still reaches Compose's throwing EmptyCanvas. A linkage failure disables the resolver.
 */
internal class DefaultComposeDrawingResolver : ComposeDrawingResolver {
    private val reflectionUtils = ReflectionUtils()
    private val unsupportedDrawing = UnsupportedDrawingException()
    private val cache = ComposeDrawingCache()

    @Volatile
    private var linkageFailed = false

    override fun canResolve(modifier: Modifier): Boolean =
        !linkageFailed && (callbackField(modifier) != null || isLegacyIndication(modifier))

    private fun callbackField(modifier: Modifier): Field? = when {
        ComposeReflection.DrawBehindElementClass?.isInstance(modifier) == true -> ComposeReflection.OnDrawField
        ComposeReflection.DrawWithContentElementClass?.isInstance(modifier) == true ->
            ComposeReflection.OnDrawFieldOfDrawWithContentElement
        ComposeReflection.DrawWithCacheElementClass?.isInstance(modifier) == true ->
            ComposeReflection.OnBuildDrawCacheField
        else -> null
    }

    @Suppress("DEPRECATION") // Current Material components can still use the legacy indication.
    private fun isLegacyIndication(modifier: Modifier): Boolean = modifier is DrawModifier &&
        modifier.javaClass.name == "androidx.compose.foundation.IndicationModifier"

    @Suppress("ReturnCount", "UnsafeThirdPartyFunctionCall")
    override fun resolve(
        node: SemanticsNode,
        modifier: ModifierInfo,
        internalLogger: InternalLogger
    ): ResolvedComposeDrawing? {
        if (!canResolve(modifier.modifier) || !modifier.coordinates.isAttached) return null
        val dimensions = modifier.coordinates.size
        val density = node.layoutInfo.density
        val direction = node.layoutInfo.layoutDirection
        val key = ComposeDrawingCache.Key(modifier.modifier, dimensions.width, dimensions.height, density, direction)
        cache.get(key)?.let { return it.drawing }
        val size = Size(dimensions.width.toFloat(), dimensions.height.toFloat())
        val reads = ComposeDrawingCache.Reads()
        val recording = Snapshot.observe(readObserver = { reads.add(it) }) {
            record(modifier.modifier, density, direction, size, internalLogger)
        }
        if (recording.cacheable) cache.put(key, recording.drawing, reads)
        return recording.drawing
    }

    private class Recording(val drawing: ResolvedComposeDrawing?, val cacheable: Boolean)

    @Suppress("UnsafeThirdPartyFunctionCall")
    private fun record(
        modifier: Modifier,
        density: Density,
        direction: LayoutDirection,
        size: Size,
        internalLogger: InternalLogger
    ): Recording = try {
        val drawing = drawingFor(modifier, density, direction, size)
        if (drawing == null) {
            Recording(null, cacheable = false)
        } else {
            val base = CanvasDrawScope().apply {
                drawParams.density = density
                drawParams.layoutDirection = direction
                drawParams.size = size
            }
            val recorder = RectangleScope(base)
            drawing(recorder)
            val resolved = if (recorder.contentCalls == 1) {
                ResolvedComposeDrawing(recorder.before, recorder.after)
            } else {
                null
            }
            Recording(resolved, cacheable = true)
        }
    } catch (_: UnsupportedOperationException) {
        // Expected: an unrecorded command, either from this recorder or from Compose's EmptyCanvas.
        Recording(null, cacheable = true)
    } catch (e: LinkageError) {
        linkageFailed = true
        internalLogger.logFailure(
            "Disabling structural Compose drawing capture for an unsupported Compose runtime",
            e
        )
        Recording(null, cacheable = false)
    } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
        // Application draw callbacks can throw any exception; the node keeps its pixel or semantic fallback.
        internalLogger.logFailure("Unable to record a Compose drawing modifier", e)
        Recording(null, cacheable = false)
    }

    private fun InternalLogger.logFailure(message: String, error: Throwable) = log(
        InternalLogger.Level.WARN,
        InternalLogger.Target.TELEMETRY,
        { message },
        error,
        onlyOnce = true
    )

    @Suppress("UNCHECKED_CAST", "ReturnCount", "DEPRECATION", "UnsafeThirdPartyFunctionCall")
    internal fun drawingFor(
        modifier: Modifier,
        density: Density,
        direction: LayoutDirection,
        size: Size
    ): (ContentDrawScope.() -> Unit)? {
        if (isLegacyIndication(modifier)) return { with(modifier as DrawModifier) { draw() } }
        val callback = callbackField(modifier)?.getSafe(modifier) ?: return null
        return when {
            ComposeReflection.DrawBehindElementClass?.isInstance(modifier) == true -> {
                val block = callback as? (DrawScope.() -> Unit) ?: return null
                val onDraw: ContentDrawScope.() -> Unit = {
                    block()
                    drawContent()
                }
                onDraw
            }
            ComposeReflection.DrawWithContentElementClass?.isInstance(modifier) == true ->
                callback as? (ContentDrawScope.() -> Unit)
            ComposeReflection.DrawWithCacheElementClass?.isInstance(modifier) == true -> {
                val build = callback as? (CacheDrawScope.() -> DrawResult) ?: return null
                val cache = CacheDrawScope()
                val parameters = object : BuildDrawCacheParams {
                    override val size: Size = size
                    override val density: Density = density
                    override val layoutDirection: LayoutDirection = direction
                }
                cacheParamsField.set(cache, parameters)
                resultBlockField.get(build(cache)) as? (ContentDrawScope.() -> Unit)
            }
            else -> null
        }
    }

    /** Other draw operations reach CanvasDrawScope's throwing EmptyCanvas and fail closed. */
    @Suppress("UnsafeThirdPartyFunctionCall") // Finite primitive geometry; resolve guards third-party draw callbacks.
    private inner class RectangleScope(private val base: CanvasDrawScope) : ContentDrawScope, DrawScope by base {
        val before = mutableListOf<ComposeDrawingRect>()
        val after = mutableListOf<ComposeDrawingRect>()
        var contentCalls = 0

        override fun drawContent() { contentCalls++ }

        override fun drawRect(
            color: Color,
            topLeft: Offset,
            size: Size,
            alpha: Float,
            style: DrawStyle,
            colorFilter: ColorFilter?,
            blendMode: BlendMode
        ) = addRect(
            topLeft,
            size,
            style,
            colorFilter,
            blendMode,
            CapturedShapeStyle(backgroundColor = format(color, alpha))
        )

        override fun drawRect(
            brush: Brush,
            topLeft: Offset,
            size: Size,
            alpha: Float,
            style: DrawStyle,
            colorFilter: ColorFilter?,
            blendMode: BlendMode
        ) {
            val fill = if (brush is SolidColor) {
                CapturedShapeStyle(backgroundColor = format(brush.value, alpha))
            } else {
                CapturedShapeStyle(backgroundGradient = gradient(brush, topLeft, size, base.size, alpha))
            }
            addRect(topLeft, size, style, colorFilter, blendMode, fill)
        }

        override fun drawRoundRect(
            color: Color,
            topLeft: Offset,
            size: Size,
            cornerRadius: CornerRadius,
            style: DrawStyle,
            alpha: Float,
            colorFilter: ColorFilter?,
            blendMode: BlendMode
        ) {
            if (cornerRadius.x != cornerRadius.y) unsupported()
            addRect(
                topLeft,
                size,
                style,
                colorFilter,
                blendMode,
                CapturedShapeStyle(backgroundColor = format(color, alpha), cornerRadius = cornerRadius.x.toDouble())
            )
        }

        override fun drawRoundRect(
            brush: Brush,
            topLeft: Offset,
            size: Size,
            cornerRadius: CornerRadius,
            alpha: Float,
            style: DrawStyle,
            colorFilter: ColorFilter?,
            blendMode: BlendMode
        ) {
            if (brush !is SolidColor) unsupported()
            drawRoundRect(brush.value, topLeft, size, cornerRadius, style, alpha, colorFilter, blendMode)
        }

        override fun drawCircle(
            color: Color,
            radius: Float,
            center: Offset,
            alpha: Float,
            style: DrawStyle,
            colorFilter: ColorFilter?,
            blendMode: BlendMode
        ) {
            val stroke = style as? Stroke
            val supportedStyle = style == Fill || (stroke != null && stroke.pathEffect == null)
            if (!supportedStyle || colorFilter != null || blendMode != BlendMode.SrcOver) unsupported()
            val thickness = stroke?.width ?: 0f
            if (stroke != null && thickness <= 0f) unsupported()
            val outer = radius + thickness / 2
            if (outer <= 0f) return
            val formatted = format(color, alpha)
            addPrimitive(
                ComposeDrawingRect(
                    Offset(center.x - outer, center.y - outer),
                    Size(outer * 2, outer * 2),
                    CapturedShapeStyle(
                        backgroundColor = formatted.takeIf { stroke == null },
                        cornerRadius = outer.toDouble()
                    ),
                    stroke?.let { CapturedShapeBorder(formatted, thickness.roundToLong().coerceAtLeast(1)) }
                )
            )
        }

        override fun drawLine(
            color: Color,
            start: Offset,
            end: Offset,
            strokeWidth: Float,
            cap: StrokeCap,
            pathEffect: PathEffect?,
            alpha: Float,
            colorFilter: ColorFilter?,
            blendMode: BlendMode
        ) {
            val horizontal = start.y == end.y
            val axisAligned = horizontal || start.x == end.x
            val simpleStroke = strokeWidth > 0f && pathEffect == null
            val simplePaint = colorFilter == null && blendMode == BlendMode.SrcOver
            if (!axisAligned || !simpleStroke || !simplePaint) unsupported()
            val extension = if (cap == StrokeCap.Butt) 0f else strokeWidth / 2
            val left = if (horizontal) min(start.x, end.x) - extension else start.x - strokeWidth / 2
            val top = if (horizontal) start.y - strokeWidth / 2 else min(start.y, end.y) - extension
            val width = if (horizontal) abs(end.x - start.x) + extension * 2 else strokeWidth
            val height = if (horizontal) strokeWidth else abs(end.y - start.y) + extension * 2
            addPrimitive(
                ComposeDrawingRect(
                    Offset(left, top),
                    Size(width, height),
                    CapturedShapeStyle(
                        backgroundColor = format(color, alpha),
                        cornerRadius = if (cap == StrokeCap.Round) (strokeWidth / 2).toDouble() else null
                    )
                )
            )
        }

        private fun addPrimitive(rectangle: ComposeDrawingRect) {
            if (contentCalls > 1) unsupported()
            (if (contentCalls == 0) before else after) += rectangle
        }

        private fun addRect(
            position: Offset,
            size: Size,
            style: DrawStyle,
            filter: ColorFilter?,
            blend: BlendMode,
            fill: CapturedShapeStyle
        ) {
            val simpleFill = style == Fill && filter == null && blend == BlendMode.SrcOver
            if (!simpleFill || contentCalls > 1) unsupported()
            if (size.width > 0 && size.height > 0) {
                addPrimitive(ComposeDrawingRect(position, size, fill))
            }
        }
    }

    @Suppress("UNCHECKED_CAST", "UnsafeThirdPartyFunctionCall") // Cached gradient fields; resolve catches failures.
    private fun gradient(
        brush: Brush,
        position: Offset,
        size: Size,
        area: Size,
        alpha: Float
    ): CapturedBackgroundGradient {
        if (ComposeReflection.Gradients.LinearGradientClass?.isInstance(brush) != true) unsupported()
        val tileMode =
            ComposeReflection.Gradients.LinearGradientTileModeField?.getSafe(brush) as? Number ?: unsupported()
        if (tileMode.toInt() != 0) unsupported()
        val colors = reflectionUtils.getBrushColors(brush) ?: unsupported()
        val stops = ComposeReflection.Gradients.LinearGradientStopsField?.getSafe(brush) as? List<Float>
        if (colors.size < 2 || (stops != null && stops.size != colors.size)) unsupported()
        val start = ComposeReflection.Gradients.LinearGradientStartField?.getSafe(brush) as? Number ?: unsupported()
        val end = ComposeReflection.Gradients.LinearGradientEndField?.getSafe(brush) as? Number ?: unsupported()
        return CapturedBackgroundGradient(
            colors.mapIndexed { index, color ->
                CapturedGradientStop(
                    format(color, alpha),
                    stops?.get(index)?.toDouble() ?: index.toDouble() / (colors.size - 1)
                )
            },
            gradientPoint(start.toLong(), position, size, area),
            gradientPoint(end.toLong(), position, size, area)
        )
    }

    private fun gradientPoint(value: Long, position: Offset, size: Size, area: Size): CapturedPoint {
        val x = Float.fromBits((value shr OFFSET_SHIFT).toInt())
        val y = Float.fromBits(value.toInt())
        val resolvedX = if (x == Float.POSITIVE_INFINITY) area.width else x
        val resolvedY = if (y == Float.POSITIVE_INFINITY) area.height else y
        return CapturedPoint(
            ((resolvedX - position.x) / size.width).toDouble(),
            ((resolvedY - position.y) / size.height).toDouble()
        )
    }

    @Suppress("ThrowingInternalException") // Resolve catches this control-flow signal and keeps semantic content.
    private fun unsupported(): Nothing = throw unsupportedDrawing

    private fun format(color: Color, alpha: Float): String {
        val resolved = color.copy(alpha = color.alpha * alpha)
        return DefaultColorStringFormatter.formatColorAndAlphaAsHexString(
            resolved.toArgb(),
            (resolved.alpha * COLOR_MAX).roundToInt()
        )
    }

    /** Reused for every unsupported command: it never escapes [resolve], so it needs no stack trace. */
    private class UnsupportedDrawingException : UnsupportedOperationException("Unsupported drawing operation") {
        override fun fillInStackTrace(): Throwable = this
    }

    private companion object {
        @Suppress("UnsafeThirdPartyFunctionCall") // Lazy lookup is guarded by resolve.
        val cacheParamsField: Field by lazy {
            CacheDrawScope::class.java.getDeclaredField("cacheParams").apply {
                isAccessible =
                    true
            }
        }

        @Suppress("UnsafeThirdPartyFunctionCall") // Lazy lookup is guarded by resolve.
        val resultBlockField: Field by lazy {
            DrawResult::class.java.getDeclaredField("block").apply {
                isAccessible =
                    true
            }
        }
        const val OFFSET_SHIFT = 32
        const val COLOR_MAX = 255
    }
}

/** The style of a drawing that is exactly one full-size, square-cornered solid fill, or null. */
@Suppress("UnsafeThirdPartyFunctionCall", "ReturnCount") // Primitive float comparisons on recorded geometry.
internal fun ResolvedComposeDrawing.uniformFill(size: IntSize): CapturedShapeStyle? {
    val rect = before.singleOrNull()?.takeIf { after.isEmpty() } ?: return null
    val covers = rect.position.x == 0f && rect.position.y == 0f &&
        abs(rect.size.width - size.width) < HALF_PIXEL && abs(rect.size.height - size.height) < HALF_PIXEL
    val style = rect.style
    val solid = rect.border == null && style.backgroundGradient == null && (style.cornerRadius ?: 0.0) == 0.0
    return style.takeIf { covers && solid && it.backgroundColor != null }
}

private const val HALF_PIXEL = 0.5f
