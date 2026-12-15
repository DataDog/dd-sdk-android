/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")

package com.datadog.android.sdk.integration.sessionreplay

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Process
import android.view.Gravity
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.datadog.android.Datadog
import com.datadog.android.core.configuration.BatchSize
import com.datadog.android.core.internal.DatadogCore
import com.datadog.android.privacy.TrackingConsent
import com.datadog.android.rum.GlobalRumMonitor
import com.datadog.android.rum.Rum
import com.datadog.android.rum.RumConfiguration
import com.datadog.android.sdk.integration.RuntimeConfig
import com.datadog.android.sessionreplay.SessionReplay
import com.datadog.android.sessionreplay.TextAndInputPrivacy
import java.io.File

internal class ReplayRecoveryActivity : AppCompatActivity() {

    private lateinit var label: TextView
    private lateinit var instanceName: String
    private lateinit var core: DatadogCore

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        supportActionBar?.hide()
        label = TextView(this).apply { setTextColor(Color.WHITE) }
        setContentView(
            FrameLayout(this).apply {
                addView(label, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
            }
        )

        instanceName = checkNotNull(intent.getStringExtra(EXTRA_INSTANCE_NAME))
        val endpoint = checkNotNull(intent.getStringExtra(EXTRA_ENDPOINT))
        val record = intent.getBooleanExtra(EXTRA_RECORD, false)
        overrideProcessImportance()
        core = checkNotNull(
            Datadog.initialize(
                instanceName,
                this,
                RuntimeConfig.configBuilder().setBatchSize(BatchSize.SMALL).build(),
                TrackingConsent.GRANTED
            )
        ) as DatadogCore
        // The test runner survives fixture process death. Run the real uploader in the fixture.
        core.coreFeature.isMainProcess = true

        Rum.enable(
            RumConfiguration.Builder(instanceName)
                .useCustomEndpoint("$endpoint/rum")
                .useViewTrackingStrategy(null)
                .build(),
            core
        )
        RuntimeConfig.sessionReplayEndpointUrl = "$endpoint/replay"
        RuntimeConfig.sessionReplayCompositionEnabled = true
        SessionReplay.enable(
            RuntimeConfig.sessionReplayConfigBuilder(100f)
                .setTextAndInputPrivacy(TextAndInputPrivacy.MASK_SENSITIVE_INPUTS)
                .startRecordingImmediately(record)
                .build(),
            core
        )
        if (record) {
            GlobalRumMonitor.get(core).startView(instanceName, "recovery")
            showFrame(1)
        }
        signal(if (record) RECORDING else RESTARTED)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_STOP, false)) {
            SessionReplay.stopRecording(core)
            GlobalRumMonitor.get(core).stopView(instanceName)
            signal(STOPPED)
        } else {
            showFrame(intent.getIntExtra(EXTRA_FRAME, 0))
        }
    }

    private fun showFrame(number: Int) {
        label.text = frameText(number)
        label.setBackgroundColor(if (number % 2 == 0) Color.BLUE else Color.RED)
        window.decorView.invalidate()
        window.decorView.postInvalidateOnAnimation()
    }

    private fun signal(state: String) {
        val directory = stateDirectory(filesDir, instanceName).apply { mkdirs() }
        File(directory, state).writeText("${Process.myPid()}\n${core.rootStorageDir.name}\n")
    }

    companion object {
        private const val WRAP_CONTENT = FrameLayout.LayoutParams.WRAP_CONTENT
        const val PROCESS_SUFFIX = ":replayRecovery"
        const val EXTRA_INSTANCE_NAME = "instanceName"
        const val EXTRA_ENDPOINT = "endpoint"
        const val EXTRA_RECORD = "record"
        const val EXTRA_STOP = "stop"
        const val EXTRA_FRAME = "frame"
        const val RECORDING = "recording"
        const val RESTARTED = "restarted"
        const val STOPPED = "stopped"

        fun frameText(number: Int) = "Recovery frame $number"

        fun stateDirectory(filesDir: File, instanceName: String) = File(filesDir, "replay-recovery-$instanceName")
    }
}
