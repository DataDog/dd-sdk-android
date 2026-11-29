/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.recorder.resources

import android.graphics.Bitmap
import androidx.annotation.WorkerThread
import java.util.concurrent.atomic.AtomicBoolean

/**
 * What a capture keeps of an application's bitmap from the main thread until the resource worker processes it, so that
 * the application can change or recycle its bitmap meanwhile.
 */
internal sealed interface CapturedBitmap {

    /**
     * Returns the bitmap to compress, which the capture owns, and releases what was captured once it is not needed.
     */
    @WorkerThread
    fun prepare(): Bitmap?

    /** Releases what was captured, when it is never prepared. */
    fun release()

    /** A copy of the bitmap, which [scale] turns into the bitmap to compress when it is given. */
    class Copy(private val copy: Bitmap, private val scale: ((Bitmap) -> Bitmap?)?) : CapturedBitmap {

        @WorkerThread
        override fun prepare(): Bitmap? {
            val scale = scale ?: return copy
            return try {
                scale(copy)
            } finally {
                copy.recycle()
            }
        }

        override fun release() {
            copy.recycle()
        }
    }

    /**
     * A recording of a hardware bitmap, which holds its buffer without reading it back, and which [draw] turns into the
     * bitmap to compress. The recording is [discard]ed once, which releases the buffer, when it is drawn or released,
     * and a discarded recording has nothing left to draw.
     */
    class Recording(private val draw: () -> Bitmap?, private val discard: () -> Unit) : CapturedBitmap {

        private val isDiscarded = AtomicBoolean(false)

        @WorkerThread
        override fun prepare(): Bitmap? {
            if (isDiscarded.get()) return null
            return try {
                draw()
            } finally {
                discardOnce()
            }
        }

        override fun release() {
            discardOnce()
        }

        private fun discardOnce() {
            if (!isDiscarded.getAndSet(true)) discard()
        }
    }
}
