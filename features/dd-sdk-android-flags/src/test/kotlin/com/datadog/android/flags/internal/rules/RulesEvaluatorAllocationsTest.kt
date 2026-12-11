/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

import com.datadog.android.flags.internal.model.SplitFeature
import com.datadog.android.flags.internal.rules.RulesConfigurationBuilder.Companion.NOW_MS
import com.datadog.android.flags.internal.rules.RulesConfigurationBuilder.Companion.allocation
import com.datadog.android.flags.internal.rules.RulesConfigurationBuilder.Companion.context
import com.datadog.android.flags.internal.rules.RulesConfigurationBuilder.Companion.range
import com.datadog.android.flags.internal.rules.RulesConfigurationBuilder.Companion.shardKey
import com.datadog.android.flags.internal.rules.RulesConfigurationBuilder.Companion.split
import com.datadog.android.flags.internal.rules.RulesConfigurationBuilder.Companion.timeKey
import org.assertj.core.api.Assertions.assertThat
import org.json.JSONObject
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.util.TimeZone

/** Allocations, splits, variations and the result: time ranges, sharding, value reads and metadata. */
internal class RulesEvaluatorAllocationsTest {

    @ParameterizedTest(name = "time zone {0}")
    @ValueSource(strings = ["UTC", "Pacific/Kiritimati", "America/Los_Angeles", "Asia/Kathmandu"])
    fun `M include the start and the end W evaluate() {time range, any default time zone}`(zone: String) {
        // Given
        val defaultZone = TimeZone.getDefault()
        val builder = windowFlag(START_MS, END_MS)
        val evaluator = builder.evaluator()

        try {
            TimeZone.setDefault(TimeZone.getTimeZone(zone))

            // When
            val values = listOf(START_MS - 1, START_MS, END_MS - 1, END_MS, END_MS + 1).map {
                evaluator.evaluate(FLAG, "default", context(), it).value
            }

            // Then
            // Like the server's evaluator, the allocation is inactive only before its start or after its end. The
            // browser SDK excludes the end instant. Time coordinates are Unix milliseconds: the default time zone
            // does not change them.
            assertThat(values).containsExactly("fallback", "window", "window", "window", "fallback")
        } finally {
            TimeZone.setDefault(defaultZone)
        }
    }

    @ParameterizedTest(name = "clock {0}")
    @ValueSource(longs = [-1L, Long.MIN_VALUE])
    fun `M be before every bound W evaluate() {clock reading before 1970}`(nowMs: Long) {
        // Given
        val startOnly = windowFlag(START_MS, null).evaluator()
        val endOnly = windowFlag(null, END_MS).evaluator()
        val window = windowFlag(START_MS, END_MS).evaluator()

        // When
        val values = listOf(startOnly, endOnly, window).map { it.evaluate(FLAG, "default", context(), nowMs).value }

        // Then
        // Like iOS and the browser SDK. Read as an unsigned value, the clock would be after both bounds.
        assertThat(values).containsExactly("fallback", "window", "fallback")
    }

    @Test
    fun `M skip an allocation before its targeting W evaluate() {outside its time range}`() {
        // Given
        val builder = RulesConfigurationBuilder()
        builder.gate(key = FLAG, condition = null)
        builder.flag(
            "windowed",
            UfcVariationType.STRING,
            listOf(builder.variation("window", builder.stringValue("window"))),
            listOf(
                allocation(
                    "expired",
                    builder.dependsOn("missing-prerequisite", "on"),
                    partitionKey = listOf(timeKey()),
                    splits = listOf(split(0, ranges = listOf(range(null, START_MS)))),
                    doLog = true
                ),
                allocation("fallback", null)
            )
        )

        // When
        val evaluation = builder.evaluator().evaluate("windowed", "default", context(), NOW_MS)

        // Then
        // Like the server's evaluator: the expired allocation evaluates no condition, so no prerequisite either.
        assertThat(evaluation.value).isEqualTo("window")
        assertThat(evaluation.assignment?.allocationKey).isEqualTo("fallback")
        assertThat(evaluation.dependencies).isEmpty()
    }

