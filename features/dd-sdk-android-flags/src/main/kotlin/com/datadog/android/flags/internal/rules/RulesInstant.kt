/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

import com.datadog.android.flags.internal.evaluation.ExperimentationOptOut

/**
 * An instant with nanosecond precision: the seconds since the Unix epoch, and the nanoseconds within that second.
 * It is the randomization activation of an allocation, or the opt-out instant of a subject. Instants compare in time
 * order, seconds first, as in the browser SDK.
 *
 * @property seconds the seconds since 1970-01-01T00:00:00Z.
 * @property nanos the nanoseconds within the second, from 0 to 999,999,999.
 */
internal data class RulesInstant(val seconds: Long, val nanos: Int) : Comparable<RulesInstant> {

    override fun compareTo(other: RulesInstant): Int = when {
        seconds < other.seconds -> -1
        seconds > other.seconds -> 1
        nanos < other.nanos -> -1
        nanos > other.nanos -> 1
        else -> 0
    }

    internal companion object {

        // The range of a `google.protobuf.Timestamp`: 0001-01-01T00:00:00Z to 9999-12-31T23:59:59Z.
        private const val MIN_TIMESTAMP_SECONDS = -62_135_596_800L
        private const val MAX_TIMESTAMP_SECONDS = 253_402_300_799L
        private const val MAX_NANOS = 999_999_999
        private const val MILLIS_PER_SECOND = 1_000L
        private const val NANO_DIGITS = 9
        private const val DECIMAL_BASE = 10

        /**
         * Returns the instant of a randomization activation, or null when it is outside the range of a
         * `google.protobuf.Timestamp`, as in the browser SDK.
         */
        fun of(timestamp: UfcTimestamp): RulesInstant? {
            val isInRange = timestamp.seconds in MIN_TIMESTAMP_SECONDS..MAX_TIMESTAMP_SECONDS &&
                timestamp.nanos in 0..MAX_NANOS
            return if (isInRange) RulesInstant(timestamp.seconds, timestamp.nanos) else null
        }

        /**
         * Parses an opt-out instant with the rules that the client already uses for `dd_experimentation_opt_out_at`
         * ([ExperimentationOptOut.parseTimestamp]), which are the browser SDK's. Returns null for invalid text.
         */
        fun parse(text: String): RulesInstant? = ExperimentationOptOut.parseTimestamp(text)?.let {
            RulesInstant(it.wholeSecondMillis / MILLIS_PER_SECOND, nanos(it.fraction))
        }

        /** The first nine digits of [fraction], padded with zeros, as nanoseconds. */
        private fun nanos(fraction: String): Int {
            var nanos = 0
            repeat(NANO_DIGITS) { position ->
                nanos = nanos * DECIMAL_BASE + (fraction.getOrNull(position)?.let { it - '0' } ?: 0)
            }
            return nanos
        }
    }
}
