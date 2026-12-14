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
 * the application can change or recycle its bitmap meanwhile. Only the first call to [prepare] or [release] claims what
 * was captured, so a release while it is prepared, or any later call, does nothing.
 */
internal sealed interface CapturedBitmap {

    /**
     * Returns the bitmap to compress, which the capture owns, and releases what was captured once it is not needed.
     * Returns null when it was already claimed.
     */
    @WorkerThread
    fun prepare(): Bitmap?

    /** Releases what was captured, unless it was already claimed. */
    fun release()

    /**
     * A copy of the bitmap, which [scale] turns into the bitmap to compress when it is given. The copy is recycled once
     * it is scaled, unless [scale] returns the copy itself.
     */
    class Copy(private val copy: Bitmap, private val scale: ((Bitmap) -> Bitmap?)?) : CapturedBitmap {

        private val isClaimed = AtomicBoolean(false)

        @WorkerThread
        override fun prepare(): Bitmap? {
            val scale = scale
            return when {
                isClaimed.getAndSet(true) -> null
                scale == null -> copy
                else -> {
                    var scaled: Bitmap? = null
                    try {
                        scaled = scale(copy)
                        scaled
                    } finally {
                        if (scaled !== copy) copy.recycle()
                    }
                }
            }
        }

        override fun release() {
            if (!isClaimed.getAndSet(true)) copy.recycle()
        }
    }

    /**
     * A recording of a hardware bitmap, which holds its buffer without reading it back, and which [draw] turns into the
     * bitmap to compress. The recording is [discard]ed, which releases the buffer, once it is drawn or when it is
     * released instead.
     */
    class Recording(private val draw: () -> Bitmap?, private val discard: () -> Unit) : CapturedBitmap {

        private val isClaimed = AtomicBoolean(false)

        @WorkerThread
        override fun prepare(): Bitmap? {
            if (isClaimed.getAndSet(true)) return null
            return try {
                draw()
            } finally {
                discard()
            }
        }

        override fun release() {
            if (!isClaimed.getAndSet(true)) discard()
        }
    }
}
