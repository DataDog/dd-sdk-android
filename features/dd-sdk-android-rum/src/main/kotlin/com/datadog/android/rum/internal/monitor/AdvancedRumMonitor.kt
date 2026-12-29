/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.rum.internal.monitor

import android.app.Activity
import com.datadog.android.core.feature.event.ThreadDump
import com.datadog.android.heatmaps.CrossPlatformHeatmapActionData
import com.datadog.android.internal.telemetry.InternalTelemetryEvent
import com.datadog.android.rum.RumActionType
import com.datadog.android.rum.RumErrorSource
import com.datadog.android.rum.RumMonitor
import com.datadog.android.rum.RumPerformanceMetric
import com.datadog.android.rum.internal.debug.RumDebugListener
import com.datadog.android.rum.internal.heatmaps.NativeHeatmapActionData
import com.datadog.android.rum.internal.startup.RumStartupScenario
import com.datadog.android.rum.internal.startup.RumTTIDInfo
import com.datadog.tools.annotation.NoOpImplementation

/**
 * FOR INTERNAL USAGE ONLY.
 */
@Suppress("ComplexInterface", "TooManyFunctions")
@NoOpImplementation
internal interface AdvancedRumMonitor : RumMonitor, AdvancedNetworkRumMonitor {

    fun start()

    fun stop()

    fun checkSessionExpiry()

    fun addActionWithHeatmap(
        type: RumActionType,
        name: String,
        nativeHeatmapActionData: NativeHeatmapActionData?,
        attributes: Map<String, Any?>
    )

    fun addActionWithHeatmapAttributes(
        type: RumActionType,
        name: String,
        crossPlatformHeatmapActionData: CrossPlatformHeatmapActionData,
        attributes: Map<String, Any?>
    )

    fun getCurrentViewUrl(): String?

    fun sendWebViewEvent()

    fun addLongTask(durationNs: Long, target: String, attributes: Map<String, Any?> = emptyMap())

    fun addSessionReplaySkippedFrame()

    fun addCrash(
        message: String,
        source: RumErrorSource,
        throwable: Throwable,
        threads: List<ThreadDump>
    )

    fun eventSent(viewId: String, event: StorageEvent)

    fun eventDropped(viewId: String, event: StorageEvent)

    fun setDebugListener(listener: RumDebugListener?)

    fun sendTelemetryEvent(telemetryEvent: InternalTelemetryEvent)

    fun updatePerformanceMetric(metric: RumPerformanceMetric, value: Double)

    fun updateExternalRefreshRate(frameTimeSeconds: Double)

    fun setInternalViewAttribute(key: String, value: Any?)

    fun setSyntheticsAttribute(testId: String, resultId: String)

    fun enableJankStatsTracking(activity: Activity)

    fun sendTTIDEvent(info: RumTTIDInfo)

    fun sendAppStartEvent(scenario: RumStartupScenario)

    fun reportAppDisplayInitialized(timestampNs: Long)
}
