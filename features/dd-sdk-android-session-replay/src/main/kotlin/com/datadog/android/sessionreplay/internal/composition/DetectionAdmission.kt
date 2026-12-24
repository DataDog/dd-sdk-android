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
 * Detects pixels only after seeing them in an earlier snapshot, retaining enough history to avoid self-eviction.
 * A quiet-screen retry lets static content reach that second snapshot.
 */
internal class DetectionAdmission(
    private val scheduler: CaptureTaskScheduler,
    private val recaptureTrigger: RecaptureTrigger,
    private val minSize: Int = DEFAULT_MIN_SIZE
) {

    private var snapshotMarker = Any()

    @Suppress("UnsafeThirdPartyFunctionCall") // The size is positive.
    private val sightings = object : LruCache<Long, Any>(minSize) {
        override fun create(key: Long): Any = snapshotMarker
    }
    private val snapshotsStarted = AtomicLong(0)
    private val recaptureArmed = AtomicBoolean(false)

    fun snapshotStarted(captureCount: Int) {
        snapshotsStarted.incrementAndGet()
        snapshotMarker = Any()
        val capacity = maxOf(minSize, captureCount)
        if (sightings.maxSize() != capacity) {
            @Suppress("UnsafeThirdPartyFunctionCall") // The constructor already requires minSize > 0.
            sightings.resize(capacity)
        }
    }

    fun admits(signature: Long): Boolean {
        @Suppress("UnsafeThirdPartyFunctionCall") // Cache misses create a marker; the key is never null.
        val firstSnapshot = sightings.get(signature)
        val seenBefore = firstSnapshot != null && firstSnapshot !== snapshotMarker
        if (!seenBefore && !recaptureArmed.get() && recaptureArmed.compareAndSet(false, true)) {
            awaitQuiet(snapshotsStarted.get())
        }
        return seenBefore
    }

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
        internal const val DEFAULT_MIN_SIZE = 500

        internal val SETTLE_DELAY_NS = TimeUnit.MILLISECONDS.toNanos(300)
    }
}
