/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.tracking

import java.security.MessageDigest

/** The 64-bit hashes that the exposure cache stores instead of subject data. */
internal object ExposureCacheHash {
    private const val HEX_DIGITS = "0123456789abcdef"
    private const val HEX_DIGITS_PER_HASH = 16
    private const val BITS_PER_HEX_DIGIT = 4
    private const val BITS_PER_BYTE = 8
    private const val BYTES_PER_HASH = 8
    private const val BYTES_PER_CHAR = 2
    private const val NIBBLE_MASK = 0xfL
    private const val BYTE_MASK = 0xff
    private const val ABSENT_FIELD = '-'
    private const val LENGTH_SEPARATOR = ':'

    /** The length of [toHex] text. */
    const val HEX_LENGTH: Int = HEX_DIGITS_PER_HASH

    /**
     * Hashes [fields] with SHA-256 and keeps the first 64 bits.
     *
     * Each field is written as its length, a separator and its UTF-16 code units, and a null field as a marker that
     * no length starts with. So two different lists of fields never hash the same text.
     */
    fun of(fields: List<String?>): Long {
        val text = buildString {
            fields.forEach { field ->
                if (field == null) {
                    append(ABSENT_FIELD)
                } else {
                    append(field.length.toString())
                    append(LENGTH_SEPARATOR)
                    append(field)
                }
            }
        }
        // UTF-16 code units, so that an unpaired surrogate is hashed as it is instead of a replacement character.
        val bytes = ByteArray(text.length * BYTES_PER_CHAR)
        text.forEachIndexed { index, char ->
            bytes[index * BYTES_PER_CHAR] = (char.code shr BITS_PER_BYTE).toByte()
            bytes[index * BYTES_PER_CHAR + 1] = (char.code and BYTE_MASK).toByte()
        }
        @Suppress("UnsafeThirdPartyFunctionCall") // SHA-256 is mandatory on Android.
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(bytes)
        val hash = digest.digest()
        var result = 0L
        repeat(BYTES_PER_HASH) { index ->
            result = (result shl BITS_PER_BYTE) or (hash[index].toInt() and BYTE_MASK).toLong()
        }
        return result
    }

    /** Writes [hash] as [HEX_LENGTH] lowercase hexadecimal digits. */
    fun toHex(hash: Long): String = buildString {
        repeat(HEX_DIGITS_PER_HASH) { index ->
            val shift = (HEX_DIGITS_PER_HASH - 1 - index) * BITS_PER_HEX_DIGIT
            append(HEX_DIGITS[((hash ushr shift) and NIBBLE_MASK).toInt()])
        }
    }

    /**
     * Reads the [HEX_LENGTH] characters of [text] that start at [startIndex], as [toHex] writes them.
     * @return the hash, or null when they are not lowercase hexadecimal digits.
     */
    fun fromHex(text: String, startIndex: Int): Long? {
        val endIndex = startIndex + HEX_DIGITS_PER_HASH
        var isValid = startIndex >= 0 && text.length >= endIndex
        var result = 0L
        var index = startIndex
        while (isValid && index < endIndex) {
            val digit = HEX_DIGITS.indexOf(text[index])
            isValid = digit >= 0
            result = (result shl BITS_PER_HEX_DIGIT) or digit.toLong()
            index++
        }
        return result.takeIf { isValid }
    }
}
