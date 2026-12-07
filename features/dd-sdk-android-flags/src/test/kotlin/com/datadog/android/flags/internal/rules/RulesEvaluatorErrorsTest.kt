/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

import com.datadog.android.flags.internal.rules.RulesConfigurationBuilder.Companion.NOW_MS
import com.datadog.android.flags.internal.rules.RulesConfigurationBuilder.Companion.allocation
import com.datadog.android.flags.internal.rules.RulesConfigurationBuilder.Companion.context
import com.datadog.android.flags.internal.rules.RulesConfigurationBuilder.Companion.range
import com.datadog.android.flags.internal.rules.RulesConfigurationBuilder.Companion.shardKey
import com.datadog.android.flags.internal.rules.RulesConfigurationBuilder.Companion.split
import com.datadog.android.flags.internal.rules.UfcCondition.Kind
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.util.function.Consumer

/**
 * Error results. Like the server's evaluator, a flag whose conditions, partition keys or splits are invalid fails
 * as a whole with PARSE_ERROR, even when an earlier allocation would match first. A variation value is checked only
 * when its split is selected. Other flags of the configuration still evaluate.
 */
internal class RulesEvaluatorErrorsTest {

    @Test
    fun `M return flag not found W evaluate() {unknown flag}`() {
        // Given
        val builder = RulesConfigurationBuilder()
        builder.gate(condition = null)

        // When
        val evaluation = builder.evaluator().evaluate("unknown", 42, context(), NOW_MS)

        // Then
        assertThat(evaluation.value).isEqualTo(42)
        assertThat(evaluation.reason).isEqualTo(RulesReason.ERROR)
        assertThat(evaluation.errorCode).isEqualTo(RulesErrorCode.FLAG_NOT_FOUND)
        assertThat(evaluation.flagMetadata.keys)
            .containsExactly("__dd_eval_timestamp_ms", "__dd_observe_full_evaluation_data")
    }

