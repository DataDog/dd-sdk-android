/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.net

import com.datadog.android.sessionreplay.forge.ForgeConfigurator
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import okio.BufferedSink
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.eq
import org.mockito.kotlin.verify
import org.mockito.quality.Strictness
import java.io.IOException

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(ForgeConfigurator::class)
internal class RequestBodyExtTest {

    @Mock
    lateinit var mockSink: BufferedSink

    private lateinit var fakeBytes: ByteArray

    private lateinit var fakeLargeBytes: ByteArray

    @BeforeEach
    fun `set up`(forge: Forge) {
        fakeBytes = forge.anAlphabeticalString(size = forge.anInt(min = 1, max = 32 * 1024)).toByteArray()
        fakeLargeBytes = forge.anAlphabeticalString(
            size = forge.anInt(min = 64 * 1024, max = 1024 * 1024)
        ).toByteArray()
    }

    @Test
    fun `M write content in bounded pieces W writeTo() {body with bounded writes}`() {
        // Given
        val body = fakeLargeBytes.toRequestBodyWithBoundedWrites(null)

        // When
        body.writeTo(mockSink)

        // Then
        val offsetCaptor = argumentCaptor<Int>()
        val byteCountCaptor = argumentCaptor<Int>()
        verify(mockSink, atLeastOnce())
            .write(eq(fakeLargeBytes), offsetCaptor.capture(), byteCountCaptor.capture())
        val byteCounts = byteCountCaptor.allValues
        assertThat(byteCounts).allMatch { it <= 8 * 1024 }
        assertThat(byteCounts.sum()).isEqualTo(fakeLargeBytes.size)
        assertThat(offsetCaptor.allValues).isEqualTo(byteCounts.runningFold(0) { acc, n -> acc + n }.dropLast(1))
    }

    @Test
    fun `M return body bytes W toByteArray() {single large part with bounded writes}`() {
        // Given
        val body = fakeLargeBytes.toRequestBodyWithBoundedWrites(null)

        // When
        val result = body.toByteArray()

        // Then
        assertThat(result).isEqualTo(fakeLargeBytes)
    }

    @Test
    fun `M return body bytes W toByteArray() {known content length}`() {
        // Given
        val body = fakeBytes.toRequestBody()

        // When
        val result = body.toByteArray()

        // Then
        assertThat(result).isEqualTo(fakeBytes)
    }

    @Test
    fun `M return same bytes as Buffer W toByteArray() {multipart body}`(forge: Forge) {
        // Given
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart(
                name = forge.anAlphabeticalString(),
                filename = forge.anAlphabeticalString(),
                body = fakeBytes.toRequestBody()
            )
            .addFormDataPart(
                name = forge.anAlphabeticalString(),
                filename = forge.anAlphabeticalString(),
                body = forge.anAlphabeticalString().toRequestBody("application/json".toMediaType())
            )
            .build()

        // When
        val result = body.toByteArray()

        // Then
        assertThat(result).isEqualTo(Buffer().also { body.writeTo(it) }.readByteArray())
    }

    @Test
    fun `M return body bytes W toByteArray() {unknown content length}`() {
        // Given
        val body = FakeRequestBody(fakeBytes, declaredLength = -1L)

        // When
        val result = body.toByteArray()

        // Then
        assertThat(result).isEqualTo(fakeBytes)
    }

    @Test
    fun `M throw IOException W toByteArray() {body larger than declared length}`() {
        // Given
        val body = FakeRequestBody(fakeBytes, declaredLength = fakeBytes.size - 1L)

        // When / Then
        assertThatThrownBy { body.toByteArray() }.isInstanceOf(IOException::class.java)
    }

    @Test
    fun `M throw IOException W toByteArray() {body smaller than declared length}`() {
        // Given
        val body = FakeRequestBody(fakeBytes, declaredLength = fakeBytes.size + 1L)

        // When / Then
        assertThatThrownBy { body.toByteArray() }.isInstanceOf(IOException::class.java)
    }

    private class FakeRequestBody(
        private val bytes: ByteArray,
        private val declaredLength: Long
    ) : RequestBody() {
        override fun contentType(): MediaType? = null

        override fun contentLength(): Long = declaredLength

        override fun writeTo(sink: BufferedSink) {
            sink.write(bytes)
        }
    }
}
