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
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/** Dependent-flag conditions. The shared `dependent-flags` suite covers the main cases; these cover the limits. */
internal class RulesEvaluatorDependenciesTest {

    @Test
    fun `M reject every dependency W evaluate() {maximum depth 0}`() {
        // Given
        val builder = RulesConfigurationBuilder()
        builder.evaluatorParams = UfcEvaluatorParams(maxDependencyDepth = 0)
        builder.gate(key = "leaf", condition = null)
        builder.gate(condition = builder.dependsOn("leaf", "on"))

        // When
        val evaluation = builder.evaluator().evaluate(RulesConfigurationBuilder.GATE, false, context(), NOW_MS)

        // Then
        assertThat(evaluation.errorCode).isEqualTo(RulesErrorCode.GENERAL)
        assertThat(evaluation.errorMessage)
            .isEqualTo("prerequisite flag \"leaf\" failed: maximum flag dependency depth exceeded")
        assertThat(evaluation.dependencies).containsExactly(
            RulesDependencyEvaluation("leaf", null, RulesErrorCode.GENERAL, "maximum flag dependency depth exceeded")
        )
    }

    @ParameterizedTest(name = "maxDependencyDepth {0}")
    @ValueSource(longs = [256L, Long.MAX_VALUE, -1L])
    fun `M use the default depth of 10 W evaluate() {maximum depth above 255}`(maxDependencyDepth: Long) {
        // Given
        val builder = chain(length = 11)
        // The decoder keeps the uint64 in a Long: -1 is 2^64 - 1.
        builder.evaluatorParams = UfcEvaluatorParams(maxDependencyDepth)
        val evaluator = builder.evaluator()

        // When
        val withinDepth = evaluator.evaluate("flag-1", false, context(), NOW_MS)
        val overDepth = evaluator.evaluate("flag-0", false, context(), NOW_MS)

        // Then
        // Like the server's evaluator and the browser SDK, a value above 255 is the default, 10.
        assertThat(withinDepth.value).isTrue()
        assertThat(withinDepth.dependencies).hasSize(10)
        assertThat(overDepth.errorCode).isEqualTo(RulesErrorCode.GENERAL)
        assertThat(overDepth.errorMessage)
            .isEqualTo("prerequisite flag \"flag-11\" failed: maximum flag dependency depth exceeded")
    }

    @ParameterizedTest(name = "with evaluatorParams {0}")
    @ValueSource(booleans = [false, true])
    fun `M use the default depth of 10 W evaluate() {no maximum depth}`(hasEvaluatorParams: Boolean) {
        // Given
        val builder = chain(length = 11)
        builder.evaluatorParams = if (hasEvaluatorParams) UfcEvaluatorParams(maxDependencyDepth = null) else null
        val evaluator = builder.evaluator()

        // When
        val withinDepth = evaluator.evaluate("flag-1", false, context(), NOW_MS)
        val overDepth = evaluator.evaluate("flag-0", false, context(), NOW_MS)

        // Then
        assertThat(withinDepth.value).isTrue()
        assertThat(withinDepth.dependencies).hasSize(10)
        assertThat(overDepth.errorCode).isEqualTo(RulesErrorCode.GENERAL)
    }

    @Test
    fun `M tell a written 0 from an absent value W decode() {maximum depth}`() {
        // Given
        // FlagsConfiguration field 11 (EvaluatorParams), with and without its field 1, max_dependency_depth = 0.
        val written = byteArrayOf(0x5A, 0x02, 0x08, 0x00)
        val absent = byteArrayOf(0x5A, 0x00)

        // When
        val writtenDepth = preparedDepth(written)
        val absentDepth = preparedDepth(absent)
        val noParamsDepth = preparedDepth(ByteArray(0))

        // Then
        // The field is an optional uint64, so a 0 is on the wire, and it rejects every dependency.
        assertThat(writtenDepth).isEqualTo(0)
        assertThat(absentDepth).isEqualTo(10)
        assertThat(noParamsDepth).isEqualTo(10)
    }

    @Test
    fun `M accept 255 levels W evaluate() {maximum depth 255}`() {
        // Given
        val builder = chain(length = 255)
        builder.evaluatorParams = UfcEvaluatorParams(maxDependencyDepth = 255)

        // When
        val evaluation = builder.evaluator().evaluate("flag-0", false, context(), NOW_MS)

        // Then
        assertThat(evaluation.value).isTrue()
        assertThat(evaluation.assignment?.dependencyKeys).hasSize(255)
    }

