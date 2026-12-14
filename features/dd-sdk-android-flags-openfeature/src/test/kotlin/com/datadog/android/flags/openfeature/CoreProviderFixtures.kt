/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.openfeature

import dev.openfeature.kotlin.sdk.ImmutableContext
import dev.openfeature.kotlin.sdk.Value
import dev.openfeature.kotlin.sdk.exceptions.OpenFeatureError
import org.json.JSONArray
import org.json.JSONObject

/** The configurations of the browser SDK's `DatadogCoreProvider` tests, as the iOS port writes them. */
internal object CoreProviderFixtures {

    /**
     * The rules response of the browser's `rules-v1-wire.json`: the environment "prod", and one boolean flag,
     * `test-flag`. It serves "on" to every subject, from `allocation`, which logs exposures, with the reason
     * TARGETING_MATCH where `country` is "US", and from `fallback`, which does not, with the reason SPLIT elsewhere.
     */
    const val RULES_RESPONSE = "CgQIABAAEgRwcm9kGm0KCXRlc3QtZmxhZxJgCAAQBBoECAAoASIsCgphbGxvY2F0aW9uEAAaDBIKCgRz" +
        "YWx0EAEYZCIMCgQIABBkEAAYByABKAEiJgoIZmFsbGJhY2saDBIKCgRzYWx0EAEYZCIMCgQIABBkEAAYByACIgYSBAoCCAMiAgoAKgJv" +
        "bioDb2ZmKgJVUyoHY291bnRyeTIEXlVTJDoJCgExCgEyCgEzSgYqBAgAEAJQAA=="

    /**
     * A rules response with prerequisite flags, all boolean with the variants "on" and "off". `leaf` serves "on" to
     * every subject from `leaf-allocation`, which logs exposures. `gate` (from `gate-allocation`, which logs
     * exposures) and `quiet-gate` (from `quiet-allocation`, which does not) serve "on" when `leaf` is "on".
     * `broken-gate` needs `missing-flag`, which does not exist. `unknown-reason` serves "on" from a split without a
     * reason.
     */
    const val DEPENDENT_RULES_RESPONSE = "EgR0ZXN0GjEKBGxlYWYSKRAEGgQIACgBGgQIASgAIhkKD2xlYWYtYWxsb2NhdGlvbiIEEAAgASg" +
        "BGjMKBGdhdGUSKxAEGgQIACgBGgQIASgAIhsKD2dhdGUtYWxsb2NhdGlvbhAAIgQQACABKAEaOAoKcXVpZXQtZ2F0ZRIqEAQaBAgAKAEaB" +
        "AgBKAAiGgoQcXVpZXQtYWxsb2NhdGlvbhAAIgQQACABGjwKC2Jyb2tlbi1nYXRlEi0QBBoECAAoARoECAEoACIdChFicm9rZW4tYWxsb2N" +
        "hdGlvbhABIgQQACABKAEaOgoOdW5rbm93bi1yZWFzb24SKBAEGgQIACgBGgQIASgAIhgKEnVua25vd24tYWxsb2NhdGlvbiICEAAqAm9uK" +
        "gNvZmYqBGxlYWYqDG1pc3NpbmctZmxhZ0oHWgUIAhIBAEoHWgUIAxIBAA=="

    /**
     * A rules response, written with the flags module's `UfcJsonEncoder`, with one JSON flag, `array-flag`. It serves
     * the JSON array `["a","b"]` to every subject from `array-allocation`, which logs exposures.
     */
    const val ARRAY_RULES_RESPONSE = "CggIgPLWygYQABIEcHJvZBoyCgphcnJheS1mbGFnEiQQBRoECAAwACIaChBhcnJheS1hbGxvY2F0" +
        "aW9uIgQQACADKAEqBGxpc3RCCVsiYSIsImIiXQ=="

