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
import java.io.IOException

@Extensions(
    ExtendWith(ForgeExtension::class)
)
@ForgeConfiguration(ForgeConfigurator::class)
internal class RequestBodyExtTest {

    private lateinit var fakeBytes: ByteArray

    @BeforeEach
    fun `set up`(forge: Forge) {
        fakeBytes = forge.anAlphabeticalString(size = forge.anInt(min = 1, max = 32 * 1024)).toByteArray()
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
