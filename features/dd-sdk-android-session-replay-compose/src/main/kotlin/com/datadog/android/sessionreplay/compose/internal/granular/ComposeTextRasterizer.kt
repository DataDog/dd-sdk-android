/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.internal.granular

import android.graphics.Bitmap
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.layout.ModifierInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.MultiParagraph
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.toSize
import com.datadog.android.api.InternalLogger
import com.datadog.android.sessionreplay.compose.internal.mappers.semantics.TextLayoutInfo
import com.datadog.android.sessionreplay.compose.internal.utils.ComposeTextCaptureCache
import com.datadog.android.sessionreplay.compose.internal.utils.ComposeWindowOffset
import com.datadog.android.sessionreplay.compose.internal.utils.MeasuredComposeText
import com.datadog.android.sessionreplay.compose.internal.utils.ReflectionUtils
import com.datadog.android.sessionreplay.compose.internal.utils.SemanticsUtils
import com.datadog.android.sessionreplay.internal.composition.CompositionTextResources
import com.datadog.android.sessionreplay.utils.GlobalBounds

internal data class RasterizedComposeText(
    val bitmap: Bitmap?,
    val bounds: GlobalBounds,
    val resourceId: String? = null
)

/** Only paints the measured paragraph. It never draws or crops the host view or sibling content. */
internal fun interface ComposeTextRasterizer {
    /**
     * [state] is the node's measured text state for this capture, if its internals were readable.
     * [resources] lets unchanged glyphs reuse an already resolved resource instead of new pixels.
     * [internalLogger] is bound to the SDK core performing this capture.
     */
    @Suppress("LongParameterList") // One call carries the capture's measured state, resources and logger.
    fun rasterize(
        node: SemanticsNode,
        text: TextLayoutInfo,
        modifiers: List<ModifierInfo>,
        windowOffset: ComposeWindowOffset,
        state: ComposeTextCaptureCache.State?,
        resources: CompositionTextResources?,
        internalLogger: InternalLogger
    ): RasterizedComposeText?
}

