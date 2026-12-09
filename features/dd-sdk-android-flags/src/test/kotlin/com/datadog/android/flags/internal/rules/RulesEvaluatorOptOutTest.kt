/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

import com.datadog.android.flags.ExperimentationOptOutMode
import com.datadog.android.flags.internal.rules.RulesConfigurationBuilder.Companion.NOW_MS
import com.datadog.android.flags.internal.rules.RulesConfigurationBuilder.Companion.allocation
import com.datadog.android.flags.internal.rules.RulesConfigurationBuilder.Companion.context
import com.datadog.android.flags.internal.rules.RulesConfigurationBuilder.Companion.range
import com.datadog.android.flags.internal.rules.RulesConfigurationBuilder.Companion.shardKey
import com.datadog.android.flags.internal.rules.RulesConfigurationBuilder.Companion.split
import com.datadog.android.flags.internal.rules.RulesExperimentationOptOut.FutureExperimentsOnly
import com.datadog.android.flags.internal.rules.RulesExperimentationOptOut.Immediate
import com.datadog.android.flags.internal.rules.RulesExperimentationOptOut.None
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

/**
 * Experimentation opt-out, as the browser SDK's rules evaluator applies it. The 72 opt-out expectations of the core
 * suite cover the main cases (see [RulesSystemTestDataTest]); these cover the bounds and the order of the checks.
 */
internal class RulesEvaluatorOptOutTest {

    @Test
    fun `M keep every allocation W evaluate() {no opt-out}`() {
        // When
        val evaluation = experimentFlag(activation = null).evaluator().evaluate(FLAG, "default", context(), NOW_MS)

        // Then
        assertThat(evaluation.value).isEqualTo(EXPERIMENT)
    }

    @Test
    fun `M skip only the allocations that log exposures W evaluate() {immediate}`() {
        // Given
        val evaluator = experimentFlag(activation = before(CUTOFF)).evaluator()

        // When
        val evaluation = evaluator.evaluate(FLAG, "default", context(), NOW_MS, Immediate)

        // Then
        // The rollout logs no exposure, so the opt-out does not skip it.
        assertThat(evaluation.value).isEqualTo(ROLLOUT)
        assertThat(evaluation.assignment?.doLog).isFalse()
    }

    @ParameterizedTest(name = "activation {0}")
    @MethodSource("activations")
    fun `M skip an experiment activated at or after the cutoff W evaluate() {future experiments only}`(
        activation: UfcTimestamp?,
        expected: String
    ) {
        // Given
        val evaluator = experimentFlag(activation).evaluator()

        // When
        val evaluation = evaluator.evaluate(FLAG, "default", context(), NOW_MS, FutureExperimentsOnly(CUTOFF))

        // Then
        assertThat(evaluation.value).isEqualTo(expected)
    }

    @Test
    fun `M fail with PARSE_ERROR W evaluate() {future experiments only, unreachable invalid activation}`() {
        // Given
        val builder = RulesConfigurationBuilder()
        builder.flag(
            FLAG,
            UfcVariationType.STRING,
            listOf(builder.variation(ROLLOUT, builder.stringValue(ROLLOUT))),
            listOf(
                allocation("rollout", null, doLog = false),
                // The rollout serves every subject, so this experiment is never reached.
                allocation("experiment", null, activation = UfcTimestamp(seconds = YEAR_10000_SECONDS, nanos = 0))
            )
        )
        val evaluator = builder.evaluator()

        // When
        val future = evaluator.evaluate(FLAG, "default", context(), NOW_MS, FutureExperimentsOnly(CUTOFF))
        val immediate = evaluator.evaluate(FLAG, "default", context(), NOW_MS, Immediate)
        val none = evaluator.evaluate(FLAG, "default", context(), NOW_MS, None)

        // Then
        // Like the browser SDK: an invalid activation must not read as a missing one. The other modes read none.
        assertThat(future.errorCode).isEqualTo(RulesErrorCode.PARSE_ERROR)
        assertThat(future.errorMessage).isEqualTo("Invalid randomization activation timestamp")
        assertThat(immediate.value).isEqualTo(ROLLOUT)
        assertThat(none.value).isEqualTo(ROLLOUT)
    }

    @Test
    fun `M report the type mismatch first W evaluate() {future experiments only, invalid activation}`() {
        // Given
        val evaluator = experimentFlag(activation = UfcTimestamp(seconds = 0, nanos = NANOS_PER_SECOND)).evaluator()

        // When
        val evaluation = evaluator.evaluate(FLAG, 0, context(), NOW_MS, FutureExperimentsOnly(CUTOFF))

        // Then
        assertThat(evaluation.errorCode).isEqualTo(RulesErrorCode.TYPE_MISMATCH)
    }

