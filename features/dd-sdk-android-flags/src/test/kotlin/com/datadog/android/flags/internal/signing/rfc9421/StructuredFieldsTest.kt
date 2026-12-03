/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing.rfc9421

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Test
import java.time.Duration

internal class StructuredFieldsTest {

    @Test
    fun `M serialize the parsed form again W dictionary() + serialize()`() {
        // Given
        val text = "ffe=( \"@status\"  \"x\";req );created=1;n=\"a\\\"b\";t=tok:/x;b=:AQI=:;d=-1.50;f=?0;e"

        // When
        val inner = StructuredFields.dictionary(text, RULE).single().second as SfMember.InnerList

        // Then
        assertThat(StructuredFields.serialize(inner))
            .isEqualTo("(\"@status\" \"x\";req);created=1;n=\"a\\\"b\";t=tok:/x;b=:AQI=:;d=-1.5;f=?0;e")
    }

    @Test
    fun `M keep every member of a duplicate key W dictionary()`() {
        // When
        val members = StructuredFields.dictionary("ffe=1, other=:AA==:,\tffe=2", RULE)

        // Then
        assertThat(members.map { it.first }).isEqualTo(listOf("ffe", "other", "ffe"))
    }

    @Test
    fun `M accept an empty line W dictionary()`() {
        // When / Then
        assertThat(StructuredFields.dictionary("  ", RULE)).isEmpty()
    }

    @Test
    fun `M decode canonical base64 W dictionary() {byte sequence}`() {
        // When
        val item = StructuredFields.dictionary("a=:AQI=:", RULE).single().second as SfMember.Item

        // Then
        assertThat((item.value as SfBareItem.Bytes).value).isEqualTo(byteArrayOf(1, 2))
    }

    @Test
    fun `M fail with the caller rule W dictionary() {input outside RFC 8941}`() {
        // Given
        val invalid = listOf(
            "ffe=(\"a\");p=1;p=2",
            "Ffe=1",
            "ffe=1,",
            "ffe=1 ,ffe=2 x",
            "ffe=\"é\"",
            "ffe=\"a\\n\"",
            "ffe=(\"a\"\"b\")",
            "ffe=1234567890123456",
            "ffe=1.2345",
            "ffe=1234567890123.1",
            "ffe=:A===:",
            "ffe=:A:",
            "ffe=:AQI:",
            "ffe=:AQJ=:",
            "ffe=:AQ-_:",
            "ffe=:AQ I=:",
            "ffe=:a-b:",
            "ffe=?2",
            "ffe=(\"a\"",
            "ffe=@"
        )

        // When / Then
        invalid.forEach { text ->
            assertThatThrownBy { StructuredFields.dictionary(text, RULE) }
                .describedAs(text)
                .isInstanceOfSatisfying(SigningCheckException::class.java) { assertThat(it.rule).isEqualTo(RULE) }
        }
    }

    @Test
    fun `M fail with the caller rule W dictionary() {decimal without fraction or tab in string}`() {
        // Given
        val invalid = listOf("ffe=1.", "ffe=\"a\tb\"")

        // When / Then
        invalid.forEach { text ->
            assertThatThrownBy { StructuredFields.dictionary(text, RULE) }
                .describedAs(text)
                .isInstanceOfSatisfying(SigningCheckException::class.java) { assertThat(it.rule).isEqualTo(RULE) }
        }
    }

    @Test
    fun `M parse in linear time W dictionary() {many distinct parameters}`() {
        // Given
        val line = "other=1" + (0 until 50_000).joinToString("") { ";k$it" }

        // When / Then
        assertTimeoutPreemptively(Duration.ofSeconds(2)) {
            assertThat(StructuredFields.dictionary(line, RULE)).hasSize(1)
        }
    }

    companion object {
        private const val RULE = ResponseSigningV1.SIGNATURE_INPUT_SYNTAX
    }
}
