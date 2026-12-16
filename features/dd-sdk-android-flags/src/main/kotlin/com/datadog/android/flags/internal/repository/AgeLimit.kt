/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.repository

/**
 * An age limit of served flags: expireAfter or staleAfter. Ages count from the request on the elapsed-time clock.
 *
 * @param limitMs the maximum age in milliseconds; null is no limit
 * @param elapsedRealtimeMs the elapsed-time clock in milliseconds
 */
internal class AgeLimit(private val limitMs: Long?, private val elapsedRealtimeMs: () -> Long) {
    val hasLimit: Boolean get() = limitMs != null

    fun receivedNow(): Long = elapsedRealtimeMs()

    /**
     * The elapsed-time request of flags requested at [storedAtMs], when the device clock reads [nowMs].
     * A stored time that is not valid fails closed: the flags count as past every limit.
     */
    fun receivedAt(storedAtMs: Long, nowMs: Long): Long = if (storedAtMs <= 0L) {
        INVALID_RECEIVED_ELAPSED_MS
    } else {
        elapsedRealtimeMs() - (nowMs - storedAtMs).coerceAtLeast(0L)
    }

    fun isPast(receivedElapsedMs: Long): Boolean =
        limitMs != null && ageMs(receivedElapsedMs) >= limitMs

    fun remainingMs(receivedElapsedMs: Long): Long? =
        limitMs?.let { (it - ageMs(receivedElapsedMs)).coerceAtLeast(0L) }

    // Elapsed-time origins are not in the future, so a negative difference is an overflow: the age saturates.
    private fun ageMs(receivedElapsedMs: Long): Long =
        (elapsedRealtimeMs() - receivedElapsedMs).let { if (it < 0L) Long.MAX_VALUE else it }

    companion object {
        val NONE = AgeLimit(null) { 0L }

        // The age from this origin overflows and saturates, so it is past any limit.
        internal const val INVALID_RECEIVED_ELAPSED_MS = Long.MIN_VALUE
    }
}

/**
 * The time at which the SDK sent a flags request. expireAfter counts the age of the flags from it.
 *
 * @param elapsedRealtimeMs the elapsed-time clock in milliseconds
 * @param deviceTimestampMs the device clock in milliseconds, stored with the flags
 */
internal data class RequestTime(val elapsedRealtimeMs: Long, val deviceTimestampMs: Long)
