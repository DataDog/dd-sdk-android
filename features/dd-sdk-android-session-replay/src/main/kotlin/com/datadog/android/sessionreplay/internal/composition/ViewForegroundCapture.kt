/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import androidx.annotation.UiThread
import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.sessionreplay.composition.CapturedBounds
import com.datadog.android.internal.sessionreplay.composition.CapturedIdentity
import com.datadog.android.internal.sessionreplay.composition.CapturedShapeStyle
import com.datadog.android.internal.sessionreplay.composition.CapturedWireframe
import com.datadog.android.internal.system.BuildSdkVersionProvider
import com.datadog.android.sessionreplay.ImagePrivacy
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedMappingContext
import com.datadog.android.sessionreplay.internal.composition.mapper.PixelCaptureEligibility
import com.datadog.android.sessionreplay.utils.ALPHA_SHIFT_ANDROID
import com.datadog.android.sessionreplay.utils.ColorStringFormatter
import com.datadog.android.sessionreplay.utils.DefaultColorStringFormatter
import java.util.WeakHashMap
import kotlin.math.roundToLong

/** Copies foreground decorations independently of the content that paints beneath them. */
internal class ViewForegroundCapture(
    private val internalLogger: InternalLogger,
    private val rasterizer: ViewForegroundRasterizer = DefaultViewForegroundRasterizer(internalLogger),
    private val colorResolver: ForegroundColorResolver = DefaultForegroundColorResolver(internalLogger),
    private val colorStringFormatter: ColorStringFormatter = DefaultColorStringFormatter,
    private val pixelCapture: ViewPixelCapture = ViewPixelCapture(internalLogger),
    private val buildSdkVersionProvider: BuildSdkVersionProvider = BuildSdkVersionProvider.DEFAULT
) {
    // The answer follows from the class alone, and a lookup per view and capture would cost more than it is worth.
    private val onDrawForegroundOverrides = WeakHashMap<Class<*>, Boolean>()

    @UiThread
    @Suppress("ReturnCount") // Missing, transparent and privacy-restricted decorations contribute nothing.
    fun capture(view: View, context: CapturedMappingContext): CapturedForeground? {
        val foreground = view.foreground ?: return null
        val bounds = context.bounds ?: return null
        if (view.width <= 0 || view.height <= 0) return null
        // A separate owner prevents collisions with the view's background shape or image identity.
        val identity = context.identityFactory.layer(context.ownerIdentity, FOREGROUND_LAYER_ID)
        val paintsViewContent = view.overridesOnDrawForeground()
        val solidColor = if (usesSolidColor(view, foreground, paintsViewContent, context.imagePrivacy)) {
            visibleColor(foreground as ColorDrawable) ?: return null
        } else {
            null
        }
        val provider = if (view.clipToOutline) view.outlineProvider else null
        val outline = when (val result = provider?.let { readOutline(view, it) } ?: ViewOutlineClip.Result.None) {
            is ViewOutlineClip.Result.Clip -> result.clip
            ViewOutlineClip.Result.None -> null
            ViewOutlineClip.Result.Unsupported -> return null
        }
        return if (solidColor != null) {
            captureSolid(view, context, identity, bounds, solidColor, outline)
        } else {
            captureRaster(view, foreground, context.copy(ownerIdentity = identity), paintsViewContent, outline)?.let {
                CapturedForeground(identity, it)
            }
        }
    }

    private fun usesSolidColor(
        view: View,
        foreground: Drawable,
        paintsViewContent: Boolean,
        privacy: ImagePrivacy
    ): Boolean {
        // Keep the color when privacy rules preclude rasterizing the view's custom foreground painting.
        val capturesViewContent = paintsViewContent && pixelCapture.canMaskText && privacy == ImagePrivacy.MASK_NONE
        return !capturesViewContent && foreground.javaClass == ColorDrawable::class.java &&
            view.hasFullBoundsForeground()
    }

    @UiThread
    private fun visibleColor(drawable: ColorDrawable): Int? =
        colorResolver.resolve(drawable)?.takeIf { it ushr ALPHA_SHIFT_ANDROID != 0 }

    private fun captureSolid(
        view: View,
        context: CapturedMappingContext,
        identity: CapturedIdentity,
        bounds: CapturedBounds,
        color: Int,
        outline: ViewOutlineClip?
    ): CapturedForeground? {
        val shapeBounds = outline?.let {
            it.toShapeBounds(view, bounds) ?: return null
        } ?: bounds
        return CapturedForeground(
            identity,
            CapturedWireframe.Shape(
                context.identityFactory.shapeWireframe(identity),
                shapeBounds,
                style = CapturedShapeStyle(
                    backgroundColor = colorStringFormatter.formatColorAsHexString(color),
                    cornerRadius = outline?.let { it.radius * context.viewScale / context.screenDensity }
                )
            )
        )
    }

    @UiThread
    private fun captureRaster(
        view: View,
        foreground: Drawable,
        context: CapturedMappingContext,
        paintsViewContent: Boolean,
        outline: ViewOutlineClip?
    ): CapturedWireframe? = pixelCapture.captureDecoration(
        view,
        foreground,
        context,
        paintsViewContent = paintsViewContent
    ) {
        if (outline == null) rasterizer.rasterize(view) else rasterizer.rasterize(view, outline)
    }

    @UiThread
    @Suppress("TooGenericExceptionCaught") // The outline provider is app code.
    private fun readOutline(view: View, provider: ViewOutlineProvider): ViewOutlineClip.Result = try {
        ViewOutlineClip.read(view, provider, buildSdkVersionProvider)
    } catch (e: Exception) {
        internalLogger.log(
            InternalLogger.Level.WARN,
            InternalLogger.Target.MAINTAINER,
            { "Failed to read foreground outline" },
            e,
            onlyOnce = true
        )
        ViewOutlineClip.Result.Unsupported
    }

    private fun ViewOutlineClip.toShapeBounds(view: View, viewBounds: CapturedBounds): CapturedBounds? {
        val rect = bounds
        // A clipped shape would need a second clip if the outline extended beyond the solid drawable.
        val width = view.width
        val height = view.height
        val insideWidth = width > 0 && rect.left >= 0 && rect.right <= width
        val insideHeight = height > 0 && rect.top >= 0 && rect.bottom <= height
        if (!insideWidth || !insideHeight) return null
        val xScale = viewBounds.width.toDouble() / width
        val yScale = viewBounds.height.toDouble() / height
        val left = replayOffset(rect.left, xScale)
        val top = replayOffset(rect.top, yScale)
        return CapturedBounds(
            viewBounds.x + left,
            viewBounds.y + top,
            replayOffset(rect.right, xScale) - left,
            replayOffset(rect.bottom, yScale) - top
        )
    }

    @Suppress("UnsafeThirdPartyFunctionCall") // Owned offsets multiplied by a finite scale.
    private fun replayOffset(pixels: Int, scale: Double): Long = (pixels * scale).roundToLong()

    private fun View.hasFullBoundsForeground(): Boolean =
        foregroundGravity == Gravity.FILL && paddingLeft == 0 && paddingTop == 0 &&
            paddingRight == 0 && paddingBottom == 0 && scrollX == 0 && scrollY == 0

    // The raster draws onDrawForeground, which a subclass can override to paint anything, such as its own text.
    @Suppress("UnsafeThirdPartyFunctionCall") // UI-owned map accepts a non-null class.
    private fun View.overridesOnDrawForeground(): Boolean = onDrawForegroundOverrides.getOrPut(javaClass) {
        javaClass.declaringViewClass(ON_DRAW_FOREGROUND, Canvas::class.java) != View::class.java
    }

    private companion object {
        const val FOREGROUND_LAYER_ID = "foreground"
        const val ON_DRAW_FOREGROUND = "onDrawForeground"
    }
}

