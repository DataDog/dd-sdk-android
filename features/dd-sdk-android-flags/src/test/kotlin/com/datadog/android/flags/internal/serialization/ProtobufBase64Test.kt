/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.serialization

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.util.Base64
import kotlin.random.Random

internal class ProtobufBase64Test {

    @ParameterizedTest
    @ValueSource(strings = ["+/+/", "-_-_", "-/+_"])
    fun `M accept both alphabets W decode()`(text: String) {
        // Then
        assertThat(ProtobufBase64.decode(text)).containsExactly(0xFB, 0xFF, 0xBF)
    }

    @Test
    fun `M make padding optional and skip white space W decode()`() {
        // Then
        assertThat(ProtobufBase64.decode("AA==")).containsExactly(0x00)
        assertThat(ProtobufBase64.decode("AA")).containsExactly(0x00)
        assertThat(ProtobufBase64.decode("AAE")).containsExactly(0x00, 0x01)
        // Like the browser, `=` ends a group anywhere.
        assertThat(ProtobufBase64.decode("QQ==QQ==")).containsExactly(0x41, 0x41)
        assertThat(ProtobufBase64.decode(" A\tA\r\n= =")).containsExactly(0x00)
        assertThat(ProtobufBase64.decode("")).isEmpty()
    }

    // Any other character, and a last group with one character only, are rejected.
    @ParameterizedTest
    @ValueSource(strings = ["A", "AAAAA", "AA=A", "AA*A", "AA.A", "AA\u0000A", "AÀ", "AA%3D"])
    fun `M return null W decode() {invalid text}`(text: String) {
        // Then
        assertThat(ProtobufBase64.decode(text)).isNull()
    }

    @Test
    fun `M match the JDK W encode() and decode()`() {
        val random = Random(seed = 42)
        for (size in 0..64) {
            // Given
            val bytes = random.nextBytes(size)
            val standard = Base64.getEncoder().encodeToString(bytes)

            // Then
            assertThat(ProtobufBase64.encode(bytes)).isEqualTo(standard)
            assertThat(ProtobufBase64.decode(standard)).isEqualTo(bytes)
            assertThat(ProtobufBase64.decode(Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)))
                .isEqualTo(bytes)
            assertThat(ProtobufBase64.decode(Base64.getMimeEncoder().encodeToString(bytes))).isEqualTo(bytes)
        }
    }
}
