/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.serialization

import com.datadog.android.flags.model.EvaluationContext
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive

/**
 * The rules for the evaluation context of a portable configuration: the targeting key and the typed attributes at the
 * top level, as the browser SDK saves them.
 */
internal object PortableContext {

    /**
     * The context member that holds the assignment token. The token is a credential for the assignment request, not
     * a targeting attribute: the browser removes it before it saves or compares a context.
     */
    const val ASSIGNMENT_TOKEN: String = "dd_assignment_token"

    /** The context member that holds the targeting key. */
    const val TARGETING_KEY: String = "targetingKey"

    /** Returns a copy of [context] without the assignment token, so that a saved context never holds a credential. */
    fun withoutAssignmentToken(context: JsonObject): JsonObject = context.deepCopy().apply { remove(ASSIGNMENT_TOKEN) }

    /**
     * Returns the JSON form of [context], a map of JSON values: a [String], a [Boolean], a [Number], a [Map] with
     * [String] keys, a [List], or null. Any other value is its `toString()` text.
     */
    fun fromMap(context: Map<String, Any?>): JsonObject = JsonObject().apply {
        context.forEach { (key, value) -> add(key, jsonValue(value)) }
    }

    /**
     * Returns [context] in the form of the tracking calls, like the browser's evaluation context: the `targetingKey`
     * member, or an empty targeting key, and every other member as an attribute, but the assignment token. A string
     * stays as it is, and another value is its `JSON.stringify` text, as the precomputed fetch sends it.
     */
    fun toEvaluationContext(context: JsonObject): EvaluationContext {
        val targetingKey = context.get(TARGETING_KEY)?.takeIf { isString(it) }?.asString.orEmpty()
        val attributes = LinkedHashMap<String, String>()
        context.entrySet().forEach { (key, value) ->
            if (key != TARGETING_KEY && key != ASSIGNMENT_TOKEN) {
                attributes[key] = if (isString(value)) value.asString else JavaScriptJson.stringify(value)
            }
        }
        return EvaluationContext(targetingKey, attributes)
    }

    /**
     * Returns a copy of [context] where each number is written as the browser's `JSON.stringify` writes it, the text
     * that the precomputed request also sends ([JavaScriptJson.numberText]): `30.0` is `30`, the Float `0.1f` is
     * `0.10000000149011612`, `10^255` is `1e+255`, and NaN and the infinities are null.
     *
     * Gson writes the original value instead: `NaN` and `Infinity` are not JSON, a Float reads back as another Double
     * than the one the request sent, and a long BigInteger or BigDecimal is too long for the strict reader.
     */
    fun withJsonNumbers(context: JsonObject): JsonObject = jsonNumbers(context).asJsonObject

    // Recursive like Gson's own deepCopy() and toString(). A decoded context has at most 255 levels.
    private fun jsonNumbers(value: JsonElement): JsonElement = when {
        value.isJsonObject -> JsonObject().also { copy ->
            value.asJsonObject.entrySet().forEach { (key, member) -> copy.add(key, jsonNumbers(member)) }
        }
        value.isJsonArray -> JsonArray().also { copy -> value.asJsonArray.forEach { copy.add(jsonNumbers(it)) } }
        value.isJsonPrimitive && value.asJsonPrimitive.isNumber -> jsonNumber(value.asDouble)
        // Other primitives and null are immutable.
        else -> value
    }

    private fun jsonValue(value: Any?): JsonElement = when (value) {
        null -> JsonNull.INSTANCE
        is String -> JsonPrimitive(value)
        is Boolean -> JsonPrimitive(value)
        is Number -> JsonPrimitive(value)
        is Map<*, *> -> JsonObject().apply {
            value.forEach { (key, member) -> if (key is String) add(key, jsonValue(member)) }
        }
        is List<*> -> JsonArray().apply { value.forEach { add(jsonValue(it)) } }
        else -> JsonPrimitive(value.toString())
    }

    private fun isString(value: JsonElement): Boolean = value.isJsonPrimitive && value.asJsonPrimitive.isString

    private fun jsonNumber(value: Double): JsonElement =
        if (value.isFinite()) JsonPrimitive(JavaScriptNumber(value)) else JsonNull.INSTANCE

    /** A finite number that Gson writes with the text of `JSON.stringify`. Its conversions are those of [value]. */
    private class JavaScriptNumber(private val value: Double) : Number() {
        override fun toString(): String = JavaScriptJson.numberText(value)
        override fun toDouble(): Double = value
        override fun toFloat(): Float = value.toFloat()
        override fun toLong(): Long = value.toLong()
        override fun toInt(): Int = value.toInt()
        override fun toShort(): Short = value.toInt().toShort()
        override fun toByte(): Byte = value.toInt().toByte()
    }
}