    @Test
    fun `M evaluate no prerequisite and no shard W evaluate() {skipped experiment}`() {
        // Given
        val builder = RulesConfigurationBuilder()
        builder.gate(key = "leaf", condition = null)
        builder.flag(
            FLAG,
            UfcVariationType.STRING,
            listOf(
                builder.variation(EXPERIMENT, builder.stringValue(EXPERIMENT)),
                builder.variation(ROLLOUT, builder.stringValue(ROLLOUT))
            ),
            listOf(
                allocation(
                    "experiment",
                    builder.dependsOn("leaf", RulesConfigurationBuilder.ON),
                    partitionKey = listOf(shardKey("salt-", builder.targetingKey(), TOTAL_SHARDS)),
                    splits = listOf(split(0, ranges = listOf(range(0, TOTAL_SHARDS))))
                ),
                allocation("rollout", null, splits = listOf(split(1)), doLog = false)
            )
        )
        val evaluator = builder.evaluator()

        // When
        val optedIn = evaluator.evaluate(FLAG, "default", context(targetingKey = null), NOW_MS)
        val optedOut = evaluator.evaluate(FLAG, "default", context(targetingKey = null), NOW_MS, Immediate)

        // Then
        // The opt-out runs first, so the skipped experiment evaluates neither its prerequisite nor its shard.
        assertThat(optedIn.errorCode).isEqualTo(RulesErrorCode.TARGETING_KEY_MISSING)
        assertThat(optedOut.value).isEqualTo(ROLLOUT)
        assertThat(optedOut.dependencies).isEmpty()
    }

    @Test
    fun `M apply the same opt-out W evaluate() {prerequisite with an experiment}`() {
        // Given
        val builder = RulesConfigurationBuilder()
        builder.gate(key = "leaf", condition = null)
        dependentGate(builder)
        val evaluator = builder.evaluator()

        // When
        val optedIn = evaluator.evaluate(RulesConfigurationBuilder.GATE, false, context(), NOW_MS)
        val optedOut = evaluator.evaluate(RulesConfigurationBuilder.GATE, false, context(), NOW_MS, Immediate)

        // Then
        // The prerequisite's "targeted" allocation logs exposures. Skipped, it resolves to its fallback, "off".
        assertThat(optedIn.value).isTrue()
        assertThat(optedOut.value).isFalse()
        assertThat(optedOut.dependencies.single().assignment?.variationKey).isEqualTo(RulesConfigurationBuilder.OFF)
    }

    @Test
    fun `M fail the prerequisite with PARSE_ERROR W evaluate() {prerequisite with an invalid activation}`() {
        // Given
        val builder = RulesConfigurationBuilder()
        builder.flag(
            "leaf",
            UfcVariationType.BOOLEAN,
            listOf(builder.variation(RulesConfigurationBuilder.ON, UfcVariation.Value.BooleanValue(true))),
            listOf(allocation("experiment", null, activation = UfcTimestamp(seconds = YEAR_10000_SECONDS, nanos = 0)))
        )
        dependentGate(builder)
        val evaluator = builder.evaluator()

        // When
        val evaluation = evaluator.evaluate(
            RulesConfigurationBuilder.GATE,
            false,
            context(),
            NOW_MS,
            FutureExperimentsOnly(CUTOFF)
        )

        // Then
        assertThat(evaluation.errorCode).isEqualTo(RulesErrorCode.GENERAL)
        assertThat(evaluation.dependencies.single().errorCode).isEqualTo(RulesErrorCode.PARSE_ERROR)
    }

    @ParameterizedTest(name = "attribute [{0}]")
    @MethodSource("attributeValues")
    fun `M read the policy from the context W of()`(value: Any?, expected: RulesExperimentationOptOut?) {
        // Given
        val context = context("user", "dd_experimentation_opt_out_at" to value)

        // When
        val policy = RulesExperimentationOptOut.of(ExperimentationOptOutMode.FUTURE_EXPERIMENTS_ONLY, context)

        // Then
        assertThat(policy).isEqualTo(expected)
    }

    @Test
    fun `M read no policy W of() {disabled mode or no attribute}`() {
        // Given
        val withAttribute = context("user", "dd_experimentation_opt_out_at" to "not-a-timestamp")
        val withoutAttribute = context("user", "country" to "US")

        // When
        val disabled = RulesExperimentationOptOut.of(ExperimentationOptOutMode.DISABLED, withAttribute)
        val absent = RulesExperimentationOptOut.of(ExperimentationOptOutMode.IMMEDIATE, withoutAttribute)
        val immediate = RulesExperimentationOptOut.of(
            ExperimentationOptOutMode.IMMEDIATE,
            context("user", "dd_experimentation_opt_out_at" to "2026-10-19T12:00:00Z")
        )

        // Then
        assertThat(disabled).isEqualTo(None)
        assertThat(absent).isEqualTo(None)
        assertThat(immediate).isEqualTo(Immediate)
    }

    @Test
    fun `M compare seconds, then nanoseconds W compareTo()`() {
        // Given
        val instants = listOf(
            RulesInstant(seconds = 1, nanos = 0),
            RulesInstant(seconds = -1, nanos = 999_999_999),
            RulesInstant(seconds = 0, nanos = 1),
            RulesInstant(seconds = 0, nanos = 0)
        )

        // When
        val sorted = instants.sorted()

        // Then
        assertThat(sorted).containsExactly(
            RulesInstant(seconds = -1, nanos = 999_999_999),
            RulesInstant(seconds = 0, nanos = 0),
            RulesInstant(seconds = 0, nanos = 1),
            RulesInstant(seconds = 1, nanos = 0)
        )
    }

