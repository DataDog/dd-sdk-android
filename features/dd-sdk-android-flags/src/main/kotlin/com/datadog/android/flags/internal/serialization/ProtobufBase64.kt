/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.serialization

/**
 * The base64 of the browser's protobuf library (`base64Decode` and `base64Encode`), for the rules entry of a
 * portable configuration. So the browser, iOS and Android accept the same strings.
 *
 * `java.util.Base64` needs API 26, and `android.util.Base64` does not run in JVM tests.
 */
internal object ProtobufBase64 {

    /**
     * Decodes [text] with the browser's rules:
     * - the standard and the URL-safe alphabets, also mixed;
     * - `=` anywhere, which ends a group, so padding is optional;
     * - line feeds, carriage returns, tabs and spaces, which are skipped.
     *
     * @return the bytes, or null for any other character, or when the last group has one character only.
     */
    fun decode(text: String): ByteArray? {
        val bytes = ByteArray(text.length * BITS_PER_CHARACTER / BITS_PER_BYTE)
        var size = 0
        var buffer = 0
        var bufferedBits = 0
        for (character in text) {
            when (val value = valueOf(character)) {
                INVALID -> return null
                SKIPPED -> Unit
                // Like the browser, `=` ends the group and drops the bits that no byte holds yet.
                PADDING -> {
                    buffer = 0
                    bufferedBits = 0
                }
                else -> {
                    buffer = (buffer shl BITS_PER_CHARACTER) or value
                    bufferedBits += BITS_PER_CHARACTER
                    if (bufferedBits >= BITS_PER_BYTE) {
                        bufferedBits -= BITS_PER_BYTE
                        bytes[size++] = (buffer shr bufferedBits).toByte()
                        buffer = buffer and ((1 shl bufferedBits) - 1)
                    }
                }
            }
        }
        @Suppress("UnsafeThirdPartyFunctionCall") // Safe: size is never negative.
        val decoded = bytes.copyOf(size)
        // A group with one character holds 6 bits, which make no byte: the browser rejects it.
        return if (bufferedBits == BITS_PER_CHARACTER) null else decoded
    }

    /** Encodes [bytes] with the standard alphabet and padding, as the browser writes the rules response. */
    fun encode(bytes: ByteArray): String {
        val characters = CharArray((bytes.size + 2) / BYTES_PER_GROUP * CHARACTERS_PER_GROUP) { '=' }
        var size = 0
        var buffer = 0
        var bufferedBits = 0
        for (byte in bytes) {
            buffer = (buffer shl BITS_PER_BYTE) or (byte.toInt() and BYTE_MASK)
            bufferedBits += BITS_PER_BYTE
            while (bufferedBits >= BITS_PER_CHARACTER) {
                bufferedBits -= BITS_PER_CHARACTER
                characters[size++] = ALPHABET[(buffer shr bufferedBits) and CHARACTER_MASK]
            }
            buffer = buffer and ((1 shl bufferedBits) - 1)
        }
        if (bufferedBits > 0) {
            characters[size] = ALPHABET[(buffer shl (BITS_PER_CHARACTER - bufferedBits)) and CHARACTER_MASK]
        }
        return String(characters)
    }

    // The 6-bit value of a base64 character, or PADDING, SKIPPED or INVALID.
    private fun valueOf(character: Char): Int = when (character) {
        in 'A'..'Z' -> character - 'A'
        in 'a'..'z' -> character - 'a' + LOWERCASE_START
        in '0'..'9' -> character - '0' + DIGIT_START
        '+', '-' -> PLUS
        '/', '_' -> SLASH
        '=' -> PADDING
        '\n', '\r', '\t', ' ' -> SKIPPED
        else -> INVALID
    }

    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private const val LOWERCASE_START = 26
    private const val DIGIT_START = 52
    private const val PLUS = 62
    private const val SLASH = 63
    private const val PADDING = -1
    private const val SKIPPED = -2
    private const val INVALID = -3
    private const val BITS_PER_CHARACTER = 6
    private const val BITS_PER_BYTE = 8
    private const val BYTES_PER_GROUP = 3
    private const val CHARACTERS_PER_GROUP = 4
    private const val BYTE_MASK = 0xFF
    private const val CHARACTER_MASK = 0x3F
}