    @Test
    fun `M select the shard of MD5 salt and value W evaluate() {MD5 partition key}`() {
        // Given
        val builder = RulesConfigurationBuilder()
        val key = shardKey("test-flag-", builder.targetingKey(), 10_000)
        builder.flag(
            FLAG,
            UfcVariationType.STRING,
            listOf(
                builder.variation("in", builder.stringValue("in")),
                builder.variation("out", builder.stringValue("out"))
            ),
            listOf(
                allocation(
                    "rollout",
                    null,
                    partitionKey = listOf(key),
                    splits = listOf(
                        // MD5("test-flag-alice") starts with bytes whose unsigned value modulo 10000 is 1556. A
                        // shard range excludes its upper bound, unlike a time range.
                        split(1, ranges = listOf(range(1550, 1556)), reason = UfcReason.SPLIT),
                        split(0, ranges = listOf(range(1556, 1557)), reason = UfcReason.SPLIT),
                        split(1, ranges = listOf(range(null, null)), reason = UfcReason.SPLIT)
                    )
                )
            )
        )
        val evaluator = builder.evaluator()

        // Then
        assertThat(evaluator.evaluate(FLAG, "", context("alice"), NOW_MS).value).isEqualTo("in")
        // MD5("test-flag-bob") gives the shard 4787.
        assertThat(evaluator.evaluate(FLAG, "", context("bob"), NOW_MS).value).isEqualTo("out")
    }

    @Test
    fun `M include the end of the time range only W evaluate() {time and shard partition keys}`() {
        // Given
        val builder = RulesConfigurationBuilder()
        builder.flag(
            FLAG,
            UfcVariationType.STRING,
            listOf(
                builder.variation("in", builder.stringValue("in")),
                builder.variation("out", builder.stringValue("out"))
            ),
            listOf(
                allocation(
                    "holdout",
                    null,
                    partitionKey = listOf(timeKey(), shardKey("test-flag-", builder.targetingKey(), 10_000)),
                    splits = listOf(
                        split(0, ranges = listOf(range(START_MS, END_MS), range(0, 1556)), reason = UfcReason.SPLIT),
                        split(1, ranges = listOf(range(START_MS, END_MS), range(null, null)), reason = UfcReason.SPLIT)
                    )
                ),
                allocation("fallback", null, splits = listOf(split(0)))
            )
        )
        val evaluator = builder.evaluator()

        // When
        val atEnd = evaluator.evaluate(FLAG, "default", context("alice"), END_MS)
        val afterEnd = evaluator.evaluate(FLAG, "default", context("alice"), END_MS + 1)

        // Then
        // At the end instant, the holdout is still active, and alice's shard 1556 is outside [0, 1556).
        assertThat(atEnd.value).isEqualTo("out")
        assertThat(atEnd.assignment?.allocationKey).isEqualTo("holdout")
        assertThat(afterEnd.assignment?.allocationKey).isEqualTo("fallback")
    }

    @Test
    fun `M require the targeting key only for a bounded shard range W evaluate() {no targeting key}`() {
        // Given
        val builder = RulesConfigurationBuilder()
        val bounded = allocation(
            "bounded",
            null,
            partitionKey = listOf(shardKey("salt-", builder.targetingKey(), 100)),
            splits = listOf(split(0, ranges = listOf(range(0, 100)), reason = UfcReason.SPLIT))
        )
        val unbounded = bounded.copy(key = "unbounded", splits = listOf(split(0, ranges = listOf(range(null, null)))))
        val variations = listOf(builder.variation("on", builder.stringValue("on")))
        builder.flag("bounded", UfcVariationType.STRING, variations, listOf(bounded))
        builder.flag("unbounded", UfcVariationType.STRING, variations, listOf(unbounded))
        val evaluator = builder.evaluator()

        // When
        val boundedEvaluation = evaluator.evaluate("bounded", "default", context(null), NOW_MS)
        val unboundedEvaluation = evaluator.evaluate("unbounded", "default", context(null), NOW_MS)
        val emptyKeyEvaluation = evaluator.evaluate("bounded", "default", context(""), NOW_MS)

        // Then
        assertThat(boundedEvaluation.errorCode).isEqualTo(RulesErrorCode.TARGETING_KEY_MISSING)
        assertThat(boundedEvaluation.value).isEqualTo("default")
        assertThat(unboundedEvaluation.value).isEqualTo("on")
        assertThat(emptyKeyEvaluation.value).isEqualTo("on")
    }

