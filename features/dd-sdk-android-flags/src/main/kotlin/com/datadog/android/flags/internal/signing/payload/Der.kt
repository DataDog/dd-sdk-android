/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing.payload

/** Thrown when bytes are not valid DER for the reader that reads them. */
internal class DerException(message: String) : Exception(message)

/** One DER element: tag, and the [start, end) offsets of its value in [buf]. */
internal class Tlv(
    val tag: Int,
    val buf: ByteArray,
    /** Offset of the tag byte. */
    val offset: Int,
    /** Offset of the first value byte. */
    val start: Int,
    /** Offset after the last value byte. */
    val end: Int
) {
    val length: Int get() = end - start

    /** The value bytes. */
    fun value(): ByteArray = buf.copyOfRange(start, end)

    /** The tag, length and value bytes. */
    fun encoded(): ByteArray = buf.copyOfRange(offset, end)

    /** A strict reader for the value. */
    fun reader(): DerReader = DerReader(buf, start, end, lenient = false)

    /** A lenient reader for the value (see [DerReader]). */
    fun lreader(): DerReader = DerReader(buf, start, end, lenient = true)

    fun valueEquals(other: ByteArray): Boolean = rangeEquals(buf, start, end, other, 0, other.size)

    fun valueEquals(other: Tlv): Boolean = rangeEquals(buf, start, end, other.buf, other.start, other.end)

    fun encodedEquals(other: Tlv): Boolean = rangeEquals(buf, offset, end, other.buf, other.offset, other.end)
}

/**
 * A DER reader. It reads only low tag numbers and definite lengths, and never reads
 * outside [start, end).
 *
 * - Strict (webpki): lengths of at most 2 bytes, in the minimal form.
 * - Lenient (x509-parser, which libdd-rc uses to load a certificate): long-form lengths of
 *   any byte count, also when they are not minimal, up to 2^32 - 1.
 */
internal class DerReader(
    private val buf: ByteArray,
    private var pos: Int,
    private val end: Int,
    private val lenient: Boolean = false
) {
    fun atEnd(): Boolean = pos >= end

    fun peekTag(): Int = if (pos < end) buf[pos].toInt() and 0xFF else -1

    fun read(): Tlv {
        val offset = pos
        if (end - pos < 2) throw DerException("truncated element")
        val tag = u(pos++)
        if (tag and 0x1F == 0x1F) throw DerException("high tag numbers are not supported")
        val first = u(pos++)
        val length: Long = when {
            first < 0x80 -> first.toLong()
            !lenient && first == 0x81 -> {
                if (end - pos < 1) throw DerException("truncated length")
                val l = u(pos++)
                if (l < 0x80) throw DerException("non-minimal length")
                l.toLong()
            }
            !lenient && first == 0x82 -> {
                if (end - pos < 2) throw DerException("truncated length")
                val l = (u(pos) shl 8) or u(pos + 1)
                pos += 2
                if (l < 0x100) throw DerException("non-minimal length")
                l.toLong()
            }
            lenient && first in 0x81..0xFE -> {
                val count = first and 0x7F
                if (end - pos < count) throw DerException("truncated length")
                var l = 0L
                for (i in 0 until count) {
                    if (l ushr 24 != 0L) throw DerException("length too large")
                    l = (l shl 8) or u(pos++).toLong()
                }
                l
            }
            else -> throw DerException("unsupported length form")
        }
        if (length > end - pos) throw DerException("truncated value")
        val start = pos
        pos += length.toInt()
        return Tlv(tag, buf, offset, start, pos)
    }

    fun read(expectedTag: Int): Tlv {
        val tlv = read()
        if (tlv.tag != expectedTag) throw DerException("unexpected tag")
        return tlv
    }

    /** Reads an element with [tag] only if it is the next element. */
    fun readOptional(tag: Int): Tlv? = if (peekTag() == tag) read() else null

    fun expectEnd() {
        if (!atEnd()) throw DerException("trailing data")
    }

    private fun u(i: Int) = buf[i].toInt() and 0xFF

    companion object {
        const val BOOLEAN = 0x01
        const val INTEGER = 0x02
        const val BIT_STRING = 0x03
        const val OCTET_STRING = 0x04
        const val OID = 0x06
        const val UTC_TIME = 0x17
        const val GENERALIZED_TIME = 0x18
        const val SEQUENCE = 0x30

        /** Reads exactly one element with [tag] that fills [start, end) of [buf]. */
        fun single(buf: ByteArray, tag: Int, start: Int = 0, end: Int = buf.size, lenient: Boolean = false): Tlv {
            val r = DerReader(buf, start, end, lenient)
            val tlv = r.read(tag)
            r.expectEnd()
            return tlv
        }

        /** [single] on the value of [tlv]. */
        fun single(
            tlv: Tlv,
            tag: Int,
            lenient: Boolean = false
        ): Tlv = single(tlv.buf, tag, tlv.start, tlv.end, lenient)

        /** A DER BOOLEAN: 0xFF or 0x00. */
        fun boolean(tlv: Tlv): Boolean {
            if (tlv.length != 1) throw DerException("bad BOOLEAN")
            return when (tlv.buf[tlv.start].toInt() and 0xFF) {
                0xFF -> true
                0x00 -> false
                else -> throw DerException("bad BOOLEAN")
            }
        }
    }
}

internal fun rangeEquals(a: ByteArray, aStart: Int, aEnd: Int, b: ByteArray, bStart: Int, bEnd: Int): Boolean {
    if (aEnd - aStart != bEnd - bStart) return false
    for (i in 0 until aEnd - aStart) if (a[aStart + i] != b[bStart + i]) return false
    return true
}

private val HEX = "0123456789abcdef".toCharArray()

internal fun ByteArray.toHex(): String {
    val out = CharArray(size * 2)
    for (i in indices) {
        val v = this[i].toInt() and 0xFF
        out[2 * i] = HEX[v ushr 4]
        out[2 * i + 1] = HEX[v and 0x0F]
    }
    return String(out)
}
