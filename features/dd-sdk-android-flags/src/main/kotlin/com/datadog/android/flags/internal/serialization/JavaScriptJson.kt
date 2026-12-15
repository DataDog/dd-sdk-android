/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.serialization

import com.google.gson.JsonElement
import com.google.gson.JsonPrimitive
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/**
 * Writes JSON values as the browser's `JSON.stringify` writes them, where this SDK must write the same text as the
 * browser SDK, such as the numbers of a saved configuration's context.
 *
 * A number is written as JavaScript writes a number (`Number.prototype.toString`): `30.0` is `30`, `1e21` is `1e+21`,
 * and NaN and the infinities are `null`. Like a JavaScript number, an integer above 2^53 becomes the nearest Double,
 * so `9007199254740993` is `9007199254740992`. Object members keep their order.
 */
internal object JavaScriptJson {

    /** Returns [value] as `JSON.stringify` writes it. */
    fun stringify(value: JsonElement): String = StringBuilder().also { write(value, it) }.toString()

    /**
     * Returns [value] as JavaScript writes it: the shortest digits that read back as [value], in fixed notation from
     * 1e-6 up to 1e21, and in exponential notation outside that range. NaN and the infinities are `NaN`, `Infinity`
     * and `-Infinity`, as in JavaScript, but [stringify] writes them as `null`.
     */
    fun numberText(value: Double): String = when {
        value.isNaN() -> "NaN"
        value == Double.POSITIVE_INFINITY -> "Infinity"
        value == Double.NEGATIVE_INFINITY -> "-Infinity"
        value == 0.0 -> "0"
        else -> finiteNumberText(value)
    }

    private fun finiteNumberText(value: Double): String {
        val decimal = shortestDecimal(if (value < 0.0) -value else value)
        val digits = decimal.unscaledValue().toString()
        // The value is `digits` times 10^(exponent - digits.length), as in ECMAScript's Number::toString.
        val exponent = digits.length - decimal.scale()
        val text = StringBuilder()
        if (value < 0.0) text.append('-')
        when {
            exponent >= digits.length && exponent <= MAX_FIXED_EXPONENT -> {
                text.append(digits)
                repeat(exponent - digits.length) { text.append('0') }
            }

            exponent > 0 && exponent <= MAX_FIXED_EXPONENT -> appendWithPoint(text, digits, exponent)

            exponent > MIN_FIXED_EXPONENT && exponent <= 0 -> {
                text.append("0.")
                repeat(-exponent) { text.append('0') }
                text.append(digits)
            }

            else -> {
                appendWithPoint(text, digits, 1)
                val power = exponent - 1
                text.append(if (power < 0) "e-" else "e+").append((if (power < 0) -power else power).toString())
            }
        }
        return text.toString()
    }

    // Appends [digits] with a decimal point before the digit at [point], if the digits go that far.
    private fun appendWithPoint(text: StringBuilder, digits: String, point: Int) {
        digits.forEachIndexed { index, digit ->
            if (index == point) text.append('.')
            text.append(digit)
        }
    }

    // Recursive like Gson's own deepCopy() and toString().
    private fun write(value: JsonElement, out: StringBuilder) {
        when {
            value.isJsonObject -> {
                out.append('{')
                var separator = ""
                value.asJsonObject.entrySet().forEach { (key, member) ->
                    out.append(separator)
                    separator = ","
                    writeString(key, out)
                    out.append(':')
                    write(member, out)
                }
                out.append('}')
            }

            value.isJsonArray -> {
                out.append('[')
                var separator = ""
                value.asJsonArray.forEach { item ->
                    out.append(separator)
                    separator = ","
                    write(item, out)
                }
                out.append(']')
            }

            value.isJsonPrimitive -> writePrimitive(value.asJsonPrimitive, out)

            else -> out.append("null")
        }
    }

    private fun writePrimitive(value: JsonPrimitive, out: StringBuilder) {
        when {
            value.isString -> writeString(value.asString, out)
            value.isBoolean -> out.append(if (value.asBoolean) "true" else "false")
            else -> out.append(numberValue(value.asNumber))
        }
    }

    // The server also reads every numeric attribute as a Double, so an integer above 2^53 gets the same value there.
    private fun numberValue(number: Number): String {
        val double = number.toDouble()
        return if (double.isFinite()) numberText(double) else "null"
    }

    /**
     * Writes [value] with the escapes of `JSON.stringify`: quotes, backslashes, control characters, and lone
     * surrogates. Unlike Gson, it does not escape U+2028 and U+2029.
     */
    private fun writeString(value: String, out: StringBuilder) {
        out.append('"')
        var index = 0
        while (index < value.length) {
            val char = value[index]
            val pairsWithNext = char.isHighSurrogate() && index + 1 < value.length && value[index + 1].isLowSurrogate()
            when {
                char == '"' -> out.append("\\\"")
                char == '\\' -> out.append("\\\\")
                char == '\b' -> out.append("\\b")
                char == FORM_FEED -> out.append("\\f")
                char == '\n' -> out.append("\\n")
                char == '\r' -> out.append("\\r")
                char == '\t' -> out.append("\\t")
                pairsWithNext -> {
                    out.append(char).append(value[index + 1])
                    index++
                }
                char < ' ' || char.isSurrogate() ->
                    out.append("\\u").append(char.code.toString(HEX).padStart(UNICODE_ESCAPE_DIGITS, '0'))
                else -> out.append(char)
            }
            index++
        }
        out.append('"')
    }

    /**
     * Returns the shortest decimal that reads back as the finite, positive [value], and the closest one to [value]
     * when two have that length, as ECMAScript's Number::toString asks. A shortest decimal is the nearest decimal
     * below or above [value] at its length.
     */
    @Suppress("UnsafeThirdPartyFunctionCall") // Safe: value is finite and positive, and the decimals are never empty
    private fun shortestDecimal(value: Double): BigDecimal {
        val exact = BigDecimal(value)
        for (precision in 1 until MAX_SIGNIFICANT_DIGITS) {
            val below = exact.round(MathContext(precision, RoundingMode.FLOOR))
            val above = exact.round(MathContext(precision, RoundingMode.CEILING))
            val belowMatches = below.toString().toDouble() == value
            val aboveMatches = above.toString().toDouble() == value
            val shortest = when {
                belowMatches && aboveMatches -> closest(exact, below, above)
                belowMatches -> below
                aboveMatches -> above
                else -> null
            }
            if (shortest != null) return shortest.stripTrailingZeros()
        }
        return exact.round(MathContext(MAX_SIGNIFICANT_DIGITS, RoundingMode.HALF_EVEN)).stripTrailingZeros()
    }

    // On a tie, ECMAScript picks the decimal with an even last digit.
    private fun closest(exact: BigDecimal, below: BigDecimal, above: BigDecimal): BigDecimal {
        val comparison = exact.subtract(below).subtract(above.subtract(exact)).signum()
        return when {
            comparison < 0 -> below
            comparison > 0 -> above
            // At most 16 digits, so the unscaled value fits in a Long.
            below.unscaledValue().toLong() % 2 != 0L -> above
            else -> below
        }
    }

    // A Double needs at most 17 significant digits to read back as the same Double.
    private const val MAX_SIGNIFICANT_DIGITS = 17
    private const val MAX_FIXED_EXPONENT = 21
    private const val MIN_FIXED_EXPONENT = -6
    private const val HEX = 16
    private const val UNICODE_ESCAPE_DIGITS = 4
    private const val FORM_FEED = '\u000C'
}
