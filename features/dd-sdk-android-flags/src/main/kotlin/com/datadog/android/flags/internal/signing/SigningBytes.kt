/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing

import okio.ByteString.Companion.decodeHex
import okio.ByteString.Companion.toByteString

/** Byte helpers of the signing package. Every failure is [SigningRule.CERTIFICATE_ENCODING]. */
internal object SigningBytes {

    private const val UNSIGNED_BYTE_MASK = 0xff

    /** The bytes of the hex [value]. */
    fun fromHex(value: String): ByteArray = try {
        value.decodeHex().toByteArray()
    } catch (_: IllegalArgumentException) {
        SigningRule.CERTIFICATE_ENCODING.reject()
    }

    /** The lowercase hex of [value]. */
    @Suppress("UnsafeThirdPartyFunctionCall") // Safe: the default bounds are the whole array.
    fun toHex(value: ByteArray): String = value.toByteString().hex()

    /** A copy of [value] from [start] to [end]. */
    fun slice(value: ByteArray, start: Int, end: Int): ByteArray {
        SigningRule.CERTIFICATE_ENCODING.enforce(start >= 0 && end >= start && end <= value.size)
        @Suppress("UnsafeThirdPartyFunctionCall") // Safe: the check above makes end - start non-negative.
        return ByteArray(end - start) { value[start + it] }
    }

    /** The anchor id of a root: the padded base64 SHA-256 of its DER SubjectPublicKeyInfo (the HPKP `pin-sha256`). */
    @Suppress("UnsafeThirdPartyFunctionCall") // Safe: the default bounds are the whole array.
    fun anchor(spki: ByteArray): String = spki.toByteString().sha256().base64()

    /**
     * Compares unsigned bytes left to right, then the length. Kotlin `Byte` is signed (0x80 is -128), so each byte
     * is masked to its unsigned value 0 to 255 first. This is the DER `SET OF` order, and the numeric order of
     * big-endian values of the same length.
     */
    fun compare(a: ByteArray, b: ByteArray): Int = compare(a, 0, a.size, b, 0, b.size)

    /** [compare] of `a[aStart until aEnd]` and `b[bStart until bEnd]`, without a copy. */
    @Suppress("LongParameterList") // Two ranges.
    fun compare(a: ByteArray, aStart: Int, aEnd: Int, b: ByteArray, bStart: Int, bEnd: Int): Int {
        val aSize = aEnd - aStart
        val bSize = bEnd - bStart
        for (i in 0 until minOf(aSize, bSize)) {
            val difference =
                (a[aStart + i].toInt() and UNSIGNED_BYTE_MASK) - (b[bStart + i].toInt() and UNSIGNED_BYTE_MASK)
            if (difference != 0) return difference
        }
        return aSize - bSize
    }
}
