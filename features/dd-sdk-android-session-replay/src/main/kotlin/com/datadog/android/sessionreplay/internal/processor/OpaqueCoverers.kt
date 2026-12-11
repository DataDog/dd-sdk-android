/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.processor

/**
 * Bounds of the opaque wireframes seen so far while walking a snapshot from the top-most wireframe down.
 * Only the outermost bounds are kept: bounds inside other stored bounds can't cover anything the outer ones don't.
 */
internal class OpaqueCoverers(private val boundsUtils: BoundsUtils = BoundsUtils) {

    private val coverers = ArrayList<WireframeBounds>()

    /**
     * Returns whether [bounds] is covered by stored bounds. When [isOpaque] is true, the same pass also drops
     * the stored bounds that [bounds] contains, and stores [bounds] if it is not covered.
     */
    fun checkCoveredAndAdd(bounds: WireframeBounds, isOpaque: Boolean): Boolean {
        if (!isOpaque) {
            return coverers.any { boundsUtils.isCovering(it, bounds) }
        }
        var isCovered = false
        var write = 0
        for (read in coverers.indices) {
            val coverer = coverers[read]
            if (!isCovered && boundsUtils.isCovering(coverer, bounds)) {
                isCovered = true
            }
            // Once covered, keep the remaining coverers as they are; pruning is only an optimization.
            if (isCovered || !boundsUtils.isCovering(bounds, coverer)) {
                coverers[write++] = coverer
            }
        }
        @Suppress("UnsafeThirdPartyFunctionCall") // write is always within [0, size]
        coverers.subList(write, coverers.size).clear()
        if (!isCovered) {
            coverers.add(bounds)
        }
        return isCovered
    }
}
