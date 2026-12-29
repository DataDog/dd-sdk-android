/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
package com.datadog.android.cronet.internal

import com.datadog.android.api.instrumentation.network.HttpBodySnapshot
import com.datadog.android.internal.network.HttpSpec
import com.datadog.android.utils.forge.Configurator
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.IntForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.quality.Strictness
import java.nio.ByteBuffer

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(Configurator::class)
internal class CronetResponseBodyCaptureTest {

    @Mock
    lateinit var mockReportError: (() -> String) -> Unit

    private lateinit var testedCapture: CronetResponseBodyCapture

    @BeforeEach
    fun `set up`() {
        testedCapture = CronetResponseBodyCapture(mockReportError)
    }

    @Test
    fun `M capture the whole body W snapshot() {small buffer, cleared between reads}`(
        @StringForgery fakeBody: String,
        @IntForgery(min = 1, max = 8) fakeBufferSize: Int
    ) {
        // Given
        val fakeBytes = fakeBody.toByteArray()
        val fakeBuffer = ByteBuffer.allocateDirect(fakeBufferSize)

        // When
        fakeBytes.asList().chunked(fakeBufferSize).forEach {
            fakeBuffer.clear()
            readInto(fakeBuffer, it.toByteArray())
        }
        val result = checkNotNull(testedCapture.snapshot(MAX_BYTES, null))

        // Then
        assertThat(result.bytes).isEqualTo(fakeBytes)
        assertThat(result.isTruncated).isFalse()
    }

    @Test
    fun `M capture only the new bytes W snapshot() {buffer not cleared between reads}`(
        @StringForgery fakePrefix: String,
        @StringForgery fakeFirstChunk: String,
        @StringForgery fakeSecondChunk: String
    ) {
        // Given
        val fakeBuffer = ByteBuffer.allocateDirect(BUFFER_SIZE)
        fakeBuffer.put(fakePrefix.toByteArray())

        // When
        readInto(fakeBuffer, fakeFirstChunk.toByteArray())
        readInto(fakeBuffer, fakeSecondChunk.toByteArray())
        val result = checkNotNull(testedCapture.snapshot(MAX_BYTES, null))

        // Then
        assertThat(result.string()).isEqualTo(fakeFirstChunk + fakeSecondChunk)
    }

    @Test
    fun `M not modify the buffer W onReadCompleted()`(@StringForgery fakeChunk: String) {
        // Given
        val fakeBuffer = ByteBuffer.allocateDirect(BUFFER_SIZE)
        val fakeBytes = fakeChunk.toByteArray()

        // When
        readInto(fakeBuffer, fakeBytes)

        // Then
        assertThat(fakeBuffer.position()).isEqualTo(fakeBytes.size)
        assertThat(fakeBuffer.limit()).isEqualTo(BUFFER_SIZE)
    }

    @Test
    fun `M return an empty body W snapshot() {nothing was read}`() {
        // When
        val result = checkNotNull(testedCapture.snapshot(MAX_BYTES, null))

        // Then
        assertThat(result.bytes).isEmpty()
        assertThat(result.isTruncated).isFalse()
    }

    @Test
    fun `M not flag as truncated W snapshot() {body of exactly the maximum size}`(forge: Forge) {
        // Given
        val fakeBytes = ByteArray(MAX_BYTES.toInt()) { forge.anInt().toByte() }

        // When
        readAll(fakeBytes)
        val result = checkNotNull(testedCapture.snapshot(MAX_BYTES, null))

        // Then
        assertThat(result.bytes).isEqualTo(fakeBytes)
        assertThat(result.isTruncated).isFalse()
    }

    @Test
    fun `M keep only the beginning W snapshot() {body over the maximum size}`(
        forge: Forge,
        @IntForgery(min = 1, max = 100_000) fakeExtraSize: Int
    ) {
        // Given
        val fakeBytes = ByteArray(MAX_BYTES.toInt() + fakeExtraSize) { forge.anInt().toByte() }

        // When
        readAll(fakeBytes)
        val result = checkNotNull(testedCapture.snapshot(MAX_BYTES, null))

        // Then
        assertThat(result.bytes).isEqualTo(fakeBytes.copyOf(MAX_BYTES.toInt()))
        assertThat(result.isTruncated).isTrue()
    }

