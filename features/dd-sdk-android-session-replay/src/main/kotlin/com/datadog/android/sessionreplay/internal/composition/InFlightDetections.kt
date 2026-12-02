/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * The text detections that are running now, by the signature of the pixels they were started for.
 * A capture of pixels that a running detection already covers waits for its result instead of
 * starting another, so identical captures share one recognition and do not fill the detector's
 * limited slots.
 *
 * A detection stays listed until it ends, however long it runs, as the detector cannot cancel it and
 * its result is still worth remembering after the capture that started it gave up. One that has run
 * for longer than [maxAgeNs] is taken for lost, so that a detector which never reports cannot keep
 * the same pixels waiting: the next capture of them starts a new detection.
 */
internal class InFlightDetections(
    private val timeProvider: CaptureTimeProvider,
    private val maxAgeNs: Long = DEFAULT_MAX_AGE_NS
) {

    private val running = ConcurrentHashMap<Long, Detection>()

    /** A capture that waits for the result of a detection that another capture started. */
    fun interface Follower {
        /** The detection ended, with the resource that its pixels resolved to, or null if there is none. */
        fun onEnded(resourceId: String?)
    }

    /** What [join] decided for a capture. */
    sealed interface Joined {
        /** No detection covers the pixels: the capture starts one, and must [Detection.end] it. */
        class Leads(val detection: Detection) : Joined

        /** A detection covers the pixels: the capture is notified when it ends, unless it unfollows. */
        class Follows(val detection: Detection) : Joined
    }

    /** Makes [follower] wait for the running detection of [signature], or starts that detection. */
    fun join(signature: Long, follower: Follower): Joined {
        while (true) {
            val now = timeProvider.elapsedRealtimeNanos()
            val current = running[signature]
            if (current != null && !current.isLost(now)) {
                if (current.follow(follower)) return Joined.Follows(current)
                @Suppress("UnsafeThirdPartyFunctionCall") // Neither argument is null.
                running.remove(signature, current)
            } else {
                val own = Detection(signature, now)
                if (replace(signature, current, own)) return Joined.Leads(own)
            }
        }
    }

    // False when another capture got there first.
    @Suppress("UnsafeThirdPartyFunctionCall") // Neither argument is null.
    private fun replace(signature: Long, current: Detection?, new: Detection): Boolean =
        if (current == null) {
            running.putIfAbsent(signature, new) == null
        } else {
            running.replace(signature, current, new)
        }

    /** One running detection, and the captures that wait for its result. */
    inner class Detection internal constructor(private val signature: Long, private val startedAtNs: Long) {

        private val lock = Any()
        private val followers = mutableListOf<Follower>()
        private var ended = false

        /** False if the detection ended already. */
        internal fun follow(follower: Follower): Boolean = synchronized(lock) {
            if (!ended) {
                @Suppress("UnsafeThirdPartyFunctionCall") // The list accepts any follower.
                followers.add(follower)
            }
            !ended
        }

        /** The capture no longer waits, and its result is not needed any more. */
        fun unfollow(follower: Follower) {
            synchronized(lock) {
                @Suppress("UnsafeThirdPartyFunctionCall") // The list accepts any follower.
                followers.remove(follower)
            }
        }

        /** Ends the detection, and tells the captures that wait. Only the first call does anything. */
        fun end(resourceId: String?) {
            val waiting = synchronized(lock) {
                if (ended) return
                ended = true
                followers.toList()
            }
            @Suppress("UnsafeThirdPartyFunctionCall") // Neither argument is null.
            running.remove(signature, this)
            waiting.forEach { it.onEnded(resourceId) }
        }

        internal fun isLost(nowNs: Long): Boolean = nowNs - startedAtNs > maxAgeNs
    }

    internal companion object {
        // Well past the two seconds after which the text detection extension reports a detection as unavailable.
        internal val DEFAULT_MAX_AGE_NS = TimeUnit.SECONDS.toNanos(5)
    }
}
