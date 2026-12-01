/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.evaluation

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive

/**
 * Compares a saved context with the current context as the browser SDK does (`configMatchesContext`), with the
 * JavaScript semantics of its values, so that every SDK accepts the same saved configuration for the same context.
 *
 * Gson's `JsonObject` equality is not the same: it treats NaN as equal to NaN, and it compares two integers without
 * rounding them to doubles first, so `9007199254740993` and `9007199254740992` differ, but not in JavaScript.
 */
internal object JavaScriptContextEquality {

    /**
     * True when [saved] and [current] have the same members with equal values:
     * - numbers are equal by their double value, so `30` equals `30.0`, and NaN equals nothing;
     * - strings and booleans are equal only to the same string or boolean: `"30"` does not equal `30`;
     * - null equals only null, and a missing member is not a null member;
     * - lists are equal item by item, in order, and objects are equal member by member, in any order.
     */
    fun equal(saved: JsonObject, current: JsonObject): Boolean = valuesEqual(saved, current)

    // Recursive like Gson's own deepCopy() and equals(). A decoded context has at most 255 levels.
    private fun valuesEqual(a: JsonElement, b: JsonElement): Boolean = when {
        a.isJsonNull || b.isJsonNull -> a.isJsonNull && b.isJsonNull
        a is JsonPrimitive && b is JsonPrimitive -> primitivesEqual(a, b)
        a is JsonArray && b is JsonArray -> listsEqual(a.map { it }, b.map { it })
        a is JsonObject && b is JsonObject -> a.keySet() == b.keySet() && a.keySet().all { key ->
            val left = a.get(key)
            val right = b.get(key)
            left != null && right != null && valuesEqual(left, right)
        }
        else -> false
    }

    private fun listsEqual(a: List<JsonElement>, b: List<JsonElement>): Boolean = a.size == b.size &&
        a.mapIndexed { index, value -> b.getOrNull(index)?.let { valuesEqual(value, it) } == true }.all { it }

    private fun primitivesEqual(a: JsonPrimitive, b: JsonPrimitive): Boolean = when {
        // Double comparison with ==, which follows IEEE 754: NaN is not equal to NaN, and -0 equals 0, as in JavaScript.
        a.isNumber && b.isNumber -> a.asDouble == b.asDouble
        a.isString && b.isString -> a.asString == b.asString
        a.isBoolean && b.isBoolean -> a.asBoolean == b.asBoolean
        else -> false
    }
}
