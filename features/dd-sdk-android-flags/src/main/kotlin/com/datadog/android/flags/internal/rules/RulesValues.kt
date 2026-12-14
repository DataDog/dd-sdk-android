/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.util.Locale

/**
 * Converts attribute values for conditions, with the rules of the server's evaluator, which reads every number as a
 * 64-bit float. So a [Long] is the nearest [Double] for every condition, string conditions and sharding included.
 */
internal object RulesValues {

    // 2^53. Below this magnitude, a whole Double prints as its integer digits.
    private const val EXACT_DOUBLE_LIMIT = 9_007_199_254_740_992.0

    // A Double needs at most 17 significant digits to read back as the same Double.
    private const val MAX_SIGNIFICANT_DIGITS = 17

    // The longest whole value, sign included, that FlagValueConverter checks against the exact value of its Double.
    private const val MAX_EXACT_LENGTH = 64

    // The grammar of the server's number parsing, without the special values: ASCII digits only, no whitespace,
    // no hexadecimal, no digit separators. The digits after the integer digits need a `.`, so a long invalid text
    // does not backtrack over every split of its digits.
    private val DECIMAL_NUMBER = Regex("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?")
    private val SPECIAL_NUMBER = Regex("[+-]?(?:inf|infinity|nan)")

    /**
     * Returns the text that string conditions and sharding compare: a string as is, `true` or `false`, and a number
     * as the server prints its 64-bit float ([formatDouble]). A [Long] above 2^53 loses digits, as on the server:
     * `9007199254740993` is `9007199254740992`. Returns null for null, objects, arrays and unsupported values.
     */
    fun toConditionString(value: Any?): String? = when (value) {
        is String -> value
        is Boolean -> value.toString()
        is Long -> formatDouble(value.toDouble())
        is Double -> formatDouble(value)
        else -> null
    }

    /**
     * Returns the number that numeric conditions compare: a [Double], a [Long] as the nearest [Double], or a string
     * that the server's evaluator parses as a number ([parseNumber]). Returns null otherwise, booleans included.
     */
    fun toConditionNumber(value: Any?): Double? = when (value) {
        is Double -> value
        is Long -> value.toDouble()
        is String -> parseNumber(value)
        else -> null
    }

    /**
     * Parses a number like the server's evaluator: an optional sign, then decimal digits with an optional fraction
     * and exponent (`5.`, `.5` and `1e5` are numbers), or `inf`, `infinity` or `nan` in any case. Out-of-range values
     * become infinite or zero. Whitespace, hexadecimal and digit separators are not numbers.
     */
    fun parseNumber(text: String): Double? {
        val special = text.lowercase(Locale.US)
        return when {
            DECIMAL_NUMBER.matches(text) -> text.toDoubleOrNull()
            SPECIAL_NUMBER.matches(special) -> when {
                special.endsWith("nan") -> Double.NaN
                special.startsWith("-") -> Double.NEGATIVE_INFINITY
                else -> Double.POSITIVE_INFINITY
            }
            else -> null
        }
    }

    /**
     * Prints a [Double] like the server's evaluator: the shortest decimal that reads back as the same value, without
     * exponent and without a trailing `.0`. So `30.0` is `30`, `1e21` is `1000000000000000000000`, `-0.0` is `-0`,
     * and the special values are `NaN`, `inf` and `-inf`.
     */
    fun formatDouble(value: Double): String = when {
        value.isNaN() -> "NaN"
        value == Double.POSITIVE_INFINITY -> "inf"
        value == Double.NEGATIVE_INFINITY -> "-inf"
        value == 0.0 -> if (value.toRawBits() < 0L) "-0" else "0"
        value % 1.0 == 0.0 && value > -EXACT_DOUBLE_LIMIT && value < EXACT_DOUBLE_LIMIT -> value.toLong().toString()
        else -> shortestDecimal(value).toPlainString()
    }

    /**
     * Returns the text of a finite numeric variation value, which `FlagValueConverter` reads as it reads a precomputed
     * value. A whole value keeps its exact digits, so 2^60 is `1152921504606846976`: the converter reads a whole value
     * of 2^53 or more as a Double only when the text has its exact value. The converter checks at most 64 characters,
     * so a longer whole value, like another value, is the shortest decimal that reads back as [value], in the
     * notation of [BigDecimal.toString]. A zero keeps its sign.
     */
    fun numericVariationText(value: Double): String {
        @Suppress("UnsafeThirdPartyFunctionCall") // Safe: value is finite
        val exact = if (value != 0.0 && value % 1.0 == 0.0) BigDecimal(value).toPlainString() else null
        return when {
            value == 0.0 -> value.toString()
            exact != null && exact.length <= MAX_EXACT_LENGTH -> exact
            else -> shortestDecimal(value).toString()
        }
    }

    /**
     * Returns the shortest decimal that reads back as the finite, nonzero [value], and the closest one to [value]
     * when two have that length. A shortest decimal is the nearest decimal below or above [value] at its length.
     * Like Rust's `Display` for `f64`, which the server's evaluator uses, a tie goes away from zero:
     * 900000000000000.25 is `900000000000000.3`, where Java and JavaScript give `900000000000000.2`.
     */
    @Suppress("UnsafeThirdPartyFunctionCall") // Safe: value is finite, and the decimals are never empty
    private fun shortestDecimal(value: Double): BigDecimal {
        val exact = BigDecimal(value)
        var precision = 1
        var shortest: BigDecimal? = null
        while (shortest == null && precision < MAX_SIGNIFICANT_DIGITS) {
            val below = exact.round(MathContext(precision, RoundingMode.FLOOR))
            val above = exact.round(MathContext(precision, RoundingMode.CEILING))
            val belowMatches = below.toString().toDouble() == value
            val aboveMatches = above.toString().toDouble() == value
            shortest = when {
                belowMatches && aboveMatches -> closest(exact, below, above)
                belowMatches -> below
                aboveMatches -> above
                else -> null
            }
            precision++
        }
        return (shortest ?: exact.round(MathContext(MAX_SIGNIFICANT_DIGITS, RoundingMode.HALF_UP)))
            .stripTrailingZeros()
    }

    private fun closest(exact: BigDecimal, below: BigDecimal, above: BigDecimal): BigDecimal {
        val belowDistance = exact.subtract(below)
        val aboveDistance = above.subtract(exact)
        val comparison = belowDistance.compareTo(aboveDistance)
        return when {
            comparison < 0 -> below
            comparison > 0 -> above
            exact.signum() < 0 -> below
            else -> above
        }
    }
}
