/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.serialization

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject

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

    /** Returns a copy of [context] without the assignment token, so that a saved context never holds a credential. */
    fun withoutAssignmentToken(context: JsonObject): JsonObject = context.deepCopy().apply { remove(ASSIGNMENT_TOKEN) }

    /**
     * Returns a copy of [context] where each NaN or infinite number is null, as the browser's `JSON.stringify` writes
     * it. Gson writes them as `NaN` or `Infinity`, which is not JSON, so no SDK could read the string.
     */
    fun withJsonNumbers(context: JsonObject): JsonObject = jsonNumbers(context).asJsonObject

    // Recursive like Gson's own deepCopy() and toString(). A decoded context has at most 255 levels.
    private fun jsonNumbers(value: JsonElement): JsonElement = when {
        value.isJsonObject -> JsonObject().also { copy ->
            value.asJsonObject.entrySet().forEach { (key, member) -> copy.add(key, jsonNumbers(member)) }
        }
        value.isJsonArray -> JsonArray().also { copy -> value.asJsonArray.forEach { copy.add(jsonNumbers(it)) } }
        isNonFiniteNumber(value) -> JsonNull.INSTANCE
        // Primitives and null are immutable.
        else -> value
    }

    private fun isNonFiniteNumber(value: JsonElement): Boolean =
        value.isJsonPrimitive && value.asJsonPrimitive.isNumber && !value.asDouble.isFinite()
}