// An unknown method owner counts as custom painting for privacy checks.
@Suppress("UnsafeThirdPartyFunctionCall") // The failures of the lookup are caught.
private fun Class<*>.declaringViewClass(name: String, vararg parameterTypes: Class<*>): Class<*>? = try {
    getMethod(name, *parameterTypes).declaringClass
} catch (_: ReflectiveOperationException) {
    null
} catch (_: SecurityException) {
    null
}

internal fun interface ViewForegroundRasterizer {
    fun rasterize(view: View): Bitmap?

    fun rasterize(view: View, outline: ViewOutlineClip): Bitmap? = null
}

/**
 * Android resolves foreground gravity, padding, layout direction and current drawable state here.
 * A foreground that paints nothing, such as a ripple at rest, yields no bitmap. Views whose `getForeground()`
 * owner overrides `draw(Canvas)` without overriding `onDrawForeground(Canvas)` (such as Material's
 * `ForegroundLinearLayout` and its subclasses) store their foreground outside `View` and paint it in `draw()`;
 * when `onDrawForeground()` leaves the raster transparent, the drawable is drawn directly over the bounds the view
 * gave it.
 */
internal class DefaultViewForegroundRasterizer(private val internalLogger: InternalLogger) : ViewForegroundRasterizer {
    // The answer follows from the class alone, and a lookup per view and capture would cost more than it is worth.
    private val foregroundDrawnInDraw = WeakHashMap<Class<*>, Boolean>()
    private val customForegrounds = WeakHashMap<Class<*>, Boolean>()

