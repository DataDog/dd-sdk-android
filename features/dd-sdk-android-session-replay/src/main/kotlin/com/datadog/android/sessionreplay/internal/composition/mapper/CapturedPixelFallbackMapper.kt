/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition.mapper

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.ScrollView
import androidx.annotation.UiThread
import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.sessionreplay.composition.CapturedWireframe
import com.datadog.android.internal.system.BuildSdkVersionProvider
import com.datadog.android.sessionreplay.internal.composition.ViewOutlineClip
import com.datadog.android.sessionreplay.internal.composition.ViewPixelCapture
import com.datadog.android.sessionreplay.internal.composition.ViewTransform
import com.datadog.android.sessionreplay.internal.composition.toCaptured
import com.datadog.android.sessionreplay.utils.DefaultViewBoundsResolver
import com.datadog.android.sessionreplay.utils.GlobalBounds
import com.datadog.android.sessionreplay.utils.ViewBoundsResolver

/**
 * Raster fallback with structural [fallbackMapper] output when capture is refused.
 * Image privacy is checked before drawing; text masking is a separate processing stage.
 *
 * Containers are opt-in: one raster replaces their subtree and can lose overflow or nested Compose content.
 * A container's background can be captured separately so its children retain their own text and input privacy.
 * The background still passes through text detection because a decoration can contain text.
 */
