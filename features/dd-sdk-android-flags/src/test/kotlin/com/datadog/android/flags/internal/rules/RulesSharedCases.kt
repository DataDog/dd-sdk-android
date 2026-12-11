/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

import com.datadog.android.flags.internal.model.SplitFeature
import com.datadog.android.flags.internal.model.forDestination
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import org.assertj.core.api.Assertions.assertThat
import org.json.JSONObject
import java.io.File
import java.math.BigDecimal

/**
 * Reads the shared evaluation cases of `ffe-system-test-data` and checks a [RulesEvaluation] against their expected
 * results. The `pullFeatureFlagsFixtures` task fetches each suite into a git-ignored resource folder (`rules-core`,
 * `rules-dependent-flags` and `rules-regex`), at the commit pinned in `ci/feature-flags-precomputed-fixtures.json`.
 */
internal object RulesSharedCases {

    // The provenance and digests that the fixture importer writes in each folder. It is not a case file.
    private const val SOURCE_FILE = "SOURCE.json"

    // The Android SDK has no canonical platform in the fixtures yet: no `_skip` or `_include` entry names it.
    private const val PLATFORM = "android"

    /** One evaluation case. [index] is its position in [file]. */
    class Case(val file: String, val index: Int, val json: JsonObject) {
        val flag: String = json["flag"].asString
        val variationType: String = json["variationType"].asString
        val result: JsonObject = json["result"].asJsonObject
        val description: String = json["description"]?.asString ?: ""

        override fun toString(): String = "$file[$index] $flag ${json["targetingKey"]} ${json["attributes"]}"
    }

    fun readText(path: String): String = readBytes(path).toString(Charsets.UTF_8)

    fun readBytes(path: String): ByteArray =
        checkNotNull(javaClass.classLoader?.getResourceAsStream(path)) { missing(path) }.use { it.readBytes() }

    /**
     * Lists the JSON case files of a resource directory, sorted, without the importer's `SOURCE.json`. Fails when the
     * directory is missing or has no case file.
     */
    fun listFiles(path: String): List<String> {
        val url = checkNotNull(javaClass.classLoader?.getResource(path)) { missing(path) }
        val files = File(url.toURI()).list { _, name -> name.endsWith(".json") && name != SOURCE_FILE }
            ?.sorted()
            .orEmpty()
        check(files.isNotEmpty()) { "No case file in $path" }
        return files
    }

    private fun missing(path: String): String = "Missing $path: run the pullFeatureFlagsFixtures task"

    fun readCases(file: String, path: String): List<Case> =
        JsonParser.parseString(readText(path)).asJsonArray.mapIndexed { index, case ->
            Case(file, index, case.asJsonObject)
        }

    /** Whether the case's `_skip` or `_include` filter excludes this platform. */
    fun isExcludedForPlatform(case: Case): Boolean {
        val skip = case.json["_skip"]?.asJsonArray?.any { it.asJsonObject["platform"].asString == PLATFORM } == true
        val include = case.json["_include"]?.asJsonArray
        return skip || (include != null && include.none { it.asJsonObject["platform"].asString == PLATFORM })
    }

    /** The context of the evaluation-only core: the targeting key and the attributes at the top level. */
    fun contextOf(case: Case): RulesEvaluationContext {
        val context = case.json["attributes"].asJsonObject.deepCopy()
        context.add(RulesEvaluationContext.TARGETING_KEY, case.json["targetingKey"] ?: JsonNull.INSTANCE)
        return RulesEvaluationContext.fromJson(context)
    }

    /** Evaluates [case] with the default value of its variation type, as an Android getter reads it. */
    fun evaluate(
        evaluator: RulesEvaluator,
        case: Case,
        evaluationTimeMs: Long,
        optOut: RulesExperimentationOptOut = RulesExperimentationOptOut.None
    ): RulesEvaluation<out Any> =
        evaluator.evaluate(case.flag, defaultValue(case), contextOf(case), evaluationTimeMs, optOut)

    /** The default value of [case], as the type that an Android getter of its variation type reads. */
    fun defaultValue(case: Case): Any {
        val default = case.json["defaultValue"]
        return when (case.variationType) {
            "BOOLEAN" -> default.asBoolean
            "STRING" -> default.asString
            "INTEGER" -> default.asInt
            "NUMERIC" -> default.asDouble
            "JSON" -> JSONObject(default.toString())
            else -> error("Unknown variation type ${case.variationType}")
        }
    }

    /** Checks the value, reason and error code, and the serial ID, logging decision and features when present. */
    fun assertResult(case: Case, actual: RulesEvaluation<out Any>, expected: JsonObject = case.result) {
        val message = "$case: $actual"
        assertThat(sameValue(toJson(actual.value), expected["value"])).describedAs(message).isTrue()
        assertThat(actual.reason.name).describedAs(message).isEqualTo(expected["reason"].asString)
        val errorCode = expected["errorCode"]
        if (errorCode != null && !errorCode.isJsonNull) {
            assertThat(actual.errorCode?.name).describedAs(message).isEqualTo(errorCode.asString)
        } else if (expected["reason"].asString != RulesReason.ERROR.name) {
            assertThat(actual.errorCode).describedAs(message).isNull()
        }
        expected["serialId"]?.let { serialId ->
            val expectedSerialId = if (serialId.isJsonNull) null else serialId.asInt
            assertThat(actual.assignment?.serialId).describedAs(message).isEqualTo(expectedSerialId)
        }
        expected["doLog"]?.let { assertThat(actual.assignment?.doLog).describedAs(message).isEqualTo(it.asBoolean) }
        expected["features"]?.asJsonObject?.let { assertFeatures(message, actual.assignment?.features.orEmpty(), it) }
    }

    private fun assertFeatures(message: String, features: List<SplitFeature>, expected: JsonObject) {
        for (destination in listOf("HOOK", "EXPOSURE", "EVALUATION")) {
            val routed = features.forDestination(destination)
            val expectedRouted = expected[destination]?.asJsonObject ?: JsonObject()
            assertThat(routed.keys).describedAs("$message $destination").isEqualTo(expectedRouted.keySet())
            for ((key, value) in routed) {
                assertThat(sameValue(toJson(value), expectedRouted[key])).describedAs("$message $destination $key")
                    .isTrue()
            }
        }
    }

    /** Converts a value that the evaluator returned to JSON. */
    fun toJson(value: Any?): JsonElement = when (value) {
        null, JSONObject.NULL -> JsonNull.INSTANCE
        is JSONObject -> JsonParser.parseString(value.toString())
        is String -> JsonPrimitive(value)
        is Boolean -> JsonPrimitive(value)
        is Number -> JsonPrimitive(value)
        else -> error("Unexpected value type ${value::class}")
    }

    /** Compares JSON values, and numbers by value: `5`, `5.0` and `5e0` are the same number. */
    fun sameValue(actual: JsonElement?, expected: JsonElement?): Boolean = when {
        actual == null || expected == null -> actual == expected
        actual is JsonObject && expected is JsonObject -> actual.keySet() == expected.keySet() &&
            actual.keySet().all { sameValue(actual[it], expected[it]) }
        actual is JsonArray && expected is JsonArray -> actual.size() == expected.size() &&
            (0 until actual.size()).all { sameValue(actual[it], expected[it]) }
        actual is JsonPrimitive && expected is JsonPrimitive && actual.isNumber && expected.isNumber ->
            BigDecimal(actual.asString).compareTo(BigDecimal(expected.asString)) == 0
        else -> actual == expected
    }
}