    @Test
    fun `M evaluate a prerequisite once W evaluate() {prerequisite used twice}`() {
        // Given
        val builder = RulesConfigurationBuilder()
        builder.gate(key = "leaf", condition = null)
        builder.gate(key = "middle", condition = builder.dependsOn("leaf", "on"))
        builder.gate(condition = builder.all(builder.dependsOn("leaf", "on"), builder.dependsOn("middle", "on")))

        // When
        val evaluation = builder.evaluator().evaluate(RulesConfigurationBuilder.GATE, false, context(), NOW_MS)

        // Then
        assertThat(evaluation.value).isTrue()
        assertThat(evaluation.dependencies.map { it.flagKey }).containsExactly("leaf", "middle")
        assertThat(evaluation.assignment?.dependencyKeys).containsExactly("leaf", "middle")
    }

    @Test
    fun `M report the prerequisite's error and fail with general W evaluate() {prerequisite fails}`() {
        // Given
        val builder = RulesConfigurationBuilder()
        builder.flag(
            "sharded",
            UfcVariationType.STRING,
            listOf(builder.variation("on", builder.stringValue("on"))),
            listOf(
                allocation(
                    "rollout",
                    null,
                    partitionKey = listOf(shardKey("salt-", builder.targetingKey(), 100)),
                    splits = listOf(split(0, ranges = listOf(range(0, 100))))
                )
            )
        )
        builder.gate(key = "middle", condition = builder.dependsOn("sharded", "on"))
        builder.gate(condition = builder.dependsOn("middle", "on"))

        // When
        val evaluation = builder.evaluator().evaluate(RulesConfigurationBuilder.GATE, false, context(null), NOW_MS)

        // Then
        val message = "prerequisite flag \"sharded\" failed: Targeting key is required for split evaluation"
        assertThat(evaluation.errorCode).isEqualTo(RulesErrorCode.GENERAL)
        assertThat(evaluation.errorMessage).isEqualTo(message)
        assertThat(evaluation.dependencies).containsExactly(
            RulesDependencyEvaluation(
                "sharded",
                null,
                RulesErrorCode.TARGETING_KEY_MISSING,
                "Targeting key is required for split evaluation"
            ),
            RulesDependencyEvaluation("middle", null, RulesErrorCode.GENERAL, message)
        )
    }

    @Test
    fun `M fail with general W evaluate() {invalid prerequisite}`() {
        // Given
        val builder = RulesConfigurationBuilder()
        builder.flag("invalid", UfcVariationType(9), emptyList(), emptyList())
        builder.gate(condition = builder.dependsOn("invalid", "on"))

        // When
        val evaluation = builder.evaluator().evaluate(RulesConfigurationBuilder.GATE, false, context(), NOW_MS)

        // Then
        assertThat(evaluation.errorCode).isEqualTo(RulesErrorCode.GENERAL)
        assertThat(evaluation.dependencies.single().errorCode).isEqualTo(RulesErrorCode.PARSE_ERROR)
    }

    @Test
    fun `M not check the prerequisite type W evaluate() {string prerequisite of a boolean flag}`() {
        // Given
        val builder = RulesConfigurationBuilder()
        builder.flag(
            "color",
            UfcVariationType.STRING,
            listOf(builder.variation("blue", builder.stringValue("#0000ff"))),
            listOf(allocation("static", null))
        )
        builder.gate(condition = builder.dependsOn("color", "blue"))
        builder.gate(key = "not-blue", condition = builder.dependsOn("color", "blue", negate = true))
        val evaluator = builder.evaluator()

        // Then
        assertThat(evaluator.evaluate(RulesConfigurationBuilder.GATE, false, context(), NOW_MS).value).isTrue()
        assertThat(evaluator.evaluate("not-blue", false, context(), NOW_MS).value).isFalse()
    }

    @Test
    fun `M fail with general W evaluate() {flag that depends on itself}`() {
        // Given
        val builder = RulesConfigurationBuilder()
        builder.gate(condition = builder.dependsOn(RulesConfigurationBuilder.GATE, "on"))

        // When
        val evaluation = builder.evaluator().evaluate(RulesConfigurationBuilder.GATE, false, context(), NOW_MS)

        // Then
        assertThat(evaluation.errorCode).isEqualTo(RulesErrorCode.GENERAL)
        assertThat(
            evaluation.errorMessage
        ).isEqualTo("prerequisite flag \"gate\" failed: flag dependency cycle detected")
        assertThat(evaluation.dependencies).isEmpty()
    }

