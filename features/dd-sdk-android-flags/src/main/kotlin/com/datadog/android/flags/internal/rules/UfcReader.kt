/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

// A tag is `field number shl FIELD_SHIFT or wire type`. Each decoder matches whole tags, so a known field with an
// unexpected wire type is skipped like an unknown field, as protobuf-java does.
internal const val FIELD_SHIFT = 3
internal const val WIRE_VARINT = 0
internal const val WIRE_I64 = 1
internal const val WIRE_LEN = 2
internal const val WIRE_START_GROUP = 3
internal const val WIRE_END_GROUP = 4
internal const val WIRE_I32 = 5

/** Returned by [UfcReader.nextTag] at the end of the current message. No valid tag is 0. */
internal const val END = 0

/**
 * Reads the fields of the rules-based configuration (`ufc.proto`). It only decodes: the SDK never encodes this
 * format.
 *
 * It never throws. Malformed input (see [UfcWireInput]), a field number 0 or an unmatched group sets [isMalformed],
 * and then [nextTag] returns [END] so every decode loop stops.
 *
 * The value types are the ones of protobuf-java: `uint32` and enums are an [Int], `uint64` is a [Long], each with
 * the bit pattern of the unsigned value.
 */
internal class UfcReader(bytes: ByteArray) {

    @PublishedApi
    internal val input: UfcWireInput = UfcWireInput(bytes)

    private var groupDepth = 0

    val isMalformed: Boolean
        get() = input.isMalformed

    /**
     * Reads the next field tag, or returns [END] at the end of the current message or after malformed input.
     * Like protobuf-java, the tag keeps the low 32 bits of its varint.
     */
    fun nextTag(): Int {
        if (!input.hasRemaining) return END
        val tag = input.readVarint().toInt()
        if (tag ushr FIELD_SHIFT == 0) input.isMalformed = true
        return if (input.isMalformed) END else tag
    }

    /** Calls [onField] with the tag of each field of the current message, in order. */
    inline fun forEachField(onField: (tag: Int) -> Unit) {
        var tag = nextTag()
        while (tag != END) {
            onField(tag)
            tag = nextTag()
        }
    }

    /** Skips the value of a field, so that a newer schema does not break this decoder. */
    fun skipField(tag: Int) {
        when (tag and WIRE_TYPE_MASK) {
            WIRE_VARINT -> input.readVarint()
            WIRE_I64 -> input.skip(FIXED64_SIZE)
            WIRE_LEN -> input.skip(input.readLength())
            WIRE_START_GROUP -> skipGroup(tag)
            WIRE_I32 -> input.skip(FIXED32_SIZE)
            // An end-group tag outside its group, or the wire types 6 and 7, which do not exist.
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

    /**
     * Skips a group, up to its end-group tag. The schema has no groups, but an unknown field from a newer schema can
     * use the group encoding (protobuf editions call it delimited). Like protobuf-java, groups nest up to 100 levels.
     */
    private fun skipGroup(startTag: Int) {
        val endTag = startTag - WIRE_START_GROUP + WIRE_END_GROUP
        groupDepth++
        if (groupDepth > MAX_GROUP_DEPTH) input.isMalformed = true
        var tag = nextTag()
        while (tag != END && tag != endTag) {
            skipField(tag)
            tag = nextTag()
        }
        if (tag != endTag) input.isMalformed = true
        groupDepth--
    }

    private companion object {
        private const val WIRE_TYPE_MASK = 0x07
        private const val FIXED64_SIZE = 8
        private const val FIXED32_SIZE = 4
        private const val MAX_GROUP_DEPTH = 100
    }
}
