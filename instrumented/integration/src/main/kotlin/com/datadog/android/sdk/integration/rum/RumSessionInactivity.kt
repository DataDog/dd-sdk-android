/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package com.datadog.android.sdk.integration.rum

import com.datadog.android.api.SdkCore
import com.datadog.android.rum.GlobalRumMonitor
import com.datadog.android.rum.internal.domain.scope.RumSessionScope
import com.datadog.android.rum.internal.monitor.DatadogRumMonitor
import java.util.concurrent.TimeUnit

// The SDK has no setting for the inactivity timeout, so the playgrounds patch the active session and the expiry
// checker in place to avoid waiting the default 15 minutes. This reaches into private SDK state and must be
// updated if RumSessionScope.sessionInactivityNanos is renamed.
internal fun shortenSessionInactivity(sdkCore: SdkCore, inactivityMs: Long, checkIntervalMs: Long) {
    val monitor = GlobalRumMonitor.get(sdkCore) as DatadogRumMonitor
    val inactivityField = RumSessionScope::class.java.getDeclaredField("sessionInactivityNanos")
        .apply { isAccessible = true }
    synchronized(monitor.rootScope) {
        monitor.rootScope.childScopes.forEach {
            inactivityField.setLong(it, TimeUnit.MILLISECONDS.toNanos(inactivityMs))
        }
        monitor.sessionExpirationChecker.checkIntervalMs = checkIntervalMs
    }
}
