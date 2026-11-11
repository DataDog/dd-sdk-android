/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.benchmark.sample.config

import android.os.Bundle

internal class BenchmarkConfig(
    val run: SyntheticsRun? = null,
    val scenario: SyntheticsScenario? = null,
    val sessionReplayPipeline: SessionReplayPipeline = SessionReplayPipeline.Legacy,
    val isMacrobenchmark: Boolean = false
) {

    fun getRun(): String {
        return run?.value ?: ""
    }

    fun getScenario(): String {
        return scenario?.value ?: ""
    }

    companion object {
        fun resolveSyntheticsBundle(bundle: Bundle?): BenchmarkConfig {
            val scenario = bundle?.getString(BM_SYNTHETICS_SCENARIO)
            val run = bundle?.getString(BM_SYNTHETICS_RUN)
            val pipeline = bundle?.getString(BM_SESSION_REPLAY_PIPELINE)
            return BenchmarkConfig(
                scenario = resolveScenario(scenario),
                run = resolveRun(run),
                sessionReplayPipeline = pipeline?.let { SessionReplayPipeline.from(it) }
                    ?: SessionReplayPipeline.Legacy,
                isMacrobenchmark = bundle?.getString(BM_MACROBENCHMARK).toBoolean()
            )
        }

        private fun resolveRun(run: String?): SyntheticsRun? {
            return run?.let {
                SyntheticsRun.from(it)
            }
        }

        private fun resolveScenario(scenario: String?): SyntheticsScenario? {
            return scenario?.let {
                SyntheticsScenario.from(it)
            }
        }

        private const val BM_SYNTHETICS_SCENARIO = "synthetics.benchmark.scenario"
        private const val BM_SYNTHETICS_RUN = "synthetics.benchmark.run"
        private const val BM_SESSION_REPLAY_PIPELINE = "synthetics.benchmark.sr_pipeline"
        private const val BM_MACROBENCHMARK = "synthetics.benchmark.macrobenchmark"
    }
}
