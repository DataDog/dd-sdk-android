/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.evaluation

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

internal class JavaScriptContextEqualityTest {

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "30|30.0", "30|3e1", "0.1|0.10", "9007199254740993|9007199254740992", "-0|0", "1e400|1e999",
            "\"a\"|\"a\"", "true|true", "null|null", "[]|[]", "{}|{}", "[1,[2,{\"a\":null}]]|[1.0,[2,{\"a\":null}]]",
            "{\"a\":1,\"b\":[true]}|{\"b\":[true],\"a\":1.0}"
        ]
    )
    fun `M return true W equal() {values equal in JavaScript}`(saved: String, current: String) {
        // When / Then
        assertThat(JavaScriptContextEquality.equal(context(saved), context(current))).isTrue()
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "30|\"30\"", "1|true", "0|false", "\"\"|null", "0|null", "[]|{}", "[1,2]|[2,1]", "[1]|[1,1]",
            "{\"a\":1}|{\"a\":1,\"b\":1}", "{\"a\":null}|{}", "\"User\"|\"user\"", "9007199254740994|9007199254740992"
        ]
    )
    fun `M return false W equal() {values not equal in JavaScript}`(saved: String, current: String) {
        // When / Then
        assertThat(JavaScriptContextEquality.equal(context(saved), context(current))).isFalse()
        assertThat(JavaScriptContextEquality.equal(context(current), context(saved))).isFalse()
    }

    @Test
    fun `M return false W equal() {NaN}`() {
        // Given
        // Gson's JsonPrimitive.equals treats NaN as equal to NaN. JavaScript does not.
        val nan = JsonObject().apply { addProperty("value", Double.NaN) }

        // When / Then
        assertThat(nan).isEqualTo(nan.deepCopy())
        assertThat(JavaScriptContextEquality.equal(nan, nan.deepCopy())).isFalse()
        assertThat(JavaScriptContextEquality.equal(nan, context("null"))).isFalse()
    }

    @Test
    fun `M round integers to doubles W equal() {longs above 2^53}`() {
        // Given
        // Gson compares two integers exactly. JavaScript reads both as the same double.
        val saved = JsonObject().apply { addProperty("value", 9_007_199_254_740_993L) }
        val current = JsonObject().apply { addProperty("value", 9_007_199_254_740_992L) }

        // When / Then
        assertThat(saved).isNotEqualTo(current)
        assertThat(JavaScriptContextEquality.equal(saved, current)).isTrue()
    }

    @Test
    fun `M compare the targeting key as a string W equal()`() {
        // When / Then
        assertThat(JavaScriptContextEquality.equal(targetingKey("\"user-1\""), targetingKey("\"user-1\""))).isTrue()
        assertThat(JavaScriptContextEquality.equal(targetingKey("\"1\""), targetingKey("1"))).isFalse()
        assertThat(JavaScriptContextEquality.equal(targetingKey("\"\""), JsonObject())).isFalse()
    }

    private fun context(value: String): JsonObject =
        JsonParser.parseString("""{"targetingKey":"subject","value":$value}""").asJsonObject

    private fun targetingKey(value: String): JsonObject =
        JsonParser.parseString("""{"targetingKey":$value}""").asJsonObject
}