    @UiThread
    override fun rasterize(view: View): Bitmap? = draw(view, null)

    @UiThread
    override fun rasterize(view: View, outline: ViewOutlineClip): Bitmap? = draw(view, outline)

    @UiThread
    @Suppress("TooGenericExceptionCaught") // Draw failures caught below.
    private fun draw(view: View, outline: ViewOutlineClip?): Bitmap? {
        var bitmap: Bitmap? = null
        return try {
            if (paintsNothing(view.foreground, view)) return null
            // A view over the raster budget is drawn smaller rather than allocated at full resolution.
            val (width, height) = PixelCaptureEligibility.rasterSize(view.width, view.height)
            val captured = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            bitmap = captured
            val canvas = Canvas(captured)
            canvas.scale(width / view.width.toFloat(), height / view.height.toFloat())
            outline?.let {
                @Suppress("UnsafeThirdPartyFunctionCall") // The bitmap canvas and outline path are owned.
                canvas.clipPath(it.toPath())
            }
            view.clipBounds?.let {
                @Suppress("UnsafeThirdPartyFunctionCall") // The bitmap canvas is owned.
                canvas.clipRect(it)
            }
            canvas.translate(-view.scrollX.toFloat(), -view.scrollY.toFloat())
            if (view.drawForeground(canvas, captured, width, height)) {
                captured
            } else {
                captured.recycle()
                null
            }
        } catch (e: Exception) {
            bitmap?.recycle()
            internalLogger.log(
                InternalLogger.Level.WARN,
                InternalLogger.Target.MAINTAINER,
                { "Failed to rasterize view foreground" },
                e,
                onlyOnce = true
            )
            null
        }
    }

    // A standalone, fully transparent ColorDrawable paints nothing: exact ColorDrawable reports TRANSPARENT only
    // without alpha, filter or tint, whereas a ColorDrawable subclass can override draw() and a container such as a
    // StateListDrawable can still be cross-fading a previous state. A ripple without content is judged by a thumbnail:
    // it paints across the whole view or not at all, and one at rest is the common foreground. Any other drawable, and
    // any content layer of a ripple, can paint something a thumbnail skips, such as a nine-patch frame or a bitmap
    // line, so it is judged on its own raster. Custom view painting can contribute independently of its drawable and
    // must be judged on its own raster too.
    @UiThread
    private fun paintsNothing(foreground: Drawable?, view: View): Boolean {
        if (view.drawsCustomForeground()) return false
        return if (foreground?.javaClass == ColorDrawable::class.java) {
            (foreground as ColorDrawable).isFullyTransparent()
        } else {
            val current = foreground?.current
            current is RippleDrawable && !current.hasContentLayer() && thumbnailPaintsNothing(view)
        }
    }

    @Suppress("UnsafeThirdPartyFunctionCall") // UI-owned map accepts a non-null class.
    private fun View.drawsCustomForeground(): Boolean = customForegrounds.getOrPut(javaClass) {
        javaClass.declaringViewClass(ON_DRAW_FOREGROUND, Canvas::class.java) != View::class.java
    }

    @Suppress("DEPRECATION") // ColorDrawable still reports TRANSPARENT exactly, on every level from API 23 to 37.
    private fun ColorDrawable.isFullyTransparent(): Boolean = opacity == PixelFormat.TRANSPARENT

    // The mask only shapes the ripple and is never drawn, so every other layer is content.
    private fun RippleDrawable.hasContentLayer(): Boolean {
        val maskLayers = if (findDrawableByLayerId(android.R.id.mask) != null) 1 else 0
        return numberOfLayers > maskLayers
    }

    // A thumbnail tells whether a ripple paints anything, and spares a full-size bitmap that would stay transparent.
    @UiThread
    private fun thumbnailPaintsNothing(view: View): Boolean {
        val longSide = maxOf(view.width, view.height, THUMBNAIL_SIDE_PX)
        val width = maxOf(1, view.width * THUMBNAIL_SIDE_PX / longSide)
        val height = maxOf(1, view.height * THUMBNAIL_SIDE_PX / longSide)

        @Suppress("UnsafeThirdPartyFunctionCall") // Positive dimensions.
        val thumbnail = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        return try {
            @Suppress("UnsafeThirdPartyFunctionCall") // Owned mutable bitmap.
            val canvas = Canvas(thumbnail)
            canvas.scale(width / view.width.toFloat(), height / view.height.toFloat())
            canvas.translate(-view.scrollX.toFloat(), -view.scrollY.toFloat())
            !view.drawForeground(canvas, thumbnail, width, height)
        } finally {
            thumbnail.recycle()
        }
    }

