/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal

import com.datadog.android.flags.internal.model.VariationType
import com.datadog.android.flags.model.UnparsedFlag
import org.json.JSONObject
import java.math.BigDecimal
import java.util.Locale
import kotlin.reflect.KClass

/**
 * Exception thrown when a flag's type doesn't match the requested type.
 *
 * @param message Description of the type mismatch
 */
internal class TypeMismatchException(message: String) : Exception(message)

internal class UnsupportedVariationTypeException(message: String) : Exception(message)

/**
 * Handles type conversion for feature flag values.
 *
 * This object provides stateless type conversion utilities. It encapsulates all type conversion logic:
 * - Type compatibility checking
 * - String to typed value conversion
 * - JSON object parsing
 */
internal object FlagValueConverter {

    private val INT_MIN = BigDecimal(Int.MIN_VALUE)
    private val INT_MAX = BigDecimal(Int.MAX_VALUE)

    // The longest decimal value that Int reads, and Double reads of zero or of 2^53 or more, parse with BigDecimal.
    // This bounds the BigDecimal work on each read.
    private const val MAX_DECIMAL_LENGTH = 64

    // 2^53. Below this magnitude, Double holds every whole value exactly.
    private const val EXACT_DOUBLE_LIMIT = 9_007_199_254_740_992.0

    /**
     * Converts a flag's string value to the expected type.
     *
     * @param T The expected type of the flag value
     * @param variationValue The raw string value from the flag
     * @param variationType The type specified in the flag metadata
     * @param targetType The target type class to convert to. [Any] reads an object flag's JSON object as a [Map] and
     * its JSON array as a [List].
     * @return Result containing the converted value on success,
     *         or a Failure with UnsupportedVariationTypeException if this SDK doesn't support [variationType],
     *         or a Failure with TypeMismatchException if types are incompatible
     *         or a numeric value can't be read as Int without loss,
     *         or a whole value isn't exactly a Double, or a nonzero value rounds to a zero Double,
     *         or a Failure with the parse exception if conversion failed
     */
    @Suppress("UNCHECKED_CAST")
    fun <T : Any> convert(variationValue: String, variationType: String, targetType: KClass<T>): Result<T> {
        val typeError = when {
            !VariationType.isSupported(variationType) ->
                UnsupportedVariationTypeException("Unsupported variation type '$variationType'")
            !isTypeCompatible(variationType, targetType) ->
                TypeMismatchException("Flag has type '$variationType' but ${getTypeName(targetType)} was requested")
            else -> null
        }
        if (typeError != null) return Result.failure(typeError)

        return runCatching {
            @Suppress("UNCHECKED_CAST")
            val result: T? = when (targetType) {
                Boolean::class -> variationValue.lowercase(Locale.US).toBooleanStrictOrNull() as? T
                String::class -> variationValue as T
                Int::class -> parseLosslessInt(variationValue, variationType) as? T
                Double::class -> parseLosslessDouble(variationValue, variationType) as? T
                Map::class -> variationValue.toMap() as? T
                // An object flag can hold a JSON object or a JSON array, as in the browser SDK.
                Any::class -> variationValue.toMapOrList() as? T
                JSONObject::class -> {
                    @Suppress("UnsafeThirdPartyFunctionCall") // Safe: wrapped in runCatching
                    val json = JSONObject(variationValue)
                    @Suppress("UNCHECKED_CAST")
                    json as? T
                }
                else -> {
                    // Check if targetType is a Map implementation
                    // Safe: isAssignableFrom is a standard Java reflection call
                    @Suppress("UnsafeThirdPartyFunctionCall")
                    if (Map::class.java.isAssignableFrom(targetType.java)) {
                        variationValue.toMap() as? T
                    } else {
                        null
                    }
                }
            }

            result ?: throw IllegalArgumentException("Failed to parse value '$variationValue'")
        }
    }

    /**
     * Returns [flags] without the assignments that native getters reject: an unsupported variation type, or a
     * numeric value that neither an Int nor a Double getter can read, such as `1e400`, `1e-400`, or a whole value
     * that Double can't hold exactly. Bridges and other exports read numbers from the raw literal, so they must not
     * receive such a value.
     */
    fun <T : UnparsedFlag> exportable(flags: Map<String, T>): Map<String, T> {
        val exportable = flags.filterValues { flag ->
            VariationType.isSupported(flag.variationType) && (
                !isNumeric(flag.variationType) ||
                    convert(flag.variationValue, flag.variationType, Int::class).isSuccess ||
                    convert(flag.variationValue, flag.variationType, Double::class).isSuccess
                )
        }
        return if (exportable.size == flags.size) flags else exportable
    }

    /**
     * Checks if the variation type from the flag is compatible with the requested type.
     *
     * @param variationType The type specified in the flag metadata (e.g., "boolean", "string", "integer")
     * @param targetType The target type class to check compatibility for
     * @return true if types are compatible, false otherwise
     */
    fun isTypeCompatible(variationType: String, targetType: KClass<*>): Boolean = when (targetType) {
        Boolean::class -> variationType == VariationType.BOOLEAN.value
        String::class -> variationType == VariationType.STRING.value
        Int::class, Double::class -> isNumeric(variationType)
        JSONObject::class -> variationType == VariationType.OBJECT.value
        Map::class -> variationType == VariationType.OBJECT.value
        Any::class -> variationType == VariationType.OBJECT.value
        else -> {
            // Check if targetType is a Map implementation (e.g., LinkedHashMap, HashMap, etc.)
            // Safe: isAssignableFrom is a standard Java reflection call
            @Suppress("UnsafeThirdPartyFunctionCall")
            if (Map::class.java.isAssignableFrom(targetType.java)) {
                variationType == VariationType.OBJECT.value
            } else {
                false
            }
        }
    }