    @Test
    fun `M fail with invalid context W evaluate() {missing or unusable shard attribute}`() {
        // Given
        val builder = RulesConfigurationBuilder()
        builder.flag(
            FLAG,
            UfcVariationType.STRING,
            listOf(builder.variation("on", builder.stringValue("on"))),
            listOf(
                allocation(
                    "by-account",
                    null,
                    partitionKey = listOf(shardKey("salt-", builder.attribute("account"), 100)),
                    splits = listOf(split(0, ranges = listOf(range(0, 100))))
                )
            )
        )
        val evaluator = builder.evaluator()

        // Then
        assertThat(evaluator.evaluate(FLAG, "", context(), NOW_MS).errorCode).isEqualTo(RulesErrorCode.INVALID_CONTEXT)
        assertThat(evaluator.evaluate(FLAG, "", context("user", "account" to listOf(1L)), NOW_MS).errorCode)
            .isEqualTo(RulesErrorCode.INVALID_CONTEXT)
        assertThat(evaluator.evaluate(FLAG, "", context("user", "account" to 42L), NOW_MS).value).isEqualTo("on")
    }

    @Test
    fun `M shard a Long as the nearest Double W evaluate() {MD5 partition key, Long above 2^53}`() {
        // Given
        val builder = RulesConfigurationBuilder()
        builder.flag(
            FLAG,
            UfcVariationType.STRING,
            listOf(
                builder.variation("in", builder.stringValue("in")),
                builder.variation("out", builder.stringValue("out"))
            ),
            listOf(
                allocation(
                    "by-account",
                    null,
                    partitionKey = listOf(shardKey("salt-", builder.attribute("account"), 10_000)),
                    splits = listOf(
                        // MD5("salt-9007199254740992") gives the shard 8814, and MD5("salt-9007199254740993") 4605.
                        split(0, ranges = listOf(range(8814, 8815)), reason = UfcReason.SPLIT),
                        split(1, ranges = listOf(range(null, null)), reason = UfcReason.SPLIT)
                    )
                )
            )
        )
        val evaluator = builder.evaluator()

        // When
        val long = evaluator.evaluate(FLAG, "", context("user", "account" to 9_007_199_254_740_993L), NOW_MS)
        val text = evaluator.evaluate(FLAG, "", context("user", "account" to "9007199254740993"), NOW_MS)

        // Then
        // Like the server, which shards the text of its 64-bit float, where 2^53 + 1 is 2^53.
        assertThat(long.value).isEqualTo("in")
        assertThat(text.value).isEqualTo("out")
    }

    @Test
    fun `M keep every digit W evaluate() {integer variation above 2^53}`() {
        // Given
        val builder = integerFlag(9_007_199_254_740_993L)
        builder.gate(condition = builder.dependsOn(FLAG, "value"))
        val evaluator = builder.evaluator()

        // When
        val intRead = evaluator.evaluate(FLAG, 0, context(), NOW_MS)
        val doubleRead = evaluator.evaluate(FLAG, 0.0, context(), NOW_MS)
        val dependent = evaluator.evaluate(RulesConfigurationBuilder.GATE, false, context(), NOW_MS)

        // Then
        // The browser SDK fails with PARSE_ERROR: a JavaScript number cannot hold the value. The assignment keeps
        // it, and Android's getters read it like a precomputed flag: neither Int nor Double holds it exactly.
        assertThat(dependent.value).isTrue()
        assertThat(dependent.dependencies.single().assignment?.variationValue).isEqualTo("9007199254740993")
        assertThat(intRead.errorCode).isEqualTo(RulesErrorCode.TYPE_MISMATCH)
        assertThat(doubleRead.errorCode).isEqualTo(RulesErrorCode.TYPE_MISMATCH)
    }

