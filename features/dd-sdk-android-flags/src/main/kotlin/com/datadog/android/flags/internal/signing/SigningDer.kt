/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing

/**
 * The DER identifier and length octets that the signing certificate profile uses. DER is the Distinguished Encoding
 * Rules of ITU-T X.690: the one canonical binary encoding of an ASN.1 value, which X.509 certificates use.
 */
internal object DerTag {
    // Universal tags (X.690 §8.1.2, X.680 §8.4).
    const val BOOLEAN: Int = 0x01
    const val INTEGER: Int = 0x02
    const val BIT_STRING: Int = 0x03
    const val OCTET_STRING: Int = 0x04
    const val NULL: Int = 0x05
    const val OID: Int = 0x06
    const val UTC_TIME: Int = 0x17
    const val GENERALIZED_TIME: Int = 0x18
    const val SEQUENCE: Int = 0x30
    const val SET: Int = 0x31

    // Bits of the identifier octet (X.690 §8.1.2.2 to §8.1.2.4).
    const val CLASS_MASK: Int = 0xC0
    const val CONSTRUCTED_BIT: Int = 0x20
    const val HIGH_TAG_NUMBER: Int = 0x1F

    // Bits of the first length octet (X.690 §8.1.3.4 and §8.1.3.5).
    const val LONG_FORM_BIT: Int = 0x80
    const val LENGTH_COUNT_MASK: Int = 0x7F
}

/**
 * Bounded, canonical DER envelope reader for the restricted signing certificate profile.
 *
 * The reader never trusts a length before it checks it against the remaining input. Each byte read goes through
 * [Cursor.readByte], which checks the bound first. Every failure is a [SigningCheckException] with the rule code
 * [CertificateChainVerifier.CERTIFICATE_ENCODING]. [CertificateChainVerifier.verifyChain] converts it to a
 * [ChainResult.Rejected], so no exception from this reader reaches a caller of the verifier.
 */
