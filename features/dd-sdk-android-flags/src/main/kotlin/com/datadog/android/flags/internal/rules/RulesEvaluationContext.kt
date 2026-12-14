/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive

/**
 * The evaluation context of [RulesEvaluator]: a targeting key and typed attributes.
 *
 * The attributes hold JSON values, normalized once: `null`, [String], [Boolean], [Long] for whole numbers that
 * [Long] holds, [Double] for other numbers, [Map] for objects and [List] for arrays. Conditions read every number as
 * the nearest [Double], like the server's evaluator (see [RulesValues]). A value of any other type, such as a
 * `java.util.Date`, is kept as [Unsupported]: it is present, but no condition reads it, because the server's
 * evaluator only knows JSON values.
 *
 * The targeting key is not an attribute: only the targeting-key reference of a condition reads it, like in the
 * server's evaluator.
 *
 * @property targetingKey the targeting key, or null when the context has none.
 * @property attributes the normalized attributes.
 */
internal class RulesEvaluationContext private constructor(
    val targetingKey: String?,
    val attributes: Map<String, Any?>
) {

    /** An attribute value of a type that conditions do not read. */
    object Unsupported

    internal companion object {

        /** The JSON member that holds the targeting key in [fromJson]. */
        const val TARGETING_KEY = "targetingKey"

        /**
         * Creates a context from typed attributes. A [Float] keeps its decimal text, as JSON would carry it: `0.1f`
         * is the Double `0.1`.
         */
        fun create(targetingKey: String?, attributes: Map<String, Any?>): RulesEvaluationContext =
            RulesEvaluationContext(targetingKey, normalizeMap(attributes))

        /**
         * Creates a context from the JSON shape of the evaluation-only core: the targeting key and the attributes
         * at the top level. A `targetingKey` member that is not a string leaves the context without a targeting key.
         */
        fun fromJson(context: JsonObject): RulesEvaluationContext {
            val targetingKey = (context.get(TARGETING_KEY) as? JsonPrimitive)?.let {
                if (it.isString) it.asString else null
            }
            val attributes = LinkedHashMap<String, Any?>()
            for ((key, value) in context.entrySet()) {
                if (key != TARGETING_KEY) attributes[key] = fromJsonElement(value)
            }
            return RulesEvaluationContext(targetingKey, attributes)
        }

        private fun normalizeMap(map: Map<*, *>): Map<String, Any?> {
            val normalized = LinkedHashMap<String, Any?>()
            for ((key, value) in map) {
                if (key is String) normalized[key] = normalize(value)
            }
            return normalized
        }

        private fun normalize(value: Any?): Any? = when (value) {
            null, is String, is Boolean, is Long, is Double -> value
            is Int -> value.toLong()
            is Short -> value.toInt().toLong()
            is Byte -> value.toInt().toLong()
            is Float -> value.toString().toDoubleOrNull() ?: value.toDouble()
            // BigInteger, BigDecimal and other numbers: exact when Long holds the value, else the nearest Double.
            is Number -> normalizeNumberText(value.toString())
            is Map<*, *> -> normalizeMap(value)
            is List<*> -> value.map { normalize(it) }
            is JsonElement -> fromJsonElement(value)
            else -> Unsupported
        }

        private fun fromJsonElement(element: JsonElement?): Any? = when (element) {
            null -> null
            is JsonObject -> LinkedHashMap<String, Any?>().also { map ->
                for ((key, value) in element.entrySet()) map[key] = fromJsonElement(value)
            }
            is JsonArray -> element.map { fromJsonElement(it) }
            is JsonPrimitive -> when {
                element.isString -> element.asString
                element.isBoolean -> element.asBoolean
                else -> normalizeNumberText(element.asString)
            }
            else -> null
        }

        /**
         * A whole number that [Long] holds stays exact. Other numbers are the nearest [Double], and so is `-0`, which a
         * [Long] would read as `0`: the server prints it `-0`.
         */
        private fun normalizeNumberText(text: String): Any {
            // JSON writes a negative zero as `-0`, or with a fraction or an exponent, which a Long does not read.
            val whole = if (text == "-0") null else text.toLongOrNull()
            return whole ?: text.toDoubleOrNull() ?: Unsupported
        }
    }
}