    fun getTypeName(targetType: KClass<*>): String = when (targetType) {
        Boolean::class -> "Boolean"
        String::class -> "String"
        Int::class -> "Int"
        Double::class -> "Double"
        JSONObject::class -> "JSONObject"
        Map::class -> "Map"
        Any::class -> "JSON object or array"
        else -> targetType.simpleName ?: "Unknown"
    }

    private fun isNumeric(variationType: String): Boolean = variationType == VariationType.INTEGER.value ||
        variationType == VariationType.NUMBER.value ||
        variationType == VariationType.FLOAT.value

    /**
     * Int reads are lossless: a whole value within Int range, such as `5` or `5.0`, reads as Int whatever the
     * numeric type. A fractional or out-of-range value is a type mismatch. A value that can't be parsed returns null,
     * which [convert] reports as a parse error. So does a value that is not a plain Int and is longer than
     * [MAX_DECIMAL_LENGTH] characters.
     */
    @Throws(TypeMismatchException::class)
    private fun parseLosslessInt(variationValue: String, variationType: String): Int? = variationValue.toIntOrNull()
        ?: variationValue.takeIf { it.length <= MAX_DECIMAL_LENGTH }
            ?.toBigDecimalOrNull()
            ?.let { requireLosslessInt(it, variationValue, variationType) }

    // Compare with the Int bounds instead of calling BigDecimal.intValueExact(): on Android 9, intValueExact()
    // expands the power of ten, so a short value such as `1e10000000` takes seconds.
    @Throws(TypeMismatchException::class)
    private fun requireLosslessInt(decimal: BigDecimal, variationValue: String, variationType: String): Int {
        val problem = when {
            isFractional(decimal) -> "fractional value '$variationValue'"
            decimal < INT_MIN || decimal > INT_MAX -> "value '$variationValue' outside Int range"
            else -> null
        }
        if (problem != null) {
            @Suppress("ThrowingInternalException") // Caught by runCatching in convert()
            throw TypeMismatchException("Flag has type '$variationType' with $problem but Int was requested")
        }
        return decimal.toInt()
    }

    /**
     * A whole value reads as Double only when the Double equals it. So `9007199254740993` and `1e300` are type
     * mismatches. A fractional value reads as the nearest Double, such as `1.2`, unless a nonzero value rounds to
     * zero, such as `1e-400`: that is a type mismatch. A value that can't be parsed returns null, which [convert]
     * reports as a parse error. So does a value whose parsed Double is zero or 2^53 or more in magnitude, when the
     * value is longer than [MAX_DECIMAL_LENGTH] characters or [BigDecimal] can't parse it.
     */
    @Throws(TypeMismatchException::class)
    private fun parseLosslessDouble(variationValue: String, variationType: String): Double? =
        variationValue.toDoubleOrNull()?.let { double ->
            if (double != 0.0 && double > -EXACT_DOUBLE_LIMIT && double < EXACT_DOUBLE_LIMIT) {
                double
            } else {
                variationValue.takeIf { it.length <= MAX_DECIMAL_LENGTH }
                    ?.toBigDecimalOrNull()
                    ?.let { requireLosslessDouble(it, double, variationValue, variationType) }
            }
        }

    @Throws(TypeMismatchException::class)
    private fun requireLosslessDouble(
        decimal: BigDecimal,
        double: Double,
        variationValue: String,
        variationType: String
    ): Double {
        val problem = when {
            double == 0.0 && decimal.signum() != 0 -> "nonzero value '$variationValue' that Double rounds to zero"
            !isFractional(decimal) && !isExactDouble(decimal, double) ->
                "whole value '$variationValue' that Double can't hold exactly"
            else -> null
        }
        if (problem != null) {
            @Suppress("ThrowingInternalException") // Caught by runCatching in convert()
            throw TypeMismatchException("Flag has type '$variationType' with $problem but Double was requested")
        }
        return double
    }

    @Suppress("UnsafeThirdPartyFunctionCall") // Safe: BigDecimal(Double) only runs for a finite Double
    private fun isExactDouble(decimal: BigDecimal, double: Double): Boolean =
        double != Double.POSITIVE_INFINITY && double != Double.NEGATIVE_INFINITY &&
            decimal.compareTo(BigDecimal(double)) == 0

    /**
     * A value with a scale of 0 or less is whole. Check the scale first: it also prevents
     * [BigDecimal.stripTrailingZeros] from overflowing the scale for a value such as `100e2147483647`.
     * Zero is whole at any scale: some older Android versions return a zero such as `0.0` unchanged from
     * [BigDecimal.stripTrailingZeros].
     */
    private fun isFractional(decimal: BigDecimal): Boolean {
        if (decimal.scale() <= 0 || decimal.signum() == 0) return false
        @Suppress("UnsafeThirdPartyFunctionCall") // Safe: the scale is positive, so it can't overflow
        val stripped = decimal.stripTrailingZeros()
        return stripped.scale() > 0
    }
}
