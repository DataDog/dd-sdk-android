/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.core.internal.utils

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import java.util.Date

// Serializer used by generated models in build-logic tests.
object JsonSerializer {
    fun toJsonElement(item: Any?): JsonElement {
        return when (item) {
            null, is JsonNull -> JsonNull.INSTANCE
            is Boolean -> JsonPrimitive(item)
            is Int -> JsonPrimitive(item)
            is Long -> JsonPrimitive(item)
            is Float -> JsonPrimitive(item)
            is Double -> JsonPrimitive(item)
            is String -> JsonPrimitive(item)
            is Date -> JsonPrimitive(item.time)
            // JsonArray implements Iterable, so match it first.
            is JsonArray -> item
            is Iterable<*> -> item.toJsonArray()
            is Map<*, *> -> item.toJsonObject()
            is JsonObject -> item
            is JsonPrimitive -> item
            else -> JsonPrimitive(item.toString())
        }
    }

    private fun Iterable<*>.toJsonArray(): JsonArray {
        val array = JsonArray()
        for (value in this) {
            array.add(toJsonElement(value))
        }
        return array
    }

    private fun Map<*, *>.toJsonObject(): JsonObject {
        val obj = JsonObject()
        for ((key, value) in this) {
            obj.add(key.toString(), toJsonElement(value))
        }
        return obj
    }
}
