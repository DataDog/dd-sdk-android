/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

internal class UfcReaderTest {

    @Test
    fun `M read each tag and skip each wire type W nextTag() + skipField()`() {
        // Given
        // One field of each wire type. Field 1000 has a two-byte tag. Each skip must stop at the next tag.
        val testedReader = UfcReader(
            bytesOf(0x08, 0x96, 0x01, 0x11, 1, 2, 3, 4, 5, 6, 7, 8, 0x1A, 0x02, 0xAA, 0xBB, 0xC5, 0x3E, 1, 2, 3, 4)
        )
        val tags = mutableListOf<Int>()

        // When
        testedReader.forEachField { tag ->
            tags.add(tag)
            testedReader.skipField(tag)
        }

        // Then
        assertThat(tags).isEqualTo(
            listOf(
                (1 shl FIELD_SHIFT) or WIRE_VARINT,
                (2 shl FIELD_SHIFT) or WIRE_I64,
                (3 shl FIELD_SHIFT) or WIRE_LEN,
                (1000 shl FIELD_SHIFT) or WIRE_I32
            )
        )
        assertThat(testedReader.isMalformed).isFalse()
    }

    @Test
    fun `M mark the input as malformed W nextTag() {field number 0}`() {
        // Given
        val testedReader = UfcReader(bytesOf(0x00, 0x01))

        // When
        val tag = testedReader.nextTag()

        // Then
        assertThat(tag).isEqualTo(END)
        assertThat(testedReader.isMalformed).isTrue()
    }

    @Test
    fun `M mark the input as malformed W nextTag() {end-group tag, wire type 6 or 7}`() {
        // Given
        // Field 1 with the end-group wire type but no group to end, then with the wire types 6 and 7, which do not
        // exist. Each tag is followed by a valid varint.
        val readers = listOf(0x0C, 0x0E, 0x0F).map { UfcReader(bytesOf(it, 0x01)) }

        // When
        val tags = readers.map { it.nextTag() }

        // Then
        assertThat(tags).containsOnly(END)
        assertThat(readers).allMatch { it.isMalformed }
    }

    @Test
    fun `M mark the input as malformed W nextTag() {tag of 6 bytes in a message}`() {
        // Given
        // The tag of field 1 with the varint wire type, written in 5 and in 6 bytes, then a varint. SwiftProtobuf reads
        // the tags of a message in at most 5 bytes.
        val fiveBytes = UfcReader(bytesOf(0x88, 0x80, 0x80, 0x80, 0x00, 0x01))
        val sixBytes = UfcReader(bytesOf(0x88, 0x80, 0x80, 0x80, 0x80, 0x00, 0x01))

        // When
        val tags = listOf(fiveBytes.nextTag(), sixBytes.nextTag())

        // Then
        assertThat(tags).isEqualTo(listOf((1 shl FIELD_SHIFT) or WIRE_VARINT, END))
        assertThat(fiveBytes.isMalformed).isFalse()
        assertThat(sixBytes.isMalformed).isTrue()
    }

    @Test
    fun `M read a tag of 10 bytes W mapEntry()`() {
        // Given
        // A map entry of 11 bytes: the tag of field 1 with the varint wire type, written in 10 bytes, then a varint.
        // SwiftProtobuf reads the tags of a map entry as any varint.
        val testedReader = UfcReader(bytesOf(0x0B, 0x88, 0x80, 0x80, 0x80, 0x80, 0x80, 0x80, 0x80, 0x80, 0x00, 0x01))
        val tags = mutableListOf<Int>()

        // When
        testedReader.mapEntry { tag ->
            tags.add(tag)
            testedReader.skipField(tag)
        }

        // Then
        assertThat(tags).isEqualTo(listOf((1 shl FIELD_SHIFT) or WIRE_VARINT))
        assertThat(testedReader.isMalformed).isFalse()
    }

    @Test
    fun `M read the largest field number W nextTag()`() {
        // Given
        // The tag of field 2^29 - 1 with the varint wire type: the varint 2^32 - 8.
        val testedReader = UfcReader(bytesOf(0xF8, 0xFF, 0xFF, 0xFF, 0x0F, 0x01))

        // When
        val tag = testedReader.nextTag()

        // Then
        assertThat(tag ushr FIELD_SHIFT).isEqualTo((1 shl 29) - 1)
        assertThat(tag and 0x07).isEqualTo(WIRE_VARINT)
        assertThat(testedReader.isMalformed).isFalse()
    }

