/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing.payload

/** Thrown when bytes are not strict DER. */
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

    /** A reader for the value of a constructed element. */
    fun reader(): DerReader = DerReader(buf, start, end)

    fun valueEquals(other: Tlv): Boolean = rangeEquals(buf, start, end, other.buf, other.start, other.end)

    fun encodedEquals(other: Tlv): Boolean = rangeEquals(buf, offset, end, other.buf, other.offset, other.end)
}

/**
 * A strict DER reader. It accepts only low tag numbers, definite lengths and
 * minimal length encodings. It never reads outside [start, end).
 */
internal class DerReader(private val buf: ByteArray, private var pos: Int, private val end: Int) {

    constructor(buf: ByteArray) : this(buf, 0, buf.size)

    fun atEnd(): Boolean = pos >= end

    fun peekTag(): Int = if (pos < end) buf[pos].toInt() and 0xFF else -1

    fun read(): Tlv {
        val offset = pos
        if (end - pos < 2) throw DerException("truncated element")
        val tag = buf[pos++].toInt() and 0xFF
        if (tag and 0x1F == 0x1F) throw DerException("high tag numbers are not supported")
        val first = buf[pos++].toInt() and 0xFF
        val length: Int
        if (first < 0x80) {
            length = first
        } else {
            val count = first and 0x7F
            // 0x80 is the indefinite length form. More than 3 bytes is never needed here.
            if (count == 0 || count > 3) throw DerException("unsupported length form")
            if (end - pos < count) throw DerException("truncated length")
            var l = 0
            for (i in 0 until count) l = (l shl 8) or (buf[pos++].toInt() and 0xFF)
            if (buf[pos - count].toInt() == 0) throw DerException("non-minimal length")
            if (l < 0x80) throw DerException("non-minimal length")
            length = l
        }
        if (length > end - pos) throw DerException("truncated value")
        val start = pos
        pos += length
        return Tlv(tag, buf, offset, start, pos)
    }

    fun read(expectedTag: Int): Tlv {
        val tlv = read()
        if (tlv.tag !=
            expectedTag
        ) {
            throw DerException("unexpected tag 0x%02x, want 0x%02x".format(tlv.tag, expectedTag))
        }
        return tlv
    }

    /** Reads an element with [tag] only if it is the next element. */
    fun readOptional(tag: Int): Tlv? = if (peekTag() == tag) read() else null

    fun expectEnd() {
        if (!atEnd()) throw DerException("trailing data")
    }

    companion object {
        const val BOOLEAN = 0x01
        const val INTEGER = 0x02
        const val BIT_STRING = 0x03
        const val OCTET_STRING = 0x04
        const val NULL = 0x05
        const val OID = 0x06
        const val UTC_TIME = 0x17
        const val GENERALIZED_TIME = 0x18
        const val SEQUENCE = 0x30

        /** Reads exactly one element that fills all of [bytes]. */
        fun single(bytes: ByteArray, expectedTag: Int): Tlv {
            val r = DerReader(bytes)
            val tlv = r.read(expectedTag)
            r.expectEnd()
            return tlv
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
