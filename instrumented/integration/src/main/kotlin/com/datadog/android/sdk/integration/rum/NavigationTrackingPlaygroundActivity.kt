/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sdk.integration.rum

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.datadog.android.Datadog
import com.datadog.android.rum.Rum
import com.datadog.android.rum.tracking.NavigationViewTrackingStrategy
import com.datadog.android.sdk.integration.R
import com.datadog.android.sdk.integration.RuntimeConfig
import com.datadog.android.sdk.utils.getTrackingConsent
import java.util.concurrent.TimeUnit

internal class NavigationTrackingPlaygroundActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val sdkCore = checkNotNull(
            Datadog.initialize(
                this,
                RuntimeConfig.configBuilder().build(),
                intent.getTrackingConsent()
            )
        )

        Rum.enable(
            sdkCore = sdkCore,
            rumConfiguration = RuntimeConfig.rumConfigBuilder()
                .useViewTrackingStrategy(
                    NavigationViewTrackingStrategy(R.id.nav_host_fragment, trackArguments = false)
                )
                // These events also renew the session and could hide how a stale session is handled.
                .trackLongTasks(0)
                .trackNonFatalAnrs(false)
                .build()
        )
        // Without the periodic check, only the return to foreground can find that the session went stale.
        shortenSessionInactivity(
            sdkCore,
            inactivityMs = SESSION_INACTIVITY_MS,
            checkIntervalMs = DISABLED_CHECK_INTERVAL_MS
        )

        setContentView(R.layout.navigation_tracking_layout)
    }

    companion object {
        const val SESSION_INACTIVITY_MS = 5_000L
        private val DISABLED_CHECK_INTERVAL_MS = TimeUnit.HOURS.toMillis(1)
    }
}
