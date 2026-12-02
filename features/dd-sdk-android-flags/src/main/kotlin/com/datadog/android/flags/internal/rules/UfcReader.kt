/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

// A tag is `field number shl FIELD_SHIFT or wire type`. Each decoder matches whole tags, and gives its last field
// number to `UfcReader.skipField`, so that a known field with another wire type is malformed.
internal const val FIELD_SHIFT = 3
internal const val WIRE_VARINT = 0
internal const val WIRE_I64 = 1
internal const val WIRE_LEN = 2
internal const val WIRE_I32 = 5

/** Returned by [UfcReader.nextTag] at the end of the current message. No valid tag is 0. */
internal const val END = 0

/**
 * Reads the fields of the rules-based configuration (`ufc.proto`). It only decodes: the SDK never encodes this
 * format.
 *
 * It never throws. Malformed input (see [UfcWireInput]) sets [isMalformed], and then [nextTag] returns [END] so every
 * decode loop stops. The reader is strict, with the same rules as the iOS decoder, so that both SDKs accept and reject
 * the same bytes:
 * - a tag must be a varint of up to 10 bytes, with a field number from 1 to 2^29 - 1;
 * - the wire type must be 0, 1, 2 or 5: proto3 has no groups (3 and 4), and 6 and 7 do not exist;
 * - a known field must have the wire type of its schema type (see [skipField]).
 *
 * The value types are the ones of protobuf-java: `uint32` and enums are an [Int], `uint64` is a [Long], each with
 * the bit pattern of the unsigned value.
 */
internal class UfcReader(bytes: ByteArray) {

    @PublishedApi
    internal val input: UfcWireInput = UfcWireInput(bytes)

    val isMalformed: Boolean
        get() = input.isMalformed

    /**
     * Reads the next field tag, or returns [END] at the end of the current message or after malformed input.
     * The tag is the whole varint: protobuf-java keeps only its low 32 bits, but the iOS decoder cannot.
     */
    fun nextTag(): Int {
        if (!input.hasRemaining) return END
        val tag = input.readVarint()
        val fieldNumber = tag ushr FIELD_SHIFT
        if (fieldNumber < 1 || fieldNumber > MAX_FIELD_NUMBER || !isSupportedWireType(tag.toInt() and WIRE_TYPE_MASK)) {
            input.isMalformed = true
        }
        return if (input.isMalformed) END else tag.toInt()
    }

    /** Calls [onField] with the tag of each field of the current message, in order. */
    inline fun forEachField(onField: (tag: Int) -> Unit) {
        var tag = nextTag()
        while (tag != END) {
            onField(tag)
            tag = nextTag()
        }
    }

    /**
     * Skips the value of a field that a message decoder does not match, so that a newer schema does not break this
     * decoder.
     *
     * The fields of that message are 1 to [lastField] (0 for a message without fields). Such a field comes here only
     * with another wire type than the one of its schema type, and that is malformed. protobuf-java skips it like an
     * unknown field instead, but the value can then be lost without an error.
     */
    fun skipField(tag: Int, lastField: Int = 0) {
        if (tag ushr FIELD_SHIFT in 1..lastField) {
            input.isMalformed = true
            return
        }
        when (tag and WIRE_TYPE_MASK) {
            WIRE_VARINT -> input.readVarint()
            WIRE_I64 -> input.skip(FIXED64_SIZE)
            WIRE_LEN -> input.skip(input.readLength())
            WIRE_I32 -> input.skip(FIXED32_SIZE)
            // `nextTag` never returns another wire type.
            else -> input.isMalformed = true
        }
    }

    /** Reads an `int32`, a `uint32` or an enum value: the low 32 bits of a varint. */
    fun int32(): Int = input.readVarint().toInt()

    /** Reads an `int64` or a `uint64` value. */
    fun int64(): Long = input.readVarint()

    fun bool(): Boolean = input.readVarint() != 0L

    fun double(): Double = Double.fromBits(input.readFixed64())

    fun string(): String = input.readString(input.readLength())

    fun bytes(): ByteArray = input.readBytes(input.readLength())

    /** Reads an embedded message: [decode] reads its fields until [nextTag] returns [END]. */
    inline fun <T> message(decode: (UfcReader) -> T): T {
        val outerLimit = input.pushLimit(input.readLength())
        val value = decode(this)
        input.popLimit(outerLimit)
        return value
    }

    private fun isSupportedWireType(wireType: Int): Boolean {
        return wireType == WIRE_VARINT || wireType == WIRE_I64 || wireType == WIRE_LEN || wireType == WIRE_I32
    }

    private companion object {
        private const val WIRE_TYPE_MASK = 0x07
        private const val FIXED64_SIZE = 8
        private const val FIXED32_SIZE = 4

        // The largest field number of protobuf: 2^29 - 1.
        private const val MAX_FIELD_NUMBER = (1L shl 29) - 1
    }
}
