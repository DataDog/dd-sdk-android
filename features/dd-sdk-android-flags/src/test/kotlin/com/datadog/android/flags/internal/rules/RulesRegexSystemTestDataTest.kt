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
 * seconds or more in such an engine. It also skips the cases whose `_skip` or `_include` filter excludes Android: the
 * differences that the translator keeps on purpose, such as `(?-u)`.
 */
internal class RulesRegexSystemTestDataTest {

    @TestFactory
    fun `M match like the Rust regex crate W evaluate() {regex suite case}`(): List<DynamicTest> =
        applicableCases.map { case ->
            DynamicTest.dynamicTest("${case.file}[${case.index}] ${case.flag} ${case.json["attributes"]}") {
                RulesSharedCases.assertResult(case, RulesSharedCases.evaluate(evaluator, case, EVALUATION_TIME_MS))
            }
        }

    @Test
    fun `M run every case file W evaluate() {regex suite}`() {
        // Fails when the suite renames or removes the skipped file, or when a case file has no case for Android.
        assertThat(CASE_FILES).contains(BACKTRACKING_FILE)
        assertThat(applicableCases.map { it.file }.toSet()).isEqualTo(CASE_FILES.toSet() - BACKTRACKING_FILE)
    }

    private companion object {
        // The `regex` suite (`evaluation-suites/regex`), fetched by the `rules-regex` fixture source.
        const val SUITE = "rules-regex"
        const val BACKTRACKING_FILE = "backtracking.json"
        const val EVALUATION_TIME_MS = 1_796_083_200_000L

        val CASE_FILES: List<String> = RulesSharedCases.listFiles("$SUITE/cases")

        val applicableCases: List<Case> = CASE_FILES.filter { it != BACKTRACKING_FILE }.flatMap { file ->
            RulesSharedCases.readCases(file, "$SUITE/cases/$file")
        }.filterNot { RulesSharedCases.isExcludedForPlatform(it) }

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