    @Test
    fun `M mark the input as malformed W nextTag() {tag above 32 bits}`() {
        // Given
        // The varints 2^32 (field 2^29) and 2^32 + 8. The low 32 bits of the second one are the tag of field 1, which
        // protobuf-java reads.
        val testedReaders = listOf(
            UfcReader(bytesOf(0x80, 0x80, 0x80, 0x80, 0x10, 0x01)),
            UfcReader(bytesOf(0x88, 0x80, 0x80, 0x80, 0x10, 0x01))
        )

        // When
        val tags = testedReaders.map { it.nextTag() }

        // Then
        assertThat(tags).containsOnly(END)
        assertThat(testedReaders).allMatch { it.isMalformed }
    }

    @Test
    fun `M skip a group W skipField()`() {
        // Given
        // Field 1000 as a group, holding a varint and field 1001 as an empty group, then field 1 as a varint. A tag in
        // a group can have up to 10 bytes: the end tag of field 1001 has 6.
        val testedReader = UfcReader(
            bytesOf(0xC3, 0x3E, 0x08, 0x05, 0xCB, 0x3E, 0xCC, 0xBE, 0x80, 0x80, 0x80, 0x00, 0xC4, 0x3E, 0x08, 0x07)
        )

        // When
        testedReader.skipField(testedReader.nextTag())
        val nextTag = testedReader.nextTag()

        // Then
        assertThat(nextTag).isEqualTo((1 shl FIELD_SHIFT) or WIRE_VARINT)
        assertThat(testedReader.isMalformed).isFalse()
    }

    @Test
    fun `M mark the input as malformed W skipField() {group without its end tag}`() {
        // Given
        // Field 1000 as a group that ends with the end tag of field 1001, then as a group without an end tag.
        val testedReaders = listOf(
            UfcReader(bytesOf(0xC3, 0x3E, 0xCC, 0x3E)),
            UfcReader(bytesOf(0xC3, 0x3E, 0x08, 0x01))
        )

        // When
        testedReaders.forEach { it.skipField(it.nextTag()) }

        // Then
        assertThat(testedReaders).allMatch { it.isMalformed }
    }

    @Test
    fun `M mark the input as malformed W skipField() {groups nested deeper than 100 levels}`() {
        // Given
        // 99 and 100 nested groups of field 1000. The top-level message is the first of the 100 levels.
        val testedReaders = listOf(99, 100).map { UfcReader(nestedGroups(it)) }

        // When
        testedReaders.forEach { it.skipField(it.nextTag()) }

        // Then
        assertThat(testedReaders.map { it.isMalformed }).isEqualTo(listOf(false, true))
    }

    @Test
    fun `M read varints W int64() + int32()`() {
        // When / Then
        assertThat(UfcReader(bytesOf(0x00)).int64()).isEqualTo(0L)
        assertThat(UfcReader(bytesOf(0x96, 0x01)).int64()).isEqualTo(150L)
        // The longest valid varint (10 bytes): the bit pattern of the uint64 maximum, or -1.
        assertThat(UfcReader(MAX_VARINT).int64()).isEqualTo(-1L)
        assertThat(UfcReader(MAX_VARINT).int32()).isEqualTo(-1)
        assertThat(UfcReader(bytesOf(0x01)).bool()).isTrue()
    }

    @Test
    fun `M mark the input as malformed W int64() {11 bytes or truncated}`() {
        // Given
        val tooLongReader = UfcReader(bytesOf(0xFF) + MAX_VARINT)
        val truncatedReader = UfcReader(bytesOf(0xFF))

        // When
        tooLongReader.int64()
        truncatedReader.int64()

        // Then
        assertThat(tooLongReader.isMalformed).isTrue()
        assertThat(truncatedReader.isMalformed).isTrue()
    }

    @Test
    fun `M read little-endian IEEE 754 W double()`() {
        // When / Then
        assertThat(UfcReader(bytesOf(0, 0, 0, 0, 0, 0, 0x04, 0x40)).double()).isEqualTo(2.5)
    }