    @Test
    fun `M evaluate W evaluate() {conditions in progress up to the limit}`() {
        // Given
        // 8 flags of 64 nested conditions each: 512 conditions in progress at the deepest point.
        val builder = nestedChain(flags = MAX_NESTING_FLAGS, nesting = FLAG_NESTING)

        // When
        val evaluation = builder.evaluator().evaluate("flag-0", false, context(), NOW_MS)

        // Then
        assertThat(evaluation.errorCode).isNull()
        assertThat(evaluation.value).isTrue()
    }

    @Test
    fun `M fail with general W evaluate() {conditions in progress above the limit}`() {
        // Given
        // A ninth flag of nested conditions starts a condition above the limit of 512.
        val builder = nestedChain(flags = MAX_NESTING_FLAGS + 1, nesting = FLAG_NESTING)

        // When
        val evaluation = builder.evaluator().evaluate("flag-0", false, context(), NOW_MS)

        // Then
        assertThat(evaluation.errorCode).isEqualTo(RulesErrorCode.GENERAL)
        assertThat(evaluation.errorMessage)
            .isEqualTo("prerequisite flag \"flag-8\" failed: maximum condition nesting exceeded")
        // The prerequisite where the failure starts keeps its own message, and the flags above it the root message.
        val records = evaluation.dependencies.associate { it.flagKey to it.errorMessage }
        assertThat(records["flag-8"]).isEqualTo("maximum condition nesting exceeded")
        assertThat(records["flag-7"])
            .isEqualTo("prerequisite flag \"flag-8\" failed: maximum condition nesting exceeded")
    }

    @Test
    fun `M fail with general W evaluate() {deep nesting in a long chain, on a 1 MB stack}`() {
        // Given
        // 256 flags of 64 nested conditions pass both limits of the validator: 16,384 conditions in progress.
        val builder = nestedChain(flags = 256, nesting = FLAG_NESTING)
        val evaluator = builder.evaluator()
        var outcome: Result<RulesEvaluation<Boolean>>? = null

        // When
        val thread = Thread(
            null,
            { outcome = runCatching { evaluator.evaluate("flag-0", false, context(), NOW_MS) } },
            "evaluation",
            ONE_MEGABYTE
        )
        thread.start()
        thread.join()

        // Then
        // Without a limit across the prerequisites, the evaluation throws StackOverflowError on this stack.
        assertThat(checkNotNull(outcome).getOrThrow().errorCode).isEqualTo(RulesErrorCode.GENERAL)
    }

    /** `flag-0` depends on `flag-1`, which depends on `flag-2`, up to `flag-[length]`, which is always on. */
    private fun chain(length: Int): RulesConfigurationBuilder {
        val builder = RulesConfigurationBuilder()
        for (index in 0 until length) {
            builder.gate(key = "flag-$index", condition = builder.dependsOn("flag-${index + 1}", "on"))
        }
        builder.gate(key = "flag-$length", condition = null)
        return builder
    }

    private fun preparedDepth(bytes: ByteArray): Int {
        val configuration = checkNotNull(RulesConfigurationDecoder.decode(bytes)) { "Expected a valid configuration" }
        return RulesPreparedConfiguration(configuration).maxDependencyDepth
    }

    /**
     * `flag-0` depends on `flag-1`, up to `flag-[flags]`, which is always on. Each dependency is a dependent-flag
     * condition inside [nesting] - 1 nested ALL conditions, so each flag has [nesting] conditions in progress at its
     * deepest point. The maximum dependency depth allows the whole chain.
     */
    private fun nestedChain(flags: Int, nesting: Int): RulesConfigurationBuilder {
        val builder = RulesConfigurationBuilder()
        builder.evaluatorParams = UfcEvaluatorParams(maxDependencyDepth = 255)
        for (index in 0 until flags) {
            var condition = builder.dependsOn("flag-${index + 1}", "on")
            repeat(nesting - 1) { condition = builder.all(condition) }
            builder.gate(key = "flag-$index", condition = condition)
        }
        builder.gate(key = "flag-$flags", condition = null)
        return builder
    }

    private companion object {
        // The validator's limit for one flag: 63 nested ALL conditions around one dependent-flag condition.
        const val FLAG_NESTING = 64
        const val MAX_NESTING_FLAGS = RulesEvaluationSession.MAX_CONDITION_NESTING / FLAG_NESTING
        const val ONE_MEGABYTE = 1L shl 20
    }
}
