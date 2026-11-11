/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.sample.benchmark.macro

import android.content.Intent
import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.Metric
import androidx.benchmark.macro.TraceSectionMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * Measures scrolling jank in the same feed with Session Replay off, recording with the legacy
 * recorder, and recording with the composition pipeline, for both a View and a Compose feed.
 *
 * Besides frame timing, recording runs report the main-thread capture time from the
 * `SnapshotProducer` trace section that both recorders open around each capture: divide
 * `SnapshotProducerSumMs` by `SnapshotProducerCount` for the average capture. Count jank from the
 * `App Deadline Missed` frames in each iteration's trace rather than from `frameOverrunMs`, which
 * frames queued ahead of the display distort.
 *
 * Run `./gradlew :sample:benchmark-macro:connectedBenchmarkAndroidTest` on an unlocked physical
 * device running API 24 or later. It installs the profileable `benchmark` build of `:sample:benchmark`.
 */
@RunWith(Parameterized::class)
class SessionReplayScrollBenchmark(
    private val feed: Feed,
    private val recording: Recording
) {

    @get:Rule
    val benchmarkRule = MacrobenchmarkRule()

    @Test
    fun scroll() {
        benchmarkRule.measureRepeated(
            packageName = TARGET_PACKAGE,
            metrics = metrics(),
            iterations = ITERATIONS,
            setupBlock = {
                // A startup mode would kill the app before the scroll; restart it here instead, so
                // every iteration measures a freshly initialized SDK.
                killProcess()
                startActivityAndWait(launchIntent())
                check(device.wait(Until.hasObject(feed.selector), LAUNCH_TIMEOUT_MS)) {
                    "The ${feed.name} feed did not appear"
                }
                device.waitForIdle()
            }
        ) {
            val list = device.findObject(feed.selector)
            // Keep flings clear of the system gesture areas at the screen edges.
            list.setGestureMargin(device.displayWidth / GESTURE_MARGIN_DIVISOR)
            repeat(FLINGS_PER_DIRECTION) {
                list.fling(Direction.DOWN)
                device.waitForIdle()
            }
            repeat(FLINGS_PER_DIRECTION) {
                list.fling(Direction.UP)
                device.waitForIdle()
            }
        }
    }

    @OptIn(ExperimentalMetricApi::class)
    private fun metrics(): List<Metric> = if (recording == Recording.OFF) {
        listOf(FrameTimingMetric())
    } else {
        // Sum mode reports both the total time and the number of sections.
        listOf(FrameTimingMetric(), TraceSectionMetric(CAPTURE_SECTION, TraceSectionMetric.Mode.Sum))
    }

    private fun launchIntent() = Intent().apply {
        setClassName(TARGET_PACKAGE, LAUNCH_ACTIVITY)
        putExtra(EXTRA_SCENARIO, feed.scenario)
        putExtra(EXTRA_RUN, recording.run)
        recording.pipeline?.let { putExtra(EXTRA_PIPELINE, it) }
        putExtra(EXTRA_MACROBENCHMARK, "true")
    }

    /** The two feeds render the same rows; only the UI toolkit differs. */
    enum class Feed(val scenario: String, val selector: BySelector) {
        VIEWS("sr_feed", By.res(TARGET_PACKAGE, FEED_RESOURCE_NAME)),

        // Compose publishes the test tag as the resource name, without a package.
        COMPOSE("sr_compose_feed", By.res(FEED_RESOURCE_NAME))
    }

    /** Session Replay off (RUM only), or recording with one of the two pipelines. */
    enum class Recording(val run: String, val pipeline: String?) {
        OFF("baseline", null),
        LEGACY("instrumented", "legacy"),
        COMPOSITION("instrumented", "composition")
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}_{1}")
        fun parameters(): List<Array<Any>> = Feed.entries.flatMap { feed ->
            Recording.entries.map { recording -> arrayOf(feed, recording) }
        }

        private const val TARGET_PACKAGE = "com.datadog.sample.benchmark"
        private const val LAUNCH_ACTIVITY = "com.datadog.benchmark.sample.activities.LaunchActivity"
        private const val FEED_RESOURCE_NAME = "feed"

        // Intent extras read by the benchmark app's BenchmarkConfig.
        private const val EXTRA_SCENARIO = "synthetics.benchmark.scenario"
        private const val EXTRA_RUN = "synthetics.benchmark.run"
        private const val EXTRA_PIPELINE = "synthetics.benchmark.sr_pipeline"
        private const val EXTRA_MACROBENCHMARK = "synthetics.benchmark.macrobenchmark"

        // Must match TraceSectionBenchmarkProfiler.CAPTURE_SPAN_NAME in the benchmark app.
        private const val CAPTURE_SECTION = "SnapshotProducer"

        private const val ITERATIONS = 5
        private const val FLINGS_PER_DIRECTION = 3
        private const val GESTURE_MARGIN_DIVISOR = 5
        private const val LAUNCH_TIMEOUT_MS = 10_000L
    }
}
