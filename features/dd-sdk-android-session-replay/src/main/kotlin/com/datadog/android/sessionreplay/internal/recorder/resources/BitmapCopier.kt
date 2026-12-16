/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.recorder.resources

import android.graphics.Bitmap
import android.os.Build
import androidx.annotation.MainThread
import androidx.annotation.RequiresApi
import androidx.annotation.WorkerThread
import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.system.BuildSdkVersionProvider
import com.datadog.android.sessionreplay.internal.utils.DrawableUtils
import com.datadog.android.sessionreplay.recorder.wrappers.BitmapWrapper

/**
 * Makes the bitmaps Session Replay owns from an application's bitmaps: copies, scaled copies, and, from API 28, for a
 * hardware bitmap a recording drawn on the GPU at the size it is captured at.
 */
internal class BitmapCopier(
    private val logger: InternalLogger,
    private val drawableUtils: DrawableUtils,
    private val bitmapWrapper: BitmapWrapper,
    private val reservationEstimator: ImageReservationEstimator,
    private val buildSdkVersionProvider: BuildSdkVersionProvider
) {

    // The application can change or recycle its bitmap once this returns, so the worker gets one of its own: a copy,
    // an ALPHA_8 copy it converts, below API 28 a hardware bitmap's full readback, which it scales when it is large,
    // and from API 28 a recording of a hardware bitmap, which costs no readback here and which the worker draws on the
    // GPU at the size it is captured at.
    @MainThread
    fun captureBitmap(
        bitmap: Bitmap,
        argbByteCount: Long,
        isAlpha8: Boolean,
        isHardware: Boolean
    ): CapturedBitmap? {
        if (isHardware && buildSdkVersionProvider.isAtLeastP) return recordHardwareBitmap(bitmap)
        val copy = when {
            isAlpha8 -> copyPixels(bitmap, Bitmap.Config.ALPHA_8)
            isHardware -> copyPixels(bitmap, Bitmap.Config.ARGB_8888)
            else -> copyBitmap(bitmap, argbByteCount, isHardware = false)
        }
        val isReadBackToScale = isHardware && reservationEstimator.isScaledDown(bitmap, argbByteCount)
        val scale: ((Bitmap) -> Bitmap?)? = if (isReadBackToScale) {
            { readback -> drawableUtils.createScaledArgb8888Bitmap(readback) }
        } else {
            null
        }
        return copy?.let { CapturedBitmap.Copy(copy, scale) }
    }

    // A hardware bitmap is compressed as it is, which reads it back once, unless it is scaled down. Then, instead of
    // Bitmap.createScaledBitmap, which would read it back in full and upload the result to the GPU again, it is drawn
    // on the GPU at the scaled size from API 28, and below API 28 read back once into a copy that is scaled. Scaling
    // keeps a bitmap's own format, so an RGBA_F16 one is drawn straight into ARGB_8888 to stay within the drawing
    // limit.
    @WorkerThread
    fun scaleDrawableBitmap(bitmap: Bitmap, isScaledHardware: Boolean): Bitmap? {
        return when {
            isScaledHardware && buildSdkVersionProvider.isAtLeastP -> drawScaledHardwareBitmap(bitmap)
            isScaledHardware -> copyBitmap(bitmap, reservationEstimator.argbBytes(bitmap), isHardware = true)
            reservationEstimator.isHardwareBitmap(bitmap) -> bitmap
            // A Canvas cannot draw a bitmap with unpremultiplied alpha, so one is copied at full size instead.
            reservationEstimator.isUnpremultiplied(bitmap) -> copyPixels(bitmap, Bitmap.Config.ARGB_8888)
            isRgbaF16Bitmap(bitmap) -> drawableUtils.createScaledArgb8888Bitmap(bitmap)
            else -> drawableUtils.createScaledBitmap(bitmap)
        }
    }

    fun isRgbaF16Bitmap(bitmap: Bitmap): Boolean =
        buildSdkVersionProvider.isAtLeastO && bitmap.config == Bitmap.Config.RGBA_F16

    @RequiresApi(Build.VERSION_CODES.P)
    private fun recordHardwareBitmap(bitmap: Bitmap): CapturedBitmap? {
        val width = bitmap.width
        val height = bitmap.height
        val picture = bitmapWrapper.recordBitmap(bitmap) ?: return null
        return CapturedBitmap.Recording(
            draw = { drawableUtils.createScaledHardwareBitmap(picture, width, height) },
            discard = { bitmapWrapper.discardRecording(picture) }
        )
    }

    @RequiresApi(Build.VERSION_CODES.P)
    @WorkerThread
    private fun drawScaledHardwareBitmap(bitmap: Bitmap): Bitmap? = recordHardwareBitmap(bitmap)?.prepare()

    // A large image is scaled down to the size drawables are rasterized to instead of being kept at full size, and a
    // long one so that its long edge fits the WebP encoder.
    private fun copyBitmap(bitmap: Bitmap, argbByteCount: Long, isHardware: Boolean): Bitmap? {
        return when {
            !reservationEstimator.isScaledDown(bitmap, argbByteCount) -> copyPixels(bitmap, Bitmap.Config.ARGB_8888)
            // A hardware bitmap cannot be drawn into another bitmap, so it is read back once and that copy is scaled.
            isHardware -> copyPixels(bitmap, Bitmap.Config.ARGB_8888)?.let { copy ->
                drawableUtils.createScaledArgb8888Bitmap(copy).also { copy.recycle() }
            }
            // A Canvas cannot draw a bitmap with unpremultiplied alpha, so one is copied at full size instead.
            reservationEstimator.isUnpremultiplied(bitmap) -> copyPixels(bitmap, Bitmap.Config.ARGB_8888)
            else -> drawableUtils.createScaledArgb8888Bitmap(bitmap)
        }
    }

    private fun copyPixels(bitmap: Bitmap, config: Bitmap.Config): Bitmap? {
        return try {
            bitmap.copy(config, false)
        } catch (e: IllegalArgumentException) {
            logCopyFailure(e)
            null
        } catch (e: IllegalStateException) {
            // The application can recycle its bitmap from another thread.
            logCopyFailure(e)
            null
        }
    }

    private fun logCopyFailure(error: RuntimeException) {
        logger.log(
            InternalLogger.Level.ERROR,
            InternalLogger.Target.MAINTAINER,
            { BITMAP_COPY_FAILED },
            error,
            onlyOnce = true
        )
    }

    private companion object {
        private const val BITMAP_COPY_FAILED = "Unable to copy a bitmap for Session Replay"
    }
}