    @Test
    fun `M mark the input as malformed W double() {truncated}`() {
        // Given
        val testedReader = UfcReader(bytesOf(0, 0, 0))

        // When
        testedReader.double()

        // Then
        assertThat(testedReader.isMalformed).isTrue()
    }

    @Test
    fun `M read UTF-8 W string()`() {
        // When / Then
        assertThat(UfcReader(bytesOf(0x04, 0x66, 0xC3, 0xA9, 0x65)).string()).isEqualTo("fée")
        assertThat(UfcReader(bytesOf(0x00)).string()).isEqualTo("")
    }

    @Test
    fun `M mark the input as malformed W string() {invalid UTF-8}`() {
        // Given
        val testedReader = UfcReader(bytesOf(0x02, 0xC3, 0x28))

        // When
        val value = testedReader.string()

        // Then
        assertThat(value).isEqualTo("")
        assertThat(testedReader.isMalformed).isTrue()
    }

    @Test
    fun `M mark the input as malformed W string() {length above 32 bits}`() {
        // Given
        // The length 2^32 + 1, then 1 byte. protobuf-java keeps the low 32 bits of the length, so it reads 1 byte.
        val testedReader = UfcReader(bytesOf(0x81, 0x80, 0x80, 0x80, 0x10, 0x61))

        // When
        val value = testedReader.string()

        // Then
        assertThat(value).isEmpty()
        assertThat(testedReader.isMalformed).isTrue()
    }

    @Test
    fun `M mark the input as malformed W bytes() {length past the end}`() {
        // Given
        val testedReader = UfcReader(bytesOf(0x05, 0x01))

        // When
        val value = testedReader.bytes()

        // Then
        assertThat(value).isEmpty()
        assertThat(testedReader.isMalformed).isTrue()
    }

    @Test
    fun `M read the packed encoding W readPackedInt32s()`() {
        // Given
        // A packed run of 3 bytes with the varints 7 and 150.
        val testedReader = UfcReader(bytesOf(0x03, 0x07, 0x96, 0x01))
        val values = mutableListOf<Int>()

        // When
        testedReader.input.readPackedInt32s(values)

        // Then
        assertThat(values).isEqualTo(listOf(7, 150))
        assertThat(testedReader.isMalformed).isFalse()
    }

    @Test
    fun `M mark the input as malformed W readPackedInt32s() {varint across the packed length}`() {
        // Given
        // The packed run declares 2 bytes, but its second varint continues past them.
        val testedReader = UfcReader(bytesOf(0x02, 0x07, 0x96, 0x01))

        // When
        testedReader.input.readPackedInt32s(mutableListOf())

        // Then
        assertThat(testedReader.isMalformed).isTrue()
    }

    @Test
    fun `M read both encodings of a repeated uint32 W merge() {unpacked then packed}`() {
        // Given
        // `condition_indexes` as one unpacked varint (3), then as a packed run of 7 and 150.
        val testedReader = UfcReader(bytesOf(0x08, 0x03, 0x0A, 0x03, 0x07, 0x96, 0x01))

        // When
        val operands = UfcConditionOperands.Builder().apply { merge(testedReader) }.build()

        // Then
        assertThat(operands.conditionIndexes).isEqualTo(listOf(3, 7, 150))
    }

    @Test
    fun `M skip a known field with another wire type W decode()`() {
        // Given
        // `seconds` (field 1) as a fixed32, then `nanos` 7. protobuf-java and SwiftProtobuf skip the first field like an
        // unknown field, so `seconds` keeps its default value.
        val testedReader = UfcReader(bytesOf(0x0D, 1, 2, 3, 4, 0x10, 0x07))

        // When
        val timestamp = UfcTimestamp.decode(testedReader, base = null)

        // Then
        assertThat(timestamp).isEqualTo(UfcTimestamp(seconds = 0, nanos = 7))
        assertThat(testedReader.isMalformed).isFalse()
    }

    private fun bytesOf(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    private fun nestedGroups(count: Int): ByteArray {
        val start = bytesOf(0xC3, 0x3E)
        val end = bytesOf(0xC4, 0x3E)
        return (List(count) { start } + List(count) { end }).reduce(ByteArray::plus)
    }

    companion object {
        private val MAX_VARINT = ByteArray(10) { if (it < 9) 0xFF.toByte() else 0x01 }
    }
}
