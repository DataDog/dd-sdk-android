/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package com.datadog.android.sdk.integration.rum

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.datadog.android.Datadog
import com.datadog.android.core.internal.utils.UPLOAD_WORKER_NAME
import com.datadog.android.privacy.TrackingConsent
import com.datadog.android.rum.GlobalRumMonitor
import com.datadog.android.sdk.integration.rum.TimeseriesTrackingPlaygroundActivity.Companion.SAMPLE_INTERVAL_MS
import com.datadog.android.sdk.rules.RumMockServerActivityTestRule
import com.datadog.tools.unit.ConditionWatcher
import org.assertj.core.api.Assertions.assertThat
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Starts the SDK once the activity is already resumed, as cross-platform SDKs do, and checks that
 * the next background transition still reaches the process lifecycle callbacks of the SDK.
 */
@RunWith(AndroidJUnit4::class)
@LargeTest
internal class LateSdkInitializationTest {

    @get:Rule
    val mockServerRule = RumMockServerActivityTestRule(
        TimeseriesTrackingPlaygroundActivity::class.java,
        keepRequests = true,
        trackingConsent = TrackingConsent.GRANTED,
        intentExtras = mapOf(TimeseriesTrackingPlaygroundActivity.EXTRA_DEFER_SDK_INITIALIZATION to true)
    )

    private val workManager = WorkManager.getInstance(
        InstrumentationRegistry.getInstrumentation().targetContext
    )

    @Before
    fun setUp() {
        workManager.cancelUniqueWork(UPLOAD_WORKER_NAME).result.get()
    }

    @Test
    fun verifyBackgroundTransitionIsTrackedWhenSdkStartsOnMainThreadAfterResume() {
        // Given
        InstrumentationRegistry.getInstrumentation().runOnMainSync { startSdkAndView() }
        Thread.sleep(FOREGROUND_DURATION_MS)

        // When
        mockServerRule.moveActivityToBackground()

        // Then
        assertBackgroundTransitionIsTracked()
    }

    @Test
    fun verifyBackgroundTransitionIsTrackedWhenSdkStartsOnWorkerThreadAfterResume() {
        // Given
        startSdkAndView()
        Thread.sleep(FOREGROUND_DURATION_MS)

        // When
        mockServerRule.moveActivityToBackground()

        // Then
        assertBackgroundTransitionIsTracked()
    }

    @Test
    fun verifyBackgroundTransitionIsTrackedWhenSdkRestartsInForeground() {
        // Given
        InstrumentationRegistry.getInstrumentation().runOnMainSync { startSdkAndView() }
        ConditionWatcher { currentRumContext()[SESSION_STATE_KEY] == "TRACKED" }
            .doWait(timeoutMs = RumTest.FINAL_WAIT_MS)
        Datadog.stopInstance()
        workManager.cancelUniqueWork(UPLOAD_WORKER_NAME).result.get()
        startSdkAndView()
        Thread.sleep(FOREGROUND_DURATION_MS)

        // When
        mockServerRule.moveActivityToBackground()

        // Then
        assertBackgroundTransitionIsTracked()
    }

    private fun startSdkAndView() {
        val activity = mockServerRule.activity
        val sdkCore = TimeseriesTrackingPlaygroundActivity.initializeSdk(activity, TrackingConsent.GRANTED)
        GlobalRumMonitor.get(sdkCore).startView(activity, VIEW_NAME)
    }

    private fun assertBackgroundTransitionIsTracked() {
        val uploadWorkStates = workManager.getWorkInfosForUniqueWork(UPLOAD_WORKER_NAME).get().map { it.state }
        assertThat(uploadWorkStates)
            .describedAs("background upload scheduled when the app leaves the foreground")
            .anyMatch { it != WorkInfo.State.CANCELLED }
        assertThat(mockServerRule.waitForTimeseriesEvents(expectedCount = TIMESERIES_PIPELINE_COUNT))
            .describedAs("timeseries collected while visible and flushed when hidden")
            .hasSizeGreaterThanOrEqualTo(TIMESERIES_PIPELINE_COUNT)
    }

    companion object {
        private const val VIEW_NAME = "LateSdkInitializationView"
        private const val SESSION_STATE_KEY = "session_state"

        // One independent pipeline for each timeseries source: CPU and memory.
        private const val TIMESERIES_PIPELINE_COUNT = 2

        // The first CPU read only sets the baseline, so the CPU pipeline needs two reads for a data point.
        private const val FOREGROUND_DURATION_MS = SAMPLE_INTERVAL_MS * 3
    }
}
