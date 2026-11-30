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
    fun `M skip a group up to its end-group tag W skipField() {nested groups}`() {
        // Given
        // Field 1000 as a group, holding a varint and a nested group (field 2), then field 2 as a varint.
        val testedReader = UfcReader(bytesOf(0xC3, 0x3E, 0x08, 0x05, 0x13, 0x08, 0x01, 0x14, 0xC4, 0x3E, 0x10, 0x07))
        val tags = mutableListOf<Int>()

        // When
        testedReader.forEachField { tag ->
            tags.add(tag)
            testedReader.skipField(tag)
        }

        // Then
        assertThat(
            tags
        ).isEqualTo(listOf((1000 shl FIELD_SHIFT) or WIRE_START_GROUP, (2 shl FIELD_SHIFT) or WIRE_VARINT))
        assertThat(testedReader.isMalformed).isFalse()
    }

    @Test
    fun `M mark the input as malformed W skipField() {unterminated group or lone end group}`() {
        // Given
        // Field 1 with wire type 3 (start group) and no end, then field 1 with wire type 4 (end group) alone.
        val unterminatedReader = UfcReader(bytesOf(0x0B, 0x10, 0x07))
        val endGroupReader = UfcReader(bytesOf(0x0C))

        // When
        unterminatedReader.skipField(unterminatedReader.nextTag())
        endGroupReader.skipField(endGroupReader.nextTag())

        // Then
        assertThat(unterminatedReader.isMalformed).isTrue()
        assertThat(endGroupReader.isMalformed).isTrue()
        assertThat(unterminatedReader.nextTag()).isEqualTo(END)
    }

    @Test
    fun `M mark the input as malformed W skipField() {groups nested deeper than the limit}`() {
        // Given
        val depth = 1_000
        val testedReader = UfcReader(ByteArray(depth) { 0x0B } + ByteArray(depth) { 0x0C })

        // When
        testedReader.skipField(testedReader.nextTag())

        // Then
        assertThat(testedReader.isMalformed).isTrue()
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
    fun `M read both encodings of a repeated uint32 W decode() {unpacked then packed}`() {
        // Given
        // `condition_indexes` as one unpacked varint (3), then as a packed run of 7 and 150.
        val testedReader = UfcReader(bytesOf(0x08, 0x03, 0x0A, 0x03, 0x07, 0x96, 0x01))

        // When
        val operands = UfcConditionOperands.decode(testedReader, base = null)

        // Then
        assertThat(operands.conditionIndexes).isEqualTo(listOf(3, 7, 150))
    }

    @Test
    fun `M skip a known field with another wire type W decode()`() {
        // Given
        // `seconds` (field 1) as a fixed32, an unknown field 3, then `nanos` 7.
        val testedReader = UfcReader(bytesOf(0x0D, 1, 2, 3, 4, 0x18, 0x05, 0x10, 0x07))

        // When
        val timestamp = UfcTimestamp.decode(testedReader, base = null)

        // Then
        assertThat(timestamp).isEqualTo(UfcTimestamp(seconds = 0, nanos = 7))
        assertThat(testedReader.isMalformed).isFalse()
    }

    private fun bytesOf(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    companion object {
        private val MAX_VARINT = ByteArray(10) { if (it < 9) 0xFF.toByte() else 0x01 }
    }
}
