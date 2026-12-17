/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.textdetection.internal

import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import java.io.ByteArrayInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

@ExtendWith(ForgeExtension::class)
internal class ReadIntoDirectBufferTest {

    private lateinit var fakeContent: ByteArray

    @BeforeEach
    fun `set up`(forge: Forge) {
        fakeContent = ByteArray(forge.anInt(min = MIN_CONTENT_BYTES, max = MAX_CONTENT_BYTES)) {
            forge.anInt(min = 0, max = BYTE_VALUES).toByte()
        }
    }

    @Test
    fun `M hold the stream in a native-order direct buffer W readIntoDirectBuffer() {hint is the size}`() {
        // When
        val result = readIntoDirectBuffer(ByteArrayInputStream(fakeContent), fakeContent.size)

        // Then
        assertThat(result.isDirect).isTrue()
        assertThat(result.order()).isEqualTo(ByteOrder.nativeOrder())
        assertThat(result.capacity()).isEqualTo(fakeContent.size)
        assertThat(result.position()).isEqualTo(0)
        assertThat(result.bytes()).isEqualTo(fakeContent)
    }

    @Test
    fun `M grow and hold the bytes of the stream W readIntoDirectBuffer() {hint is smaller than the size}`(
        forge: Forge
    ) {
        // Given
        val fakeHint = forge.anInt(min = 0, max = fakeContent.size)

        // When
        val result = readIntoDirectBuffer(ByteArrayInputStream(fakeContent), fakeHint)

        // Then
        assertThat(result.capacity()).isEqualTo(fakeContent.size)
        assertThat(result.position()).isEqualTo(0)
        assertThat(result.bytes()).isEqualTo(fakeContent)
    }

    @Test
    fun `M hold exactly the bytes of the stream W readIntoDirectBuffer() {hint is larger than the size}`(
        forge: Forge
    ) {
        // Given
        val fakeHint = fakeContent.size + forge.anInt(min = 1, max = MAX_CONTENT_BYTES)

        // When
        val result = readIntoDirectBuffer(ByteArrayInputStream(fakeContent), fakeHint)

        // Then
        assertThat(result.isDirect).isTrue()
        assertThat(result.capacity()).isEqualTo(fakeContent.size)
        assertThat(result.position()).isEqualTo(0)
        assertThat(result.bytes()).isEqualTo(fakeContent)
    }

    @Test
    fun `M hold the bytes of the stream W readIntoDirectBuffer() {stream gives a few bytes per read}`(
        forge: Forge
    ) {
        // Given
        val fakeReadLimit = forge.anInt(min = 1, max = SHORT_READ_BYTES)
        val stream = object : FilterInputStream(ByteArrayInputStream(fakeContent)) {
            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, minOf(len, fakeReadLimit))
        }

        // When
        val result = readIntoDirectBuffer(stream, fakeContent.size)

        // Then
        assertThat(result.capacity()).isEqualTo(fakeContent.size)
        assertThat(result.bytes()).isEqualTo(fakeContent)
    }

    @Test
    fun `M return an empty buffer W readIntoDirectBuffer() {stream is empty}`(
        forge: Forge
    ) {
        // Given
        val fakeHint = forge.anInt(min = 0, max = MAX_CONTENT_BYTES)

        // When
        val result = readIntoDirectBuffer(ByteArrayInputStream(ByteArray(0)), fakeHint)

        // Then
        assertThat(result.isDirect).isTrue()
        assertThat(result.capacity()).isEqualTo(0)
    }

    @Test
    fun `M leave the stream open W readIntoDirectBuffer()`() {
        // Given
        var closed = false
        val stream = object : FilterInputStream(ByteArrayInputStream(fakeContent)) {
            override fun close() {
                closed = true
                super.close()
            }
        }

        // When
        readIntoDirectBuffer(stream, fakeContent.size)

        // Then
        assertThat(closed).isFalse()
    }

    @Test
    fun `M let the failure reach the caller W readIntoDirectBuffer() {stream fails to read}`() {
        // Given
        val fakeFailure = IOException()
        val stream = object : InputStream() {
            override fun read(): Int = throw fakeFailure
        }

        // When / Then
        assertThatThrownBy { readIntoDirectBuffer(stream, fakeContent.size) }.isSameAs(fakeFailure)
    }

    private fun ByteBuffer.bytes(): ByteArray {
        val copy = duplicate()
        return ByteArray(copy.remaining()).also { copy.get(it) }
    }

    private companion object {
        // Several chunks of the read.
        const val MIN_CONTENT_BYTES = 40_001
        const val MAX_CONTENT_BYTES = 120_000
        const val BYTE_VALUES = 256
        const val SHORT_READ_BYTES = 200
    }
}