    @Test
    fun `M read an integer variation W evaluate() {Int and Double reads}`() {
        // Given
        val evaluator = integerFlag(-2_147_483_648L).evaluator()

        // Then
        assertThat(evaluator.evaluate(FLAG, 0, context(), NOW_MS).value).isEqualTo(Int.MIN_VALUE)
        assertThat(evaluator.evaluate(FLAG, 0.0, context(), NOW_MS).value).isEqualTo(-2_147_483_648.0)
        assertThat(integerFlag(2_147_483_648L).evaluator().evaluate(FLAG, 0, context(), NOW_MS).errorCode)
            .isEqualTo(RulesErrorCode.TYPE_MISMATCH)
    }

    @Test
    fun `M read a whole numeric value as Int W evaluate() {3_0 and 2_5}`() {
        // Given
        val three = numericFlag(3.0).evaluator()
        val twoAndHalf = numericFlag(2.5).evaluator()

        // When
        val threeAsInt = three.evaluate(FLAG, 0, context(), NOW_MS)
        val twoAndHalfAsInt = twoAndHalf.evaluate(FLAG, 0, context(), NOW_MS)
        val twoAndHalfAsDouble = twoAndHalf.evaluate(FLAG, 0.0, context(), NOW_MS)

        // Then
        // The server's precompute service sends both integer and numeric flags as `number`, and Android reads a
        // number as Int only without loss. The same flag gives the same value in precomputed and rules modes.
        assertThat(threeAsInt.value).isEqualTo(3)
        assertThat(threeAsInt.reason).isEqualTo(RulesReason.STATIC)
        assertThat(twoAndHalfAsInt.errorCode).isEqualTo(RulesErrorCode.TYPE_MISMATCH)
        assertThat(twoAndHalfAsInt.value).isEqualTo(0)
        assertThat(twoAndHalfAsDouble.value).isEqualTo(2.5)
    }

    @ParameterizedTest(name = "value {0}")
    @ValueSource(
        doubles = [1_152_921_504_606_846_976.0, -9_007_199_254_740_994.0, 1e20, 1e64, -1e300, Double.MAX_VALUE]
    )
    fun `M read the Double W evaluate() {whole numeric value of 2^53 or more}`(value: Double) {
        // When
        val evaluation = numericFlag(value).evaluator().evaluate(FLAG, 0.0, context(), NOW_MS)

        // Then
        // The configuration holds a Double, which a Double read returns, like the browser SDK and the server. The
        // text of a value above 64 digits, such as 1e300, is not its exact value, so FlagValueConverter rejects it.
        assertThat(evaluation.errorCode).isNull()
        assertThat(evaluation.value).isEqualTo(value)
    }

    @Test
    fun `M fail with type mismatch W evaluate() {whole numeric value above Int read as Int}`() {
        // When
        val evaluation = numericFlag(1e300).evaluator().evaluate(FLAG, 0, context(), NOW_MS)

        // Then
        assertThat(evaluation.errorCode).isEqualTo(RulesErrorCode.TYPE_MISMATCH)
    }

    @Test
    fun `M return a type mismatch before the allocations W evaluate() {other value type}`() {
        // Given
        val builder = RulesConfigurationBuilder()
        builder.gate(key = FLAG, condition = builder.dependsOn("missing-prerequisite", "on"))

        // When
        val evaluation = builder.evaluator().evaluate(FLAG, "default", context(), NOW_MS)

        // Then
        assertThat(evaluation.errorCode).isEqualTo(RulesErrorCode.TYPE_MISMATCH)
        assertThat(evaluation.reason).isEqualTo(RulesReason.ERROR)
        assertThat(evaluation.dependencies).isEmpty()
    }

    @Test
    fun `M read JSON objects with exact integers W evaluate() {JSON variation}`() {
        // Given
        val builder = jsonFlag("""{"id":9007199254740993,"nested":{"ok":true}}""")

        // When
        val evaluation = builder.evaluator().evaluate(FLAG, JSONObject(), context(), NOW_MS)

        // Then
        assertThat(evaluation.value.getLong("id")).isEqualTo(9_007_199_254_740_993L)
        assertThat(evaluation.value.getJSONObject("nested").getBoolean("ok")).isTrue()
        assertThat(evaluation.flagMetadata[RulesEvaluator.LEGACY_VARIATION_TYPE]).isEqualTo("object")
    }

