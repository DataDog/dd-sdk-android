/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.function.ThrowingSupplier
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import java.math.BigDecimal
import java.time.Duration
import java.util.Random

/**
 * The conversions where JavaScript and Kotlin differ. The expected texts are those of the server's evaluator, which
 * prints a 64-bit float with Rust's `Display` and parses numbers with Rust's `f64::from_str`.
 */
internal class RulesValuesTest {

    @ParameterizedTest(name = "{0} prints as {1}")
    @MethodSource("doubleTexts")
    fun `M print like the server W formatDouble()`(value: Double, expected: String) {
        // When
        val text = RulesValues.formatDouble(value)

        // Then
        assertThat(text).isEqualTo(expected)
    }

    @Test
    fun `M print the shortest digits W formatDouble() {largest and smallest Double}`() {
        // When
        val largest = RulesValues.formatDouble(Double.MAX_VALUE)
        val smallest = RulesValues.formatDouble(Double.MIN_VALUE)

        // Then
        // Rust prints the 17 shortest digits, then zeros. Java's Double.toString uses exponents.
        assertThat(largest).isEqualTo("17976931348623157" + "0".repeat(292))
        assertThat(smallest).isEqualTo("0." + "0".repeat(323) + "5")
    }

    @ParameterizedTest(name = "{0} prints as {1}")
    @MethodSource("longTexts")
    fun `M print a Long as the nearest Double W toConditionString()`(value: Long, expected: String) {
        // When
        val text = RulesValues.toConditionString(value)

        // Then
        // The server parses a JSON number as a 64-bit float, so a Long above 2^53 loses digits there too.
        assertThat(text).isEqualTo(expected)
    }

    @ParameterizedTest(name = "\"{0}\" parses as {1}")
    @MethodSource("numberTexts")
    fun `M parse like the server W parseNumber()`(text: String, expected: Double?) {
        // When
        val number = RulesValues.parseNumber(text)

        // Then
        when {
            expected == null -> assertThat(number).isNull()
            expected.isNaN() -> assertThat(number).isNaN()
            else -> assertThat(number).isEqualTo(expected)
        }
    }

