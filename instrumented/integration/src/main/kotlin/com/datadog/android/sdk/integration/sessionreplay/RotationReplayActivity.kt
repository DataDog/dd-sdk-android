/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sdk.integration.sessionreplay

import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.datadog.android.Datadog
import com.datadog.android.rum.Rum
import com.datadog.android.sdk.integration.RuntimeConfig
import com.datadog.android.sdk.utils.getTrackingConsent
import com.datadog.android.sessionreplay.SessionReplay
import com.datadog.android.sessionreplay.TextAndInputPrivacy

internal open class RotationReplayActivity : AppCompatActivity() {

    private lateinit var label: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (!Datadog.isInitialized()) {
            val core = checkNotNull(
                Datadog.initialize(this, RuntimeConfig.configBuilder().build(), intent.getTrackingConsent())
            )
            Rum.enable(RuntimeConfig.rumConfigBuilder().useViewTrackingStrategy(null).build(), core)
            SessionReplay.enable(
                RuntimeConfig.sessionReplayConfigBuilder(100f)
                    .setTextAndInputPrivacy(TextAndInputPrivacy.MASK_SENSITIVE_INPUTS)
                    .build(),
                core
            )
        }
        supportActionBar?.hide()
        label = TextView(this).apply { setTextColor(Color.WHITE) }
        setContentView(FrameLayout(this).apply { addView(label) })
        applyOrientation(resources.configuration.orientation)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyOrientation(newConfig.orientation)
    }

    private fun applyOrientation(orientation: Int) {
        val landscape = orientation == Configuration.ORIENTATION_LANDSCAPE
        label.text = if (landscape) LANDSCAPE_TEXT else PORTRAIT_TEXT
        label.setBackgroundColor(if (landscape) Color.BLUE else Color.RED)
        label.layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            if (landscape) Gravity.CENTER else Gravity.TOP or Gravity.START
        )
    }

    companion object {
        const val PORTRAIT_TEXT = "Portrait replay"
        const val LANDSCAPE_TEXT = "Landscape replay"
    }
}

internal class InPlaceRotationReplayActivity : RotationReplayActivity()
