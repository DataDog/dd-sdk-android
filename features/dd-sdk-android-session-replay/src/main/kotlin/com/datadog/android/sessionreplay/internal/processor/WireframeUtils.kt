/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.processor

import com.datadog.android.sessionreplay.internal.utils.hasOpaqueBackground
import com.datadog.android.sessionreplay.model.MobileSegment
import kotlin.math.max
import kotlin.math.min

internal class WireframeUtils(private val boundsUtils: BoundsUtils = BoundsUtils) {

    /** Returns the intersection of the parents' bounds, or null when there are no parents. */
    internal fun resolveParentsBounds(parents: List<MobileSegment.Wireframe>): WireframeBounds? {
        if (parents.isEmpty()) return null
        var top = Long.MIN_VALUE
        var bottom = Long.MAX_VALUE
        var left = Long.MIN_VALUE
        var right = Long.MAX_VALUE
        for (parent in parents) {
            val parentBounds = boundsUtils.resolveBounds(parent)
            top = max(top, parentBounds.top)
            bottom = min(bottom, parentBounds.bottom)
            left = max(left, parentBounds.left)
            right = min(right, parentBounds.right)
        }
        return WireframeBounds(left, right, top, bottom, width = right - left, height = bottom - top)
    }

    internal fun resolveWireframeClip(
        wireframe: MobileSegment.Wireframe,
        parentsBounds: WireframeBounds?
    ): MobileSegment.WireframeClip? {
        val previousClip = wireframe.clip()
        var clipTop = previousClip?.top ?: 0L
        var clipLeft = previousClip?.left ?: 0L
        var clipRight = previousClip?.right ?: 0L
        var clipBottom = previousClip?.bottom ?: 0L
        if (parentsBounds != null) {
            val wireframeBounds = boundsUtils.resolveBounds(wireframe)
            clipTop = max(parentsBounds.top - wireframeBounds.top, clipTop)
            clipBottom = max(wireframeBounds.bottom - parentsBounds.bottom, clipBottom)
            clipLeft = max(parentsBounds.left - wireframeBounds.left, clipLeft)
            clipRight = max(wireframeBounds.right - parentsBounds.right, clipRight)
        }

        @Suppress("ComplexCondition")
        return if (clipTop > 0 || clipBottom > 0 || clipLeft > 0 || clipRight > 0) {
            MobileSegment.WireframeClip(
                top = clipTop,
                bottom = clipBottom,
                left = clipLeft,
                right = clipRight
            )
        } else {
            null
        }
    }

    internal fun resolveWireframe(wireframe: MobileSegment.Wireframe): ResolvedWireframe {
        return ResolvedWireframe(wireframe, boundsUtils.resolveBounds(wireframe), wireframe.hasOpaqueBackground())
    }

    /**
     * Checks [resolvedWireframe] against the opaque wireframes above it, then adds it to [opaqueCoverers]
     * if it is opaque and not covered. Call it from the top-most wireframe down.
     */
    internal fun checkWireframeIsCovered(
        resolvedWireframe: ResolvedWireframe,
        opaqueCoverers: OpaqueCoverers
    ): Boolean {
        val wireframe = resolvedWireframe.wireframe
        // Hidden embedded content is never opaque, so it can't cover anything: skip the scan.
        if (wireframe is MobileSegment.Wireframe.EmbeddedContentWireframe &&
            wireframe.isVisible == false
        ) {
            return false
        }
        return opaqueCoverers.checkCoveredAndAdd(
            resolvedWireframe.bounds,
            isOpaque = resolvedWireframe.hasOpaqueBackground
        )
    }

    internal fun checkWireframeIsValid(resolvedWireframe: ResolvedWireframe): Boolean {
        val wireframe = resolvedWireframe.wireframe
        if (wireframe is MobileSegment.Wireframe.EmbeddedContentWireframe &&
            wireframe.isVisible == false
        ) {
            return true
        }
        val wireframeBounds = resolvedWireframe.bounds
        return (
            wireframeBounds.width > 0 &&
                wireframeBounds.height > 0 &&
                !(
                    wireframe is MobileSegment.Wireframe.ShapeWireframe &&
                        wireframe.shapeStyle == null &&
                        wireframe.border == null
                    )
            )
    }

    private fun MobileSegment.Wireframe.clip(): MobileSegment.WireframeClip? {
        return when (this) {
            is MobileSegment.Wireframe.ShapeWireframe -> this.clip
            is MobileSegment.Wireframe.TextWireframe -> this.clip
            is MobileSegment.Wireframe.ImageWireframe -> this.clip
            is MobileSegment.Wireframe.PlaceholderWireframe -> this.clip
            is MobileSegment.Wireframe.WebviewWireframe -> this.clip
            is MobileSegment.Wireframe.EmbeddedContentWireframe -> this.clip
        }
    }

    internal class ResolvedWireframe(
        val wireframe: MobileSegment.Wireframe,
        val bounds: WireframeBounds,
        val hasOpaqueBackground: Boolean
    )
}