    @Test
    fun `M fail every flag that uses the regex W evaluate() {invalid regex in two conditions}`() {
        // Given
        // Two flags use the same invalid regex: the validator compiles it once, and both flags fail.
        val builder = RulesConfigurationBuilder()
        val email = builder.attribute("email")
        val regex = builder.regex("*@x.com")
        builder.gate(key = "first", condition = builder.condition(Kind.Regex(UfcRegexCondition(email, regex, false))))
        builder.gate(key = "second", condition = builder.condition(Kind.Regex(UfcRegexCondition(email, regex, true))))
        val evaluator = builder.evaluator()

        // When
        val evaluations = listOf("first", "second").map {
            evaluator.evaluate(it, false, context("user", "email" to "a@x.com"), NOW_MS)
        }

        // Then
        assertThat(evaluations.map { it.errorCode }).containsExactly(
            RulesErrorCode.PARSE_ERROR,
            RulesErrorCode.PARSE_ERROR
        )
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidFlags")
    fun `M fail with parse error and keep other flags W evaluate() {invalid flag}`(
        description: String,
        invalidate: Consumer<RulesConfigurationBuilder>
    ) {
        // Given
        val builder = RulesConfigurationBuilder()
        builder.gate(key = "valid", condition = null)
        invalidate.accept(builder)
        val evaluator = builder.evaluator()

        // When
        val evaluation = evaluator.evaluate(RulesConfigurationBuilder.GATE, false, context(), NOW_MS)

        // Then
        assertThat(evaluation.errorCode).describedAs("$description: $evaluation").isEqualTo(RulesErrorCode.PARSE_ERROR)
        assertThat(evaluation.reason).isEqualTo(RulesReason.ERROR)
        assertThat(evaluation.value).isFalse()
        assertThat(evaluator.evaluate("valid", false, context(), NOW_MS).value).isTrue()
    }

    @Test
    fun `M check the variation only when selected W evaluate() {invalid unselected variation}`() {
        // Given
        val builder = RulesConfigurationBuilder()
        val variations = listOf(
            builder.variation("valid", UfcVariation.Value.NumericValue(1.5)),
            builder.variation("infinite", UfcVariation.Value.NumericValue(Double.POSITIVE_INFINITY)),
            builder.variation("mismatch", UfcVariation.Value.BooleanValue(true))
        )
        val country = builder.attribute("country")
        builder.flag(
            "flag",
            UfcVariationType.NUMERIC,
            variations,
            listOf(
                allocation("infinite", builder.oneOf(country, "FR"), splits = listOf(split(1))),
                allocation("mismatch", builder.oneOf(country, "DE"), splits = listOf(split(2))),
                allocation("missing", builder.oneOf(country, "IT"), splits = listOf(split(3))),
                allocation("valid", null)
            )
        )
        val evaluator = builder.evaluator()

        // Then
        assertThat(evaluator.evaluate("flag", 0.0, context(), NOW_MS).value).isEqualTo(1.5)
        listOf("FR", "DE", "IT").forEach { value ->
            val evaluation = evaluator.evaluate("flag", 0.0, context("user", "country" to value), NOW_MS)
            assertThat(evaluation.errorCode).isEqualTo(RulesErrorCode.PARSE_ERROR)
        }
    }

    private companion object {

        @JvmStatic
        fun invalidFlags(): List<Arguments> = listOf(
            invalid("an unsupported feature level") {
                it.gate(condition = null)
                it.flag(RulesConfigurationBuilder.GATE, UfcVariationType.BOOLEAN, emptyList(), emptyList(), 1)
            },
            invalid("an unknown variation type") {
                it.flag(RulesConfigurationBuilder.GATE, UfcVariationType(9), emptyList(), emptyList())
            },
            invalid("an invalid regular expression after a matching allocation") { builder ->
                builder.gateAfterMatch(
                    builder.condition(
                        Kind.Regex(UfcRegexCondition(builder.attribute("email"), builder.regex("*@x.com"), false))
                    )
                )
            },
            invalid("a version comparand above 2^64 - 1") { builder ->
                builder.gateAfterMatch(
                    builder.condition(
                        Kind.Version(
                            UfcVersionCondition(
                                builder.attribute("app_version"),
                                UfcVersionComparator.EQUAL,
                                builder.version(listOf("18446744073709551616", "0", "0"))
                            )
                        )
                    )
                )
            },
            invalid("a NaN numeric comparand") { builder ->
                builder.gateAfterMatch(
                    builder.condition(
                        Kind.Numeric(
                            UfcNumericCondition(builder.attribute("age"), UfcNumericComparator.LESS_THAN, Double.NaN)
                        )
                    )
                )
            },
            invalid("an unknown comparator") { builder ->
                builder.gate(
                    condition = builder.condition(
                        Kind.Numeric(UfcNumericCondition(builder.attribute("age"), UfcNumericComparator(9), 1.0))
                    )
                )
            },
            invalid("an unknown condition kind") { it.gate(condition = it.condition(null)) },
            invalid("an unknown attribute reference") { builder ->
                builder.gate(condition = builder.oneOf(builder.reference(null), "x"))
            },
            invalid("an attribute path that starts with an array index") { builder ->
                builder.gate(condition = builder.oneOf(builder.path(0), "x"))
            },
            invalid("a condition index out of range") { it.gate(condition = 99) },
            invalid("an operand that is not a preceding condition") { builder ->
                val index = builder.all(1)
                builder.oneOf(builder.attribute("country"), "US")
                builder.gate(condition = index)
            },
            invalid("conditions nested too deep") { builder ->
                var index = builder.oneOf(builder.attribute("country"), "US")
                repeat(64) { index = builder.all(index) }
                builder.gate(condition = index)
            },
            invalid("a dependent-flag condition without variant keys") { builder ->
                builder.gate(condition = builder.dependsOn("other"))
            },
            invalid("a dependent-flag condition with an empty flag key") { builder ->
                builder.gate(condition = builder.dependsOn("", "on"))
            },
            invalid("zero total shards") { it.shardedGate(totalShards = 0, ranges = listOf(range(0, 1))) },
            invalid("total shards above 2^32 - 1") {
                it.shardedGate(totalShards = 4_294_967_296L, ranges = listOf(range(0, 1)))
            },
            invalid("a negative shard bound") { it.shardedGate(totalShards = 100, ranges = listOf(range(-1, 1))) },
            invalid("a split without a range for each partition key") {
                it.shardedGate(totalShards = 100, ranges = emptyList())
            },
            invalid("an unknown partition key") { builder ->
                builder.gate(condition = null)
                builder.flag(
                    RulesConfigurationBuilder.GATE,
                    UfcVariationType.BOOLEAN,
                    listOf(builder.variation("on", UfcVariation.Value.BooleanValue(true))),
                    listOf(allocation("a", null, listOf(UfcPartitionKey(null)), listOf(split(0, listOf(range(0, 1))))))
                )
            }
        )

        fun invalid(description: String, invalidate: (RulesConfigurationBuilder) -> Unit): Arguments =
            Arguments.of(description, Consumer<RulesConfigurationBuilder> { invalidate(it) })

        /** A gate whose first allocation always matches, before an allocation with [condition]. */
        fun RulesConfigurationBuilder.gateAfterMatch(condition: Int) {
            val variations = listOf(variation("on", UfcVariation.Value.BooleanValue(true)))
            flag(
                RulesConfigurationBuilder.GATE,
                UfcVariationType.BOOLEAN,
                variations,
                listOf(allocation("always", null), allocation("invalid", condition))
            )
        }

        fun RulesConfigurationBuilder.shardedGate(totalShards: Long, ranges: List<UfcPartitionRange>) {
            flag(
                RulesConfigurationBuilder.GATE,
                UfcVariationType.BOOLEAN,
                listOf(variation("on", UfcVariation.Value.BooleanValue(true))),
                listOf(
                    allocation(
                        "sharded",
                        null,
                        partitionKey = listOf(shardKey("salt-", targetingKey(), totalShards)),
                        splits = listOf(split(0, ranges = ranges))
                    )
                )
            )
        }
    }
}
