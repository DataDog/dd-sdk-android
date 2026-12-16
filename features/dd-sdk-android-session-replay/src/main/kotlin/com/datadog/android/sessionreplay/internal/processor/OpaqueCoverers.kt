/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.processor

/**
 * Bounds of the opaque wireframes seen so far while walking a snapshot from the top-most wireframe down.
 * Only the outermost bounds are kept: bounds inside other stored bounds can't cover anything the outer ones don't,
 * so stored bounds never contain each other.
 */
internal class OpaqueCoverers(private val boundsUtils: BoundsUtils = BoundsUtils) {

    private val coverers = ArrayList<WireframeBounds>()

    /**
     * Returns whether [bounds] is covered by stored bounds. When [isOpaque] is true and [bounds] is not covered,
     * the same pass drops the stored bounds that [bounds] contains, then stores [bounds].
     */
    fun checkCoveredAndAdd(bounds: WireframeBounds, isOpaque: Boolean): Boolean {
        return if (isOpaque) checkCoveredAndAddOpaque(bounds) else isCovered(bounds)
    }

    private fun checkCoveredAndAddOpaque(bounds: WireframeBounds): Boolean {
        var write = 0
        for (read in coverers.indices) {
            val coverer = coverers[read]
            if (boundsUtils.isCovering(coverer, bounds)) {
                // Stored bounds never contain each other, so nothing has been dropped before this point.
                return true
            }
            if (!boundsUtils.isCovering(bounds, coverer)) {
                coverers[write++] = coverer
            }
        }
        @Suppress("UnsafeThirdPartyFunctionCall") // write is always within [0, size]
        coverers.subList(write, coverers.size).clear()
        coverers.add(bounds)
        return false
    }

    private fun isCovered(bounds: WireframeBounds): Boolean {
        for (index in coverers.indices) {
            if (boundsUtils.isCovering(coverers[index], bounds)) {
                return true
            }
        }
        return false
    }
}
