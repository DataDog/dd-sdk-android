/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import android.graphics.Bitmap
import com.datadog.android.internal.system.BuildSdkVersionProvider
import com.datadog.android.sessionreplay.internal.recorder.resources.BitmapSignatureGenerator

/**
 * Signs a bitmap with every one of its pixels, so that a change anywhere in it changes the signature.
 * [com.datadog.android.sessionreplay.internal.recorder.resources.DefaultBitmapSignatureGenerator] only samples
 * a grid of pixels, which is enough to tell resources apart cheaply but not to decide that a capture is
 * unchanged: a change between the sampled pixels would go unseen.
 */
internal class FullBitmapSignatureGenerator(
    private val buildSdkVersionProvider: BuildSdkVersionProvider = BuildSdkVersionProvider.DEFAULT
) : BitmapSignatureGenerator {

    @Suppress("UnsafeThirdPartyFunctionCall") // The bitmap is valid and the buffer holds whole rows.
    override fun generateSignature(bitmap: Bitmap): Long? {
        val width = bitmap.width
        val height = bitmap.height
        if (!bitmap.isReadable()) return null

        val rowsPerRead = (READ_BUFFER_PIXELS / width).coerceAtLeast(1).coerceAtMost(height)
        val pixels = IntArray(rowsPerRead * width)
        var hash = mix(mix(FNV_OFFSET_BASIS, width), height)
        var firstRow = 0
        while (firstRow < height) {
            val rows = if (firstRow + rowsPerRead < height) rowsPerRead else height - firstRow
            bitmap.getPixels(pixels, 0, width, 0, firstRow, width, rows)
            for (index in 0 until rows * width) hash = mix(hash, pixels[index])
            firstRow += rows
        }
        return hash
    }

    // HARDWARE bitmaps live in GPU memory and cannot be read back.
    private fun Bitmap.isReadable(): Boolean {
        val isHardware = buildSdkVersionProvider.isAtLeastO && config == Bitmap.Config.HARDWARE
        return !isRecycled && width > 0 && height > 0 && !isHardware
    }

    private fun mix(hash: Long, value: Int): Long = (hash xor value.toLong()) * FNV_PRIME

    private companion object {
        // 64-bit FNV-1a, with a pixel as its unit rather than a byte.
        private const val FNV_OFFSET_BASIS = -3750763034362895579L
        private const val FNV_PRIME = 1099511628211L

        // Bounds what a read allocates, whatever the size of the bitmap.
        private const val READ_BUFFER_PIXELS = 16_384
    }
}
