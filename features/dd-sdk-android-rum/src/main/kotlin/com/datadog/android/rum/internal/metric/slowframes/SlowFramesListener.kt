/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
package com.datadog.android.rum.internal.metric.slowframes

import androidx.metrics.performance.FrameData
import com.datadog.android.rum.configuration.SlowFramesConfiguration
import com.datadog.android.rum.internal.domain.FrameMetricsData
import com.datadog.android.rum.internal.domain.state.SlowFrameRecord
import com.datadog.android.rum.internal.domain.state.ViewUIPerformanceReport
import com.datadog.android.rum.internal.instrumentation.insights.InsightsCollector
import com.datadog.android.rum.internal.vitals.FrameStateListener
import java.util.concurrent.ConcurrentHashMap

internal interface SlowFramesListener : FrameStateListener {
    fun onViewCreated(viewId: String, startedTimestampNs: Long)
    fun resolveReport(viewId: String, isViewCompleted: Boolean, viewDurationNs: Long): ViewUIPerformanceReport.Snapshot?
    fun onAddLongTask(durationNs: Long)
}

internal class DefaultSlowFramesListener(
    internal val configuration: SlowFramesConfiguration,
    internal val metricDispatcher: UISlownessMetricDispatcher,
    internal val insightsCollector: InsightsCollector
) : SlowFramesListener {

    @Volatile
    private var activeView: ActiveView? = null

    private val slowFramesRecords = ConcurrentHashMap<String, ViewUIPerformanceReport>()

    // Called from the RUM thread
    override fun onViewCreated(viewId: String, startedTimestampNs: Long) {
        val report = ViewUIPerformanceReport(
            startedTimestampNs,
            configuration.maxSlowFramesAmount,
            configuration.minViewLifetimeThresholdNs
        )
        slowFramesRecords[viewId] = report
        activeView = ActiveView(viewId, report)
        metricDispatcher.onViewCreated(viewId)
    }

    // Called from the RUM thread
    override fun resolveReport(
        viewId: String,
        isViewCompleted: Boolean,
        viewDurationNs: Long
    ): ViewUIPerformanceReport.Snapshot? {
        @Suppress("UnsafeThirdPartyFunctionCall") // can't have NPE here
        val report = if (isViewCompleted) slowFramesRecords.remove(viewId) else slowFramesRecords[viewId]

        if (isViewCompleted && activeView?.viewId == viewId) activeView = null

        if (report == null) {
            if (isViewCompleted) metricDispatcher.discardMetric(viewId)
            return null
        }

        // making sure that report is not partially updated
        return synchronized(report) {
            if (isViewCompleted) {
                if (report.hasData) {
                    metricDispatcher.sendMetric(viewId, viewDurationNs)
                } else {
                    metricDispatcher.discardMetric(viewId)
                }
            }
            if (report.hasData) report.snapshot() else null
        }
    }

    // Called from the background thread
    override fun onFrame(volatileFrameData: FrameData) {
        val view = activeView
        if (view == null || volatileFrameData.frameStartNanos < view.report.viewStartedTimeStamp) {
            if (view != null) {
                metricDispatcher.incrementMissedFrameCount(view.viewId)
            }
            // Due to the asynchronous nature of collecting jank frames data, there is a possible situation where
            // androidx.performance.metrics started detecting jank frames on a previous view, but reported them after the new view
            // was started. In this case, we don't save this data, because the previous view has already
            // sent its report, so there is no way to add more data to it, adding a slow frame to the
            // current view, would be also wrong, so we just drop such frame data.
            return
        }
        val viewId = view.viewId
        val report = view.report
        val frameDurationNs = volatileFrameData.frameDurationUiNanos
        val frameStartedTimestampNs = volatileFrameData.frameStartNanos

        // We have to synchronize here because it's the only way to update
        // all fields of ViewUIPerformanceReport atomically. onFrame is a "hot" method
        // so we can't make ViewUIPerformanceReport immutable because that will force us to
        // create tons of copies on each call which will lead to a lot of gc calls
        synchronized(report) {
            report.hasData = true
            report.totalFramesDurationNs += frameDurationNs

            if (frameDurationNs > configuration.maxSlowFrameThresholdNs || !volatileFrameData.isJank) {
                // Frame duration is too big to be considered as a slow frame or not jank
                metricDispatcher.incrementIgnoredFrameCount(viewId)
                return
            }

            report.slowFramesDurationNs += frameDurationNs
            metricDispatcher.incrementSlowFrameCount(viewId)
            val previousSlowFrameRecord = report.lastSlowFrameRecord
            val previousSlowFrameEndTimestampNs = report.lastSlowFrameEndTimestampNs

            val maxSlowFrameRecordDurationNs = configuration.maxSlowFrameThresholdNs - 1

            val isContinuous = previousSlowFrameEndTimestampNs != null &&
                frameStartedTimestampNs - previousSlowFrameEndTimestampNs <=
                configuration.continuousSlowFrameThresholdNs

            val fitsInPreviousRecord = previousSlowFrameRecord != null &&
                frameDurationNs <= maxSlowFrameRecordDurationNs - previousSlowFrameRecord.durationNs

            if (previousSlowFrameRecord == null || !isContinuous || !fitsInPreviousRecord) {
                // No previous slow frame record or amount of time since the last update
                // is significant enough to consider it idle, or merging would exceed the
                // maximum record duration - adding a new slow frame record.
                if (frameDurationNs > 0) {
                    report.slowFramesRecords += SlowFrameRecord(
                        frameStartedTimestampNs,
                        frameDurationNs
                    )
                    insightsCollector.onSlowFrame(frameDurationNs)
                }
            } else {
                // It's a continuous slow frame – increasing duration
                previousSlowFrameRecord.durationNs += frameDurationNs
                insightsCollector.onSlowFrame(frameDurationNs)
            }
            report.lastSlowFrameEndTimestampNs = frameStartedTimestampNs + frameDurationNs
        }
    }

    // Called from the RUM thread
    override fun onAddLongTask(durationNs: Long) {
        val view = activeView
        if (durationNs >= configuration.freezeDurationThresholdNs && view != null) {
            val report = view.report
            synchronized(report) {
                report.hasData = true
                report.freezeFramesDuration += durationNs
            }
        }
    }

    // Called from the main thread
    override fun onFrameMetricsData(data: FrameMetricsData) {
        // do nothing
    }

    private class ActiveView(val viewId: String, val report: ViewUIPerformanceReport)
}
