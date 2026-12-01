/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

import com.datadog.android.flags.internal.rules.RulesSharedCases.Case
import com.google.gson.JsonParser
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

/**
 * Runs the `core` suite of `ffe-system-test-data` against [RulesEvaluator], with the protobuf configuration that the
 * production converter generated from the suite's `ufc-config.json` (`rules-resources/generated/canonical-evaluator`).
 * The configuration goes through [RulesConfigurationDecoder], like a response of the client rules endpoint.
 */
internal class RulesSystemTestDataTest {

    @TestFactory
    fun `M match the expected result W evaluate() {core suite case}`(): List<DynamicTest> =
        applicableCases().map { case ->
            DynamicTest.dynamicTest(case.toString()) {
                RulesSharedCases.assertResult(case, RulesSharedCases.evaluate(evaluator, case, EVALUATION_TIME_MS))
            }
        }

    @Test
    fun `M run every case of a converted flag W evaluate() {core suite}`() {
        // Given
        val cases = allCases()

        // When
        val skipped = cases.filter { skipReason(it) != null }

        // Then
        assertThat(cases).hasSize(TOTAL_CASES)
        assertThat(applicableCases()).hasSize(TOTAL_CASES - skipped.size)
        assertThat(skipped.groupingBy { skipReason(it) }.eachCount()).isEqualTo(
            mapOf(
                OMITTED_BY_CONVERTER to OMITTED_CASES,
                UNANNOTATED_MALFORMED_SPLIT to UNANNOTATED_CASES
            )
        )
    }

    @Test
    fun `M not run any capability W evaluate() {experimentation opt-out}`() {
        // Given
        val capabilities = allCases().mapNotNull { it.json["capabilities"]?.asJsonObject }

        // Then
        // Experimentation opt-out is not implemented: the cases run with the default options and check `result`.
        assertThat(capabilities.flatMap { it.keySet() }.toSet()).isEqualTo(
            setOf("experimentationOptOutImmediate", "experimentationOptOutFutureExperimentsOnly")
        )
    }

    private fun applicableCases(): List<Case> = allCases().filter { skipReason(it) == null }

    private fun allCases(): List<Case> = CASE_FILES.flatMap { file ->
        RulesSharedCases.readCases(file, "${RulesSharedCases.ROOT}/evaluation-cases/$file")
    }

    /**
     * Why a case does not run, or null when it runs:
     * - the converter omitted the flag (disabled or not convertible), so the client endpoint would not serve it;
     * - the flag is malformed in a way that the converted protobuf no longer shows: its split has no reason.
     */
    private fun skipReason(case: Case): String? = when {
        RulesSharedCases.isExcludedForPlatform(case) -> EXCLUDED_FOR_PLATFORM
        case.flag in OMITTED_FLAG_KEYS -> OMITTED_BY_CONVERTER
        case.flag in UNANNOTATED_SPLIT_FLAGS -> UNANNOTATED_MALFORMED_SPLIT
        else -> null
    }

    private companion object {
        const val CANONICAL_CONFIGURATION = "rules-resources/generated/canonical-evaluator/ufc.pb"
        const val MANIFEST = "rules-resources/generated/manifest.json"

        // 2026-12-01T00:00:00Z: inside every allocation window of the suite.
        const val EVALUATION_TIME_MS = 1_796_083_200_000L

        const val TOTAL_CASES = 398
        const val OMITTED_CASES = 20
        const val UNANNOTATED_CASES = 2

        const val EXCLUDED_FOR_PLATFORM = "excluded for this platform"
        const val OMITTED_BY_CONVERTER = "flag omitted by the converter"
        const val UNANNOTATED_MALFORMED_SPLIT = "malformed split converted without a reason"

        // The two splits that the fixtures leave without a reason on purpose (ci/validate-fixtures.py). The
        // converter writes them as valid splits with REASON_UNSPECIFIED, which the evaluator reports as UNKNOWN.
        val UNANNOTATED_SPLIT_FLAGS = setOf("missing-split-shards-flag", "null-shard-range-flag")

        val CASE_FILES: List<String> = RulesSharedCases.listFiles("${RulesSharedCases.ROOT}/evaluation-cases")

        val OMITTED_FLAG_KEYS: Set<String> = JsonParser.parseString(
            RulesSharedCases.readText("${RulesSharedCases.ROOT}/$MANIFEST")
        ).asJsonObject["resources"].asJsonArray.single().asJsonObject["omittedFlagKeys"].asJsonArray
            .map { it.asString }
            .toSet()

        val evaluator = RulesEvaluator(
            checkNotNull(
                RulesConfigurationDecoder.decode(
                    RulesSharedCases.readBytes("${RulesSharedCases.ROOT}/$CANONICAL_CONFIGURATION")
                )
            ) { "The canonical configuration must decode" }
        )
    }
}
