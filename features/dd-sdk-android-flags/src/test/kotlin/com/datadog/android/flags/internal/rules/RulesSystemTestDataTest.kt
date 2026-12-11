/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

import com.datadog.android.flags.ExperimentationOptOutMode
import com.datadog.android.flags.internal.rules.RulesSharedCases.Case
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

/**
 * Runs the `core` suite of `ffe-system-test-data` against [RulesEvaluator], with the protobuf configuration that the
 * production converter generated from the suite's `ufc-config.json` (`rules-resources/generated/canonical-evaluator`).
 * The configuration goes through [RulesConfigurationDecoder], like a response of the client rules endpoint.
 *
 * The fetched `rules-core` folder has the cases of `evaluation-cases`, and in `config` the two configurations and the
 * converter's `manifest.json`.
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

    /**
     * The experimentation opt-out expectations, as the browser SDK runs them: each case also has a result for each
     * opt-out mode, with the subject's `dd_experimentation_opt_out_at` attribute. An invalid attribute fails the
     * evaluation with INVALID_CONTEXT before the flag lookup, so the evaluator does not run.
     *
     * `ufc.pb` has no randomization activations at this commit, so the cases run on the same flags converted from
     * `ufc-config.json`, with their activations, as on iOS. The immediate cases read no activation, so they also run
     * on `ufc.pb`.
     */
    @TestFactory
    fun `M match the expected opt-out result W evaluate() {core suite capability}`(): List<DynamicTest> =
        capabilityCases().flatMap { (case, capability, expected) ->
            val mode = OPT_OUT_MODES.getValue(capability)
            val evaluators = listOf(CONVERTED to convertedEvaluator) +
                listOfNotNull((CANONICAL to evaluator).takeIf { mode == ExperimentationOptOutMode.IMMEDIATE })
            evaluators.map { (source, sourceEvaluator) ->
                DynamicTest.dynamicTest("$case $capability ($source)") {
                    assertOptOutResult(case, mode, expected, sourceEvaluator)
                }
            }
        }

    @Test
    fun `M have no randomization activation W decode() {canonical protobuf at the pinned commit}`() {
        // When ufc.pb has activations, run the future-experiments-only cases on it too.
        assertThat(canonicalConfiguration.flags.values.flatMap { it.allocations }.map { it.randomizationActivatedAt })
            .containsOnlyNulls()
    }

    @Test
    fun `M run every opt-out expectation W evaluate() {core suite capabilities}`() {
        // Given
        val capabilities = allCases().flatMap { it.json["capabilities"]?.asJsonObject?.keySet().orEmpty() }

        // Then
        assertThat(capabilities).hasSize(TOTAL_CAPABILITIES)
        assertThat(capabilities.toSet()).isEqualTo(OPT_OUT_MODES.keys)
        assertThat(capabilityCases()).hasSize(TOTAL_CAPABILITIES)
    }

    private fun applicableCases(): List<Case> = allCases().filter { skipReason(it) == null }

    private fun assertOptOutResult(
        case: Case,
        mode: ExperimentationOptOutMode,
        expected: JsonObject,
        sourceEvaluator: RulesEvaluator
    ) {
        val optOut = RulesExperimentationOptOut.of(mode, RulesSharedCases.contextOf(case))
        if (optOut == null) {
            val defaultValue = RulesSharedCases.toJson(RulesSharedCases.defaultValue(case))
            assertThat(expected["reason"].asString).describedAs("$case").isEqualTo(RulesReason.ERROR.name)
            assertThat(expected["errorCode"].asString).describedAs("$case")
                .isEqualTo(RulesErrorCode.INVALID_CONTEXT.name)
            assertThat(RulesSharedCases.sameValue(defaultValue, expected["value"])).describedAs("$case").isTrue()
        } else {
            val evaluation = RulesSharedCases.evaluate(sourceEvaluator, case, EVALUATION_TIME_MS, optOut)
            RulesSharedCases.assertResult(case, evaluation, expected)
        }
    }

    private fun capabilityCases(): List<Triple<Case, String, JsonObject>> = applicableCases().flatMap { case ->
        case.json["capabilities"]?.asJsonObject?.entrySet().orEmpty().map { (capability, expected) ->
            Triple(case, capability, expected.asJsonObject)
        }
    }

    private fun allCases(): List<Case> = CASE_FILES.flatMap { file ->
        RulesSharedCases.readCases(file, "$SUITE/$file")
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
        const val SUITE = "rules-core"
        const val CANONICAL_CONFIGURATION = "$SUITE/config/ufc.pb"
        const val SOURCE_CONFIGURATION = "$SUITE/config/ufc-config.json"

        // The flags that the converter omitted.
        const val MANIFEST = "$SUITE/config/manifest.json"

        // 2026-12-01T00:00:00Z: inside every allocation window of the suite.
        const val EVALUATION_TIME_MS = 1_796_083_200_000L

        const val TOTAL_CASES = 398

        // 28 expectations in immediate mode and 44 in future-experiments-only mode.
        const val TOTAL_CAPABILITIES = 72
        val OPT_OUT_MODES = mapOf(
            "experimentationOptOutImmediate" to ExperimentationOptOutMode.IMMEDIATE,
            "experimentationOptOutFutureExperimentsOnly" to ExperimentationOptOutMode.FUTURE_EXPERIMENTS_ONLY
        )
        const val OMITTED_CASES = 20
        const val UNANNOTATED_CASES = 2

        const val EXCLUDED_FOR_PLATFORM = "excluded for this platform"
        const val OMITTED_BY_CONVERTER = "flag omitted by the converter"
        const val UNANNOTATED_MALFORMED_SPLIT = "malformed split converted without a reason"

        // The two splits that the fixtures leave without a reason on purpose (ci/validate-fixtures.py). The
        // converter writes them as valid splits with REASON_UNSPECIFIED, which the evaluator reports as UNKNOWN.
        val UNANNOTATED_SPLIT_FLAGS = setOf("missing-split-shards-flag", "null-shard-range-flag")

        val CASE_FILES: List<String> = RulesSharedCases.listFiles(SUITE)

        val OMITTED_FLAG_KEYS: Set<String> = JsonParser.parseString(
            RulesSharedCases.readText(MANIFEST)
        ).asJsonObject["resources"].asJsonArray.single().asJsonObject["omittedFlagKeys"].asJsonArray
            .map { it.asString }
            .toSet()

        const val CANONICAL = "ufc.pb"
        const val CONVERTED = "converted ufc-config.json"

        val canonicalConfiguration: RulesConfiguration = checkNotNull(
            RulesConfigurationDecoder.decode(
                RulesSharedCases.readBytes(CANONICAL_CONFIGURATION)
            )
        ) { "The canonical configuration must decode" }

        val evaluator = RulesEvaluator(canonicalConfiguration)

        /** The flags of `ufc.pb`, converted from `ufc-config.json` with their randomization activations. */
        val convertedEvaluator: RulesEvaluator = run {
            val root = JsonParser.parseString(RulesSharedCases.readText(SOURCE_CONFIGURATION)).asJsonObject
            val flags = JsonObject()
            for ((key, flag) in root["flags"].asJsonObject.entrySet()) {
                if (key in canonicalConfiguration.flags) flags.add(key, flag)
            }
            root.add("flags", flags)
            RulesEvaluator(
                checkNotNull(RulesConfigurationDecoder.decode(UfcJsonEncoder().encode(root))) {
                    "The converted configuration must decode"
                }
            )
        }
    }
}
