/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

import com.datadog.android.flags.internal.rules.RulesConfigurationBuilder.Companion.NOW_MS
import com.datadog.android.flags.internal.rules.RulesConfigurationBuilder.Companion.allocation
import com.datadog.android.flags.internal.rules.RulesConfigurationBuilder.Companion.context
import com.datadog.android.flags.internal.rules.RulesConfigurationBuilder.Companion.matches
import com.datadog.android.flags.internal.rules.RulesConfigurationBuilder.Companion.split
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.function.ThrowingSupplier
import java.time.Duration

/**
 * Conditions that other conditions share. Like the browser SDK, the evaluator keeps the outcome of each condition for
 * the flag it evaluates, so a shared condition is evaluated once.
 */
internal class RulesEvaluatorSharedConditionsTest {

    @Test
    fun `M evaluate a shared condition once W evaluate() {nested conditions that share their operand}`() {
        // Given
        // Each condition is ALL(previous, previous). Read as a tree, the graph has 2^40 leaves, so an evaluation that
        // does not keep outcomes would not end.
        val builder = RulesConfigurationBuilder()
        var condition = builder.oneOf(builder.attribute("plan"), "pro")
        repeat(SHARED_LEVELS) { condition = builder.all(condition, condition) }
        builder.gate(condition = condition)
        val evaluator = builder.evaluator()

        // When
        val matches = assertTimeoutPreemptively(
            TIMEOUT,
            ThrowingSupplier { evaluator.matches(context("user", "plan" to "pro")) }
        )

        // Then
        assertThat(matches).isTrue()
    }

    @Test
    fun `M select the prerequisite again W evaluate() {shared condition after an allocation that does not match}`() {
        // Given
        // The first allocation needs `leaf` and the plan "free". The context has the plan "pro", so the allocation
        // does not match and removes the `leaf` exposure. The second allocation needs only `leaf`: the kept outcome of
        // that condition must select `leaf` again.
        val builder = RulesConfigurationBuilder()
        builder.gate(key = "leaf", condition = null)
        val needsLeaf = builder.dependsOn("leaf", RulesConfigurationBuilder.ON)
        builder.flag(
            RulesConfigurationBuilder.GATE,
            UfcVariationType.BOOLEAN,
            listOf(
                builder.variation(RulesConfigurationBuilder.ON, UfcVariation.Value.BooleanValue(true)),
                builder.variation(RulesConfigurationBuilder.OFF, UfcVariation.Value.BooleanValue(false))
            ),
            listOf(
                allocation(
                    "leaf and free plan",
                    builder.all(needsLeaf, builder.oneOf(builder.attribute("plan"), "free")),
                    splits = listOf(split(1))
                ),
                allocation("leaf", needsLeaf, splits = listOf(split(0)))
            )
        )

        // When
        val evaluation = builder.evaluator().evaluate(
            RulesConfigurationBuilder.GATE,
            false,
            context("user", "plan" to "pro"),
            NOW_MS
        )

        // Then
        assertThat(evaluation.value).isTrue()
        assertThat(evaluation.assignment?.allocationKey).isEqualTo("leaf")
        assertThat(evaluation.assignment?.dependencyKeys).containsExactly("leaf")
    }

    @Test
    fun `M select the prerequisite once W evaluate() {nested conditions that share a dependent-flag condition}`() {
        // Given
        // Each condition is ALL(previous, previous) over one dependent-flag condition. An outcome that repeats the
        // traces of both operands would hold 2^40 traces of `leaf`.
        val builder = RulesConfigurationBuilder()
        builder.gate(key = "leaf", condition = null)
        var condition = builder.dependsOn("leaf", RulesConfigurationBuilder.ON)
        repeat(SHARED_LEVELS) { condition = builder.all(condition, condition) }
        builder.gate(condition = condition)
        val evaluator = builder.evaluator()

        // When
        val evaluation = assertTimeoutPreemptively(
            TIMEOUT,
            ThrowingSupplier { evaluator.evaluate(RulesConfigurationBuilder.GATE, false, context(), NOW_MS) }
        )

        // Then
        assertThat(evaluation.value).isTrue()
        assertThat(evaluation.assignment?.dependencyKeys).containsExactly("leaf")
    }

    private companion object {
        const val SHARED_LEVELS = 40
        val TIMEOUT: Duration = Duration.ofSeconds(10)
    }
}
