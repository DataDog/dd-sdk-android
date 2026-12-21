/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.core.internal.utils

import com.datadog.android.api.InternalLogger
import com.datadog.android.core.internal.thread.sleepSafe
import com.datadog.android.lint.InternalApi
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import org.json.JSONArray
import org.json.JSONObject
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Retries [block] until it returns `true`, up to [times] attempts in total.
 *
 * The first attempt is made immediately. After each failed attempt, this function waits at
 * least [retryDelayNs] nanoseconds before retrying. An exception thrown by [block] is logged
 * and counts as a failed attempt. If the thread is interrupted while waiting, retrying stops
 * immediately instead of honoring the remaining attempts.
 *
 * @return `true` as soon as [block] returns `true`, or `false` if every attempt failed or
 * retrying was interrupted.
 */
@Suppress("TooGenericExceptionCaught", "ReturnCount", "NestedBlockDepth")
internal fun retryWithDelay(
    times: Int,
    retryDelayNs: Long,
    internalLogger: InternalLogger,
    block: () -> Boolean
): Boolean {
    repeat(times) { attempt ->
        if (attempt > 0) {
            // round up so a floored sub-millisecond remainder never causes an undersleep
            val sleepTimeMs = TimeUnit.NANOSECONDS.toMillis(retryDelayNs) + 1
            val wasInterrupted = sleepSafe(sleepTimeMs, internalLogger)
            if (wasInterrupted) {
                return false
            }
        }
        try {
            if (block()) {
                return true
            }
        } catch (e: Exception) {
            internalLogger.log(
                InternalLogger.Level.ERROR,
                targets = listOf(
                    InternalLogger.Target.MAINTAINER,
                    InternalLogger.Target.TELEMETRY
                ),
                { "Internal I/O operation failed" },
                e
            )
        }
    }
    return false
}

@Suppress("UndocumentedPublicClass")
@InternalApi
object JsonSerializer {
    // it could be an extension function, but since the scope is very wide (Any?) in order to avoid
    // polluting user-space, we are going to encapsulate it. Maybe later if we have an internal
    // package it can be converted back to the extension function.

    internal const val ITEM_SERIALIZATION_ERROR = "Error serializing value for key %s, value was dropped."

    /**
     * Converts arbitrary object to the [JsonElement] with the best effort. [Any.toString] is
     * used as a fallback.
     */
    @InternalApi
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
            // this line should come before Iterable, otherwise this branch is never executed
            is JsonArray -> item
            is Iterable<*> -> item.toJsonArray()
            is Map<*, *> -> item.toJsonObject()
            is JsonObject -> item
            is JsonPrimitive -> item
            is JSONObject -> item.toJsonObject()
            is JSONArray -> item.toJsonArray()
            else -> if (item === JSONObject.NULL) JsonNull.INSTANCE else JsonPrimitive(item.toString())
        }
    }

    /** Replaces top-level null attribute values with an explicit JSON null. */
    @InternalApi
    fun Map<String, Any?>.withExplicitJsonNulls(): Map<String, Any> {
        return mapValues { (_, value) -> value ?: JSONObject.NULL }
    }

    /**
     * This method will convert all values to JSON in a safe way, meaning if serialization fails
     * for the particular value, the process will continue and faulty value will be dropped.
     */
    @InternalApi
    fun Map<String, Any?>.safeMapValuesToJson(internalLogger: InternalLogger): Map<String, JsonElement> {
        val result = mutableMapOf<String, JsonElement>()
        forEach {
            try {
                result[it.key] = toJsonElement(it.value)
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                internalLogger.log(
                    InternalLogger.Level.ERROR,
                    targets = listOf(InternalLogger.Target.USER, InternalLogger.Target.TELEMETRY),
                    messageBuilder = { ITEM_SERIALIZATION_ERROR.format(Locale.US, it.key) },
                    throwable = e
                )
            }
        }
        return result
    }
}

private fun Iterable<*>.toJsonArray(): JsonArray {
    val array = JsonArray()
    forEach {
        array.add(JsonSerializer.toJsonElement(it))
    }
    return array
}

private fun Map<*, *>.toJsonObject(): JsonObject {
    val obj = JsonObject()
    forEach {
        obj.add(it.key.toString(), JsonSerializer.toJsonElement(it.value))
    }
    return obj
}

private fun JSONObject.toJsonObject(): JsonObject {
    val obj = JsonObject()
    for (key in keys()) {
        @Suppress("UnsafeThirdPartyFunctionCall") // iteration over keys which exist
        obj.add(key, JsonSerializer.toJsonElement(get(key)))
    }
    return obj
}

private fun JSONArray.toJsonArray(): JsonArray {
    val obj = JsonArray()
    for (index in 0 until length()) {
        @Suppress("UnsafeThirdPartyFunctionCall") // iteration over indexes which exist
        obj.add(JsonSerializer.toJsonElement(get(index)))
    }
    return obj
}
