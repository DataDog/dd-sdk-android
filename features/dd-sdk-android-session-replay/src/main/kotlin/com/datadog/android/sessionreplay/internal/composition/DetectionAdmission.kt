/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import androidx.collection.LruCache
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Admits pixels to text detection once a capture has had them before, so that content which changes
 * with every capture, such as an animation or a scroll, never reaches the detector, while content that
 * stays does. Only the signature of the pixels is kept, never the pixels. The oldest signatures are
 * forgotten once [maxSize] distinct ones are held.
 *
 * Pixels that are not admitted wait for a later capture, and a screen that does not change would not
 * give them one. So when no snapshot has started for [SETTLE_DELAY_NS] after pixels were turned away,
 * a recapture is requested through [recaptureTrigger]. While snapshots keep coming no recapture is
 * requested, as they are the later captures.
 */
internal class DetectionAdmission(
    private val scheduler: CaptureTaskScheduler,
    private val recaptureTrigger: RecaptureTrigger,
    maxSize: Int = DEFAULT_MAX_SIZE
) {

    @Suppress("UnsafeThirdPartyFunctionCall") // The size is positive.
    private val sightings = LruCache<Long, Boolean>(maxSize)
    private val snapshotsStarted = AtomicLong(0)
    private val recaptureArmed = AtomicBoolean(false)

    /** A snapshot starts to be processed: the screen is not quiet. */
    fun snapshotStarted() {
        snapshotsStarted.incrementAndGet()
    }

    /** Records a capture of the pixels with [signature], and tells whether an earlier capture had them. */
    fun admits(signature: Long): Boolean {
        @Suppress("UnsafeThirdPartyFunctionCall") // The cache is bounded; neither argument is null.
        val seenBefore = sightings.put(signature, true) != null
        if (!seenBefore && recaptureArmed.compareAndSet(false, true)) awaitQuiet(snapshotsStarted.get())
        return seenBefore
    }

    // Looks again after each delay in which a snapshot started, so that content that keeps changing never asks
    // for a capture of its own.
    private fun awaitQuiet(snapshotsAtArming: Long) {
        scheduler.schedule(SETTLE_DELAY_NS) {
            val snapshots = snapshotsStarted.get()
            if (snapshots == snapshotsAtArming) {
                recaptureArmed.set(false)
                recaptureTrigger.requestRecapture()
            } else {
                awaitQuiet(snapshots)
            }
        }
    }

    internal companion object {
        // Room for the pixels of every capture on screen at once, with some changing between captures.
        internal const val DEFAULT_MAX_SIZE = 500

        // Long enough for a screen that is still changing to start another snapshot, short enough to be unnoticed.
        internal val SETTLE_DELAY_NS = TimeUnit.MILLISECONDS.toNanos(300)
    }
}
