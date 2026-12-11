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
 * Runs the `regex` suite of `ffe-system-test-data` against [RulesEvaluator]: MATCHES and NOT_MATCHES in the dialect
 * of the Rust `regex` crate, which the server's evaluator uses. The suite has no generated protobuf, so
 * [UfcJsonEncoder] converts its `ufc-config.json`.
 *
 * The test skips `cases/backtracking.json`, as on iOS: `java.util.regex` backtracks, and its inputs are made to take
 * seconds or more in such an engine.
 */
internal class RulesRegexSystemTestDataTest {

    @TestFactory
    fun `M match like the Rust regex crate W evaluate() {regex suite case}`(): List<DynamicTest> =
        cases.map { case ->
            DynamicTest.dynamicTest("${case.file}[${case.index}] ${case.flag} ${case.json["attributes"]}") {
                RulesSharedCases.assertResult(case, RulesSharedCases.evaluate(evaluator, case, EVALUATION_TIME_MS))
            }
        }

    @Test
    fun `M run every case W evaluate() {regex suite}`() {
        // Fails when the suite renames or removes the skipped file.
        assertThat(CASE_FILES).contains(BACKTRACKING_FILE)
        assertThat(cases).hasSize(TOTAL_CASES)
        assertThat(cases.none { RulesSharedCases.isExcludedForPlatform(it) }).isTrue()
    }

    private companion object {
        // The `regex` suite (`evaluation-suites/regex`), fetched by the `rules-regex` fixture source.
        const val SUITE = "rules-regex"
        const val BACKTRACKING_FILE = "backtracking.json"

        // literals.json (25), semantics.json (27) and unsupported-syntax.json (5).
        const val TOTAL_CASES = 57
        const val EVALUATION_TIME_MS = 1_796_083_200_000L

        val CASE_FILES: List<String> = RulesSharedCases.listFiles("$SUITE/cases")

        val cases: List<Case> = CASE_FILES.filter { it != BACKTRACKING_FILE }.flatMap { file ->
            RulesSharedCases.readCases(file, "$SUITE/cases/$file")
        }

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
