/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.recorder.resources

import android.graphics.Bitmap
import com.datadog.android.internal.system.BuildSdkVersionProvider
import com.datadog.android.sessionreplay.internal.utils.DrawableUtils

/**
 * Estimates the bitmap bytes an image capture reserves in [PendingImageRequests], from the bitmap formats that decide
 * whether the capture copies, reads back or converts a bitmap.
 */
internal class ImageReservationEstimator(
    private val buildSdkVersionProvider: BuildSdkVersionProvider,
    private val maxPendingBytes: Long
) {

    fun isHardwareBitmap(bitmap: Bitmap): Boolean =
        buildSdkVersionProvider.isAtLeastO && bitmap.config == Bitmap.Config.HARDWARE

    fun isUnpremultiplied(bitmap: Bitmap): Boolean =
        bitmap.config == Bitmap.Config.ARGB_8888 && !bitmap.isPremultiplied && bitmap.hasAlpha()

    // A bitmap drawable's ALPHA_8 bitmap is scaled rather than converted, so only its other full-size work is limited.
    fun isDrawableBitmapTooLargeToCapture(bitmap: Bitmap): Boolean =
        bitmap.config != Bitmap.Config.ALPHA_8 && isTooLargeToCapture(bitmap)

    fun argbBytes(bitmap: Bitmap): Long = argbBytes(bitmap.width, bitmap.height)

    // A copy is scaled down when it would exceed the drawing limit or its long edge the WebP encoder's limit.
    fun isScaledDown(bitmap: Bitmap, argbByteCount: Long): Boolean =
        argbByteCount > MAX_COPY_SIZE_BYTES || maxOf(bitmap.width, bitmap.height) > DrawableUtils.MAX_WEBP_DIMENSION

    // A full-size operation that alone would exceed the budget is skipped rather than risk its allocation: converting
    // an ALPHA_8 bitmap, which happens at full size while its copy is still held, copying an unpremultiplied one,
    // which a Canvas cannot scale, and below API 28 reading back a hardware bitmap, which also holds a temporary copy
    // of its buffer. Neither an ALPHA_8 nor an unpremultiplied bitmap is scaled to fit the WebP encoder either, so one
    // too long to encode is skipped.
    fun isTooLargeToCapture(bitmap: Bitmap): Boolean {
        val isAlpha8 = bitmap.config == Bitmap.Config.ALPHA_8
        return when {
            isAlpha8 || isUnpremultiplied(bitmap) -> {
                val heldBytes = argbBytes(bitmap) + if (isAlpha8) bitmap.width.toLong() * bitmap.height else 0L
                heldBytes > maxPendingBytes || maxOf(bitmap.width, bitmap.height) > DrawableUtils.MAX_WEBP_DIMENSION
            }

            isHardwareBitmap(bitmap) && !buildSdkVersionProvider.isAtLeastP ->
                argbBytes(bitmap) + bitmap.allocationByteCount > maxPendingBytes

            else -> false
        }
    }

    // A capture reserves what its queued work holds until the worker processes it. A large bitmap is scaled straight to
    // the drawing limit, an ALPHA_8 one is copied in its own format, which the worker converts, and an unpremultiplied
    // one is copied at full size. A hardware one is, from API 28, recorded, which keeps the application's buffer alive,
    // and below API 28 read back in full, which the worker scales.
    fun estimateBitmapBytes(bitmap: Bitmap, argbByteCount: Long, isAlpha8: Boolean, isHardware: Boolean): Long {
        return when {
            isAlpha8 -> bitmap.width.toLong() * bitmap.height
            isHardware && buildSdkVersionProvider.isAtLeastP -> bitmap.allocationByteCount.toLong()
            isHardware || isUnpremultiplied(bitmap) -> argbByteCount
            else -> minOf(argbByteCount, MAX_COPY_SIZE_BYTES)
        }
    }

    private companion object {
        private const val MAX_COPY_SIZE_BYTES = DrawableUtils.MAX_BITMAP_SIZE_BYTES_WITH_RESOURCE_ENDPOINT.toLong()
    }
}

/** The bytes of an ARGB_8888 bitmap of the given size, which every captured image is processed as. */
internal fun argbBytes(width: Int, height: Int): Long =
    width.toLong() * height * DrawableUtils.ARGB_8888_PIXEL_SIZE_BYTES
