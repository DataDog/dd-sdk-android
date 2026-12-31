/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package com.datadog.android.sdk.integration.rum

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.os.Bundle
import com.datadog.android.Datadog
import com.datadog.android.api.SdkCore
import com.datadog.android.privacy.TrackingConsent
import com.datadog.android.rum.DdRumContentProvider
import com.datadog.android.rum.ExperimentalRumApi
import com.datadog.android.rum.Rum
import com.datadog.android.rum.timeseries.TimeseriesConfiguration
import com.datadog.android.rum.timeseries.TimeseriesType
import com.datadog.android.rum.tracking.ActivityViewTrackingStrategy
import com.datadog.android.sdk.integration.RuntimeConfig
import com.datadog.android.sdk.utils.getTrackingConsent

@OptIn(ExperimentalRumApi::class)
internal class TimeseriesTrackingPlaygroundActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (!intent.getBooleanExtra(EXTRA_DEFER_SDK_INITIALIZATION, false)) {
            initializeSdk(
                this,
                intent.getTrackingConsent(),
                shortenSessionInactivity = intent.getBooleanExtra(EXTRA_SHORTEN_SESSION_INACTIVITY, true)
            )
        }
    }

    companion object {
        const val SAMPLE_INTERVAL_MS = TimeseriesConfiguration.DEFAULT_SAMPLING_INTERVAL_MS

        // The buffer must not fill before the session expires, at most SESSION_INACTIVITY_MS plus one
        // expiry check interval (a third of it) after the last RUM event, or a batch is written while still tracked.
        const val BUFFER_SIZE = 20
        const val SESSION_INACTIVITY_MS = 10_000L
        private const val SESSION_EXPIRATION_CHECK_INTERVAL_MS = SESSION_INACTIVITY_MS / 3

        // Leaves the SDK uninitialized in onCreate, so that a test can initialize it once the activity is
        // visible, as cross-platform SDKs do.
        const val EXTRA_DEFER_SDK_INITIALIZATION = "defer_sdk_initialization"
        const val EXTRA_SHORTEN_SESSION_INACTIVITY = "shorten_session_inactivity"

        fun initializeSdk(
            context: Context,
            trackingConsent: TrackingConsent,
            shortenSessionInactivity: Boolean = true
        ): SdkCore {
            val sdkCore = checkNotNull(
                Datadog.initialize(
                    context,
                    RuntimeConfig.configBuilder().build(),
                    trackingConsent
                )
            )

            DdRumContentProvider.processImportance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND

            val timeseriesConfiguration = TimeseriesConfiguration(
                setOf(TimeseriesType.CPU, TimeseriesType.MEMORY),
                bufferSize = BUFFER_SIZE,
                samplingIntervalMs = TimeseriesConfiguration.DEFAULT_SAMPLING_INTERVAL_MS,
                viewTransitionDelayMs = TimeseriesConfiguration.BACKGROUND_TRANSITION_DELAY_MS
            )

            Rum.enable(
                sdkCore = sdkCore,
                rumConfiguration = RuntimeConfig.rumConfigBuilder()
                    .useViewTrackingStrategy(ActivityViewTrackingStrategy(trackExtras = false))
                    .setTimeseriesConfiguration(timeseriesConfiguration)
                    // These events also trigger session expiry checks and could mask a broken timeseries notifier.
                    .trackLongTasks(0)
                    .trackNonFatalAnrs(false)
                    .build()
            )
            if (shortenSessionInactivity) {
                shortenSessionInactivity(
                    sdkCore,
                    inactivityMs = SESSION_INACTIVITY_MS,
                    checkIntervalMs = SESSION_EXPIRATION_CHECK_INTERVAL_MS
                )
            }
            return sdkCore
        }
    }
}
