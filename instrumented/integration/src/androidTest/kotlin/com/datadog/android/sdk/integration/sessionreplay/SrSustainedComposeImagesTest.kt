/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sdk.integration.sessionreplay

import com.datadog.android.privacy.TrackingConsent
import com.datadog.android.sdk.rules.SessionReplayTestRule
import com.datadog.android.sdk.utils.SR_IMAGE_PRIVACY
import com.datadog.android.sessionreplay.ImagePrivacy
import org.junit.Rule
import org.junit.Test

internal class SrSustainedComposeImagesTest :
    BaseSrSustainedImagesTest<SessionReplaySustainedComposeImagesActivity>() {

    @get:Rule
    override val rule = SessionReplayTestRule(
        SessionReplaySustainedComposeImagesActivity::class.java,
        trackingConsent = TrackingConsent.GRANTED,
        keepRequests = true,
        intentExtras = mapOf(
            SR_IMAGE_PRIVACY to ImagePrivacy.MASK_NONE
        )
    )

    @Test
    fun assessBoundedMemoryWhileCarouselMovesMaskNone() {
        assessBoundedMemoryWhileImagesKeepChanging(
            expectedNewImageCount = SessionReplaySustainedComposeImagesActivity.CAROUSEL_IMAGE_COUNT -
                BaseSessionReplaySustainedImagesActivity.SLOT_COUNT
        )
    }
}
