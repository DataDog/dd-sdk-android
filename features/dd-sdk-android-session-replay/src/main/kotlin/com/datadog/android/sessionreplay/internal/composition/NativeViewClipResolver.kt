/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import androidx.annotation.UiThread
import com.datadog.android.internal.sessionreplay.composition.CapturedBounds
import com.datadog.android.sessionreplay.utils.GlobalBounds
import com.datadog.android.sessionreplay.utils.ViewBoundsResolver

/**
 * The clips that bound a copied view: [explicit] and [pixel] cut its own drawing, [childPadding] and
 * [pixelChildPadding] cut its children. The pixel variants keep raw screen pixels for geometry that
 * cannot be normalized into replay coordinates yet.
 */
internal data class NativeViewClips(
    val explicit: CapturedBounds?,
    val childPadding: CapturedBounds?,
    val pixel: GlobalBounds?,
    val pixelChildPadding: GlobalBounds?
)

/** Resolves the [NativeViewClips] of a view from its live clip bounds and the padding of its children. */
internal class NativeViewClipResolver(private val viewBoundsResolver: ViewBoundsResolver) {

    /**
     * [clippedChildren] is the group whose children are cut by its padding. A [rasterized] view has its
     * explicit clip baked into the bitmap, so that clip is rounded outwards, never trimming the bitmap.
     */
    @UiThread
    fun resolve(
        view: View,
        pixels: GlobalBounds?,
        transform: ViewTransform?,
        rasterized: Boolean,
        clippedChildren: ViewGroup?,
        density: Float
    ): NativeViewClips {
        val pixelChildPadding = clippedChildren?.let { pixels?.paddingClip(it, transform) }
        val pixelClip = resolvePixelClip(view, pixels, transform)
        return NativeViewClips(
            explicit = resolveExplicitClip(view, pixels, pixelClip, density, rasterized),
            childPadding = resolvePaddingClip(clippedChildren, pixelChildPadding, density),
            pixel = pixelClip,
            pixelChildPadding = pixelChildPadding
        )
    }

    @UiThread
    private fun resolvePaddingClip(
        children: ViewGroup?,
        pixelPadding: GlobalBounds?,
        density: Float
    ): CapturedBounds? {
        if (pixelPadding != null) return pixelPadding.toNormalizedBounds(density)
        return if (children != null && children.clipToPadding && children.hasNonZeroPadding()) {
            viewBoundsResolver.resolveViewPaddedBounds(children, density).toCaptured()
        } else {
            null
        }
    }

    @UiThread
    private fun resolveExplicitClip(
        view: View,
        pixels: GlobalBounds?,
        pixelClip: GlobalBounds?,
        density: Float,
        rasterized: Boolean
    ): CapturedBounds? = when {
        rasterized -> pixelClip?.toTransformedReplayBounds(density)
        pixels != null -> pixelClip?.toNormalizedClip(density)
        else -> view.clipBoundsOnScreen(density)
    }

    // A placeholder has no bitmap to bake the clip into, so every transformed view keeps its clip.
    @UiThread
    private fun resolvePixelClip(
        view: View,
        pixels: GlobalBounds?,
        transform: ViewTransform?
    ): GlobalBounds? = when {
        transform != null -> view.clipBounds?.let { transform.mapBoundingBox(it.toGlobalBounds()) }
        else -> pixels?.explicitClip(view)
    }
}

/** Explicit view clips apply to the view and its whole subtree, regardless of clipChildren. */
@UiThread
private fun View.clipBoundsOnScreen(screenDensity: Float): CapturedBounds? {
    val clip = clipBounds ?: return null
    val location = IntArray(2)
    @Suppress("UnsafeThirdPartyFunctionCall") // The coordinate array always has two entries.
    getLocationOnScreen(location)
    val inverseDensity = if (screenDensity == 0f) 1f else 1f / screenDensity
    val left = ((location[0].toLong() + clip.left) * inverseDensity).toLong()
    val top = ((location[1].toLong() + clip.top) * inverseDensity).toLong()
    val right = ((location[0].toLong() + clip.right) * inverseDensity).toLong()
    val bottom = ((location[1].toLong() + clip.bottom) * inverseDensity).toLong()
    return CapturedBounds(left, top, right - left, bottom - top)
}

// Android applies clipToPadding only when at least one padding edge is non-zero.
private fun ViewGroup.hasNonZeroPadding(): Boolean =
    paddingLeft != 0 || paddingTop != 0 || paddingRight != 0 || paddingBottom != 0

private fun GlobalBounds.toNormalizedClip(screenDensity: Float): CapturedBounds {
    val inverseDensity = if (screenDensity == 0f) 1f else 1f / screenDensity
    val left = (x * inverseDensity).toLong()
    val top = (y * inverseDensity).toLong()
    val right = ((x + width) * inverseDensity).toLong()
    val bottom = ((y + height) * inverseDensity).toLong()
    return CapturedBounds(left, top, right - left, bottom - top)
}

private fun GlobalBounds.paddedBounds(view: View): GlobalBounds = GlobalBounds(
    x + view.paddingLeft,
    y + view.paddingTop,
    width - view.paddingLeft - view.paddingRight,
    height - view.paddingTop - view.paddingBottom
)

private fun GlobalBounds.explicitClip(view: View): GlobalBounds? = view.clipBounds?.let {
    GlobalBounds(x + it.left, y + it.top, it.right.toLong() - it.left, it.bottom.toLong() - it.top)
}

private fun Rect.toGlobalBounds() = GlobalBounds(left.toLong(), top.toLong(), width().toLong(), height().toLong())

private fun GlobalBounds.paddingClip(view: ViewGroup, transform: ViewTransform?): GlobalBounds? {
    if (!view.clipToPadding || !view.hasNonZeroPadding()) return null
    return transform?.mapUniformBounds(
        GlobalBounds(
            view.paddingLeft.toLong(),
            view.paddingTop.toLong(),
            (view.width - view.paddingLeft - view.paddingRight).toLong(),
            (view.height - view.paddingTop - view.paddingBottom).toLong()
        )
    ) ?: paddedBounds(view)
}
