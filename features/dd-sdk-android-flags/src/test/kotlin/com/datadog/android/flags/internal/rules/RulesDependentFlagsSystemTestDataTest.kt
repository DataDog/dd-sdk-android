/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

import com.datadog.android.flags.internal.rules.RulesSharedCases.Case
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

/**
 * Runs the `dependent-flags` suite of `ffe-system-test-data` against [RulesEvaluator]. The suite has no generated
 * protobuf, so [UfcJsonEncoder] converts its `ufc-config.json`, and [RulesConfigurationDecoder] decodes the bytes.
 *
 * Besides the result, each case checks the evaluation events (the prerequisites, then the requested flag) and the
 * exposures (the prerequisites that selected the assignment, then the requested flag) when it lists them, as the
 * browser SDK's runner does.
 */
internal class RulesDependentFlagsSystemTestDataTest {

    @TestFactory
    fun `M match the expected result and events W evaluate() {dependent-flags suite case}`(): List<DynamicTest> =
        cases.map { case ->
            DynamicTest.dynamicTest("${case.index} ${case.description}") {
                val evaluation = RulesSharedCases.evaluate(evaluator, case, EVALUATION_TIME_MS)
                RulesSharedCases.assertResult(case, evaluation)
                val expectations = case.json["expectations"]?.asJsonObject
                expectations?.get("evaluationEvents")?.let {
                    assertEvents(case, evaluationEvents(case, evaluation), it.asJsonArray.map { e -> e.asJsonObject })
                }
                expectations?.get("exposures")?.let {
                    assertEvents(case, exposures(case, evaluation), it.asJsonArray.map { e -> e.asJsonObject })
                }
            }
        }

    @Test
    fun `M run every case W evaluate() {dependent-flags suite}`() {
        assertThat(cases).hasSize(TOTAL_CASES)
        assertThat(cases.none { RulesSharedCases.isExcludedForPlatform(it) }).isTrue()
    }

    private fun evaluationEvents(case: Case, evaluation: RulesEvaluation<out Any>): List<Map<String, String?>> =
        evaluation.dependencies.map { mapOf(FLAG to it.flagKey, ERROR_CODE to it.errorCode?.name) } +
            mapOf(FLAG to case.flag, ERROR_CODE to evaluation.errorCode?.name)

    /** The exposures of a successful evaluation: the selected prerequisites, then the requested flag. */
    private fun exposures(case: Case, evaluation: RulesEvaluation<out Any>): List<Map<String, String?>> {
        val assignment = evaluation.assignment ?: return emptyList()
        val dependencies = evaluation.dependencies.associateBy { it.flagKey }
        val dependencyExposures = assignment.dependencyKeys.mapNotNull { key ->
            dependencies[key]?.assignment?.takeIf { it.doLog }?.let { exposure(key, it) }
        }
        return dependencyExposures + listOfNotNull(assignment.takeIf { it.doLog }?.let { exposure(case.flag, it) })
    }

    private fun exposure(flagKey: String, assignment: RulesAssignment): Map<String, String?> = mapOf(
        FLAG to flagKey,
        ALLOCATION to assignment.allocationKey,
        VARIANT to assignment.variationKey,
        ERROR_CODE to null
    )

    /**
     * Matches the expected events in order, like the browser SDK's runner: each expected event consumes `_count`
     * actual events (one by default) whose listed fields are equal. With `noUnmatchedEvents`, no event may remain.
     */
    private fun assertEvents(case: Case, actual: List<Map<String, String?>>, expected: List<JsonObject>) {
        val remaining = actual.toMutableList()
        for (event in expected) {
            val count = event["_count"]?.asInt ?: 1
            repeat(count) {
                val match = remaining.indexOfFirst { candidate ->
                    event.keySet().filter { it != "_count" }.all { key ->
                        val value = event[key]
                        candidate[key] == (if (value.isJsonNull) null else value.asString)
                    }
                }
                assertThat(match).describedAs("$case: expected $event in $actual").isNotNegative()
                remaining.removeAt(match)
            }
        }
        if (case.json["expectations"].asJsonObject["noUnmatchedEvents"]?.asBoolean == true) {
            assertThat(remaining).describedAs("$case: unmatched events").isEmpty()
        }
    }

    private companion object {
        // The `dependent-flags` suite (`evaluation-suites/dependent-flags`), fetched by the `rules-dependent-flags`
        // fixture source.
        const val SUITE = "rules-dependent-flags"
        const val TOTAL_CASES = 16
        const val EVALUATION_TIME_MS = 1_796_083_200_000L

        const val FLAG = "flag"
        const val ALLOCATION = "allocation"
        const val VARIANT = "variant"
        const val ERROR_CODE = "errorCode"

        val cases = RulesSharedCases.readCases("dependent-flags.json", "$SUITE/cases/dependent-flags.json")

        val evaluator = RulesEvaluator(
            checkNotNull(
                RulesConfigurationDecoder.decode(
                    UfcJsonEncoder().encode(
                        JsonParser.parseString(RulesSharedCases.readText("$SUITE/ufc-config.json")).asJsonObject
                    )
                )
            ) { "The converted configuration must decode" }
        )
    }
}
