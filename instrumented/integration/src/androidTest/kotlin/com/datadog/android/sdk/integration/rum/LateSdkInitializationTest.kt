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
import com.datadog.android.api.SdkCore
import com.datadog.android.core.internal.utils.TAG_DATADOG_UPLOAD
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
import java.util.UUID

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
        intentExtras = mapOf(
            TimeseriesTrackingPlaygroundActivity.EXTRA_DEFER_SDK_INITIALIZATION to true,
            TimeseriesTrackingPlaygroundActivity.EXTRA_SHORTEN_SESSION_INACTIVITY to false
        )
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
        lateinit var sdkCore: SdkCore
        InstrumentationRegistry.getInstrumentation().runOnMainSync { sdkCore = startSdkAndView() }
        val sessionId = waitForTrackedSession(otherThan = null)
        Thread.sleep(FOREGROUND_DURATION_MS)
        val previousWorkIds = currentUploadWorkIds()

        // When
        mockServerRule.moveActivityToBackground()

        // Then
        assertBackgroundTransitionIsTracked(sdkCore.name, previousWorkIds, sessionId)
    }

    @Test
    fun verifyBackgroundTransitionIsTrackedWhenSdkStartsOnWorkerThreadAfterResume() {
        // Given
        val sdkCore = startSdkAndView()
        val sessionId = waitForTrackedSession(otherThan = null)
        Thread.sleep(FOREGROUND_DURATION_MS)
        val previousWorkIds = currentUploadWorkIds()

        // When
        mockServerRule.moveActivityToBackground()

        // Then
        assertBackgroundTransitionIsTracked(sdkCore.name, previousWorkIds, sessionId)
    }

    @Test
    fun verifyBackgroundTransitionIsTrackedWhenSdkRestartsInForeground() {
        // Given
        InstrumentationRegistry.getInstrumentation().runOnMainSync { startSdkAndView() }
        val firstSessionId = waitForTrackedSession(otherThan = null)
        Datadog.stopInstance()
        workManager.cancelUniqueWork(UPLOAD_WORKER_NAME).result.get()
        val restartedCore = startSdkAndView()
        val restartedSessionId = waitForTrackedSession(otherThan = firstSessionId)
        Thread.sleep(FOREGROUND_DURATION_MS)
        val previousWorkIds = currentUploadWorkIds()

        // When
        mockServerRule.moveActivityToBackground()

        // Then
        assertBackgroundTransitionIsTracked(restartedCore.name, previousWorkIds, restartedSessionId)
    }

    private fun startSdkAndView(): SdkCore {
        val activity = mockServerRule.activity
        val sdkCore = TimeseriesTrackingPlaygroundActivity.initializeSdk(
            activity,
            TrackingConsent.GRANTED,
            shortenSessionInactivity = false
        )
        GlobalRumMonitor.get(sdkCore).startView(activity, VIEW_NAME)
        return sdkCore
    }

    private fun waitForTrackedSession(otherThan: String?): String {
        var sessionId: String? = null
        ConditionWatcher {
            val rumContext = currentRumContext()
            sessionId = rumContext[SESSION_ID_KEY] as? String
            rumContext[SESSION_STATE_KEY] == "TRACKED" && sessionId != null && sessionId != otherThan
        }.doWait(timeoutMs = RumTest.FINAL_WAIT_MS)
        return checkNotNull(sessionId)
    }

    private fun currentUploadWorkIds(): Set<UUID> =
        workManager.getWorkInfosForUniqueWork(UPLOAD_WORKER_NAME).get().map { it.id }.toSet()

    private fun assertBackgroundTransitionIsTracked(
        instanceName: String,
        previousWorkIds: Set<UUID>,
        sessionId: String
    ) {
        val expectedTag = "$TAG_DATADOG_UPLOAD/$instanceName"
        ConditionWatcher {
            val hasNewUploadWork = workManager.getWorkInfosForUniqueWork(UPLOAD_WORKER_NAME).get().any { workInfo ->
                workInfo.id !in previousWorkIds &&
                    workInfo.state != WorkInfo.State.CANCELLED &&
                    expectedTag in workInfo.tags
            }
            assertThat(hasNewUploadWork)
                .describedAs("new background upload scheduled when the app leaves the foreground")
                .isTrue()
            true
        }.doWait(timeoutMs = RumTest.FINAL_WAIT_MS)
        ConditionWatcher {
            val sessionTimeseriesNames = mockServerRule.timeseriesEvents()
                .filter { it.getAsJsonObject(SESSION_KEY)?.get(ID_KEY)?.asString == sessionId }
                .mapNotNull { it.getAsJsonObject(TIMESERIES_KEY)?.get(NAME_KEY)?.asString }
                .toSet()
            assertThat(sessionTimeseriesNames)
                .describedAs("CPU and memory timeseries flushed for active session when leaving foreground")
                .containsExactlyInAnyOrder(CPU_TIMESERIES_NAME, MEMORY_TIMESERIES_NAME)
            true
        }.doWait(timeoutMs = RumTest.FINAL_WAIT_MS)
    }

    companion object {
        private const val VIEW_NAME = "LateSdkInitializationView"
        private const val SESSION_STATE_KEY = "session_state"
        private const val SESSION_ID_KEY = "session_id"
        private const val SESSION_KEY = "session"
        private const val ID_KEY = "id"
        private const val TIMESERIES_KEY = "timeseries"
        private const val NAME_KEY = "name"
        private const val CPU_TIMESERIES_NAME = "cpu"
        private const val MEMORY_TIMESERIES_NAME = "memory"

        // The first CPU read only sets the baseline, so the CPU pipeline needs two reads for a data point.
        private const val FOREGROUND_DURATION_MS = SAMPLE_INTERVAL_MS * 3
    }
}
