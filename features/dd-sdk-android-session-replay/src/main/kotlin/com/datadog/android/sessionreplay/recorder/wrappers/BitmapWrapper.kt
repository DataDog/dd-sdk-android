/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.recorder.wrappers

import android.graphics.Bitmap
import android.graphics.Bitmap.Config
import android.graphics.Picture
import android.graphics.Rect
import android.os.Build
import android.util.DisplayMetrics
import androidx.annotation.RequiresApi
import com.datadog.android.api.InternalLogger
import com.datadog.android.lint.InternalApi

/**
 * Wraps the Bitmap class to catch potential crashes.
 */
@InternalApi
class BitmapWrapper(
    private val logger: InternalLogger = InternalLogger.UNBOUND
) {
    /**
     * Creates a bitmap with the given parameters.
     * @param bitmapWidth the width of the bitmap.
     * @param bitmapHeight the height of the bitmap.
     * @param config the config of the bitmap.
     * @param displayMetrics the optional display metrics to use.
     * @return the created bitmap or null if it failed.
     */
    fun createBitmap(
        bitmapWidth: Int,
        bitmapHeight: Int,
        config: Config,
        displayMetrics: DisplayMetrics? = null
    ): Bitmap? {
        return try {
            if (displayMetrics != null) {
                Bitmap.createBitmap(displayMetrics, bitmapWidth, bitmapHeight, config)
            } else {
                Bitmap.createBitmap(bitmapWidth, bitmapHeight, config)
            }
        } catch (e: IllegalArgumentException) {
            // should never happen since config is given as valid type and width/height are
            // normalized to be at least 1
            // TODO RUM-806 Add logs here once the sdkLogger is added
            logger.log(
                level = InternalLogger.Level.ERROR,
                target = InternalLogger.Target.MAINTAINER,
                { FAILED_TO_CREATE_BITMAP },
                e
            )
            null
        }
    }

    @Suppress("TooGenericExceptionCaught")
    internal fun createScaledBitmap(
        src: Bitmap,
        dstWidth: Int,
        dstHeight: Int,
        filter: Boolean
    ): Bitmap? {
        return try {
            Bitmap.createScaledBitmap(src, dstWidth, dstHeight, filter)
        } catch (e: IllegalArgumentException) {
            // should never happen since config is given as valid type and width/height are
            // normalized to be at least 1
            // TODO RUM-806 Add logs here once the sdkLogger is added
            logger.log(
                level = InternalLogger.Level.ERROR,
                target = InternalLogger.Target.MAINTAINER,
                { FAILED_TO_CREATE_SCALED_BITMAP },
                e
            )
            null
        } catch (e: RuntimeException) {
            // It's still possible that RuntimeException is thrown after checking the bitmap
            // is not recycled.
            logger.log(
                level = InternalLogger.Level.ERROR,
                target = InternalLogger.Target.USER,
                { FAILED_TO_CREATE_SCALED_BITMAP },
                e
            )
            null
        }
    }

    // Records a hardware bitmap without reading it back, filling the recording whatever the bitmap's density. The
    // recording holds the bitmap's buffer, so it can be drawn on another thread after the application recycles its
    // bitmap, until it is discarded.
    @RequiresApi(Build.VERSION_CODES.P)
    @Suppress("TooGenericExceptionCaught") // A Canvas rejects a recycled bitmap with a RuntimeException.
    internal fun recordBitmap(bitmap: Bitmap): Picture? {
        return try {
            val picture = Picture()
            val bounds = Rect(0, 0, bitmap.width, bitmap.height)
            picture.beginRecording(bitmap.width, bitmap.height).drawBitmap(bitmap, null, bounds, null)
            picture.endRecording()
            picture
        } catch (e: RuntimeException) {
            logPictureFailure(e) { FAILED_TO_RECORD_HARDWARE_BITMAP }
            null
        }
    }

    // A Picture cannot be closed, but recording an empty one over it releases what it recorded, and with it the buffer
    // of a hardware bitmap, instead of waiting for the garbage collector to finalize it.
    @RequiresApi(Build.VERSION_CODES.P)
    internal fun discardRecording(picture: Picture) {
        try {
            picture.beginRecording(1, 1)
            picture.endRecording()
        } catch (e: IllegalStateException) {
            logPictureFailure(e) { FAILED_TO_DISCARD_RECORDING }
        }
    }

    // Draws a recording on the GPU into a hardware bitmap of the given size, scaled to fill it. A failure loses the
    // image, so it is reported to the user, and to telemetry to find the devices whose GPU cannot draw it.
    @RequiresApi(Build.VERSION_CODES.P)
    internal fun createBitmap(picture: Picture, width: Int, height: Int): Bitmap? {
        val bitmap: Bitmap? = try {
            Bitmap.createBitmap(picture, width, height, Config.HARDWARE)
        } catch (e: IllegalArgumentException) {
            logDrawFailure(e) { FAILED_TO_DRAW_RECORDING }
            return null
        }
        // The platform returns null when the GPU cannot allocate the bitmap, although its signature says otherwise.
        if (bitmap == null) logDrawFailure(error = null) { DRAWING_RECORDING_RETURNED_NO_BITMAP }
        return bitmap
    }

    private fun logPictureFailure(error: RuntimeException, message: () -> String) {
        logger.log(
            level = InternalLogger.Level.ERROR,
            target = InternalLogger.Target.MAINTAINER,
            messageBuilder = message,
            throwable = error,
            onlyOnce = true
        )
    }

    private fun logDrawFailure(error: IllegalArgumentException?, message: () -> String) {
        logger.log(
            level = InternalLogger.Level.ERROR,
            targets = listOf(InternalLogger.Target.USER, InternalLogger.Target.TELEMETRY),
            messageBuilder = message,
            throwable = error,
            onlyOnce = true
        )
    }

    private companion object {
        private const val FAILED_TO_CREATE_BITMAP = "Failed to create bitmap"
        private const val FAILED_TO_CREATE_SCALED_BITMAP = "Failed to create scaled bitmap"
        private const val FAILED_TO_RECORD_HARDWARE_BITMAP = "Failed to record a hardware bitmap"
        private const val FAILED_TO_DISCARD_RECORDING = "Failed to discard the recording of a hardware bitmap"
        private const val FAILED_TO_DRAW_RECORDING =
            "Session Replay failed to draw a hardware bitmap, so the image is missing from the replay"
        private const val DRAWING_RECORDING_RETURNED_NO_BITMAP =
            "Session Replay got no hardware bitmap to draw an image into, so the image is missing from the replay"
    }
}