internal class CapturedPixelFallbackMapper(
    private val fallbackMapper: CapturedViewMapper<View>,
    private val internalLogger: InternalLogger,
    private val viewBoundsResolver: ViewBoundsResolver = DefaultViewBoundsResolver,
    viewRasterizer: ViewRasterizer = DefaultViewRasterizer(internalLogger),
    canMaskText: Boolean = false,
    canDetectSize: (widthPx: Int, heightPx: Int) -> Boolean = { _, _ -> true },
    private val pixelCapture: ViewPixelCapture =
        ViewPixelCapture(internalLogger, viewBoundsResolver, viewRasterizer, canMaskText, canDetectSize),
    private val capturesContainers: Boolean = false,
    private val backgroundRasterizer: ViewBackgroundRasterizer = DefaultViewBackgroundRasterizer()
) : CapturedViewMapper<View> {

    @UiThread
    override fun map(view: View, mappingContext: CapturedMappingContext): CapturedViewMapperResult =
        pixelCaptureOrFallback(view, mappingContext, fallbackMapper.map(view, mappingContext))

    @UiThread
    override fun capture(view: View, mappingContext: CapturedMappingContext): CapturedViewData {
        val fallback = fallbackMapper.capture(view, mappingContext)
        // Solid backgrounds retain their copied opacity/coverage flags and deferred style mapping.
        if (isDescribedWithoutPixels(view, mappingContext, fallback.isOcclusionBounded)) return fallback
        return CapturedViewData.Mapped(pixelCaptureOrFallback(view, mappingContext, fallback.map(mappingContext)))
    }

    /**
     * Pixel capture of [view], or [fallbackResult] (the fallback's output, already computed by the
     * caller) when the view doesn't need or can't take one.
     */
    @UiThread
    @Suppress("ReturnCount")
    private fun pixelCaptureOrFallback(
        view: View,
        mappingContext: CapturedMappingContext,
        fallbackResult: CapturedViewMapperResult
    ): CapturedViewMapperResult {
        // Keep plain containers semantic when their background is sufficient; replacing them
        // with a privacy placeholder would cover the independently captured child content.
        // ImageView and ImageButton also draw an image above that background, so they must
        // still reach pixel capture.
        if (isDescribedWithoutPixels(view, mappingContext, fallbackResult is CapturedViewMapperResult.Wireframes)) {
            return fallbackResult
        }

        // Scrolling containers (ScrollView, RecyclerView, ...) always report willNotDraw() ==
        // false, regardless of background: the platform reserves their onDraw()/draw() override
        // for the overscroll edge-glow, which paints nothing outside an active fling-past-the-end
        // gesture. Absent an actual background of their own, there is no persistent visual content
        // here to protect or capture - only the momentary glow, which isn't worth a pixel capture
        // and isn't privacy-sensitive. A view with a real background (even non-solid) still falls
        // through to the normal capture-or-placeholder logic below, since that background is
        // genuine, persistent content.
        if (view.background == null && isEdgeEffectOnlyContainer(view)) {
            return fallbackResult
        }

        if (view.width <= 0 || view.height <= 0) {
            return fallbackResult
        }

        val visibleRect = Rect()
        @Suppress("UnsafeThirdPartyFunctionCall") // visibleRect is a freshly-allocated non-null Rect, never null
        if (!view.getGlobalVisibleRect(visibleRect) || visibleRect.isEmpty) {
            return fallbackResult
        }

        val background = view.background
        if (background != null && isBackgroundOnlyEligible(view)) {
            return captureBackground(view, background, mappingContext) ?: fallbackResult
        }
        return pixelCapture.capture(view, mappingContext) ?: fallbackResult
    }

    /**
     * Whether [view] needs no pixels: it draws nothing, it is a container left to the fallback (see
     * [capturesContainers]) other than one whose background alone is captured, its fallback output already describes it ([hasFallbackOutput]) unless
     * an image draws above that, it is an empty leaf with nothing to paint, or it is a composition
     * host, whose content is described by its decomposition and which a raster would duplicate
     * while bypassing the privacy modifiers inside it.
     */
    @UiThread
    private fun isDescribedWithoutPixels(
        view: View,
        mappingContext: CapturedMappingContext,
        hasFallbackOutput: Boolean
    ): Boolean = mappingContext.isCompositionHost ||
        view.willNotDraw() ||
        (view is ViewGroup && !capturesContainers && !isBackgroundOnlyEligible(view)) ||
        isEmptyLeaf(view) ||
        (hasFallbackOutput && !hasImageContent(view))

    @UiThread
    private fun hasImageContent(view: View): Boolean = view is ImageView && view.drawable != null

    private fun resolveBounds(view: View, mappingContext: CapturedMappingContext): GlobalBounds =
        mappingContext.bounds?.let { GlobalBounds(it.x, it.y, it.width, it.height) }
            ?: viewBoundsResolver.resolveViewGlobalBounds(view, mappingContext.screenDensity)

    private fun isBackgroundOnlyEligible(view: View): Boolean =
        !capturesContainers && view is ViewGroup && view.childCount > 0 && view.background != null

    @UiThread
    private fun captureBackground(
        view: View,
        background: Drawable,
        context: CapturedMappingContext
    ): CapturedViewMapperResult? {
        val bounds = resolveBounds(view, context)
        val label = PixelCaptureEligibility.placeholderLabelFor(context.imagePrivacy, bounds)
        if (label != null) {
            return CapturedViewMapperResult.Wireframes(
                listOf(
                    CapturedWireframe.PrivacyPlaceholder(
                        context.identityFactory.placeholderWireframe(context.ownerIdentity),
                        bounds.toCaptured(),
                        label = label
                    )
                ),
                isTerminal = true
            )
        }
        val wireframe = if (containsHardwareSurface(view)) {
            null
        } else {
            pixelCapture.captureDecoration(
                view,
                background,
                context.copy(bounds = bounds.toCaptured()),
                paintsViewContent = false
            ) {
                backgroundRasterizer.rasterize(view)
            }
        }
        return wireframe?.let {
            @Suppress("UnsafeThirdPartyFunctionCall") // One capture-owned, non-null wireframe.
            val wireframes = listOf(it)
            CapturedViewMapperResult.Wireframes(wireframes, isTerminal = false)
        }
    }

    private fun containsHardwareSurface(view: View): Boolean = when (view) {
        is SurfaceView, is TextureView -> true
        is ViewGroup -> (0 until view.childCount).any { containsHardwareSurface(view.getChildAt(it)) }
        else -> false
    }

    /**
     * Unlike a [ViewGroup], a plain [View] and an [ImageView] without a drawable report
     * `willNotDraw() == false` even though they draw nothing without a visible background, so a
     * transparent touch overlay, a spacer or an empty image slot would otherwise end as a placeholder
     * hiding the content captured underneath it. Their foreground is captured on its own layer, not by
     * this mapper. A [View] subclass may draw in
     * `onDraw()`, so only the exact class qualifies; an [ImageView] paints only its drawable, and
     * is matched by type, like [hasImageContent], since AppCompat inflates it as a subclass.
     */
    @UiThread
    private fun isEmptyLeaf(view: View): Boolean {
        val isPlainView = view.javaClass == View::class.java
        val isImageWithoutDrawable = view is ImageView && !hasImageContent(view)
        return (isPlainView || isImageWithoutDrawable) && isInvisible(view.background)
    }

    private fun isInvisible(background: Drawable?): Boolean =
        background == null || (background is ColorDrawable && background.alpha == 0)

    /**
     * `NestedScrollView`/`RecyclerView` are matched by class name rather than type, the same way
     * [com.datadog.android.sessionreplay.internal.composition.AndroidWindowTraversal] recognizes a
     * Compose host - this module doesn't depend on `androidx.core`/`androidx.recyclerview`, and a
     * hard dependency isn't worth adding just to widen this check. Apps and libraries subclass both
     * routinely, so a name is matched anywhere up the superclass chain, as a type check would.
     */
    private fun isEdgeEffectOnlyContainer(view: View): Boolean = when (view) {
        is ScrollView, is HorizontalScrollView, is AbsListView -> true
        else -> view.hasSuperclassNamed(EDGE_EFFECT_ONLY_CLASS_NAMES)
    }

    private fun View.hasSuperclassNamed(names: Set<String>): Boolean {
        var type: Class<*>? = javaClass
        while (type != null) {
            if (type.name in names) return true
            type = type.superclass
        }
        return false
    }

    private companion object {
        val EDGE_EFFECT_ONLY_CLASS_NAMES = setOf(
            "androidx.core.widget.NestedScrollView",
            "androidx.recyclerview.widget.RecyclerView"
        )
    }
}