    // Views whose getForeground() owner overrides draw(Canvas) without overriding onDrawForeground(Canvas) (such as
    // Material's ForegroundLinearLayout and its subclasses, even if a subclass overrides onDrawForeground() and
    // forwards to super) paint their stored foreground in draw(). When onDrawForeground() leaves the bitmap
    // transparent, draw the foreground directly over the bounds the view already resolved without invalidating it
    // or drawing forwarding overrides twice.
    @UiThread
    private fun View.drawForeground(canvas: Canvas, bitmap: Bitmap, width: Int, height: Int): Boolean {
        @Suppress("UnsafeThirdPartyFunctionCall") // The callers catch the view's own drawing.
        onDrawForeground(canvas)
        var hasPixels = !bitmap.isTransparent(width, height)
        if (!hasPixels && drawsForegroundInDraw()) {
            @Suppress("UnsafeThirdPartyFunctionCall") // The callers catch the drawable's own drawing.
            foreground?.draw(canvas)
            hasPixels = !bitmap.isTransparent(width, height)
        }
        return hasPixels
    }

    @Suppress("UnsafeThirdPartyFunctionCall") // UI-owned map accepts a non-null class.
    private fun View.drawsForegroundInDraw(): Boolean = foregroundDrawnInDraw.getOrPut(javaClass) {
        val owner = javaClass.declaringViewClass(GET_FOREGROUND)?.takeIf { it != View::class.java }
        owner != null &&
            owner.declaringViewClass(DRAW, Canvas::class.java) == owner &&
            owner.declaringViewClass(ON_DRAW_FOREGROUND, Canvas::class.java) == View::class.java
    }

    // Read in strips, since copying a full-size raster into one array would double its memory.
    private fun Bitmap.isTransparent(width: Int, height: Int): Boolean {
        val strip = IntArray(width * minOf(height, SCAN_STRIP_ROWS))
        var top = 0
        while (top < height) {
            val rows = minOf(SCAN_STRIP_ROWS, height - top)
            @Suppress("UnsafeThirdPartyFunctionCall") // Owned bitmap and array, rows within the bitmap.
            getPixels(strip, 0, width, 0, top, width, rows)
            for (i in 0 until width * rows) {
                if (strip[i] ushr ALPHA_SHIFT_ANDROID != 0) return false
            }
            top += rows
        }
        return true
    }

    private companion object {
        const val THUMBNAIL_SIDE_PX = 64
        const val SCAN_STRIP_ROWS = 32
        const val DRAW = "draw"
        const val GET_FOREGROUND = "getForeground"
        const val ON_DRAW_FOREGROUND = "onDrawForeground"
    }
}

internal fun interface ForegroundColorResolver {
    fun resolve(drawable: ColorDrawable): Int?
}

/**
 * Samples the foreground as the view paints it: the live drawable over its own bounds, scaled onto one pixel,
 * so that its color filter, tint, alpha and state all count without multiplying the view alpha. A copy could not
 * do this, since it reads no color filter before API 29. The bounds of the live drawable are left as they are,
 * since resizing it invalidates its view and every capture would then request the next one. A drawable that its
 * view has not drawn yet has no bounds, so a copy stands in for it.
 */
internal class DefaultForegroundColorResolver(private val internalLogger: InternalLogger) : ForegroundColorResolver {
    @UiThread
    @Suppress("TooGenericExceptionCaught") // Draw failures caught below.
    override fun resolve(drawable: ColorDrawable): Int? {
        var bitmap: Bitmap? = null
        return try {
            val bounds = drawable.bounds
            val hasBounds = !bounds.isEmpty
            val sample: Drawable = if (hasBounds) drawable else copyOf(drawable) ?: return null
            val captured = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
            bitmap = captured
            val canvas = Canvas(captured)
            if (hasBounds) {
                canvas.scale(1f / bounds.width(), 1f / bounds.height())
                canvas.translate(-bounds.left.toFloat(), -bounds.top.toFloat())
            }
            sample.draw(canvas)
            captured.getPixel(0, 0)
        } catch (e: Exception) {
            internalLogger.log(
                InternalLogger.Level.WARN,
                InternalLogger.Target.MAINTAINER,
                { "Failed to resolve foreground color" },
                e,
                onlyOnce = true
            )
            null
        } finally {
            bitmap?.recycle()
        }
    }

    private fun copyOf(drawable: ColorDrawable): Drawable? {
        @Suppress("UnsafeThirdPartyFunctionCall") // The caller catches a failing copy.
        val sample = drawable.constantState?.newDrawable()?.mutate() ?: return null
        sample.setState(drawable.state)
        sample.colorFilter = drawable.colorFilter
        sample.setBounds(0, 0, 1, 1)
        return sample
    }
}