    @Test
    fun `M accept the range of a protobuf timestamp only W RulesInstant_of()`() {
        // Then
        assertThat(RulesInstant.of(UfcTimestamp(seconds = YEAR_1_SECONDS, nanos = 0))).isNotNull()
        assertThat(RulesInstant.of(UfcTimestamp(seconds = YEAR_10000_SECONDS - 1, nanos = MAX_NANOS))).isNotNull()
        assertThat(RulesInstant.of(UfcTimestamp(seconds = YEAR_1_SECONDS - 1, nanos = 0))).isNull()
        assertThat(RulesInstant.of(UfcTimestamp(seconds = YEAR_10000_SECONDS, nanos = 0))).isNull()
        assertThat(RulesInstant.of(UfcTimestamp(seconds = 0, nanos = -1))).isNull()
        assertThat(RulesInstant.of(UfcTimestamp(seconds = 0, nanos = NANOS_PER_SECOND))).isNull()
    }

    /**
     * The `gate` flag, on when the prerequisite `leaf` is on. Its allocations log no exposure, so an opt-out does not
     * skip them, and the prerequisite is evaluated.
     */
    private fun dependentGate(builder: RulesConfigurationBuilder) {
        builder.flag(
            RulesConfigurationBuilder.GATE,
            UfcVariationType.BOOLEAN,
            listOf(
                builder.variation(RulesConfigurationBuilder.ON, UfcVariation.Value.BooleanValue(true)),
                builder.variation(RulesConfigurationBuilder.OFF, UfcVariation.Value.BooleanValue(false))
            ),
            listOf(
                allocation(
                    "targeted",
                    builder.dependsOn("leaf", RulesConfigurationBuilder.ON),
                    splits = listOf(split(0, reason = UfcReason.TARGETING_MATCH)),
                    doLog = false
                ),
                allocation("fallback", null, splits = listOf(split(1)), doLog = false)
            )
        )
    }

    /** An experiment that logs exposures, then a rollout that does not. Both serve every subject. */
    private fun experimentFlag(activation: UfcTimestamp?): RulesConfigurationBuilder {
        val builder = RulesConfigurationBuilder()
        builder.flag(
            FLAG,
            UfcVariationType.STRING,
            listOf(
                builder.variation(EXPERIMENT, builder.stringValue(EXPERIMENT)),
                builder.variation(ROLLOUT, builder.stringValue(ROLLOUT))
            ),
            listOf(
                allocation("experiment", null, splits = listOf(split(0)), activation = activation),
                allocation("rollout", null, splits = listOf(split(1)), doLog = false)
            )
        )
        return builder
    }

    private companion object {
        const val FLAG = "opt-out-flag"
        const val EXPERIMENT = "experiment"
        const val ROLLOUT = "rollout"
        const val TOTAL_SHARDS = 100L
        const val NANOS_PER_SECOND = 1_000_000_000
        const val MAX_NANOS = 999_999_999

        // 0001-01-01T00:00:00Z and 10000-01-01T00:00:00Z.
        const val YEAR_1_SECONDS = -62_135_596_800L
        const val YEAR_10000_SECONDS = 253_402_300_800L

        // 2026-10-19T12:00:00.123456789Z
        val CUTOFF = RulesInstant(seconds = 1_792_411_200L, nanos = 123_456_789)

        fun before(instant: RulesInstant) = UfcTimestamp(instant.seconds - 1, instant.nanos)

        @JvmStatic
        fun activations(): List<Arguments> = listOf(
            Arguments.of(UfcTimestamp(CUTOFF.seconds - 1, MAX_NANOS), EXPERIMENT),
            Arguments.of(UfcTimestamp(CUTOFF.seconds, CUTOFF.nanos - 1), EXPERIMENT),
            Arguments.of(UfcTimestamp(CUTOFF.seconds, CUTOFF.nanos), ROLLOUT),
            Arguments.of(UfcTimestamp(CUTOFF.seconds, CUTOFF.nanos + 1), ROLLOUT),
            // A missing activation counts as after every opt-out.
            Arguments.of(null, ROLLOUT)
        )

        @JvmStatic
        fun attributeValues(): List<Arguments> = listOf(
            Arguments.of("2026-10-19T12:00:00.123456789Z", FutureExperimentsOnly(CUTOFF)),
            // An offset, lowercase separators, and digits after the ninth, which are dropped.
            Arguments.of("2026-10-19t08:00:00.1234567891-04:00", FutureExperimentsOnly(CUTOFF)),
            Arguments.of("not-a-timestamp", null),
            Arguments.of("2026-02-30T12:00:00Z", null),
            Arguments.of("2026-10-19T24:00:00Z", null),
            Arguments.of("", null),
            Arguments.of(true, null),
            Arguments.of(1_792_411_200L, null),
            Arguments.of(null, null)
        )
    }
}
