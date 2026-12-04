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
    fun receivedNow(): Long = elapsedRealtimeMs()

    /**
     * The elapsed-time request of flags requested at [storedAtMs], when the device clock reads [nowMs].
     * A stored time that is not valid fails closed: the flags count as past the limit.
     */
    fun receivedAt(storedAtMs: Long, nowMs: Long): Long = if (storedAtMs <= 0L) {
        elapsedRealtimeMs() - (limitMs ?: 0L)
    } else {
        elapsedRealtimeMs() - (nowMs - storedAtMs).coerceAtLeast(0L)
    }

    fun isPast(receivedElapsedMs: Long): Boolean =
        limitMs != null && elapsedRealtimeMs() - receivedElapsedMs >= limitMs

    // Subtracts the age from the limit, so a limit near Long.MAX_VALUE does not overflow.
    fun remainingMs(receivedElapsedMs: Long): Long? =
        limitMs?.let { (it - (elapsedRealtimeMs() - receivedElapsedMs)).coerceAtLeast(0L) }

    companion object {
        val NONE = AgeLimit(null) { 0L }
    }
}

/**
 * The time at which the SDK sent a flags request. expireAfter counts the age of the flags from it.
 *
 * @param elapsedRealtimeMs the elapsed-time clock in milliseconds
 * @param deviceTimestampMs the device clock in milliseconds, stored with the flags
 */
internal data class RequestTime(val elapsedRealtimeMs: Long, val deviceTimestampMs: Long)
