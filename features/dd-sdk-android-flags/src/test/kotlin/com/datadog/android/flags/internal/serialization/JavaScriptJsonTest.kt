/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.serialization

import com.google.gson.JsonArray
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.math.BigDecimal
import java.math.BigInteger
import java.util.Random

internal class JavaScriptJsonTest {

    // The expected texts are what `String(Number(value))` gives in a browser.
    @ParameterizedTest
    @CsvSource(
        "30.0, 30",
        "-30.0, -30",
        "-0.0, 0",
        "0.5, 0.5",
        "0.1, 0.1",
        "100.0, 100",
        "-1.5, -1.5",
        "123456.789, 123456.789",
        "0.30000000000000004, 0.30000000000000004",
        "0.000001, 0.000001",
        "0.000012345, 0.000012345",
        "1e-7, 1e-7",
        "1.5e-7, 1.5e-7",
        "123e-20, 1.23e-18",
        "1e20, 100000000000000000000",
        "123456789012345680000, 123456789012345680000",
        "1e21, 1e+21",
        "1.5e21, 1.5e+21",
        "2e23, 2e+23",
        "9007199254740993, 9007199254740992",
        "1.7976931348623157e308, 1.7976931348623157e+308",
        "4.9e-324, 5e-324"
    )
    fun `M write the number as JavaScript does W numberText()`(value: Double, expected: String) {
        // When
        val text = JavaScriptJson.numberText(value)

        // Then
        assertThat(text).isEqualTo(expected)
    }

    @Test
    fun `M write the special values as JavaScript does W numberText()`() {
        // Then
        assertThat(JavaScriptJson.numberText(Double.NaN)).isEqualTo("NaN")
        assertThat(JavaScriptJson.numberText(Double.POSITIVE_INFINITY)).isEqualTo("Infinity")
        assertThat(JavaScriptJson.numberText(Double.NEGATIVE_INFINITY)).isEqualTo("-Infinity")
    }

    @Test
    fun `M read back the same Double W numberText() {random values}`() {
        // Given
        val random = Random(SEED)
        val values = List(VALUE_COUNT) { Double.fromBits(random.nextLong()) }.filter { it.isFinite() }

        // When
        val texts = values.map { JavaScriptJson.numberText(it) }

        // Then
        texts.zip(values).forEach { (text, value) -> assertThat(text.toDouble()).isEqualTo(value) }
    }

    @Test
    fun `M write each number type W stringify()`() {
        // Then
        assertThat(JavaScriptJson.stringify(JsonPrimitive(30))).isEqualTo("30")
        assertThat(JavaScriptJson.stringify(JsonPrimitive(30L))).isEqualTo("30")
        assertThat(JavaScriptJson.stringify(JsonPrimitive(30.0))).isEqualTo("30")
        assertThat(JavaScriptJson.stringify(JsonPrimitive(BigDecimal("1.10")))).isEqualTo("1.1")
        assertThat(JavaScriptJson.stringify(JsonParser.parseString("1e2"))).isEqualTo("100")
        // A Float is written as the Double with the same value, as a JavaScript number would hold it.
        assertThat(JavaScriptJson.stringify(JsonPrimitive(0.1f))).isEqualTo("0.10000000149011612")
    }

    @Test
    fun `M write null W stringify() {NaN or infinite number}`() {
        // Then
        assertThat(JavaScriptJson.stringify(JsonPrimitive(Double.NaN))).isEqualTo("null")
        assertThat(JavaScriptJson.stringify(JsonPrimitive(Double.POSITIVE_INFINITY))).isEqualTo("null")
        assertThat(JavaScriptJson.stringify(JsonPrimitive(Double.NEGATIVE_INFINITY))).isEqualTo("null")
    }

    @Test
    fun `M write the nearest Double W stringify() {integer above 2^53}`() {
        // Then
        assertThat(JavaScriptJson.stringify(JsonPrimitive(9_007_199_254_740_992L))).isEqualTo("9007199254740992")
        assertThat(JavaScriptJson.stringify(JsonPrimitive(9_007_199_254_740_993L))).isEqualTo("9007199254740992")
        assertThat(JavaScriptJson.stringify(JsonPrimitive(Long.MAX_VALUE))).isEqualTo("9223372036854776000")
        assertThat(JavaScriptJson.stringify(JsonPrimitive(Long.MIN_VALUE))).isEqualTo("-9223372036854776000")
        assertThat(JavaScriptJson.stringify(JsonPrimitive(BigInteger.ONE.shiftLeft(70))))
            .isEqualTo("1.1805916207174113e+21")
        assertThat(JavaScriptJson.stringify(JsonPrimitive(BigInteger.ONE.shiftLeft(1024)))).isEqualTo("null")
    }

    @Test
    fun `M write booleans, null, arrays and objects W stringify()`() {
        // Given
        val value = JsonObject().apply {
            addProperty("b", 2.50)
            add("none", JsonNull.INSTANCE)
            add(
                "a",
                JsonObject().apply {
                    add(
                        "items",
                        JsonArray().apply {
                            add(1e21)
                            add("x")
                            add(true)
                            add(JsonNull.INSTANCE)
                            add(Double.NaN)
                        }
                    )
                }
            )
            add("empty", JsonObject())
            add("list", JsonArray())
        }

        // When
        val text = JavaScriptJson.stringify(value)

        // Then
        assertThat(text).isEqualTo(
            """{"b":2.5,"none":null,"a":{"items":[1e+21,"x",true,null,null]},"empty":{},"list":[]}"""
        )
    }

    @Test
    fun `M escape strings as JavaScript does W stringify()`() {
        // Given
        val value = JsonPrimitive(
            "q\" b\\ n\n t\t r\r b\b f\u000C c\u0001\u001f " +
                "p\u2028\u2029 e\u00e9 s\uD83D\uDE00 h\uD800 l\uDC00"
        )

        // When
        val text = JavaScriptJson.stringify(value)

        // Then
        assertThat(text).isEqualTo(
            "\"q\\\" b\\\\ n\\n t\\t r\\r b\\b f\\f c\\u0001\\u001f " +
                "p\u2028\u2029 e\u00e9 s\uD83D\uDE00 h\\ud800 l\\udc00\""
        )
    }

    private companion object {
        const val SEED = 20261201L
        const val VALUE_COUNT = 5_000
    }
}
