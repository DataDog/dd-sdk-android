/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sdk.integration.sessionreplay

import android.os.Build
import androidx.test.filters.SdkSuppress
import com.datadog.android.privacy.TrackingConsent
import com.datadog.android.sdk.rules.SessionReplayTestRule
import com.datadog.android.sdk.utils.SR_IMAGE_PRIVACY
import com.datadog.android.sessionreplay.ImagePrivacy
import org.junit.Rule
import org.junit.Test

/**
 * Session Replay records a hardware bitmap when it captures the screen and draws the recording on the GPU instead of
 * reading the bitmap back. What this holds is graphics memory, which the native heap does not include, so only the
 * recorded images are checked.
 */
internal class SrSustainedHardwareComposeImagesTest :
    BaseSrSustainedImagesTest<SessionReplaySustainedComposeImagesActivity>() {

    @get:Rule
    override val rule = SessionReplayTestRule(
        SessionReplaySustainedComposeImagesActivity::class.java,
        trackingConsent = TrackingConsent.GRANTED,
        keepRequests = true,
        intentExtras = mapOf(
            SR_IMAGE_PRIVACY to ImagePrivacy.MASK_NONE,
            BaseSessionReplaySustainedImagesActivity.EXTRA_HARDWARE_IMAGES to true
        )
    )

    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.P)
    @Test
    fun assessRecordedHardwareImagesWhileCarouselMovesMaskNone() {
        assessRecordedImagesWhileImagesKeepChanging(
            expectedNewImageCount = SessionReplaySustainedComposeImagesActivity.CAROUSEL_IMAGE_COUNT -
                BaseSessionReplaySustainedImagesActivity.SLOT_COUNT
        )
    }
}