    @Test
    fun `M keep only the requested bytes W snapshot() {maxBytes lower than the body size}`(
        @StringForgery(regex = "[a-z]{20,40}") fakeBody: String,
        @IntForgery(min = 1, max = 20) fakeMaxBytes: Int
    ) {
        // Given
        readAll(fakeBody.toByteArray())

        // When
        val result = checkNotNull(testedCapture.snapshot(fakeMaxBytes.toLong(), null))

        // Then
        assertThat(result.string()).isEqualTo(fakeBody.take(fakeMaxBytes))
        assertThat(result.isTruncated).isTrue()
    }

    @Test
    fun `M decode with the declared charset W snapshot()`(
        @StringForgery(regex = "[à-ü]{4,16}") fakeBody: String
    ) {
        // Given
        val fakeContentType = "${HttpSpec.ContentType.APPLICATION_JSON}; charset=ISO-8859-1"
        readAll(fakeBody.toByteArray(Charsets.ISO_8859_1))

        // When
        val result = checkNotNull(testedCapture.snapshot(MAX_BYTES, fakeContentType))

        // Then
        assertThat(result.contentType).isEqualTo(fakeContentType)
        assertThat(result.string()).isEqualTo(fakeBody)
    }

    @Test
    fun `M drop the body and report once W onReadCompleted() {unknown start of the new bytes}`(
        @StringForgery fakeFirstChunk: String,
        @StringForgery fakeMissedChunk: String,
        @StringForgery fakeLastChunk: String
    ) {
        // Given
        val fakeBuffer = ByteBuffer.allocateDirect(BUFFER_SIZE)
        readInto(fakeBuffer, fakeFirstChunk.toByteArray())

        // When
        repeat(2) {
            fakeBuffer.put(fakeMissedChunk.toByteArray())
            testedCapture.onReadCompleted(fakeBuffer)
        }
        readInto(fakeBuffer, fakeLastChunk.toByteArray())

        // Then
        assertThat(testedCapture.snapshot(MAX_BYTES, null)).isNull()
        verifyErrorReportedOnce()
    }

    @Test
    fun `M drop the body and report W onReadCompleted() {position moved backwards}`(
        @StringForgery fakeChunk: String
    ) {
        // Given
        val fakeBuffer = ByteBuffer.allocateDirect(BUFFER_SIZE)
        fakeBuffer.put(fakeChunk.toByteArray())
        testedCapture.onRead(fakeBuffer)
        fakeBuffer.clear()

        // When
        testedCapture.onReadCompleted(fakeBuffer)

        // Then
        assertThat(testedCapture.snapshot(MAX_BYTES, null)).isNull()
        verifyErrorReportedOnce()
    }

    @Test
    fun `M drop the body and report W onReadCompleted() {null buffer}`() {
        // Given
        testedCapture.onRead(ByteBuffer.allocateDirect(BUFFER_SIZE))

        // When
        testedCapture.onReadCompleted(null)

        // Then
        assertThat(testedCapture.snapshot(MAX_BYTES, null)).isNull()
        verifyErrorReportedOnce()
    }

    @Test
    fun `M not report any error W onReadCompleted() {consistent reads}`(@StringForgery fakeBody: String) {
        // When
        readAll(fakeBody.toByteArray())

        // Then
        verifyNoInteractions(mockReportError)
    }

    private fun readAll(bytes: ByteArray) {
        val buffer = ByteBuffer.allocateDirect(BUFFER_SIZE)
        for (start in bytes.indices step BUFFER_SIZE) {
            buffer.clear()
            readInto(buffer, bytes.copyOfRange(start, minOf(start + BUFFER_SIZE, bytes.size)))
        }
    }

    private fun readInto(buffer: ByteBuffer, chunk: ByteArray) {
        testedCapture.onRead(buffer)
        buffer.put(chunk)
        testedCapture.onReadCompleted(buffer)
    }

    private fun verifyErrorReportedOnce() {
        argumentCaptor<() -> String> {
            verify(mockReportError).invoke(capture())
            assertThat(firstValue()).isEqualTo(CronetResponseBodyCapture.ERROR_INCONSISTENT_READ)
        }
    }

    private companion object {
        const val MAX_BYTES = HttpBodySnapshot.DEFAULT_MAX_BODY_BYTES
        const val BUFFER_SIZE = 32 * 1024
    }
}