internal class SigningDer private constructor(
    val tag: Int,
    val encoded: ByteArray,
    val value: ByteArray,
    val children: List<SigningDer>
) {
    /** The children of this node. It must be a SEQUENCE. */
    fun sequence(): List<SigningDer> {
        requireDer(tag == DerTag.SEQUENCE)
        return children
    }

    /** A read position in [bytes] that never goes past [limit]. */
    private class Cursor(private val bytes: ByteArray, var offset: Int, private val limit: Int) {
        fun readByte(): Int {
            requireDer(offset < limit)
            return bytes[offset++].toInt() and UNSIGNED_BYTE_MASK
        }

        val remaining: Int get() = limit - offset
    }

    companion object {
        /** The deepest nesting of constructed values. A v3 certificate with extensions needs fewer than 10 levels. */
        private const val MAX_DEPTH = 24

        /** The most nodes in one input. It bounds the work for one certificate of at most 4096 bytes. */
        private const val MAX_NODES = 512

        /** The most octets in a long-form length. Two octets can express every length up to 65535. */
        private const val MAX_LENGTH_OCTETS = 2

        /** The smallest length that needs a long form, and the smallest one that needs two length octets. */
        private const val MIN_LONG_FORM_LENGTH = 0x80
        private const val MIN_TWO_OCTET_LENGTH = 0x100

        private const val UNSIGNED_BYTE_MASK = 0xFF
        private const val HIGH_BIT = 0x80
        private const val BOOLEAN_FALSE: Byte = 0x00
        private const val BOOLEAN_TRUE: Byte = -1 // 0xFF
        private const val MAX_UNUSED_BITS = 7

        /** Reads one DER value that fills all of [bytes]. */
        fun read(bytes: ByteArray): SigningDer {
            val nodeBudget = intArrayOf(MAX_NODES)
            val (node, end) = parse(bytes, 0, bytes.size, 0, nodeBudget)
            requireDer(end == bytes.size)
            return node
        }

        /** Reads the value that starts at [start] and ends at or before [limit]. Returns it and its end offset. */
        private fun parse(
            bytes: ByteArray,
            start: Int,
            limit: Int,
            depth: Int,
            nodeBudget: IntArray
        ): Pair<SigningDer, Int> {
            requireDer(depth <= MAX_DEPTH)
            requireDer(--nodeBudget[0] >= 0)
            val cursor = Cursor(bytes, start, limit)
            val tag = cursor.readByte()
            // The profile has no tag number above 30, so the multi-octet tag form is not valid.
            requireDer(tag and DerTag.HIGH_TAG_NUMBER != DerTag.HIGH_TAG_NUMBER)
            val length = readLength(cursor)
            requireDer(length <= cursor.remaining)
            val valueStart = cursor.offset
            val end = valueStart + length
            val value = signingSlice(bytes, valueStart, end)
            val children = if (tag and DerTag.CONSTRUCTED_BIT != 0) {
                requireAllowedConstructed(tag)
                parseChildren(bytes, valueStart, end, depth, nodeBudget)
            } else {
                emptyList()
            }
            requireCanonical(tag, value, children)
            return SigningDer(tag, signingSlice(bytes, start, end), value, children) to end
        }

        private fun parseChildren(
            bytes: ByteArray,
            start: Int,
            end: Int,
            depth: Int,
            nodeBudget: IntArray
        ): List<SigningDer> {
            val children = mutableListOf<SigningDer>()
            var offset = start
            // The loop ends: each child moves offset forward by at least 2 bytes (tag and length), never past end,
            // and each child uses one unit of the node budget.
            while (offset < end) {
                val (child, childEnd) = parse(bytes, offset, end, depth + 1, nodeBudget)
                children.add(child)
                offset = childEnd
            }
            return children
        }

        /**
         * Reads a definite length in its shortest form (X.690 §8.1.3 and §10.1):
         * - Short form: one octet below 0x80 is the length.
         * - Long form: 0x80 plus a count of 1 or 2, then that many length octets, big-endian. The first length octet
         *   is not zero, and the length is too large for a shorter form. The indefinite form (count 0) is not valid.
         */
        private fun readLength(cursor: Cursor): Int {
            val first = cursor.readByte()
            if (first and DerTag.LONG_FORM_BIT == 0) return first
            val count = first and DerTag.LENGTH_COUNT_MASK
            requireDer(count in 1..MAX_LENGTH_OCTETS)
            var length = 0
            repeat(count) { index ->
                val octet = cursor.readByte()
                requireDer(index > 0 || octet != 0)
                length = (length shl Byte.SIZE_BITS) or octet
            }
            requireDer(length >= MIN_LONG_FORM_LENGTH && (count == 1 || length >= MIN_TWO_OCTET_LENGTH))
            return length
        }

        /** Only SEQUENCE and SET may be constructed universal types in this profile, as in the browser SDK. */
        private fun requireAllowedConstructed(tag: Int) {
            val universal = tag and DerTag.CLASS_MASK == 0
            requireDer(!universal || tag == DerTag.SEQUENCE || tag == DerTag.SET)
        }

        private fun requireCanonical(tag: Int, value: ByteArray, children: List<SigningDer>) {
            when (tag) {
                // X.690 §11.1: one octet, 0x00 for false and 0xFF for true.
                DerTag.BOOLEAN -> requireDer(
                    value.size == 1 && (value[0] == BOOLEAN_FALSE || value[0] == BOOLEAN_TRUE)
                )
                DerTag.INTEGER -> requireCanonicalInteger(value)
                DerTag.BIT_STRING -> requireCanonicalBitString(value)
                DerTag.NULL -> requireDer(value.isEmpty())
                DerTag.OID -> requireCanonicalOid(value)
                // Every time value is a real date, as in the reference, not only the certificate validity.
                DerTag.UTC_TIME, DerTag.GENERALIZED_TIME -> signingTime(tag, value)
                DerTag.SET -> requireSortedSet(children)
            }
        }

        /** X.690 §8.3.2: at least one octet, and the first 9 bits are not all 0 or all 1 (shortest form). */
        private fun requireCanonicalInteger(value: ByteArray) {
            requireDer(value.isNotEmpty())
            if (value.size == 1) return
            val secondHighBit = value[1].toInt() and HIGH_BIT != 0
            requireDer(!(value[0] == 0.toByte() && !secondHighBit))
            requireDer(!(value[0] == (-1).toByte() && secondHighBit))
        }

        /**
         * X.690 §8.6.2 and §11.2: the first octet is the count of unused bits (0 to 7) in the last octet. An empty
         * bit string has the count 0. The unused bits are 0.
         */
        private fun requireCanonicalBitString(value: ByteArray) {
            requireDer(value.isNotEmpty())
            val unusedBits = value[0].toInt()
            requireDer(unusedBits in 0..MAX_UNUSED_BITS && (value.size > 1 || unusedBits == 0))
            val unusedMask = (1 shl unusedBits) - 1
            requireDer(value[value.size - 1].toInt() and unusedMask == 0)
        }

        /**
         * X.690 §8.19.2: each subidentifier is base 128, with the high bit set on every octet except its last. The
         * value ends a subidentifier, and no subidentifier starts with 0x80 (a leading zero digit).
         */
        private fun requireCanonicalOid(value: ByteArray) {
            requireDer(value.isNotEmpty() && value[value.size - 1].toInt() and HIGH_BIT == 0)
            value.forEachIndexed { index, octet ->
                val startsSubidentifier = index == 0 || value[index - 1].toInt() and HIGH_BIT == 0
                requireDer(!(startsSubidentifier && octet == HIGH_BIT.toByte()))
            }
        }

        /** X.690 §11.6: the elements of a SET OF are in ascending order of their encodings. */
        private fun requireSortedSet(children: List<SigningDer>) {
            children.zipWithNext().forEach { (a, b) -> requireDer(signingCompare(a.encoded, b.encoded) <= 0) }
        }

        private fun requireDer(condition: Boolean) =
            signingCheck(condition, CertificateChainVerifier.CERTIFICATE_ENCODING)
    }
}