/** Draws whole native content, with an optional copied transform for unsupported geometry. */
internal fun interface ViewRasterizer {
    @UiThread
    fun rasterize(view: View): Bitmap?

    /**
     * Draws [view] as it appears under [transform], within its own bounds when [clipToBounds]. An implementation
     * that cannot draw under a transform returns null, and the view then ends as a placeholder.
     */
    @UiThread
    fun rasterize(view: View, transform: ViewTransform, clipToBounds: Boolean): Bitmap? = null
}

internal class DefaultViewRasterizer(
    private val internalLogger: InternalLogger = InternalLogger.UNBOUND,
    private val buildSdkVersionProvider: BuildSdkVersionProvider = BuildSdkVersionProvider.DEFAULT
) : ViewRasterizer {
    @UiThread
    override fun rasterize(view: View): Bitmap? = draw(view, null, false)

    @UiThread
    override fun rasterize(view: View, transform: ViewTransform, clipToBounds: Boolean): Bitmap? =
        draw(view, transform, clipToBounds)

    @UiThread
    @Suppress("TooGenericExceptionCaught", "UnsafeThirdPartyFunctionCall") // App drawing failures are isolated.
    private fun draw(view: View, transform: ViewTransform?, clipToBounds: Boolean): Bitmap? {
        var bitmap: Bitmap? = null
        return try {
            val outlineProvider = if (view.clipToOutline) view.outlineProvider else null
            val outlineClip = outlineProvider?.let {
                ViewOutlineClip.read(view, it, buildSdkVersionProvider)?.toPath() ?: return null
            }
            val sourceWidth = transform?.pixelBounds?.width?.toInt() ?: view.width
            val sourceHeight = transform?.pixelBounds?.height?.toInt() ?: view.height
            // A view over the raster budget is drawn smaller rather than allocated at full resolution.
            val (width, height) = PixelCaptureEligibility.rasterSize(sourceWidth, sourceHeight)
            bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.scale(width / sourceWidth.toFloat(), height / sourceHeight.toFloat())
            if (transform != null) {
                canvas.translate(-transform.pixelBounds.x.toFloat(), -transform.pixelBounds.y.toFloat())
                canvas.concat(Matrix().apply { setValues(transform.matrix) })
                if (clipToBounds) canvas.clipRect(0, 0, view.width, view.height)
            }
            outlineClip?.let { canvas.clipPath(it) }
            view.clipBounds?.let(canvas::clipRect)
            // Scroll moves the content inside the view-local clips.
            canvas.translate(-view.scrollX.toFloat(), -view.scrollY.toFloat())
            view.draw(canvas)
            bitmap
        } catch (e: Exception) {
            bitmap?.recycle()
            internalLogger.log(
                InternalLogger.Level.WARN,
                InternalLogger.Target.MAINTAINER,
                { "Failed to rasterize view for pixel-fallback capture" },
                e,
                onlyOnce = true
            )
            null
        }
    }
}
