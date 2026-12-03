/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing

/**
 * Bounded, canonical DER envelope reader for the restricted signing certificate profile. Every failure has the rule
 * code [CertificateChainVerifier.CERTIFICATE_ENCODING].
 */
@Suppress("MagicNumber") // DER tags, length forms and bit masks are wire constants.
internal class SigningDer private constructor(
    val tag: Int,
    val encoded: ByteArray,
    val value: ByteArray,
    val children: List<SigningDer>
) {
    fun sequence(): List<SigningDer> {
        check(tag == 0x30)
        return children
    }

    companion object {
        fun read(bytes: ByteArray): SigningDer {
            val budget = intArrayOf(512)
            val (node, end) = parse(bytes, 0, bytes.size, 0, budget)
            check(end == bytes.size)
            return node
        }

        private fun parse(
            bytes: ByteArray,
            start: Int,
            limit: Int,
            depth: Int,
            budget: IntArray
        ): Pair<SigningDer, Int> {
            check(depth <= 24 && --budget[0] >= 0 && start + 2 <= limit)
            var offset = start
            val tag = bytes[offset++].toInt() and 255
            check(tag != 0 && tag and 31 != 31)
            var length = bytes[offset++].toInt() and 255
            if (length >= 128) {
                val count = length and 127
                check(count in 1..2 && offset + count <= limit && bytes[offset] != 0.toByte())
                length = 0
                repeat(count) { length = (length shl 8) or (bytes[offset++].toInt() and 255) }
                check(length >= 128 && (count == 1 || length >= 256))
            }
            check(length <= limit - offset)
            val end = offset + length
            val value = signingSlice(bytes, offset, end)
            val children = mutableListOf<SigningDer>()
            if (tag and 32 != 0) {
                // Only SEQUENCE and SET may be constructed universal types in this profile, as in the browser.
                check(tag and 192 != 0 || tag == 0x30 || tag == 0x31)
                while (offset < end) {
                    val child = parse(bytes, offset, end, depth + 1, budget)
                    children.add(child.first)
                    offset = child.second
                }
            }
            canonical(tag, value, children)
            return SigningDer(tag, signingSlice(bytes, start, end), value, children) to end
        }

        private fun canonical(tag: Int, value: ByteArray, children: List<SigningDer>) {
            when (tag) {
                1 -> check(value.size == 1 && (value[0] == 0.toByte() || value[0] == (-1).toByte()))
                2 -> {
                    check(value.isNotEmpty())
                    if (value.size > 1) {
                        check(!(value[0] == 0.toByte() && value[1].toInt() and 128 == 0))
                        check(!(value[0] == (-1).toByte() && value[1].toInt() and 128 != 0))
                    }
                }
                3 -> {
                    check(value.isNotEmpty())
                    val unused = value[0].toInt()
                    check(unused in 0..7 && (value.size > 1 || unused == 0))
                    check(value[value.size - 1].toInt() and ((1 shl unused) - 1) == 0)
                }
                5 -> check(value.isEmpty())
                6 -> {
                    check(value.isNotEmpty() && value[value.size - 1].toInt() and 128 == 0)
                    value.forEachIndexed { i, b ->
                        check(!(b == 128.toByte() && (i == 0 || value[i - 1].toInt() and 128 == 0)))
                    }
                }
                23 -> check(value.toString(Charsets.US_ASCII).matches(Regex("[0-9]{12}Z")))
                24 -> check(value.toString(Charsets.US_ASCII).matches(Regex("[0-9]{14}Z")))
                0x31 -> children.zipWithNext().forEach { (a, b) ->
                    check(signingCompare(a.encoded, b.encoded) <= 0)
                }
            }
        }

        private fun check(condition: Boolean) = signingCheck(condition, CertificateChainVerifier.CERTIFICATE_ENCODING)
    }
}
