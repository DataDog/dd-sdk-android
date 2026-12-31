/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import java.util.concurrent.TimeUnit

/**
 * Shares detections by pixel signature. Capacity and expiry limit the index, not the work:
 * overflow detections run unshared, and expired entries can still deliver late results.
 */
internal class InFlightDetections(
    private val timeProvider: CaptureTimeProvider,
    private val scheduler: CaptureTaskScheduler,
    private val maxAgeNs: Long = DEFAULT_MAX_AGE_NS
) {

    private val lock = Any()
    private val running: MutableMap<Long, Detection> = HashMap()
    private var cleanupScheduled = false

    internal val size: Int get() = synchronized(lock) { running.size }

    fun interface Follower {
        fun onEnded(resourceId: String?)
    }

    sealed interface Joined {
        /** The caller owns [Detection.end]. */
        class Leads(val detection: Detection) : Joined

        class Follows(val detection: Detection) : Joined
    }

    fun join(signature: Long, follower: Follower): Joined {
        var shouldScheduleCleanup = false
        val joined = synchronized(lock) {
            val nowNs = timeProvider.elapsedRealtimeNanos()
            val current = running[signature]
            if (current != null && !current.isLost(nowNs) && current.follow(follower)) {
                Joined.Follows(current)
            } else {
                running.remove(signature)
                val own = Detection(signature, nowNs)
                if (running.size < MAX_RUNNING_DETECTIONS) running[signature] = own
                if (!cleanupScheduled) {
                    cleanupScheduled = true
                    shouldScheduleCleanup = true
                }
                Joined.Leads(own)
            }
        }
        if (shouldScheduleCleanup) scheduleCleanup(maxAgeNs)
        return joined
    }

    // Only the registry is retained, never a completed detection or a task for every signature.
    private fun scheduleCleanup(delayNs: Long) {
        scheduler.schedule(delayNs) {
            val nextDelayNs = synchronized(lock) {
                val nowNs = timeProvider.elapsedRealtimeNanos()
                var nextDelayNs: Long? = null
                for (signature in running.keys.toList()) {
                    val remainingNs = running[signature]?.remainingLifetimeNs(nowNs) ?: continue
                    if (remainingNs <= 0) {
                        running.remove(signature)
                    } else {
                        nextDelayNs = minOf(nextDelayNs ?: remainingNs, remainingNs)
                    }
                }
                cleanupScheduled = nextDelayNs != null
                nextDelayNs
            }
            if (nextDelayNs != null) scheduleCleanup(nextDelayNs)
        }
    }

    inner class Detection internal constructor(private val signature: Long, private val startedAtNs: Long) {

        private val followers = mutableListOf<Follower>()
        private var ended = false

        /** Caller holds the registry lock. */
        internal fun follow(follower: Follower): Boolean {
            if (!ended) {
                @Suppress("UnsafeThirdPartyFunctionCall") // The list accepts any follower.
                followers.add(follower)
            }
            return !ended
        }

        fun unfollow(follower: Follower) {
            synchronized(lock) {
                @Suppress("UnsafeThirdPartyFunctionCall") // The list accepts any follower.
                followers.remove(follower)
            }
        }

        /** Notifies followers once; the leader completes itself. */
        fun end(resourceId: String?) {
            val waiting = synchronized(lock) {
                if (ended) return
                ended = true
                if (running[signature] === this) running.remove(signature)
                followers.toList().also { followers.clear() }
            }
            waiting.forEach { it.onEnded(resourceId) }
        }

        internal fun isLost(nowNs: Long): Boolean = remainingLifetimeNs(nowNs) <= 0

        internal fun remainingLifetimeNs(nowNs: Long): Long = maxAgeNs - (nowNs - startedAtNs)
    }

    internal companion object {
        // A separate metadata limit, well above the detector's eight inference slots.
        private const val MAX_RUNNING_DETECTIONS = 200

        // Well past the two seconds after which the text detection extension reports a detection as unavailable.
        internal val DEFAULT_MAX_AGE_NS = TimeUnit.SECONDS.toNanos(5)
    }
}