internal class DefaultComposeTextRasterizer(
    private val semanticsUtils: SemanticsUtils = SemanticsUtils(),
    private val reflectionUtils: ReflectionUtils = ReflectionUtils()
) : ComposeTextRasterizer {
    private val bitmapCache = ComposeTextBitmapCache()

    @Suppress("ReturnCount") // Reuse uses the same measured inputs and copied geometry.
    override fun rasterize(
        node: SemanticsNode,
        text: TextLayoutInfo,
        modifiers: List<ModifierInfo>,
        windowOffset: ComposeWindowOffset,
        state: ComposeTextCaptureCache.State?,
        resources: CompositionTextResources?,
        internalLogger: InternalLogger
    ): RasterizedComposeText? {
        val action = node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action ?: return null
        val sourceText = text.sourceText ?: text.text
        val bounds = semanticsUtils.resolveTextBounds(node, windowOffset) ?: return null
        val modifier = modifiers.firstOrNull { reflectionUtils.isTextStringSimpleElement(it.modifier) }?.modifier
        val inputs = ComposeTextBitmapCache.DrawInputs(modifier, text.color.toLong(), sourceText)
        // A resolved resource skips both drawing and re-hashing pixels that may still be alive.
        bitmapCache.findResourceId(node.id, state, inputs, resources)?.let {
            return RasterizedComposeText(null, bounds, resourceId = it)
        }
        bitmapCache.get(node.id, state, inputs)?.let { return RasterizedComposeText(it, bounds) }
        val measured = state?.measured
        if (measured != null && measured.matches(sourceText, text.color)) {
            return rasterizeMeasured(node.id, state, inputs, measured, bounds, resources, internalLogger)
        }
        return rasterizeLayout(node, text, state, inputs, action, bounds, resources, internalLogger)
    }

    // Validate current layout before allocating glyph output.
    @Suppress("ReturnCount", "UnsafeThirdPartyFunctionCall", "LongParameterList")
    private fun rasterizeLayout(
        node: SemanticsNode,
        text: TextLayoutInfo,
        state: ComposeTextCaptureCache.State?,
        inputs: ComposeTextBitmapCache.DrawInputs,
        action: (MutableList<TextLayoutResult>) -> Boolean,
        bounds: GlobalBounds,
        resources: CompositionTextResources?,
        internalLogger: InternalLogger
    ): RasterizedComposeText? {
        val sourceText = text.sourceText ?: text.text
        val results = mutableListOf<TextLayoutResult>()
        internalLogger.callApplication({ "Unable to read a Compose text layout for glyph capture" }) {
            action.invoke(results)
        } ?: return null
        val layout = results.firstOrNull() ?: return null
        // The privacy decision was made for this exact text on the same main-thread traversal.
        val originalText = layout.layoutInput.text.text
        if (originalText != sourceText) {
            return null
        }
        val paintStyle = layout.layoutInput.style
        val size = layout.size
        if (size.width <= 0 || size.height <= 0 || size.width.toLong() * size.height > MAX_TEXT_PIXELS) return null
        val density = node.layoutInfo.density
        val pixels = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
        var completed = false
        return try {
            internalLogger.callApplication({ "Unable to draw Compose text for glyph capture" }) {
                CanvasDrawScope().draw(
                    density,
                    layout.layoutInput.layoutDirection,
                    Canvas(pixels.asImageBitmap()),
                    size.toSize()
                ) {
                    val color = if (layout.layoutInput.style.brush != null) Color.Unspecified else Color(text.color)
                    drawText(measuredLayout(layout), color = color)
                }
            } ?: return null
            rememberPixels(node.id, state, inputs, paintStyle, pixels, resources)
            completed = true
            RasterizedComposeText(pixels, bounds)
        } finally {
            if (!completed) pixels.recycle()
        }
    }

    // Guard bounded recorder-owned output.
    @Suppress("ReturnCount", "UnsafeThirdPartyFunctionCall", "LongParameterList")
    private fun rasterizeMeasured(
        nodeId: Int,
        state: ComposeTextCaptureCache.State,
        inputs: ComposeTextBitmapCache.DrawInputs,
        measured: MeasuredComposeText,
        bounds: GlobalBounds,
        resources: CompositionTextResources?,
        internalLogger: InternalLogger
    ): RasterizedComposeText? {
        val size = measured.size
        if (size.width <= 0 || size.height <= 0 || size.width.toLong() * size.height > MAX_TEXT_PIXELS) return null
        val pixels = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
        var completed = false
        return try {
            internalLogger.callApplication({ "Unable to draw Compose text for glyph capture" }) {
                measured.draw(Canvas(pixels.asImageBitmap()))
            } ?: return null
            rememberPixels(nodeId, state, inputs, measured.style, pixels, resources)
            completed = true
            RasterizedComposeText(pixels, bounds)
        } finally {
            if (!completed) pixels.recycle()
        }
    }

    private fun rememberPixels(
        nodeId: Int,
        state: ComposeTextCaptureCache.State?,
        inputs: ComposeTextBitmapCache.DrawInputs,
        style: TextStyle,
        pixels: Bitmap,
        resources: CompositionTextResources?
    ) {
        val key = bitmapCache.put(nodeId, state, inputs, style, pixels) ?: return
        resources?.registerCapture(key, pixels)
    }

    /** Simple text semantics can reconstruct a paragraph at the parent's maximum width while
     * retaining the narrower measured size. Center/end alignment must use the measured width.
     * Unwrapped overflowing text deliberately retains its original paragraph width.
     */
    // Valid measured constraints; the ellipsis constructor supports older Compose binaries.
    @Suppress("DEPRECATION", "UnsafeThirdPartyFunctionCall")
    private fun measuredLayout(layout: TextLayoutResult): TextLayoutResult {
        val input = layout.layoutInput
        val unwrappedOverflow = !input.softWrap && input.overflow != TextOverflow.Ellipsis
        val invalidWidth = layout.size.width <= 0 || layout.multiParagraph.width <= layout.size.width
        if (unwrappedOverflow || invalidWidth) return layout
        return TextLayoutResult(
            input,
            MultiParagraph(
                intrinsics = layout.multiParagraph.intrinsics,
                constraints = Constraints(maxWidth = layout.size.width, maxHeight = input.constraints.maxHeight),
                maxLines = if (!input.softWrap && input.overflow == TextOverflow.Ellipsis) 1 else input.maxLines,
                ellipsis = input.overflow == TextOverflow.Ellipsis
            ),
            layout.size
        )
    }

    private companion object {
        const val MAX_TEXT_PIXELS = 4_000_000L
    }
}
