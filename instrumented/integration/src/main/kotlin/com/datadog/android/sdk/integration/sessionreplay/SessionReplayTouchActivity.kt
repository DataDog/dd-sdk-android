/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sdk.integration.sessionreplay

import android.os.Bundle
import com.datadog.android.sdk.integration.R
import com.datadog.android.sdk.integration.RuntimeConfig
import com.datadog.android.sdk.utils.getTouchPrivacy
import com.datadog.android.sessionreplay.ImagePrivacy
import com.datadog.android.sessionreplay.SessionReplayConfiguration
import com.datadog.android.sessionreplay.TextAndInputPrivacy

internal class SessionReplayTouchActivity : BaseSessionReplayActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.sr_touch_layout)
    }

    override fun sessionReplayConfiguration(
        sampleRate: Float
    ): SessionReplayConfiguration {
        val touchPrivacy = intent.getTouchPrivacy()
        return if (touchPrivacy != null) {
            RuntimeConfig.sessionReplayConfigBuilder(sampleRate)
                .setImagePrivacy(ImagePrivacy.MASK_NONE)
                .setTextAndInputPrivacy(TextAndInputPrivacy.MASK_SENSITIVE_INPUTS)
                .setTouchPrivacy(touchPrivacy)
                .build()
        } else {
            super.sessionReplayConfiguration(sampleRate)
        }
    }
}