    const val TEST_FLAG = "test-flag"
    const val STATIC_FLAG = "static-flag"
    const val UNDECODABLE_RULES = "Rules configuration response could not be decoded"
    const val CONTEXT_MISMATCH = "Precomputed flags configuration does not match the current context"
    const val NO_USABLE_CAPABILITY = "Flags configuration contains no usable capability"
    const val NO_CONFIGURATION = "No flags configuration has been set"

    /** The browser's rules wire. */
    val RULES_WIRE: String = rulesWire(etag = "rules-etag")

    /** A wire with the rules entry of [DEPENDENT_RULES_RESPONSE]. */
    val DEPENDENT_RULES_WIRE: String = wire(rules = rulesEntry(response = DEPENDENT_RULES_RESPONSE))

    /** The browser's `precomputedConfiguration`: one string flag, for `static-user` with the plan `free`. */
    val PRECOMPUTED_WIRE: String = wire(precomputed = precomputedEntry())

    fun rulesWire(etag: String? = null, fetchedAt: Double? = null): String =
        wire(rules = rulesEntry(etag = etag, fetchedAt = fetchedAt))

    fun rulesEntry(response: String = RULES_RESPONSE, etag: String? = null, fetchedAt: Double? = null): JSONObject =
        JSONObject().apply {
            put("response", response)
            etag?.let { put("etag", it) }
            fetchedAt?.let { put("fetchedAt", it) }
        }

    fun precomputedEntry(
        context: JSONObject? = JSONObject().put("targetingKey", "static-user").put("plan", "free"),
        createdAt: String = "2026-07-06T23:01:56.822Z",
        flags: JSONObject = JSONObject().put(STATIC_FLAG, staticFlag()),
        etag: String? = null,
        fetchedAt: Double? = null
    ): JSONObject {
        val response = JSONObject().put(
            "data",
            JSONObject().put("attributes", JSONObject().put("createdAt", createdAt).put("flags", flags))
        )
        return JSONObject().apply {
            put("response", response.toString())
            context?.let { put("context", it) }
            etag?.let { put("etag", it) }
            fetchedAt?.let { put("fetchedAt", it) }
        }
    }

    fun staticFlag(): JSONObject = flag("string", "static-value", "static-variation", "static-allocation")

    fun flag(
        type: String,
        value: Any,
        variationKey: String = "variation",
        allocationKey: String = "allocation"
    ): JSONObject = JSONObject()
        .put("allocationKey", allocationKey)
        .put("variationKey", variationKey)
        .put("variationType", type)
        .put("variationValue", value)
        .put("reason", "TARGETING_MATCH")
        .put("doLog", true)

    /** A portable configuration string with these entries. */
    fun wire(precomputed: JSONObject? = null, rules: JSONObject? = null): String = JSONObject().apply {
        put("version", 1)
        precomputed?.let { put("precomputed", it) }
        rules?.let { put("rules", it) }
    }.toString()

    /** The OpenFeature error that [block] throws, or null when it throws none. */
    suspend fun openFeatureErrorOf(block: suspend () -> Unit): OpenFeatureError? = try {
        block()
        null
    } catch (error: OpenFeatureError) {
        error
    }

    /** The value of a JSON element, with maps and lists, so that two JSON texts compare without key order. */
    fun jsonValue(json: Any?): Any? = when (json) {
        is JSONObject -> json.keys().asSequence().associateWith { jsonValue(json.get(it)) }
        is JSONArray -> (0 until json.length()).map { jsonValue(json.get(it)) }
        JSONObject.NULL -> null
        else -> json
    }

    fun context(targetingKey: String, vararg attributes: Pair<String, Value>): ImmutableContext =
        ImmutableContext(targetingKey, attributes.toMap())

    fun usSubject(targetingKey: String = "user-1"): ImmutableContext =
        context(targetingKey, "country" to Value.String("US"))

    fun canadaSubject(targetingKey: String = "user-1"): ImmutableContext =
        context(targetingKey, "country" to Value.String("CA"))

    fun staticUser(): ImmutableContext = context("static-user", "plan" to Value.String("free"))
}