    @Test
    fun `M reject a long invalid text in linear time W parseNumber()`() {
        // Given
        // A context string has no length limit. Every split of these digits between two repetitions took seconds.
        val text = "1".repeat(20_000) + "x"

        // When
        val number = assertTimeoutPreemptively(
            Duration.ofSeconds(1),
            ThrowingSupplier { RulesValues.parseNumber(text) }
        )

        // Then
        assertThat(number).isNull()
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `M not read a boolean as a number W toConditionNumber()`(value: Boolean) {
        // When
        val number = RulesValues.toConditionNumber(value)

        // Then
        assertThat(number).isNull()
    }

    @ParameterizedTest(name = "{0} is the variation text {1}")
    @MethodSource("variationTexts")
    fun `M keep a short text that reads back W numericVariationText()`(value: Double, expected: String) {
        // When
        val text = RulesValues.numericVariationText(value)

        // Then
        assertThat(text).isEqualTo(expected)
        assertThat(text.toDouble()).isEqualTo(value)
    }

    @Test
    fun `M print a decimal that reads back W formatDouble() {random values}`() {
        // Given
        val random = Random(RANDOM_SEED)

        repeat(RANDOM_VALUES) {
            // When
            val value = Double.fromBits(random.nextLong())
            if (!value.isFinite()) return@repeat
            val text = RulesValues.formatDouble(value)

            // Then
            assertThat(BigDecimal(text).toDouble()).describedAs("$value as $text").isEqualTo(value)
            assertThat(text).doesNotContain("E", "e")
        }
    }

    private companion object {
        const val RANDOM_SEED = 42L
        const val RANDOM_VALUES = 2_000

        @JvmStatic
        fun doubleTexts(): List<Arguments> = listOf(
            Arguments.of(30.0, "30"),
            Arguments.of(-30.0, "-30"),
            Arguments.of(0.0, "0"),
            // JavaScript prints `0`.
            Arguments.of(-0.0, "-0"),
            Arguments.of(1.5, "1.5"),
            Arguments.of(0.1, "0.1"),
            Arguments.of(2.5, "2.5"),
            Arguments.of(123_456_789.0, "123456789"),
            // JavaScript prints `1e+21` and `1e-7`.
            Arguments.of(1e21, "1000000000000000000000"),
            Arguments.of(1e-7, "0.0000001"),
            // 2^53 + 1 is not a Double: it reads as 2^53.
            Arguments.of(9_007_199_254_740_993.0, "9007199254740992"),
            // Java's Double.toString on JDK 17 prints 1.15292150460684698E18 and 9.999999999999999E22.
            Arguments.of(Math.pow(2.0, 60.0), "1152921504606847000"),
            Arguments.of(1e23, "100000000000000000000000"),
            // Ties between two shortest decimals: Rust goes away from zero, Java and JavaScript to the even digit.
            Arguments.of(900_000_000_000_000.25, "900000000000000.3"),
            Arguments.of(-900_000_000_000_000.25, "-900000000000000.3"),
            Arguments.of(123_456_789_012_345.625, "123456789012345.63"),
            Arguments.of(Double.NaN, "NaN"),
            // JavaScript prints `Infinity` and `-Infinity`.
            Arguments.of(Double.POSITIVE_INFINITY, "inf"),
            Arguments.of(Double.NEGATIVE_INFINITY, "-inf")
        )

        @JvmStatic
        fun longTexts(): List<Arguments> = listOf(
            Arguments.of(30L, "30"),
            Arguments.of(-30L, "-30"),
            Arguments.of(9_007_199_254_740_992L, "9007199254740992"),
            // 2^53 + 1 and 2^63 - 1 are not Doubles: they read as 2^53 and 2^63.
            Arguments.of(9_007_199_254_740_993L, "9007199254740992"),
            Arguments.of(Long.MAX_VALUE, "9223372036854776000"),
            Arguments.of(Long.MIN_VALUE, "-9223372036854776000")
        )

        @JvmStatic
        fun numberTexts(): List<Arguments> = listOf(
            Arguments.of("42", 42.0),
            Arguments.of("-5", -5.0),
            Arguments.of("+5", 5.0),
            Arguments.of("5.", 5.0),
            Arguments.of(".5", 0.5),
            Arguments.of("00012", 12.0),
            Arguments.of("1e3", 1000.0),
            Arguments.of("1E3", 1000.0),
            Arguments.of("1.5e-3", 0.0015),
            Arguments.of("1e400", Double.POSITIVE_INFINITY),
            Arguments.of("-1e400", Double.NEGATIVE_INFINITY),
            Arguments.of("1e-400", 0.0),
            // The browser SDK does not read these special values as numbers.
            Arguments.of("NaN", Double.NaN),
            Arguments.of("nan", Double.NaN),
            Arguments.of("inf", Double.POSITIVE_INFINITY),
            Arguments.of("+inf", Double.POSITIVE_INFINITY),
            Arguments.of("INF", Double.POSITIVE_INFINITY),
            Arguments.of("Infinity", Double.POSITIVE_INFINITY),
            Arguments.of("-Infinity", Double.NEGATIVE_INFINITY),
            Arguments.of("0x10", null),
            Arguments.of("0b1", null),
            Arguments.of("1_000", null),
            Arguments.of("1,5", null),
            Arguments.of(" 1", null),
            Arguments.of("1 ", null),
            Arguments.of("", null),
            Arguments.of(".", null),
            Arguments.of("1e", null),
            Arguments.of("e5", null),
            Arguments.of("1.5d", null),
            Arguments.of("١٢", null)
        )

        @JvmStatic
        fun variationTexts(): List<Arguments> = listOf(
            Arguments.of(3.0, "3"),
            Arguments.of(30.0, "30"),
            Arguments.of(2.5, "2.5"),
            Arguments.of(3.1415926, "3.1415926"),
            Arguments.of(-0.0, "-0.0"),
            // A whole value keeps its exact digits, up to 64 characters with the sign, so FlagValueConverter reads it.
            Arguments.of(1_152_921_504_606_846_976.0, "1152921504606846976"),
            Arguments.of(-1_152_921_504_606_846_976.0, "-1152921504606846976"),
            Arguments.of(1e20, "100000000000000000000"),
            Arguments.of(1e63, "1000000000000000057857959942726969827393378689175040438172647424"),
            Arguments.of(-1e63, "-1E+63"),
            Arguments.of(1e300, "1E+300"),
            Arguments.of(1e-7, "1E-7")
        )
    }
}