    @ParameterizedTest(name = "document [{0}]")
    @ValueSource(
        strings = [
            "{a:1}", "{'a':1}", "{} {}", "{\"a\":NaN}", "{\"a\":1,}", "/* c */ {}", "",
            // Gson's non-lenient reader accepts these: keywords in another case and control characters in a string.
            "{\"a\":TRUE}", "{\"a\":\"line\nbreak\"}",
            // Gson throws NumberFormatException for this escape.
            "{\"a\":\"\\u00zz\"}"
        ]
    )
    fun `M fail with parse error W evaluate() {invalid JSON variation}`(document: String) {
        // When
        val evaluation = jsonFlag(document).evaluator().evaluate(FLAG, JSONObject(), context(), NOW_MS)

        // Then
        // Android's org.json would accept some of these documents. The browser SDK and the server parse strict JSON.
        assertThat(evaluation.errorCode).isEqualTo(RulesErrorCode.PARSE_ERROR)
    }

    @Test
    fun `M read the JSON object W evaluate() {JSON variation with a number longer than Gson reads}`() {
        // Given
        val number = "1." + "1".repeat(1_100)

        // When
        val evaluation = jsonFlag("{\"a\":$number}").evaluator().evaluate(FLAG, JSONObject(), context(), NOW_MS)

        // Then
        // Gson 2.10 rejects a number of 1,024 characters or more, which JSON.parse and the server read.
        assertThat(evaluation.errorCode).isNull()
        assertThat(evaluation.value.getDouble("a")).isEqualTo(number.toDouble())
    }

    @Test
    fun `M report the metadata of the browser SDK W evaluate() {assignment}`() {
        // Given
        val builder = RulesConfigurationBuilder()
        builder.observeFullEvaluationData = true
        builder.flag(
            FLAG,
            UfcVariationType.INTEGER,
            listOf(builder.variation("one", UfcVariation.Value.IntegerValue(1))),
            listOf(
                allocation(
                    "experiment",
                    null,
                    splits = listOf(
                        split(
                            0,
                            serialId = 0,
                            reason = UfcReason.SPLIT,
                            features = listOf(
                                feature("holdout", UfcFeature.Value.StringValue("q3"), "HOOK", "EVALUATION"),
                                feature("holdout", UfcFeature.Value.StringValue("ignored"), "HOOK"),
                                feature("rate", UfcFeature.Value.NumberValue(Double.NaN), "HOOK"),
                                feature("rate", UfcFeature.Value.NumberValue(0.5), "EXPOSURE", "TELEMETRY", ""),
                                feature("", UfcFeature.Value.BoolValue(true), "HOOK"),
                                feature("none", UfcFeature.Value.BoolValue(true), "")
                            )
                        )
                    )
                )
            )
        )

        // When
        val evaluation = builder.evaluator().evaluate(FLAG, 0, context(), NOW_MS)

        // Then
        assertThat(evaluation.value).isEqualTo(1)
        assertThat(evaluation.variant).isEqualTo("one")
        assertThat(evaluation.reason).isEqualTo(RulesReason.SPLIT)
        assertThat(evaluation.flagMetadata).isEqualTo(
            mapOf(
                "__dd_eval_timestamp_ms" to NOW_MS,
                "__dd_observe_full_evaluation_data" to true,
                "__dd_allocation_key" to "experiment",
                "__dd_do_log" to true,
                "__dd_split_serial_id" to 0,
                "__dd_feature.holdout" to "q3",
                "__dd_evaluation_feature.holdout" to "q3",
                "__dd_has_evaluation_features" to true,
                "__dd_exposure_feature.rate" to 0.5,
                "allocationKey" to "experiment",
                "variationType" to "number",
                "doLog" to true
            )
        )
        // A non-finite number is not a valid feature, so it does not claim its key. Unknown destinations are kept.
        assertThat(evaluation.assignment?.features).containsExactly(
            SplitFeature("holdout", "q3", listOf("HOOK", "EVALUATION")),
            SplitFeature("rate", 0.5, listOf("EXPOSURE", "TELEMETRY"))
        )
    }

