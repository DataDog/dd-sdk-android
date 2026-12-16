/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.ReadOnlyBufferException
import java.nio.charset.CoderMalfunctionError

/**
 * The protobuf wire format of [buffer]: varints, fixed-size values and length-delimited values, read up to the limit
 * of the current message.
 *
 * It never throws: a read past the limit, a varint longer than 10 bytes, a length past the end of the current message
 * or invalid UTF-8 sets [isMalformed].
 */
internal class UfcWireInput(private val buffer: ByteArray) {

    /** Set by the first malformed read. It is never reset: the whole configuration is invalid. */
    var isMalformed: Boolean = false

    /** The offset of the next byte to read. */
    var position: Int = 0
        private set
    private var limit = buffer.size

    // One strict UTF-8 decoder and one char buffer, reused for every string of the configuration. The decoder
    // reports malformed input by default.
    private val utf8 = Charsets.UTF_8.newDecoder()
    private var chars: CharBuffer? = null

    /** True while the current message has bytes left to read and the input is well-formed. */
    val hasRemaining: Boolean
        get() = !isMalformed && position < limit

    /** Reads a varint of up to 10 bytes. Like protobuf-java, the bits above 64 are dropped. */
    fun readVarint(): Long {
        var result = 0L
        var shift = 0
        while (shift < MAX_VARINT_SHIFT) {
            val byte = readByte()
            result = result or ((byte and VARINT_PAYLOAD_MASK).toLong() shl shift)
            if (byte and VARINT_CONTINUATION_BIT == 0) return result
            shift += VARINT_SHIFT
        }
        isMalformed = true
        return 0L
    }

    /** Reads a little-endian fixed64 value. */
    fun readFixed64(): Long {
        var result = 0L
        for (index in 0 until FIXED64_SIZE) {
            result = result or ((readByte() and BYTE_MASK).toLong() shl (index * Byte.SIZE_BITS))
        }
        return result
    }

    /**
     * Reads the length of a length-delimited value: the whole varint, which must fit in the rest of the current message.
     * protobuf-java keeps only the low 32 bits of a length, so it accepts some lengths that are too big. This decoder
     * rejects them, as the iOS decoder does.
     */
    fun readLength(): Int {
        val length = readVarint()
        if (length < 0 || length > limit - position) isMalformed = true
        return if (isMalformed) 0 else length.toInt()
    }

    fun skip(count: Int) {
        if (count > limit - position) isMalformed = true else position += count
    }

    /** Reads [length] bytes of strict UTF-8, as protobuf requires for a proto3 `string`. */
    fun readString(length: Int): String {
        val start = position
        skip(length)
        if (isMalformed) return ""
        return try {
            var out = chars
            // UTF-8 never decodes to more chars than bytes.
            if (out == null || out.capacity() < length) {
                out = CharBuffer.allocate(length)
                chars = out
            }
            out.clear()
            utf8.reset()
            val isValid = utf8.decode(ByteBuffer.wrap(buffer, start, length), out, true).isUnderflow &&
                utf8.flush(out).isUnderflow
            out.flip()
            if (isValid) out.toString() else malformedString()
        } catch (_: IllegalArgumentException) {
            malformedString()
        } catch (_: IndexOutOfBoundsException) {
            malformedString()
        } catch (_: IllegalStateException) {
            malformedString()
        } catch (_: CoderMalfunctionError) {
            malformedString()
        } catch (_: NullPointerException) {
            malformedString()
        } catch (_: ReadOnlyBufferException) {
            malformedString()
        }
    }

    fun readBytes(length: Int): ByteArray {
        val start = position
        skip(length)
        if (isMalformed) return ByteArray(0)
        return try {
            buffer.copyOfRange(start, start + length)
        } catch (_: IndexOutOfBoundsException) {
            isMalformed = true
            ByteArray(0)
        } catch (_: IllegalArgumentException) {
            isMalformed = true
            ByteArray(0)
        }
    }

    /** Reads the packed encoding of a `repeated uint32` field: a length, then varints. */
    fun readPackedInt32s(values: MutableList<Int>) {
        val outerLimit = pushLimit(readLength())
        while (hasRemaining) {
            values.add(readVarint().toInt())
        }
        popLimit(outerLimit)
    }

    /** Starts reading an embedded message of [length] bytes. Returns the limit to give back to [popLimit]. */
    fun pushLimit(length: Int): Int {
        val outerLimit = limit
        limit = position + length
        return outerLimit
    }

    /** Ends reading an embedded message: moves to its end, and restores the limit of the enclosing message. */
    fun popLimit(outerLimit: Int) {
        position = limit
        limit = outerLimit
    }

    private fun readByte(): Int {
        if (position >= limit) {
            isMalformed = true
            return 0
        }
        return try {
            buffer[position++].toInt()
        } catch (_: IndexOutOfBoundsException) {
            isMalformed = true
            0
        }
    }

    private fun malformedString(): String {
        isMalformed = true
        return ""
    }

    private companion object {
        private const val FIXED64_SIZE = 8
        private const val BYTE_MASK = 0xFF
        private const val VARINT_PAYLOAD_MASK = 0x7F
        private const val VARINT_CONTINUATION_BIT = 0x80
        private const val VARINT_SHIFT = 7

        // 10 bytes of 7 bits: the tenth byte is read at shift 63.
        private const val MAX_VARINT_SHIFT = 70
    }
}
