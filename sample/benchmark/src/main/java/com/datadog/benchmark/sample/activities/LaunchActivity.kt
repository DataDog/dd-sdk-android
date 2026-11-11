/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.benchmark.sample.activities

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import coil.Coil
import coil.ImageLoader
import com.datadog.android.internal.profiler.GlobalBenchmark
import com.datadog.benchmark.sample.BenchmarkConfigHolder
import com.datadog.benchmark.sample.DatadogFeaturesInitializer
import com.datadog.benchmark.sample.activities.scenarios.DefaultScenarioActivity
import com.datadog.benchmark.sample.activities.scenarios.RumAutoScenarioActivity
import com.datadog.benchmark.sample.activities.scenarios.SessionReplayComposeFeedScenarioActivity
import com.datadog.benchmark.sample.activities.scenarios.SessionReplayComposeScenarioActivity
import com.datadog.benchmark.sample.activities.scenarios.SessionReplayFeedScenarioActivity
import com.datadog.benchmark.sample.activities.scenarios.SessionReplayScenarioActivity
import com.datadog.benchmark.sample.benchmarkAppComponent
import com.datadog.benchmark.sample.config.BenchmarkConfig
import com.datadog.benchmark.sample.config.SyntheticsScenario
import com.datadog.benchmark.sample.macrobenchmark.TraceSectionBenchmarkProfiler
import dagger.Lazy
import okhttp3.OkHttpClient
import javax.inject.Inject

@SuppressLint("CustomSplashScreen")
internal class LaunchActivity : BaseBenchmarkActivity() {
    @Inject
    internal lateinit var benchmarkConfigHolder: BenchmarkConfigHolder

    @Inject
    internal lateinit var benchmarkFeaturesInitializer: DatadogFeaturesInitializer

    @Inject
    internal lateinit var okHttpClient: Lazy<OkHttpClient>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        application.benchmarkAppComponent.inject(this)

        val config = BenchmarkConfig.resolveSyntheticsBundle(intent.extras)
        benchmarkConfigHolder.config = config
        if (config.isMacrobenchmark) {
            GlobalBenchmark.register(TraceSectionBenchmarkProfiler())
        }

        /*
         * The general recommendation is to initialize Datadog SDK at the Application.onCreate
         * to have all the observability as early as possible. However, in the Benchmark app we know what kind of run we
         * have [SyntheticsRun.Instrumented] or [SyntheticsRun.Baseline] only in [LaunchActivity.onCreate].
         * It is derived from intent extras.
         */
        benchmarkFeaturesInitializer.initialize(config = config, intent = intent)

        initializeCoil()

        openScenarioActivity(config)

        finish()
    }

    private fun initializeCoil() {
        Coil.setImageLoader(ImageLoader(applicationContext).newBuilder().okHttpClient(okHttpClient.get()).build())
    }

    private fun openScenarioActivity(config: BenchmarkConfig) {
        val activity = when (config.scenario) {
            SyntheticsScenario.Timeseries,
            SyntheticsScenario.RumAuto -> RumAutoScenarioActivity::class.java

            SyntheticsScenario.SessionReplayCompose -> SessionReplayComposeScenarioActivity::class.java
            SyntheticsScenario.SessionReplay -> SessionReplayScenarioActivity::class.java
            SyntheticsScenario.SessionReplayFeed -> SessionReplayFeedScenarioActivity::class.java
            SyntheticsScenario.SessionReplayComposeFeed -> SessionReplayComposeFeedScenarioActivity::class.java
            SyntheticsScenario.Profiling,
            SyntheticsScenario.RumManual,
            SyntheticsScenario.Trace,
            SyntheticsScenario.LogsCustom,
            SyntheticsScenario.LogsHeavyTraffic,
            SyntheticsScenario.Upload,
            null -> DefaultScenarioActivity::class.java
        }

        val intent = Intent(this, activity)
        startActivity(intent)
    }
}