    @Test
    fun `M report the timestamp and consent only W evaluate() {no allocation matches}`() {
        // Given
        val builder = RulesConfigurationBuilder()
        builder.flag(FLAG, UfcVariationType.BOOLEAN, emptyList(), emptyList())

        // When
        val evaluation = builder.evaluator().evaluate(FLAG, true, context(), NOW_MS)

        // Then
        assertThat(evaluation.value).isTrue()
        assertThat(evaluation.reason).isEqualTo(RulesReason.DEFAULT)
        assertThat(evaluation.variant).isNull()
        assertThat(evaluation.errorCode).isNull()
        assertThat(evaluation.flagMetadata).isEqualTo(
            mapOf("__dd_eval_timestamp_ms" to NOW_MS, "__dd_observe_full_evaluation_data" to false)
        )
    }

    @Test
    fun `M report an unknown reason W evaluate() {split reason unknown to this version}`() {
        // Given
        val builder = RulesConfigurationBuilder()
        val variations = listOf(builder.variation("on", UfcVariation.Value.BooleanValue(true)))
        val unknown = allocation("a", null, splits = listOf(split(0, reason = UfcReason(99))))
        val unspecified = allocation("a", null, splits = listOf(split(0, reason = UfcReason.UNSPECIFIED)))
        builder.flag(FLAG, UfcVariationType.BOOLEAN, variations, listOf(unknown))
        builder.flag("unspecified", UfcVariationType.BOOLEAN, variations, listOf(unspecified))
        val evaluator = builder.evaluator()

        // Then
        assertThat(evaluator.evaluate(FLAG, false, context(), NOW_MS).reason).isEqualTo(RulesReason.UNKNOWN)
        assertThat(evaluator.evaluate("unspecified", false, context(), NOW_MS).reason).isEqualTo(RulesReason.UNKNOWN)
    }

    private fun windowFlag(from: Long?, to: Long?): RulesConfigurationBuilder {
        val builder = RulesConfigurationBuilder()
        builder.flag(
            FLAG,
            UfcVariationType.STRING,
            listOf(
                builder.variation("window", builder.stringValue("window")),
                builder.variation("fallback", builder.stringValue("fallback"))
            ),
            listOf(
                allocation(
                    "window",
                    null,
                    partitionKey = listOf(timeKey()),
                    splits = listOf(split(0, ranges = listOf(range(from, to)), reason = UfcReason.DEFAULT))
                ),
                allocation("fallback", null, splits = listOf(split(1)))
            )
        )
        return builder
    }

    private fun integerFlag(value: Long) =
        singleVariationFlag(UfcVariationType.INTEGER, UfcVariation.Value.IntegerValue(value))

    private fun numericFlag(value: Double) =
        singleVariationFlag(UfcVariationType.NUMERIC, UfcVariation.Value.NumericValue(value))

    private fun jsonFlag(document: String): RulesConfigurationBuilder {
        val builder = RulesConfigurationBuilder()
        val value = UfcVariation.Value.JsonStringIndex(builder.json(document))
        return singleVariationFlag(UfcVariationType.JSON, value, builder)
    }

    private fun singleVariationFlag(
        type: UfcVariationType,
        value: UfcVariation.Value,
        builder: RulesConfigurationBuilder = RulesConfigurationBuilder()
    ): RulesConfigurationBuilder {
        builder.flag(FLAG, type, listOf(builder.variation("value", value)), listOf(allocation("static", null)))
        return builder
    }

    private fun feature(key: String, value: UfcFeature.Value?, vararg destinations: String) =
        UfcFeature(key, value, destinations.toList())

    private companion object {
        const val FLAG = "flag"
        const val START_MS = 1_790_000_000_000L
        const val END_MS = 1_800_000_000_000L
    }
}
