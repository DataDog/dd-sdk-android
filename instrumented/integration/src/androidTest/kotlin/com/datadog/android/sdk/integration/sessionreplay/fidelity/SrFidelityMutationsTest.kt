/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sdk.integration.sessionreplay.fidelity

import android.graphics.Color
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.filters.SdkSuppress
import com.datadog.android.privacy.TrackingConsent
import com.datadog.android.sdk.integration.R
import com.datadog.android.sdk.integration.sessionreplay.SessionReplayPlaygroundActivity
import com.datadog.android.sdk.rules.SessionReplayTestRule
import com.datadog.android.sdk.utils.SR_PRIVACY_LEVEL
import com.datadog.android.sessionreplay.SessionReplayPrivacy
import com.datadog.android.sessionreplay.WIREFRAME_TYPE_TEXT
import org.assertj.core.api.Assertions.assertThat
import org.junit.Rule
import org.junit.Test

/**
 * Changes the screen after Session Replay has recorded it, so that the change reaches the
 * recording as mutations (one update, one remove, one add), and checks that the replayed
 * wireframes still match the screen.
 */
internal class SrFidelityMutationsTest : SrFidelityTestBase<SessionReplayPlaygroundActivity>() {

    @get:Rule
    override val rule = SessionReplayTestRule(
        SessionReplayPlaygroundActivity::class.java,
        trackingConsent = TrackingConsent.GRANTED,
        keepRequests = true,
        intentExtras = mapOf(SR_PRIVACY_LEVEL to SessionReplayPrivacy.ALLOW)
    )

    @Test
    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.P)
    fun replaysMutationsOfAChangedScreen() {
        // Given
        val activity = rule.activity
        val density = activity.resources.displayMetrics.density
        var originalButtonText = ""

        // When
        changeScreen {
            val title = activity.findViewById<TextView>(R.id.title)
            title.text = CHANGED_TITLE
            title.setTextColor(Color.GREEN)

            val button = activity.findViewById<TextView>(R.id.button)
            originalButtonText = button.text.toString()
            button.visibility = View.GONE

            val root = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup
            root.addView(
                TextView(activity).apply {
                    text = ADDED_TEXT
                    setTextColor(Color.YELLOW)
                    translationX = ADDED_OFFSET_X_DP * density
                    translationY = ADDED_OFFSET_Y_DP * density
                }
            )
        }
        val wireframes = assessFidelity("mutations")

        // Then
        val texts = wireframes
            .filter { it.get("type")?.asString == WIREFRAME_TYPE_TEXT }
            .map { it.get("text").asString }
        assertThat(texts).contains(CHANGED_TITLE, ADDED_TEXT).doesNotContain(originalButtonText)
    }

    private companion object {
        const val CHANGED_TITLE = "Changed after the first snapshot"
        const val ADDED_TEXT = "Added after the first snapshot"
        const val ADDED_OFFSET_X_DP = 40f
        const val ADDED_OFFSET_Y_DP = 200f
    }
}
