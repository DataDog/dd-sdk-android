/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.repository

/**
 * The maxStaleAge limit of served flags, in every signing mode. Ages count from receipt on the elapsed-time clock.
 *
 * @param limitMs the maximum age in milliseconds; null is no limit
 * @param elapsedRealtimeMs the elapsed-time clock in milliseconds
 */
internal class MaxStaleAge(private val limitMs: Long?, private val elapsedRealtimeMs: () -> Long) {
    fun receivedNow(): Long = elapsedRealtimeMs()

    /** The elapsed-time receipt of flags stored at [storedAtMs], when the device clock reads [nowMs]. */
    fun receivedAt(storedAtMs: Long, nowMs: Long): Long = elapsedRealtimeMs() - (nowMs - storedAtMs).coerceAtLeast(0L)

    fun isPast(receivedElapsedMs: Long): Boolean =
        limitMs != null && elapsedRealtimeMs() - receivedElapsedMs >= limitMs

    fun remainingMs(receivedElapsedMs: Long): Long? =
        limitMs?.let { (receivedElapsedMs + it - elapsedRealtimeMs()).coerceAtLeast(0L) }

    companion object {
        val NONE = MaxStaleAge(null) { 0L }
    }
}
