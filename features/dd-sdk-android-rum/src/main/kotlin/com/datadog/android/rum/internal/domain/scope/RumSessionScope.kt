/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.rum.internal.domain.scope

import androidx.annotation.WorkerThread
import com.datadog.android.api.context.DatadogContext
import com.datadog.android.api.feature.EventWriteScope
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.storage.DataWriter
import com.datadog.android.api.storage.NoOpDataWriter
import com.datadog.android.core.InternalSdkCore
import com.datadog.android.core.internal.net.FirstPartyHostHeaderTypeResolver
import com.datadog.android.core.sampling.Sampler
import com.datadog.android.internal.heatmaps.HeatmapIdentifierRegistry
import com.datadog.android.internal.rum.RumContext
import com.datadog.android.internal.rum.RumSessionStartReason
import com.datadog.android.internal.rum.RumSessionState
import com.datadog.android.rum.RumSessionListener
import com.datadog.android.rum.RumSessionType
import com.datadog.android.rum.configuration.ViewEventWriteConfig
import com.datadog.android.rum.event.ViewEventMapper
import com.datadog.android.rum.internal.domain.InfoProvider
import com.datadog.android.rum.internal.domain.Time
import com.datadog.android.rum.internal.domain.accessibility.AccessibilityInfo
import com.datadog.android.rum.internal.domain.battery.BatteryInfo
import com.datadog.android.rum.internal.domain.display.DisplayInfo
import com.datadog.android.rum.internal.instrumentation.insights.InsightsCollector
import com.datadog.android.rum.internal.metric.SessionMetricDispatcher
import com.datadog.android.rum.internal.metric.slowframes.SlowFramesListener
import com.datadog.android.rum.internal.startup.RumSessionScopeStartupManager
import com.datadog.android.rum.internal.timeseries.NoOpTimeseriesCollector
import com.datadog.android.rum.internal.timeseries.TimeseriesCollector
import com.datadog.android.rum.internal.vitals.VitalMonitor
import com.datadog.android.rum.metric.interactiontonextview.LastInteractionIdentifier
import com.datadog.android.rum.metric.networksettled.InitialResourceIdentifier
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

