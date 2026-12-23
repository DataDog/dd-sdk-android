/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing

/**
 * The DER identifier and length octets that the signing certificate profile uses. DER is the Distinguished Encoding
 * Rules of ITU-T X.690: it gives exactly one encoding for each ASN.1 value, and X.509 certificates use it.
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
 * [DerCursor.readByte], which checks the bound first. Every failure is a [SigningCheckException] with the rule code
 * [SigningRule.CERTIFICATE_ENCODING]. [CertificateChainVerifier.verifyChain] converts it to a
 * [ChainResult.Rejected], so no exception from this reader reaches a caller of the verifier.
 *
 * A node is a view into the input array: it keeps offsets, not copies. [encoded] and [value] copy on request, so a
 * parse allocates only the nodes and the values that leave the parser.
 */
internal class SigningDer private constructor(
    private val bytes: ByteArray,
    val tag: Int,
    private val start: Int,
    private val valueStart: Int,
    private val end: Int,
    val children: List<SigningDer>,
    /** The unix seconds of a UTCTime or GeneralizedTime node, else null. The reader checks every time value. */
    val time: Long?
) {
    /** The children of this node. It must be a SEQUENCE. */
    fun sequence(): List<SigningDer> {
        requireDer(tag == DerTag.SEQUENCE)
        return children
    }

    /** The number of content octets. */
    val valueSize: Int get() = end - valueStart

    /** The content octet at [index]. */
    fun valueByte(index: Int): Byte {
        requireDer(index in 0 until valueSize)
        return bytes[valueStart + index]
    }

    /** A copy of the identifier, length and content octets. */
    fun encoded(): ByteArray = SigningBytes.slice(bytes, start, end)

    /** A copy of the content octets. */
    fun value(): ByteArray = SigningBytes.slice(bytes, valueStart, end)

    /** The lowercase hex of the content octets. */
    fun valueHex(): String = SigningBytes.toHex(value())

    /** True if the identifier, length and content octets equal [expected]. */
    fun encodedEquals(expected: ByteArray): Boolean =
        SigningBytes.compare(bytes, start, end, expected, 0, expected.size) == 0

    /** The DER order of the encodings of this node and [other]. */
    private fun compareEncoded(other: SigningDer): Int =
        SigningBytes.compare(bytes, start, end, other.bytes, other.start, other.end)

    /** The node budget of one input: each node takes one unit. */
    private class NodeBudget(private var remaining: Int) {
        fun take() {
            remaining--
            requireDer(remaining >= 0)
        }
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

        private const val HIGH_BIT = 0x80
        private const val BOOLEAN_FALSE: Byte = 0x00
        private const val BOOLEAN_TRUE: Byte = -1 // 0xFF
        private const val MAX_UNUSED_BITS = 7

        /**
         * Reads one DER value that fills all of [bytes], as the corpus reference reader does.
         *
         * @param bytes the DER input.
         * @param checkTimes false skips the check of every UTCTime and GeneralizedTime value: libdd-rc does not read
         * the time form inside an extension value or in the pinned root. A time node then has a null [time].
         * @param lenientIntegers true accepts an INTEGER with a redundant leading octet, as libdd-rc does in the
         * serial, in a name attribute and in an extension that it does not read.
         * @param lenientSets true accepts the items of a SET OF in any order, as webpki does in a name RDN, in a SAN
         * entry and in a nameConstraints base.
         */
        fun read(
            bytes: ByteArray,
            checkTimes: Boolean = true,
            lenientIntegers: Boolean = false,
            lenientSets: Boolean = false
        ): SigningDer {
            val options = ReadOptions(checkTimes, lenientIntegers, lenientSets, NodeBudget(MAX_NODES))
            val node = parse(bytes, 0, bytes.size, 0, options)
            requireDer(node.end == bytes.size)
            return node
        }

        /** X.690 §8.3.2: true if [value] has at least one octet and its first 9 bits are not all 0 or all 1. */
        private fun isShortestInteger(value: ByteArray): Boolean {
            if (value.size <= 1) return value.size == 1
            val secondHighBit = value[1].toInt() and HIGH_BIT != 0
            return !(value[0] == 0.toByte() && !secondHighBit) && !(value[0] == (-1).toByte() && secondHighBit)
        }

        /** The options of one [read]. */
        private class ReadOptions(
            val checkTimes: Boolean,
            val lenientIntegers: Boolean,
            val lenientSets: Boolean,
            val budget: NodeBudget
        )

        /** Reads the value that starts at [start] and ends at or before [limit]. */
        private fun parse(bytes: ByteArray, start: Int, limit: Int, depth: Int, options: ReadOptions): SigningDer {
            val budget = options.budget
            requireDer(depth <= MAX_DEPTH)
            budget.take()
            val cursor = DerCursor(bytes, start, limit)
            val tag = cursor.readByte()
            // The profile has no tag number above 30, so the multi-octet tag form is not valid.
            requireDer(tag and DerTag.HIGH_TAG_NUMBER != DerTag.HIGH_TAG_NUMBER)
            val length = readLength(cursor)
            requireDer(length <= cursor.remaining)
            val valueStart = cursor.offset
            val end = valueStart + length
            val children = if (tag and DerTag.CONSTRUCTED_BIT != 0) {
                requireAllowedConstructed(tag)
                parseChildren(bytes, valueStart, end, depth, options)
            } else {
                emptyList()
            }
            val time = requireCanonical(tag, bytes, valueStart, end, children, options)
            return SigningDer(bytes, tag, start, valueStart, end, children, time)
        }

        private fun parseChildren(
            bytes: ByteArray,
            start: Int,
            end: Int,
            depth: Int,
            options: ReadOptions
        ): List<SigningDer> {
            val children = mutableListOf<SigningDer>()
            var offset = start
            // The loop ends: each child moves offset forward by at least 2 bytes (tag and length), never past end,
            // and each child uses one unit of the node budget.
            while (offset < end) {
                val child = parse(bytes, offset, end, depth + 1, options)
                children.add(child)
                offset = child.end
            }
            return children
        }

        /**
         * Reads a definite length in its shortest form (X.690 §8.1.3 and §10.1):
         * - Short form: one octet below 0x80 is the length.
         * - Long form: 0x80 plus a count of 1 or 2, then that many length octets, big-endian. The first length octet
         *   is not zero, and the length is too large for a shorter form. The indefinite form (count 0) is not valid.
         */
        private fun readLength(cursor: DerCursor): Int {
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

        /**
         * Checks the content of `bytes[start until end]`. Returns the unix seconds of a time value when [checkTimes]
         * is true, else null.
         */
        @Suppress("LongParameterList") // The node content and the options of the reference reader.
        private fun requireCanonical(
            tag: Int,
            bytes: ByteArray,
            start: Int,
            end: Int,
            children: List<SigningDer>,
            options: ReadOptions
        ): Long? {
            when (tag) {
                // X.690 §11.1: one octet, 0x00 for false and 0xFF for true.
                DerTag.BOOLEAN -> requireDer(
                    end - start == 1 && (bytes[start] == BOOLEAN_FALSE || bytes[start] == BOOLEAN_TRUE)
                )
                DerTag.INTEGER -> requireDer(
                    if (options.lenientIntegers) {
                        end > start
                    } else {
                        isShortestInteger(
                            SigningBytes.slice(bytes, start, end)
                        )
                    }
                )
                DerTag.BIT_STRING -> requireCanonicalBitString(bytes, start, end)
                DerTag.NULL -> requireDer(end == start)
                DerTag.OID -> requireCanonicalOid(bytes, start, end)
                // Every time value is a real date, as in the reference, not only the certificate validity.
                DerTag.UTC_TIME, DerTag.GENERALIZED_TIME -> if (options.checkTimes) {
                    val text = SigningBytes.slice(bytes, start, end).toString(Charsets.US_ASCII)
                    val seconds = if (tag == DerTag.UTC_TIME) DerTime.utcTime(text) else DerTime.generalizedTime(text)
                    return seconds ?: SigningRule.CERTIFICATE_ENCODING.reject()
                }
                DerTag.SET -> if (!options.lenientSets) requireSortedSet(children)
            }
            return null
        }

        /**
         * X.690 §8.6.2 and §11.2: the first octet is the count of unused bits (0 to 7) in the last octet. An empty
         * bit string has the count 0. The unused bits are 0.
         */
        private fun requireCanonicalBitString(bytes: ByteArray, start: Int, end: Int) {
            requireDer(end > start)
            val unusedBits = bytes[start].toInt()
            requireDer(unusedBits in 0..MAX_UNUSED_BITS && (end - start > 1 || unusedBits == 0))
            val unusedMask = (1 shl unusedBits) - 1
            requireDer(bytes[end - 1].toInt() and unusedMask == 0)
        }

        /**
         * X.690 §8.19.2: each subidentifier is base 128, with the high bit set on every octet except its last. The
         * value ends a subidentifier, and no subidentifier starts with 0x80 (a leading zero digit).
         */
        private fun requireCanonicalOid(bytes: ByteArray, start: Int, end: Int) {
            requireDer(end > start && bytes[end - 1].toInt() and HIGH_BIT == 0)
            for (index in start until end) {
                val startsSubidentifier = index == start || bytes[index - 1].toInt() and HIGH_BIT == 0
                requireDer(!(startsSubidentifier && bytes[index] == HIGH_BIT.toByte()))
            }
        }

        /** X.690 §11.6: the elements of a SET OF are in ascending order of their encodings. */
        private fun requireSortedSet(children: List<SigningDer>) {
            children.zipWithNext().forEach { (a, b) -> requireDer(a.compareEncoded(b) <= 0) }
        }

        private fun requireDer(condition: Boolean) = SigningRule.CERTIFICATE_ENCODING.enforce(condition)
    }
}

/**
 * A read position in [bytes] that never goes past [limit]. A read past [limit] fails with
 * [SigningRule.CERTIFICATE_ENCODING].
 */
internal class DerCursor(private val bytes: ByteArray, offset: Int, private val limit: Int) {
    var offset: Int = offset
        private set

    fun readByte(): Int {
        SigningRule.CERTIFICATE_ENCODING.enforce(offset in 0 until limit)
        val octet = bytes[offset].toInt() and UNSIGNED_BYTE_MASK
        offset += 1
        return octet
    }

    val remaining: Int get() = limit - offset

    private companion object {
        private const val UNSIGNED_BYTE_MASK = 0xFF
    }
}
