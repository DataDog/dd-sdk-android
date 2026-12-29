/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing

import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Reads the two ASN.1 time types of X.509 (RFC 5280 §4.1.2.5) as unix seconds. It has no dependency on the DER
 * reader or on the signing rules, so other code can use it.
 *
 * - UTCTime is `YYMMDDHHMMSSZ`. A year YY of 50 or more is 19YY, and a year below 50 is 20YY (§4.1.2.5.1).
 * - GeneralizedTime is `YYYYMMDDHHMMSSZ` (§4.1.2.5.2).
 *
 * Both are in UTC, with seconds and no fraction. The parse uses the platform [SimpleDateFormat], not lenient, and
 * checks the round trip, so a date that does not exist (for example February 30) gives null. `java.time` needs API 26
 * or desugaring; the SDK supports API 23. `SimpleDateFormat` with `yy` uses a window around the current date, so the
 * UTCTime century is added before the parse.
 */
internal object DerTime {

    private const val UTC_TIME_DIGITS = 12
    private const val GENERALIZED_TIME_DIGITS = 14
    private const val UTC_SUFFIX = 'Z'
    private const val UTC_TIME_CENTURY_CUTOFF = 50
    private const val CENTURY_19 = "19"
    private const val CENTURY_20 = "20"
    private const val UTC_TIME_YEAR_DIGITS = 2
    private const val GENERALIZED_TIME_PATTERN = "yyyyMMddHHmmss'Z'"
    private const val UTC_ZONE = "UTC"
    private const val MILLIS_PER_SECOND = 1000

    /** A UTCTime [content] as unix seconds, or null if it is not valid or is before 1970. */
    fun utcTime(content: String): Long? {
        @Suppress("UnsafeThirdPartyFunctionCall") // Safe: after the shape check, the string has 13 characters.
        val year = if (hasShape(content, UTC_TIME_DIGITS)) content.take(UTC_TIME_YEAR_DIGITS).toIntOrNull() else null
        return year?.let { generalizedTime((if (it >= UTC_TIME_CENTURY_CUTOFF) CENTURY_19 else CENTURY_20) + content) }
    }

    /** A GeneralizedTime [content] as unix seconds, or null if it is not valid or is before 1970. */
    fun generalizedTime(content: String): Long? {
        if (!hasShape(content, GENERALIZED_TIME_DIGITS)) return null
        @Suppress("UnsafeThirdPartyFunctionCall") // Safe: constant, non-null pattern, locale and zone id.
        val format = SimpleDateFormat(GENERALIZED_TIME_PATTERN, Locale.US).apply {
            isLenient = false
            timeZone = TimeZone.getTimeZone(UTC_ZONE)
        }
        val date = try {
            @Suppress("UnsafeThirdPartyFunctionCall") // Safe: content is not null; ParseException is handled.
            format.parse(content)
        } catch (_: ParseException) {
            null
        }

        @Suppress("UnsafeThirdPartyFunctionCall") // Safe: date is not null.
        val roundTrip = date != null && format.format(date) == content
        return if (roundTrip && date.time >= 0) date.time / MILLIS_PER_SECOND else null
    }

    /** Exactly [digits] ASCII digits, then `Z`. */
    private fun hasShape(content: String, digits: Int): Boolean =
        content.length == digits + 1 && content.endsWith(UTC_SUFFIX) && content.count { it in '0'..'9' } == digits
}
