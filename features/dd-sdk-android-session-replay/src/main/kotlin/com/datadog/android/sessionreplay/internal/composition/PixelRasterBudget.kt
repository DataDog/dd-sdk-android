/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import java.util.concurrent.atomic.AtomicLong

/**
 * Bounds the memory that the pixel captures of one snapshot hold together. They stay allocated until
 * the snapshot is processed, so limiting each bitmap alone still lets many of them add up: the
 * traversal copies every view, including those scrolled out of sight.
 *
 * A raster that does not fit is not taken, and the mapper falls back as if the capture failed.
 * Bytes are reserved before the bitmap is allocated.
 */
internal class PixelRasterBudget(private val limitBytes: Long = MAX_SNAPSHOT_RASTER_BYTES) {

    private val reservedBytes = AtomicLong(0)

    /**
     * Runs [rasterize] and returns its raster if [bytes] still fit in the budget, otherwise returns
     * null without running it. The reservation is given back when [rasterize] produces nothing.
     */
    fun <T : Any> reserveAndRasterize(bytes: Long, rasterize: () -> T?): T? {
        if (!tryReserve(bytes)) return null
        val raster = rasterize()
        if (raster == null) release(bytes)
        return raster
    }

    private fun tryReserve(bytes: Long): Boolean {
        while (true) {
            val reserved = reservedBytes.get()
            val total = reserved + bytes
            if (total > limitBytes) return false
            if (reservedBytes.compareAndSet(reserved, total)) return true
        }
    }

    private fun release(bytes: Long) {
        while (true) {
            val reserved = reservedBytes.get()
            if (reservedBytes.compareAndSet(reserved, reserved - bytes)) return
        }
    }

    internal companion object {
        // Three times the budget a single raster is scaled to, about three full 1080 x 2400 screens.
        const val MAX_SNAPSHOT_RASTER_BYTES = 3L * 10 * 1024 * 1024
    }
}