@Suppress("LongParameterList", "TooManyFunctions")
internal class RumSessionScope(
    override val parentScope: RumScope,
    private val sdkCore: InternalSdkCore,
    private val sessionEndedMetricDispatcher: SessionMetricDispatcher,
    internal val sessionSampler: Sampler<String>,
    internal val backgroundTrackingEnabled: Boolean,
    trackFrustrations: Boolean,
    viewChangedListener: RumViewChangedListener?,
    internal val firstPartyHostHeaderTypeResolver: FirstPartyHostHeaderTypeResolver,
    cpuVitalMonitor: VitalMonitor,
    memoryVitalMonitor: VitalMonitor,
    frameRateVitalMonitor: VitalMonitor,
    private val sessionListener: RumSessionListener?,
    applicationDisplayed: Boolean,
    networkSettledResourceIdentifier: InitialResourceIdentifier,
    lastInteractionIdentifier: LastInteractionIdentifier?,
    slowFramesListener: SlowFramesListener?,
    accessibilityInfoProvider: InfoProvider<AccessibilityInfo>,
    batteryInfoProvider: InfoProvider<BatteryInfo>,
    displayInfoProvider: InfoProvider<DisplayInfo>,
    private val sessionInactivityNanos: Long = DEFAULT_SESSION_INACTIVITY_NS,
    private val sessionMaxDurationNanos: Long = DEFAULT_SESSION_MAX_DURATION_NS,
    private val rumSessionTypeOverride: RumSessionType?,
    private val rumSessionScopeStartupManagerFactory: () -> RumSessionScopeStartupManager,
    insightsCollector: InsightsCollector,
    viewEventMapper: ViewEventMapper,
    viewEventWriteConfig: ViewEventWriteConfig,
    heatmapIdentifierRegistry: HeatmapIdentifierRegistry?,
    private val timeseriesCollector: TimeseriesCollector = NoOpTimeseriesCollector()
) : RumScope {

    internal var sessionId = RumContext.NULL_UUID
    internal var sessionState: RumSessionState = RumSessionState.NOT_TRACKED
    internal val sessionSampleRate: Float = sessionSampler.getSampleRate() ?: RumContext.SAMPLE_ALL_RATE
    private var startReason: RumSessionStartReason = RumSessionStartReason.USER_APP_LAUNCH
    internal var isActive: Boolean = true
    private val sessionStartNs = AtomicLong(sdkCore.timeProvider.getDeviceElapsedRealtimeNanos())

    private val lastUserInteractionNs = AtomicLong(0L)

    private val noOpWriter = NoOpDataWriter<Any>()

    private var rumSessionScopeStartupManager: RumSessionScopeStartupManager? = null

    @Suppress("LongParameterList")
    internal var childScope: RumViewManagerScope? = RumViewManagerScope(
        parentScope = this,
        sdkCore = sdkCore,
        sessionEndedMetricDispatcher = sessionEndedMetricDispatcher,
        backgroundTrackingEnabled = backgroundTrackingEnabled,
        trackFrustrations = trackFrustrations,
        viewChangedListener = viewChangedListener,
        firstPartyHostHeaderTypeResolver = firstPartyHostHeaderTypeResolver,
        cpuVitalMonitor = cpuVitalMonitor,
        memoryVitalMonitor = memoryVitalMonitor,
        frameRateVitalMonitor = frameRateVitalMonitor,
        applicationDisplayed = applicationDisplayed,
        sampleRate = sessionSampleRate,
        initialResourceIdentifier = networkSettledResourceIdentifier,
        slowFramesListener = slowFramesListener,
        lastInteractionIdentifier = lastInteractionIdentifier,
        rumSessionTypeOverride = rumSessionTypeOverride,
        accessibilityInfoProvider = accessibilityInfoProvider,
        batteryInfoProvider = batteryInfoProvider,
        displayInfoProvider = displayInfoProvider,
        insightsCollector = insightsCollector,
        viewEventMapper = viewEventMapper,
        viewEventWriteConfig = viewEventWriteConfig,
        heatmapIdentifierRegistry = heatmapIdentifierRegistry
    )

    internal val activeView: RumViewScope?
        get() = if (isActive()) {
            childScope?.activeView
        } else {
            null
        }

    // region RumScope

    @WorkerThread
    override fun handleEvent(
        event: RumRawEvent,
        datadogContext: DatadogContext,
        writeScope: EventWriteScope,
        writer: DataWriter<Any>
    ): RumScope? {
        if (event is RumRawEvent.StopSession) {
            stopSession()
        }

        updateSession(event, datadogContext, writeScope, writer)

        val actualWriter = if (sessionState == RumSessionState.TRACKED) writer else noOpWriter

        val rumContext = getActiveRumContext()

        when (event) {
            is RumRawEvent.AppStartTTIDEvent -> {
                rumSessionScopeStartupManager?.onTTIDEvent(
                    event = event,
                    isSessionTracked = sessionState == RumSessionState.TRACKED,
                    datadogContext = datadogContext,
                    writeScope = writeScope,
                    writer = actualWriter,
                    rumContext = rumContext,
                    customAttributes = getCustomAttributes()
                )
            }
            is RumRawEvent.AppStartEvent -> {
                if (sessionState == RumSessionState.TRACKED) {
                    rumSessionScopeStartupManager?.onAppStartEvent(event = event)
                }
            }
            is RumRawEvent.AppStartTTFDEvent -> {
                if (sessionState == RumSessionState.TRACKED) {
                    rumSessionScopeStartupManager?.onTTFDEvent(
                        event = event,
                        datadogContext = datadogContext,
                        writeScope = writeScope,
                        writer = actualWriter,
                        rumContext = rumContext,
                        customAttributes = getCustomAttributes()
                    )
                }
            }
            is RumRawEvent.SdkInit,
            is RumRawEvent.SessionExpiryCheck -> {}
            else -> {
                childScope =
                    childScope?.handleEvent(event, datadogContext, writeScope, actualWriter) as? RumViewManagerScope
            }
        }

        timeseriesCollector.refreshRumContext()

        return if (isSessionComplete()) {
            null
        } else {
            this
        }
    }

    override fun getRumContext(): RumContext {
        val parentContext = parentScope.getRumContext()
        return parentContext.copy(
            sessionId = sessionId,
            sessionState = sessionState,
            sessionStartReason = startReason,
            isSessionActive = isActive,
            sessionSampleRate = sessionSampleRate,
            hasTimeseries = timeseriesCollector.isTimeseriesCollected(sessionId)
        )
    }

    override fun isActive(): Boolean {
        return isActive
    }

    // endregion

    // region Internal

    private fun getActiveRumContext(): RumContext {
        return activeView?.getRumContext() ?: getRumContext()
    }

    private fun TimeseriesCollector.refreshRumContext() {
        if (sessionState == RumSessionState.TRACKED && isActive && this !is NoOpTimeseriesCollector) {
            onRumContextUpdate(getActiveRumContext())
        }
    }

    private fun startTimeseries() {
        timeseriesCollector.onSessionStart(
            sessionId = sessionId,
            sessionType = getActiveRumContext().resolveSessionType(rumSessionTypeOverride)
        )
    }

    internal fun stopTimeseries() {
        timeseriesCollector.onSessionStop(sessionId)
    }

    private fun stopSession() {
        isActive = false
        stopTimeseries()
        sessionEndedMetricDispatcher.onSessionStopped(sessionId)
    }

    private fun isSessionComplete(): Boolean {
        return !isActive && childScope == null
    }

    @WorkerThread
    private fun updateSession(
        event: RumRawEvent,
        datadogContext: DatadogContext,
        writeScope: EventWriteScope,
        writer: DataWriter<Any>
    ) {
        val nowNs = sdkCore.timeProvider.getDeviceElapsedRealtimeNanos()

        // When the session is expired, time-out or stopSession API is called, session ended metric should be sent
        if (isExpired(nowNs) || isTimedOut(nowNs) || isActive.not()) {
            sessionEndedMetricDispatcher.endMetric(sessionId, sdkCore.time.serverTimeOffsetMs)
        }

        val update = resolveSessionUpdate(event, nowNs)
        when (update) {
            is SessionUpdate.Renew -> renewSession(event.eventTime, update.reason, datadogContext, writeScope, writer)
            SessionUpdate.Expire -> {
                stopTimeseries()
                sessionState = RumSessionState.EXPIRED
            }
            SessionUpdate.Keep -> Unit
        }

        val isBackgroundLaunch = (update as? SessionUpdate.Renew)?.reason == RumSessionStartReason.BACKGROUND_LAUNCH
        if (isInteractionLike(event) || isBackgroundLaunch) {
            lastUserInteractionNs.set(nowNs)
        }

        // Session Replay follows the active session only, so it doesn't alternate between the two sessions' ids
        if (isActive) {
            updateSessionStateForSessionReplay(sessionId)
        }
    }

    // Side-effect free: decides from the current state, before this event's session updates are applied
    private fun resolveSessionUpdate(event: RumRawEvent, nowNs: Long): SessionUpdate {
        val isExpired = isExpired(nowNs)
        val isTimedOut = isTimedOut(nowNs)
        // A stopped session only drains its views: the next session is started by the parent scope
        val canRenew = isActive

        return if (isInteractionLike(event)) {
            when {
                !canRenew -> SessionUpdate.Keep
                sessionId == RumContext.NULL_UUID -> SessionUpdate.Renew(RumSessionStartReason.USER_APP_LAUNCH)
                isExpired -> SessionUpdate.Renew(RumSessionStartReason.INACTIVITY_TIMEOUT)
                isTimedOut -> SessionUpdate.Renew(RumSessionStartReason.MAX_DURATION)
                else -> SessionUpdate.Keep
            }
        } else if (isExpired) {
            if (canRenew && isTrackedBackgroundEvent(event)) {
                SessionUpdate.Renew(RumSessionStartReason.BACKGROUND_LAUNCH)
            } else {
                SessionUpdate.Expire
            }
        } else if (canRenew && isTimedOut) {
            SessionUpdate.Renew(RumSessionStartReason.MAX_DURATION)
        } else {
            SessionUpdate.Keep
        }
    }

    // Events that count as a user interaction, keeping the session alive and starting a new one when needed
    private fun isInteractionLike(event: RumRawEvent): Boolean {
        return event is RumRawEvent.StartView ||
            event is RumRawEvent.StartAction ||
            (event is RumRawEvent.SdkInit && event.isAppInForeground) ||
            event is RumRawEvent.AppStartEvent
    }

    private fun isTrackedBackgroundEvent(event: RumRawEvent): Boolean {
        val isBackgroundEvent = event.javaClass in RumViewManagerScope.validBackgroundEventTypes
        val isSdkInitInBackground = event is RumRawEvent.SdkInit && !event.isAppInForeground
        return backgroundTrackingEnabled && (isBackgroundEvent || isSdkInitInBackground)
    }

    private fun isExpired(nowNs: Long): Boolean {
        return nowNs - lastUserInteractionNs.get() >= sessionInactivityNanos
    }

    private fun isTimedOut(nowNs: Long): Boolean {
        return nowNs - sessionStartNs.get() >= sessionMaxDurationNanos
    }

    @WorkerThread
    private fun renewSession(
        time: Time,
        reason: RumSessionStartReason,
        datadogContext: DatadogContext,
        writeScope: EventWriteScope,
        writer: DataWriter<Any>
    ) {
        stopTimeseries()
        // The final updates of the stopped views belong to the ending session, so they must follow
        // its sampling decision, not the new session's one. This is a hack, essentially.
        val endingSessionWriter = if (sessionState == RumSessionState.TRACKED) writer else noOpWriter
        val viewToCarryOver =
            childScope?.stopViewsForSessionRenewal(time, datadogContext, writeScope, endingSessionWriter)
        startSession(reason)
        viewToCarryOver?.let { childScope?.carryOverView(it, time) }
    }

    private fun startSession(reason: RumSessionStartReason) {
        val newSessionId = UUID.randomUUID().toString()
        val keepSession = sessionSampler.sample(newSessionId)
        startReason = reason
        sessionState = if (keepSession) RumSessionState.TRACKED else RumSessionState.NOT_TRACKED
        sessionId = newSessionId
        sessionStartNs.set(sdkCore.timeProvider.getDeviceElapsedRealtimeNanos())
        rumSessionScopeStartupManager = rumSessionScopeStartupManagerFactory()
        if (keepSession) {
            sessionEndedMetricDispatcher.startMetric(
                sessionId = sessionId,
                startReason = reason,
                ntpOffsetAtStartMs = sdkCore.time.serverTimeOffsetMs,
                backgroundEventTracking = backgroundTrackingEnabled
            )
            startTimeseries()
        }
        sessionListener?.onSessionStarted(sessionId, !keepSession)
    }

    private fun updateSessionStateForSessionReplay(sessionId: String) {
        sdkCore.getFeature(Feature.SESSION_REPLAY_FEATURE_NAME)?.sendEvent(
            mapOf(
                SESSION_REPLAY_BUS_MESSAGE_TYPE_KEY to RUM_SESSION_RENEWED_BUS_MESSAGE,
                RUM_SESSION_ID_BUS_MESSAGE_KEY to sessionId,
                RUM_SESSION_SAMPLE_RATE_BUS_MESSAGE_KEY to sessionSampleRate,
                // Kept for backward compatibility with older Session Replay modules that
                // don't yet consume sessionSampleRate.
                // RUM-15962: Remove with SDK v4 release (RUM-13454).
                RUM_KEEP_SESSION_BUS_MESSAGE_KEY to (sessionState == RumSessionState.TRACKED)
            )
        )
    }

    // endregion

    private sealed interface SessionUpdate {
        data class Renew(val reason: RumSessionStartReason) : SessionUpdate
        data object Expire : SessionUpdate
        data object Keep : SessionUpdate
    }

    companion object {

        internal const val SESSION_REPLAY_BUS_MESSAGE_TYPE_KEY = "type"
        internal const val RUM_SESSION_RENEWED_BUS_MESSAGE = "rum_session_renewed"
        internal const val RUM_SESSION_ID_BUS_MESSAGE_KEY = "sessionId"

        // RUM-15962: Remove with SDK v4 release (RUM-13454).
        internal const val RUM_KEEP_SESSION_BUS_MESSAGE_KEY = "keepSession"
        internal const val RUM_SESSION_SAMPLE_RATE_BUS_MESSAGE_KEY = "sessionSampleRate"
        internal val DEFAULT_SESSION_INACTIVITY_NS = TimeUnit.MINUTES.toNanos(15)
        internal val DEFAULT_SESSION_MAX_DURATION_NS = TimeUnit.HOURS.toNanos(4)

        internal fun RumContext.resolveSessionType(rumSessionTypeOverride: RumSessionType?): RumSessionType {
            return when {
                rumSessionTypeOverride != null -> rumSessionTypeOverride
                !syntheticsTestId.isNullOrBlank() && !syntheticsResultId.isNullOrBlank() -> RumSessionType.SYNTHETICS
                else -> RumSessionType.USER
            }
        }
    }
}
