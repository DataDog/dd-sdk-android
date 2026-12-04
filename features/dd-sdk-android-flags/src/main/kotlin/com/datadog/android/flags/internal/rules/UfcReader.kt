/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

// A tag is `field number shl FIELD_SHIFT or wire type`. Each decoder matches whole tags, so a known field with another
// wire type goes to `UfcReader.skipField`, like an unknown field.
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
 * It never throws. Malformed input (see [UfcWireInput]) sets [isMalformed], and then [nextTag] returns [END] so every
 * decode loop stops. The reader accepts and rejects the same bytes as the iOS decoder, which follows SwiftProtobuf:
 * - a known field with another wire type than the one of its schema type is skipped like an unknown field, and so is
 *   a group (see [skipField]);
 * - a tag has a field number from 1 to 2^29 - 1 and a wire type from 0 to 5. In a message, the tag varint has at most
 *   5 bytes. In a map entry or a group, it can have up to 10 bytes;
 * - messages and groups nest at most [MAX_DEPTH] levels deep, and the top-level message is the first level. A map entry
 *   is not a level.
 *
 * The value types are the ones of protobuf-java: `uint32` and enums are an [Int], `uint64` is a [Long], each with
 * the bit pattern of the unsigned value.
 */
@Suppress("TooManyFunctions") // A reader for each value type, and the tag, group and nesting rules of SwiftProtobuf.
internal class UfcReader(bytes: ByteArray) {

    @PublishedApi
    internal val input: UfcWireInput = UfcWireInput(bytes)

    // The nesting level of the current message or group.
    private var depth = 1

    val isMalformed: Boolean
        get() = input.isMalformed

    /**
     * Reads the next field tag, or returns [END] at the end of the current message or after malformed input.
     * The tag is the whole varint: protobuf-java keeps only its low 32 bits, but SwiftProtobuf does not.
     * @param isMapEntry true for the fields of a map entry, where a tag can have up to 10 bytes.
     */
    fun nextTag(isMapEntry: Boolean = false): Int {
        if (!input.hasRemaining) return END
        val tag = readTag(isShort = !isMapEntry)
        // An end tag without the start tag of its group.
        if (tag and WIRE_TYPE_MASK == WIRE_END_GROUP) input.isMalformed = true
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

    /**
     * Skips the value of a field that a message decoder does not match: an unknown field, so that a newer schema does
     * not break this decoder, or a known field with another wire type. protobuf-java and SwiftProtobuf also skip such a
     * field, so it keeps its default value.
     */
    fun skipField(tag: Int) {
        when (tag and WIRE_TYPE_MASK) {
            WIRE_VARINT -> input.readVarint()
            WIRE_I64 -> input.skip(FIXED64_SIZE)
            WIRE_LEN -> input.skip(input.readLength())
            WIRE_START_GROUP -> skipGroup(tag ushr FIELD_SHIFT)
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

    /** Reads an embedded message: [decode] reads its fields until [nextTag] returns [END]. It is one nesting level. */
    inline fun <T> message(decode: (UfcReader) -> T): T {
        val outerLimit = enterMessage()
        val value = decode(this)
        exitMessage(outerLimit)
        return value
    }

    /**
     * Reads a map entry: calls [onField] with the tag of each of its fields, in order. Like SwiftProtobuf, a map entry
     * is not a nesting level, and its tags can have up to 10 bytes.
     */
    inline fun mapEntry(onField: (tag: Int) -> Unit) {
        val outerLimit = input.pushLimit(input.readLength())
        var tag = nextTag(isMapEntry = true)
        while (tag != END) {
            onField(tag)
            tag = nextTag(isMapEntry = true)
        }
        input.popLimit(outerLimit)
    }

    /** Starts an embedded message. Returns the limit to give back to [exitMessage]. */
    @PublishedApi
    internal fun enterMessage(): Int {
        val outerLimit = input.pushLimit(input.readLength())
        enterLevel()
        return outerLimit
    }

    @PublishedApi
    internal fun exitMessage(outerLimit: Int) {
        depth--
        input.popLimit(outerLimit)
    }

    /**
     * Reads a tag varint. The field number must be from 1 to 2^29 - 1 and the wire type from 0 to 5. A short tag has at
     * most 5 bytes: SwiftProtobuf reads the tags of a message in at most 5 bytes, and the tags of a map entry or a
     * group as any varint.
     */
    private fun readTag(isShort: Boolean): Int {
        val start = input.position
        val tag = input.readVarint()
        val isTooLong = isShort && input.position - start > MAX_SHORT_TAG_SIZE
        val fieldNumber = tag ushr FIELD_SHIFT
        val wireType = tag.toInt() and WIRE_TYPE_MASK
        if (isTooLong || fieldNumber !in 1L..MAX_FIELD_NUMBER || wireType > WIRE_I32) {
            input.isMalformed = true
        }
        return tag.toInt()
    }

    /** Skips the fields of a group up to its end tag. Like SwiftProtobuf, a group is one nesting level. */
    private fun skipGroup(fieldNumber: Int) {
        enterLevel()
        var tag = nextGroupTag()
        while (tag != END && tag and WIRE_TYPE_MASK != WIRE_END_GROUP) {
            skipField(tag)
            tag = nextGroupTag()
        }
        // `END` means that the current message ends before the end tag, or that the input is malformed.
        if (tag == END || tag ushr FIELD_SHIFT != fieldNumber) input.isMalformed = true
        depth--
    }

    /** Reads the next tag of a group, or returns [END] at the end of the current message or after malformed input. */
    private fun nextGroupTag(): Int {
        if (!input.hasRemaining) return END
        val tag = readTag(isShort = false)
        return if (input.isMalformed) END else tag
    }

    private fun enterLevel() {
        depth++
        if (depth > MAX_DEPTH) input.isMalformed = true
    }

    private companion object {
        private const val WIRE_TYPE_MASK = 0x07
        private const val FIXED64_SIZE = 8
        private const val FIXED32_SIZE = 4
        private const val MAX_SHORT_TAG_SIZE = 5

        // The deepest nesting of messages and groups, as in SwiftProtobuf.
        private const val MAX_DEPTH = 100

        // The largest field number of protobuf: 2^29 - 1.
        private const val MAX_FIELD_NUMBER = (1L shl 29) - 1
    }
}
