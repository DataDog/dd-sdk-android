/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sdk.integration.rum

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import com.datadog.android.privacy.TrackingConsent
import com.datadog.android.sdk.integration.rum.NavigationTrackingPlaygroundActivity.Companion.SESSION_INACTIVITY_MS
import com.datadog.android.sdk.rules.RumMockServerActivityTestRule
import com.datadog.tools.unit.ConditionWatcher
import org.assertj.core.api.Assertions.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Returns to an app whose session went stale in the background. The session expiry check of the return
 * to foreground and the view started by the navigation tracking both react to the activity start.
 */
@RunWith(AndroidJUnit4::class)
@LargeTest
internal class NavigationSessionTimeoutTest {

    @get:Rule
    val mockServerRule = RumMockServerActivityTestRule(
        NavigationTrackingPlaygroundActivity::class.java,
        keepRequests = true,
        trackingConsent = TrackingConsent.GRANTED
    )

    @Test
    fun verifyViewStartsInNewSessionWhenReturningAfterSessionTimeout() {
        // Given
        val firstSessionId = waitForTrackedSession(otherThan = null)
        mockServerRule.moveActivityToBackground()
        Thread.sleep(SESSION_INACTIVITY_MS + INACTIVITY_MARGIN_MS)

        // When
        mockServerRule.moveActivityToForeground()

        // Then
        val secondSessionId = waitForTrackedSession(otherThan = firstSessionId)
        ConditionWatcher {
            assertThat(viewEventsInSession(secondSessionId)).isNotEmpty
            true
        }.doWait(timeoutMs = RumTest.FINAL_WAIT_MS)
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

    private fun viewEventsInSession(sessionId: String) = mockServerRule.rumEvents().filter {
        it.get(TYPE_KEY)?.asString == VIEW_TYPE &&
            it.getAsJsonObject(SESSION_KEY)?.get(ID_KEY)?.asString == sessionId
    }

    companion object {
        private const val SESSION_STATE_KEY = "session_state"
        private const val SESSION_ID_KEY = "session_id"
        private const val VIEW_TYPE = "view"
        private const val SESSION_KEY = "session"
        private const val ID_KEY = "id"
        private const val INACTIVITY_MARGIN_MS = 2_000L
    }
}
