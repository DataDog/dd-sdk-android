/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

@file:Suppress("DEPRECATION")

package com.datadog.android.rum.internal.monitor

import android.app.Activity
import android.app.ActivityManager
import android.os.Handler
import androidx.annotation.WorkerThread
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.context.DatadogContext
import com.datadog.android.api.feature.EventWriteScope
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.measureMethodCallPerf
import com.datadog.android.api.logToUser
import com.datadog.android.api.storage.DataWriter
import com.datadog.android.core.InternalSdkCore
import com.datadog.android.core.feature.event.ThreadDump
import com.datadog.android.core.internal.net.FirstPartyHostHeaderTypeResolver
import com.datadog.android.core.internal.utils.executeSafe
import com.datadog.android.core.internal.utils.getSafe
import com.datadog.android.core.internal.utils.submitSafe
import com.datadog.android.core.metrics.MethodCallSamplingRate
import com.datadog.android.core.sampling.Sampler
import com.datadog.android.heatmaps.CrossPlatformHeatmapActionData
import com.datadog.android.internal.attributes.LocalAttribute
import com.datadog.android.internal.attributes.ViewScopeInstrumentationType
import com.datadog.android.internal.heatmaps.HeatmapIdentifierRegistry
import com.datadog.android.internal.rum.RumContext
import com.datadog.android.internal.rum.RumSessionState
import com.datadog.android.internal.telemetry.InternalTelemetryEvent
import com.datadog.android.internal.telemetry.InternalTelemetryEvent.ApiUsage.AddOperationStepVital.ActionType
import com.datadog.android.internal.thread.NamedCallable
import com.datadog.android.internal.utils.isOrIsCausedByOutOfMemoryError
import com.datadog.android.rum.DdRumContentProvider
import com.datadog.android.rum.ExperimentalRumApi
import com.datadog.android.rum.RumActionType
import com.datadog.android.rum.RumAttributes
import com.datadog.android.rum.RumErrorSource
import com.datadog.android.rum.RumMonitor
import com.datadog.android.rum.RumPerformanceMetric
import com.datadog.android.rum.RumResourceKind
import com.datadog.android.rum.RumResourceMethod
import com.datadog.android.rum.RumSessionListener
import com.datadog.android.rum.RumSessionType
import com.datadog.android.rum._RumInternalProxy
import com.datadog.android.rum.configuration.ViewEventWriteConfig
import com.datadog.android.rum.event.ViewEventMapper
import com.datadog.android.rum.internal.CombinedRumSessionListener
import com.datadog.android.rum.internal.RumErrorSourceType
import com.datadog.android.rum.internal.RumFeature
import com.datadog.android.rum.internal.debug.RumDebugListener
import com.datadog.android.rum.internal.domain.InfoProvider
import com.datadog.android.rum.internal.domain.Time
import com.datadog.android.rum.internal.domain.accessibility.AccessibilityInfo
import com.datadog.android.rum.internal.domain.battery.BatteryInfo
import com.datadog.android.rum.internal.domain.display.DisplayInfo
import com.datadog.android.rum.internal.domain.event.ResourceTiming
import com.datadog.android.rum.internal.domain.scope.RumApplicationScope
import com.datadog.android.rum.internal.domain.scope.RumRawEvent
import com.datadog.android.rum.internal.domain.scope.RumScopeKey
import com.datadog.android.rum.internal.domain.scope.RumSessionScope
import com.datadog.android.rum.internal.domain.setRumContext
import com.datadog.android.rum.internal.heatmaps.NativeHeatmapActionData
import com.datadog.android.rum.internal.instrumentation.insights.InsightsCollector
import com.datadog.android.rum.internal.metric.SessionMetricDispatcher
import com.datadog.android.rum.internal.metric.slowframes.SlowFramesListener
import com.datadog.android.rum.internal.net.ResourceCacheDelivery
import com.datadog.android.rum.internal.startup.RumSessionScopeStartupManager
import com.datadog.android.rum.internal.startup.RumStartupScenario
import com.datadog.android.rum.internal.startup.RumTTIDInfo
import com.datadog.android.rum.internal.timeseries.TimeseriesCollector
import com.datadog.android.rum.internal.vitals.VitalMonitor
import com.datadog.android.rum.metric.interactiontonextview.LastInteractionIdentifier
import com.datadog.android.rum.metric.networksettled.InitialResourceIdentifier
import com.datadog.android.rum.model.ErrorEvent
import com.datadog.android.rum.operations.FailureReason
import com.datadog.android.rum.operations.OperationOptions
import com.datadog.android.rum.resource.ResourceId
import com.datadog.android.telemetry.internal.TelemetryEventHandler
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import com.datadog.android.rum.featureoperations.FailureReason as DeprecatedFailureReason

@Suppress("LongParameterList", "LargeClass", "TooManyFunctions")
internal class DatadogRumMonitor(
    applicationId: String,
    private val sdkCore: InternalSdkCore,
    internal val appPackageName: String,
    internal val sessionSampler: Sampler<String>,
    internal val backgroundTrackingEnabled: Boolean,
    trackFrustrations: Boolean,
    private val writer: DataWriter<Any>,
    internal val handler: Handler,
    internal val telemetryEventHandler: TelemetryEventHandler,
    private val sessionEndedMetricDispatcher: SessionMetricDispatcher,
    firstPartyHostHeaderTypeResolver: FirstPartyHostHeaderTypeResolver,
    cpuVitalMonitor: VitalMonitor,
    memoryVitalMonitor: VitalMonitor,
    frameRateVitalMonitor: VitalMonitor,
    sessionListener: RumSessionListener,
    internal val executorService: ExecutorService,
    initialResourceIdentifier: InitialResourceIdentifier,
    lastInteractionIdentifier: LastInteractionIdentifier?,
    slowFramesListener: SlowFramesListener?,
    rumSessionTypeOverride: RumSessionType?,
    accessibilityInfoProvider: InfoProvider<AccessibilityInfo>,
    batteryInfoProvider: InfoProvider<BatteryInfo>,
    displayInfoProvider: InfoProvider<DisplayInfo>,
    rumSessionScopeStartupManagerFactory: () -> RumSessionScopeStartupManager,
    insightsCollector: InsightsCollector,
    viewEventMapper: ViewEventMapper,
    viewEventWriteConfig: ViewEventWriteConfig,
    heatmapIdentifierRegistry: HeatmapIdentifierRegistry?,
    timeseriesCollector: TimeseriesCollector
) : RumMonitor, AdvancedRumMonitor {

    @Volatile private var cachedViewUrl: String? = null

    // The app start sent to RUM, which reportAppDisplayInitialized measures TTID from.
    @Volatile private var appStartScenario: RumStartupScenario? = null

    internal var rootScope = RumApplicationScope(
        applicationId = applicationId,
        sdkCore = sdkCore,
        sessionSampler = sessionSampler,
        backgroundTrackingEnabled = backgroundTrackingEnabled,
        trackFrustrations = trackFrustrations,
        firstPartyHostHeaderTypeResolver = firstPartyHostHeaderTypeResolver,
        cpuVitalMonitor = cpuVitalMonitor,
        memoryVitalMonitor = memoryVitalMonitor,
        frameRateVitalMonitor = frameRateVitalMonitor,
        sessionEndedMetricDispatcher = sessionEndedMetricDispatcher,
        sessionListener = CombinedRumSessionListener(sessionListener, telemetryEventHandler),
        initialResourceIdentifier = initialResourceIdentifier,
        lastInteractionIdentifier = lastInteractionIdentifier,
        slowFramesListener = slowFramesListener,
        rumSessionTypeOverride = rumSessionTypeOverride,
        accessibilityInfoProvider = accessibilityInfoProvider,
        batteryInfoProvider = batteryInfoProvider,
        displayInfoProvider = displayInfoProvider,
        rumSessionScopeStartupManagerFactory = rumSessionScopeStartupManagerFactory,
        insightsCollector = insightsCollector,
        viewEventMapper = viewEventMapper,
        viewEventWriteConfig = viewEventWriteConfig,
        heatmapIdentifierRegistry = heatmapIdentifierRegistry,
        timeseriesCollector = timeseriesCollector
    )

    @Volatile
    internal var debugListener: RumDebugListener? = null

    private val internalProxy = _RumInternalProxy(this)

    private val globalAttributes: MutableMap<String, Any> = ConcurrentHashMap()

    private val isDebugEnabled = AtomicBoolean(false)

    internal var sessionExpirationChecker = SessionExpirationChecker(
        monitor = this,
        timeProvider = sdkCore.timeProvider,
        checkIntervalMs = TimeUnit.NANOSECONDS.toMillis(RumSessionScope.DEFAULT_SESSION_INACTIVITY_NS) / 3,
        handler = handler
    )

    // region RumMonitor

    override fun getCurrentSessionId(callback: (String?) -> Unit) {
        executorService.executeSafe(
            "Get current session ID",
            sdkCore.internalLogger
        ) {
            val activeSessionId = rootScope.activeSession
                ?.getRumContext()
                ?.let {
                    val sessionId = it.sessionId
                    if (it.sessionState == RumSessionState.NOT_TRACKED ||
                        sessionId == RumContext.NULL_UUID
                    ) {
                        null
                    } else {
                        sessionId
                    }
                }
            callback(activeSessionId)
        }
    }

    override var debug: Boolean
        get() = isDebugEnabled.get()
        set(value) {
            val isEnabled = isDebugEnabled.get()
            if (value == isEnabled) return

            val rumFeatureScope = sdkCore.getFeature(Feature.RUM_FEATURE_NAME)
                ?.unwrap<RumFeature>()
            if (rumFeatureScope == null) {
                sdkCore.internalLogger.logToUser(InternalLogger.Level.WARN) { RUM_DEBUG_RUM_NOT_ENABLED_WARNING }
                return
            }

            if (value) {
                rumFeatureScope.enableDebugging(this)
            } else {
                rumFeatureScope.disableDebugging()
            }
            isDebugEnabled.set(value)
        }

    override fun startView(key: Any, name: String, attributes: Map<String, Any?>) {
        val eventTime = getEventTime(attributes)
        val viewAttributes = attributes.toMutableMap()
        val instrumentationType = viewAttributes.extractInstrumentationType()
        handleEvent(
            RumRawEvent.StartView(
                key = RumScopeKey.from(key, name),
                attributes = viewAttributes,
                eventTime = eventTime,
                instrumentationType = instrumentationType
            )
        )
    }

    override fun stopView(key: Any, attributes: Map<String, Any?>) {
        val eventTime = getEventTime(attributes)
        handleEvent(
            RumRawEvent.StopView(RumScopeKey.from(key), attributes.toMap(), eventTime)
        )
    }

    override fun addAction(type: RumActionType, name: String, attributes: Map<String, Any?>) {
        val eventTime = getEventTime(attributes)
        handleEvent(
            RumRawEvent.StartAction(
                type = type,
                name = name,
                waitForStop = false,
                attributes = attributes.toMap(),
                eventTime = eventTime
            )
        )
    }

    override fun addActionWithHeatmap(
        type: RumActionType,
        name: String,
        nativeHeatmapActionData: NativeHeatmapActionData?,
        attributes: Map<String, Any?>
    ) {
        val eventTime = getEventTime(attributes)
        handleEvent(
            RumRawEvent.StartAction(
                type = type,
                name = name,
                waitForStop = false,
                nativeHeatmapActionData = nativeHeatmapActionData,
                eventTime = eventTime,
                attributes = attributes.toMap()
            )
        )
    }

    override fun addActionWithHeatmapAttributes(
        type: RumActionType,
        name: String,
        crossPlatformHeatmapActionData: CrossPlatformHeatmapActionData,
        attributes: Map<String, Any?>
    ) {
        val eventTime = getEventTime(attributes)
        handleEvent(
            RumRawEvent.StartAction(
                type = type,
                name = name,
                waitForStop = false,
                crossPlatformHeatmapActionData = crossPlatformHeatmapActionData,
                appPackageName = appPackageName,
                eventTime = eventTime,
                attributes = attributes.toMap()
            )
        )
    }

    override fun startAction(type: RumActionType, name: String, attributes: Map<String, Any?>) {
        val eventTime = getEventTime(attributes)
        handleEvent(
            RumRawEvent.StartAction(
                type = type,
                name = name,
                waitForStop = true,
                attributes = attributes.toMap(),
                eventTime = eventTime
            )
        )
    }

    override fun stopAction(
        type: RumActionType,
        name: String,
        attributes: Map<String, Any?>
    ) {
        val eventTime = getEventTime(attributes)
        handleEvent(
            RumRawEvent.StopAction(type, name, attributes.toMap(), eventTime)
        )
    }

    override fun startResource(
        key: String,
        method: RumResourceMethod,
        url: String,
        attributes: Map<String, Any?>
    ) {
        val eventTime = getEventTime(attributes)
        handleEvent(
            RumRawEvent.StartResource(key, url, method, attributes.toMap(), eventTime)
        )
    }

    override fun stopResource(
        key: String,
        statusCode: Int?,
        size: Long?,
        kind: RumResourceKind,
        attributes: Map<String, Any?>
    ) {
        val eventTime = getEventTime(attributes)
        handleEvent(
            RumRawEvent.StopResource(
                key = key,
                statusCode = statusCode?.toLong(),
                size = size,
                kind = kind,
                cacheDelivery = ResourceCacheDelivery.fromAttributes(attributes, sdkCore.internalLogger),
                attributes = attributes - ResourceCacheDelivery.ATTRIBUTE_KEYS,
                eventTime = eventTime
            )
        )
    }

    override fun stopResourceWithError(
        key: String,
        statusCode: Int?,
        message: String,
        source: RumErrorSource,
        throwable: Throwable,
        attributes: Map<String, Any?>
    ) {
        val eventTime = getEventTime(attributes)
        handleEvent(
            RumRawEvent.StopResourceWithError(
                key,
                statusCode?.toLong(),
                message,
                source,
                throwable,
                attributes.toMap(),
                eventTime
            )
        )
    }

    override fun stopResourceWithError(
        key: String,
        statusCode: Int?,
        message: String,
        source: RumErrorSource,
        stackTrace: String,
        errorType: String?,
        attributes: Map<String, Any?>
    ) {
        val eventTime = getEventTime(attributes)
        handleEvent(
            RumRawEvent.StopResourceWithStackTrace(
                key,
                statusCode?.toLong(),
                message,
                source,
                stackTrace,
                errorType,
                attributes.toMap(),
                eventTime
            )
        )
    }

    override fun startResource(
        key: ResourceId,
        method: RumResourceMethod,
        url: String,
        attributes: Map<String, Any?>
    ) {
        val eventTime = getEventTime(attributes)
        handleEvent(
            RumRawEvent.StartResource(key, url, method, attributes.toMap(), eventTime)
        )
    }

    override fun stopResource(
        key: ResourceId,
        statusCode: Int?,
        size: Long?,
        kind: RumResourceKind,
        attributes: Map<String, Any?>
    ) {
        val eventTime = getEventTime(attributes)
        handleEvent(
            RumRawEvent.StopResource(
                key = key,
                statusCode = statusCode?.toLong(),
                size = size,
                kind = kind,
                cacheDelivery = ResourceCacheDelivery.fromAttributes(attributes, sdkCore.internalLogger),
                attributes = attributes - ResourceCacheDelivery.ATTRIBUTE_KEYS,
                eventTime = eventTime
            )
        )
    }

    override fun stopResourceWithError(
        key: ResourceId,
        statusCode: Int?,
        message: String,
        source: RumErrorSource,
        throwable: Throwable,
        attributes: Map<String, Any?>
    ) {
        val eventTime = getEventTime(attributes)
        handleEvent(
            RumRawEvent.StopResourceWithError(
                key,
                statusCode?.toLong(),
                message,
                source,
                throwable,
                attributes.toMap(),
                eventTime
            )
        )
    }

    override fun stopResourceWithError(
        key: ResourceId,
        statusCode: Int?,
        message: String,
        source: RumErrorSource,
        stackTrace: String,
        errorType: String?,
        attributes: Map<String, Any?>
    ) {
        val eventTime = getEventTime(attributes)
        handleEvent(
            RumRawEvent.StopResourceWithStackTrace(
                key,
                statusCode?.toLong(),
                message,
                source,
                stackTrace,
                errorType,
                attributes.toMap(),
                eventTime
            )
        )
    }

    override fun addError(
        message: String,
        source: RumErrorSource,
        throwable: Throwable?,
        attributes: Map<String, Any?>
    ) {
        val eventTime = getEventTime(attributes)
        val errorType = getErrorType(attributes)
        val mutableAttributes = attributes.toMutableMap()

        @Suppress("UNCHECKED_CAST")
        val threads = mutableAttributes.remove(RumAttributes.INTERNAL_ALL_THREADS) as? List<ThreadDump>
        val category = mutableAttributes.remove(RumAttributes.INTERNAL_ERROR_CATEGORY) as? ErrorEvent.Category
        handleEvent(
            RumRawEvent.AddError(
                message = message,
                source = source,
                throwable = throwable,
                stacktrace = null,
                isFatal = false,
                attributes = mutableAttributes,
                threads = threads.orEmpty(),
                eventTime = eventTime,
                type = errorType,
                category = category
            )
        )
    }

    override fun addErrorWithStacktrace(
        message: String,
        source: RumErrorSource,
        stacktrace: String?,
        attributes: Map<String, Any?>
    ) {
        val eventTime = getEventTime(attributes)
        val errorType = getErrorType(attributes)
        val errorSourceType = getErrorSourceType(attributes)
        handleEvent(
            RumRawEvent.AddError(
                message,
                source,
                null,
                stacktrace,
                false,
                attributes.toMap(),
                emptyList(),
                eventTime,
                errorType,
                errorSourceType
            )
        )
    }

    override fun addFeatureFlagEvaluation(name: String, value: Any) {
        handleEvent(
            RumRawEvent.AddFeatureFlagEvaluation(
                name,
                value,
                now()
            )
        )
    }

    override fun addFeatureFlagEvaluations(featureFlags: Map<String, Any>) {
        handleEvent(
            RumRawEvent.AddFeatureFlagEvaluations(featureFlags, now())
        )
    }

    override fun stopSession() {
        handleEvent(
            RumRawEvent.StopSession(now())
        )
    }

    @ExperimentalRumApi
    override fun reportAppFullyDisplayed() {
        handleEvent(
            RumRawEvent.AppStartTTFDEvent(now())
        )
    }

    // endregion

    // region RumMonitor/Attributes

    override fun addAttribute(key: String, value: Any?) {
        if (value == null) {
            globalAttributes.remove(key)
        } else {
            globalAttributes[key] = value
        }
    }

    override fun removeAttribute(key: String) {
        globalAttributes.remove(key)
    }

    override fun getAttributes(): Map<String, Any?> {
        return globalAttributes
    }

    override fun clearAttributes() {
        globalAttributes.clear()
    }

    // endregion

    // region AdvancedRumMonitor

    override fun sendWebViewEvent() {
        handleEvent(RumRawEvent.WebViewEvent(now()))
    }

    override fun start() {
        val processImportance = DdRumContentProvider.processImportance
        val isAppInForeground = processImportance ==
            ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
        handleEvent(
            RumRawEvent.SdkInit(isAppInForeground, now())
        )
    }

    override fun checkSessionExpiry() {
        sessionExpirationChecker.checkNow()
    }

    override fun waitForResourceTiming(key: Any) {
        handleEvent(
            RumRawEvent.WaitForResourceTiming(key, now())
        )
    }

    override fun addResourceTiming(key: Any, timing: ResourceTiming) {
        handleEvent(
            RumRawEvent.AddResourceTiming(key, timing, now())
        )
    }

    override fun addCrash(
        message: String,
        source: RumErrorSource,
        throwable: Throwable,
        threads: List<ThreadDump>
    ) {
        val now = now()
        val timeSinceAppStartNs = now.nanoTime - sdkCore.appStartTimeNs
        handleEvent(
            RumRawEvent.AddError(
                message,
                source,
                throwable,
                stacktrace = null,
                isFatal = true,
                threads = threads,
                timeSinceAppStartNs = timeSinceAppStartNs,
                eventTime = now,
                attributes = emptyMap()
            )
        )
    }

    override fun addTiming(name: String) {
        handleEvent(
            RumRawEvent.AddCustomTiming(name, now())
        )
    }

    @ExperimentalRumApi
    override fun addViewLoadingTime(overwrite: Boolean) {
        handleEvent(RumRawEvent.AddViewLoadingTime(overwrite = overwrite, now()))
    }

    override fun addViewAttributes(attributes: Map<String, Any?>) {
        handleEvent(
            RumRawEvent.AddViewAttributes(attributes, now())
        )
    }

    override fun removeViewAttributes(attributes: Collection<String>) {
        handleEvent(
            RumRawEvent.RemoveViewAttributes(attributes, now())
        )
    }

    override fun addLongTask(durationNs: Long, target: String, attributes: Map<String, Any?>) {
        handleEvent(
            RumRawEvent.AddLongTask(durationNs, target, now(), attributes.toMap())
        )
    }

    override fun eventSent(viewId: String, event: StorageEvent) {
        when (event) {
            is StorageEvent.Action -> handleEvent(
                RumRawEvent.ActionSent(
                    viewId,
                    event.frustrationCount,
                    event.type,
                    event.eventEndTimestampInNanos,
                    now()
                )
            )

            is StorageEvent.Resource -> handleEvent(
                RumRawEvent.ResourceSent(
                    viewId,
                    event.resourceId,
                    event.resourceStopTimestampInNanos,
                    now()
                )
            )

            is StorageEvent.Error -> handleEvent(
                RumRawEvent.ErrorSent(
                    viewId,
                    now(),
                    event.resourceId,
                    event.resourceStopTimestampInNanos
                )
            )

            is StorageEvent.LongTask -> handleEvent(RumRawEvent.LongTaskSent(viewId, now(), false))
            is StorageEvent.FrozenFrame -> handleEvent(RumRawEvent.LongTaskSent(viewId, now(), true))
            is StorageEvent.View -> {
                // Nothing to do
            }
        }
    }

    override fun eventDropped(viewId: String, event: StorageEvent) {
        when (event) {
            is StorageEvent.Action -> handleEvent(RumRawEvent.ActionDropped(viewId, now()))
            is StorageEvent.Resource -> handleEvent(RumRawEvent.ResourceDropped(viewId, event.resourceId, now()))
            is StorageEvent.Error -> handleEvent(RumRawEvent.ErrorDropped(viewId, now(), event.resourceId))
            is StorageEvent.LongTask -> handleEvent(RumRawEvent.LongTaskDropped(viewId, now(), false))
            is StorageEvent.FrozenFrame -> handleEvent(RumRawEvent.LongTaskDropped(viewId, now(), true))
            is StorageEvent.View -> {
                // Nothing to do
            }
        }
    }

    override fun setDebugListener(listener: RumDebugListener?) {
        debugListener = listener
    }

    override fun addSessionReplaySkippedFrame() {
        getCurrentSessionId { sessionId ->
            sessionId?.let {
                sessionEndedMetricDispatcher.onSessionReplaySkippedFrameTracked(it)
            }
        }
    }

    override fun notifyInterceptorInstantiated() {
        handleEvent(
            RumRawEvent.TelemetryEventWrapper(InternalTelemetryEvent.InterceptorInstantiated, now())
        )
    }

    override fun reportNetworkingLibraryType(type: InternalTelemetryEvent.ApiUsage.NetworkInstrumentation.LibraryType) {
        sdkCore.internalLogger.logApiUsage { InternalTelemetryEvent.ApiUsage.NetworkInstrumentation(type) }
    }

    override fun notifyResourceHeadersTrackingConfigured(
        mode: InternalTelemetryEvent.ResourceHeadersTrackingConfigured.Mode
    ) {
        handleEvent(
            RumRawEvent.TelemetryEventWrapper(InternalTelemetryEvent.ResourceHeadersTrackingConfigured(mode), now())
        )
    }

    override fun updatePerformanceMetric(metric: RumPerformanceMetric, value: Double) {
        handleEvent(RumRawEvent.UpdatePerformanceMetric(metric, value, now()))
    }

    override fun updateExternalRefreshRate(frameTimeSeconds: Double) {
        handleEvent(RumRawEvent.UpdateExternalRefreshRate(frameTimeSeconds, now()))
    }

    override fun setInternalViewAttribute(key: String, value: Any?) {
        handleEvent(RumRawEvent.SetInternalViewAttribute(key, value, now()))
    }

    override fun setSyntheticsAttribute(
        testId: String,
        resultId: String
    ) {
        handleEvent(RumRawEvent.SetSyntheticsTestAttribute(testId, resultId, now()))
    }

    override fun _getInternal(): _RumInternalProxy {
        return internalProxy
    }

    override fun sendTelemetryEvent(telemetryEvent: InternalTelemetryEvent) {
        handleEvent(RumRawEvent.TelemetryEventWrapper(telemetryEvent, now()))
    }

    override fun enableJankStatsTracking(activity: Activity) {
        sdkCore.getFeature(Feature.RUM_FEATURE_NAME)
            ?.unwrap<RumFeature>()
            ?.enableJankStatsTracking(activity)
    }

    override fun sendTTIDEvent(
        info: RumTTIDInfo
    ) {
        handleEvent(
            RumRawEvent.AppStartTTIDEvent(
                info = info,
                eventTime = now()
            )
        )
    }

    override fun sendAppStartEvent(scenario: RumStartupScenario) {
        appStartScenario = scenario
        handleEvent(
            RumRawEvent.AppStartEvent(
                scenario = scenario,
                eventTime = now()
            )
        )
    }

    override fun reportAppDisplayInitialized(timestampNs: Long) {
        val scenario = appStartScenario
        if (scenario == null) {
            sdkCore.internalLogger.log(
                InternalLogger.Level.WARN,
                InternalLogger.Target.USER,
                { REPORT_APP_DISPLAY_INITIALIZED_WITHOUT_APP_START }
            )
            return
        }
        val durationNs = timestampNs - scenario.initialTime.nanoTime
        if (durationNs < 0) {
            sdkCore.internalLogger.log(
                InternalLogger.Level.WARN,
                InternalLogger.Target.USER,
                { REPORT_APP_DISPLAY_INITIALIZED_BEFORE_APP_START }
            )
            return
        }
        sendTTIDEvent(
            RumTTIDInfo(
                scenario = scenario,
                durationNs = durationNs
            )
        )
    }

    // endregion

    // region Operations

    @OptIn(ExperimentalRumApi::class)
    @Deprecated("Use startOperation instead.", replaceWith = ReplaceWith("startOperation"))
    override fun startFeatureOperation(name: String, operationKey: String?, attributes: Map<String, Any?>) {
        startOperation(name, operationKey, OperationOptions.Empty, attributes)
    }

    @ExperimentalRumApi
    override fun startOperation(
        name: String,
        operationKey: String?,
        options: OperationOptions,
        attributes: Map<String, Any?>
    ) {
        if (!operationArgumentsValid(name, operationKey)) return

        handleEvent(
            RumRawEvent.StartOperation(
                name,
                operationKey,
                attributes.toMap(),
                eventTime = getEventTime(attributes)
            )
        )
        sdkCore.internalLogger.logToUser(InternalLogger.Level.DEBUG) {
            "Operation `$name` (operationKey `$operationKey`) started."
        }
        sdkCore.internalLogger.reportOperationApiUsage(ActionType.START)
    }

    @OptIn(ExperimentalRumApi::class)
    @Deprecated("Use succeedOperation instead.", replaceWith = ReplaceWith("succeedOperation"))
    override fun succeedFeatureOperation(name: String, operationKey: String?, attributes: Map<String, Any?>) {
        succeedOperation(name, operationKey, attributes)
    }

    @ExperimentalRumApi
    override fun succeedOperation(
        name: String,
        operationKey: String?,
        attributes: Map<String, Any?>
    ) {
        if (!operationArgumentsValid(name, operationKey)) return

        handleEvent(
            RumRawEvent.StopOperation(
                name,
                operationKey,
                attributes.toMap(),
                failureReason = null,
                eventTime = getEventTime(attributes)
            )
        )
        sdkCore.internalLogger.logToUser(InternalLogger.Level.DEBUG) {
            "Operation `$name` (operationKey `$operationKey`) successfully ended."
        }
        sdkCore.internalLogger.reportOperationApiUsage(ActionType.SUCCEED)
    }

    @OptIn(ExperimentalRumApi::class)
    @Deprecated("Use failOperation instead.", replaceWith = ReplaceWith("failOperation"))
    override fun failFeatureOperation(
        name: String,
        operationKey: String?,
        // when removing this remove @Suppress("DEPRECATION") also at the file level (for the import)
        @Suppress("DEPRECATION") failureReason: DeprecatedFailureReason,
        attributes: Map<String, Any?>
    ) {
        @Suppress("DEPRECATION")
        val newFailureReason = when (failureReason) {
            DeprecatedFailureReason.ERROR -> FailureReason.ERROR
            DeprecatedFailureReason.ABANDONED -> FailureReason.ABANDONED
            DeprecatedFailureReason.OTHER -> FailureReason.OTHER
        }
        failOperation(name, operationKey, newFailureReason, attributes)
    }

    @ExperimentalRumApi
    override fun failOperation(
        name: String,
        operationKey: String?,
        failureReason: FailureReason,
        attributes: Map<String, Any?>
    ) {
        if (!operationArgumentsValid(name, operationKey)) return

        handleEvent(
            RumRawEvent.StopOperation(
                name,
                operationKey,
                attributes.toMap(),
                failureReason = failureReason,
                eventTime = getEventTime(attributes)
            )
        )
        sdkCore.internalLogger.logToUser(InternalLogger.Level.DEBUG) {
            "Operation `$name` (operationKey `$operationKey`) unsuccessfully ended" +
                " with the following failure reason: $failureReason."
        }
        sdkCore.internalLogger.reportOperationApiUsage(ActionType.FAIL)
    }

    private fun operationArgumentsValid(name: String, operationKey: String?): Boolean {
        // Blank / empty names are rejected: the backend rejects them with
        // its own non-empty precondition before evaluating the character-set
        // regex, so drop client-side to match.
        if (name.isBlank()) {
            sdkCore.internalLogger.logToUser(InternalLogger.Level.WARN) {
                OPERATION_ERROR_INVALID_NAME.format(Locale.US, name)
            }
            return false
        }

        // Names that fail the backend's `[\w.@$-]*` character-set regex
        // trigger a warning but the event is still emitted — the backend is
        // the source of truth, so client-side drop would force a customer
        // SDK bump if the rule is ever relaxed.
        if (!name.matches(VALID_OPERATION_NAME_REGEX)) {
            sdkCore.internalLogger.logToUser(InternalLogger.Level.WARN) {
                OPERATION_ERROR_INVALID_NAME_CHARACTERS.format(Locale.US, name)
            }
        }

        // operationKey is optional: a blank value is malformed, but we warn
        // and still emit on purpose — dropping the event would lose a
        // diagnostic data point for good. (Blank `name` above stays a drop.)
        if (operationKey?.isBlank() == true) {
            sdkCore.internalLogger.logToUser(InternalLogger.Level.WARN) {
                OPERATION_ERROR_INVALID_OPERATION_KEY.format(Locale.US, operationKey)
            }
        }
        return true
    }

    // endregion

    // region Internal

    @Throws(UnsupportedOperationException::class, InterruptedException::class)
    @Suppress("UnsafeThirdPartyFunctionCall") // Used in Nightly tests only
    internal fun drainExecutorService() {
        val tasks = arrayListOf<Runnable>()
        (executorService as? ThreadPoolExecutor)
            ?.queue
            ?.drainTo(tasks)
        executorService.shutdown()
        executorService.awaitTermination(DRAIN_WAIT_SECONDS, TimeUnit.SECONDS)
        tasks.forEach {
            it.run()
        }
    }

    override fun stop() {
        synchronized(rootScope) {
            /*
             * Stops the timeseries collector on the currently active session, if any.
             *
             * Must be called from [RumFeature.onStop] **before** [GlobalRumMonitor.unregister], so that
             * the active session can stop sampling and flush buffered timeseries data while the monitor is
             * still reachable. The shared RUM scheduler executor is owned and shut down separately by
             * [RumFeature.onStop].
             *
             * Must be called **before** [RumFeature.dataWriter] is replaced with a
             * [com.datadog.android.rum.internal.storage.NoOpDataWriter]. [EventWriter.write] captures the
             * writer eagerly at call time, so the final flush issued inside [stop] will reach the real
             * writer only if this ordering is maintained. Note: the flush is best-effort — if the core SDK
             * de-initializes and shuts down its context executor before the async write task fires, the
             * write is silently skipped regardless.
             */
            // TODO RUM-18821 Stop the active RUM session when the SDK is stopped
            rootScope.activeSession?.stopTimeseries()

            // Under the same lock as onEventHandled(), so no expiry check can be posted after this one.
            sessionExpirationChecker.onSdkStopped()
        }
    }

    internal fun handleEvent(event: RumRawEvent) {
        if (event is RumRawEvent.AddError && event.isFatal) {
            val featureContexts = if (event.throwable.isOrIsCausedByOutOfMemoryError()) {
                setOf(Feature.SESSION_REPLAY_FEATURE_NAME, Feature.PROFILING_FEATURE_NAME)
            } else {
                setOf(Feature.SESSION_REPLAY_FEATURE_NAME)
            }
            val handled = sdkCore.getFeature(Feature.RUM_FEATURE_NAME)
                ?.withWriteContextSync(withFeatureContexts = featureContexts) { datadogContext, eventWriteScope ->
                    synchronized(rootScope) {
                        @Suppress("ThreadSafety") // Crash handling, can't delegate to another thread
                        rootScope.handleEvent(event, datadogContext, eventWriteScope, writer)
                        val rumContext = currentRumContext()
                        sdkCore.updateFeatureContext(Feature.RUM_FEATURE_NAME, useContextThread = false) {
                            it.setRumContext(rumContext)
                        }
                    }
                }
            if (handled != true) {
                sdkCore.internalLogger.log(
                    InternalLogger.Level.WARN,
                    InternalLogger.Target.USER,
                    { CANNOT_WRITE_CRASH_WRITE_CONTEXT_IS_NOT_AVAILABLE }
                )
            }
        } else if (event is RumRawEvent.TelemetryEventWrapper) {
            telemetryEventHandler.handleEvent(event, writer)
        } else {
            sdkCore.getFeature(Feature.RUM_FEATURE_NAME)
                ?.withWriteContext(
                    withFeatureContexts = setOf(
                        Feature.SESSION_REPLAY_FEATURE_NAME,
                        Feature.PROFILING_FEATURE_NAME,
                        Feature.TRACING_FEATURE_NAME
                    )
                ) { datadogContext, writeScope ->
                    // avoid trowing a RejectedExecutionException
                    if (!executorService.isShutdown) {
                        // we are already on the context thread, which is single and shared between the features, but we
                        // need still to delegate processing to the RUM-specific thread since it supports
                        // backpressure handling
                        val future = executorService.submitSafe(
                            "Rum event handling",
                            sdkCore.internalLogger,
                            NamedCallable("${event::class.simpleName}") {
                                synchronized(rootScope) {
                                    handleEventWithMethodCallPerf(event, datadogContext, writeScope)
                                    notifyDebugListenerWithState()
                                    val context = currentRumContext()
                                    updateCachedViewUrl(context)
                                    sessionExpirationChecker.onEventHandled(context?.sessionState)
                                    context
                                }
                            }
                        ) ?: return@withWriteContext
                        val rumContext = future.getSafe("Rum get context", sdkCore.internalLogger)
                        // the task was dropped under backpressure and never ran, keep the last known context
                        if (future.isCancelled) return@withWriteContext
                        // we are on the context thread already, so useContextThread=false
                        sdkCore.updateFeatureContext(Feature.RUM_FEATURE_NAME, useContextThread = false) {
                            it.setRumContext(rumContext)
                        }
                    }
                }
        }
    }

    @WorkerThread
    private fun handleEventWithMethodCallPerf(
        event: RumRawEvent,
        datadogContext: DatadogContext,
        writeScope: EventWriteScope
    ) {
        sdkCore.internalLogger.measureMethodCallPerf(
            javaClass,
            "RUM event - ${event::class.simpleName ?: "Unknown"}",
            MethodCallSamplingRate.RARE.rate
        ) {
            rootScope.handleEvent(event, datadogContext, writeScope, writer)
        }
    }

    /**
     * Wait for any pending events. This is mostly for integration tests to ensure that the
     * RUM context is in the correct state before proceeding.
     */
    @Suppress("UnusedPrivateFunction", "unused")
    private fun waitForPendingEvents() {
        if (!executorService.isShutdown) {
            @Suppress("UnsafeThirdPartyFunctionCall") // 1 cannot be negative
            val latch = CountDownLatch(1)
            executorService.executeSafe("pending event waiting", sdkCore.internalLogger) {
                latch.countDown()
            }
            try {
                latch.await(1, TimeUnit.SECONDS)
            } catch (_: InterruptedException) {
                sdkCore.internalLogger.log(
                    InternalLogger.Level.WARN,
                    InternalLogger.Target.MAINTAINER,
                    { "Waiting for pending RUM events was interrupted" }
                )
            }
        }
    }

    override fun getCurrentViewUrl(): String? = cachedViewUrl

    private fun updateCachedViewUrl(context: RumContext?) {
        val newUrl = context?.viewUrl
        if (cachedViewUrl != newUrl) cachedViewUrl = newUrl
    }

    private fun currentRumContext(): RumContext? {
        val activeSession = rootScope.activeSession ?: return null
        val context = activeSession.activeView?.getRumContext()
            ?: activeSession.getRumContext()
        return if (context.sessionId == RumContext.NULL_UUID) null else context
    }

    internal fun notifyDebugListenerWithState() {
        debugListener?.let {
            val sessionScope = rootScope.activeSession
            val viewManagerScope = sessionScope?.childScope
            if (viewManagerScope != null) {
                it.onReceiveRumActiveViews(
                    viewManagerScope.childrenScopes
                        .filter { viewScope -> viewScope.isActive() }
                        .mapNotNull { viewScope -> viewScope.getRumContext().viewName }
                )
            }
        }
    }

    private fun getEventTime(attributes: Map<String, Any?>): Time =
        (attributes[RumAttributes.INTERNAL_TIMESTAMP] as? Long)
            ?.let { Time.fromTimestampMillis(it, sdkCore.timeProvider) }
            ?: now()

    private fun now(): Time = Time.now(sdkCore.timeProvider)

    private fun MutableMap<String, Any?>.extractInstrumentationType(): ViewScopeInstrumentationType? {
        val crossPlatformType = remove(RumAttributes.INTERNAL_INSTRUMENTATION_TYPE) as? String
        val nativeType = remove(LocalAttribute.Key.VIEW_SCOPE_INSTRUMENTATION_TYPE.toString())
            as? ViewScopeInstrumentationType
        return if (crossPlatformType.isNullOrBlank()) {
            nativeType
        } else {
            ViewScopeInstrumentationType.Custom.create(crossPlatformType)
        }
    }

    private fun getErrorType(attributes: Map<String, Any?>): String? {
        return attributes[RumAttributes.INTERNAL_ERROR_TYPE] as? String
    }

    private fun getErrorSourceType(attributes: Map<String, Any?>): RumErrorSourceType {
        val sourceType = attributes[RumAttributes.INTERNAL_ERROR_SOURCE_TYPE] as? String

        return when (sourceType?.lowercase(Locale.US)) {
            "android" -> RumErrorSourceType.ANDROID
            "react-native" -> RumErrorSourceType.REACT_NATIVE
            "browser" -> RumErrorSourceType.BROWSER
            "flutter" -> RumErrorSourceType.FLUTTER
            "ndk" -> RumErrorSourceType.NDK
            "ndk+il2cpp" -> RumErrorSourceType.NDK_IL2CPP
            "maui" -> RumErrorSourceType.MAUI
            "unreal" -> RumErrorSourceType.UNREAL
            else -> RumErrorSourceType.ANDROID
        }
    }

    // endregion

    companion object {

        // should be aligned with CoreFeature#DRAIN_WAIT_SECONDS, but not a requirement
        internal const val DRAIN_WAIT_SECONDS = 10L

        internal const val RUM_DEBUG_RUM_NOT_ENABLED_WARNING =
            "Cannot switch RUM debugging, because RUM feature is not enabled."

        internal const val CANNOT_WRITE_CRASH_WRITE_CONTEXT_IS_NOT_AVAILABLE =
            "Cannot write JVM crash, because write context is not available."

        internal const val REPORT_APP_DISPLAY_INITIALIZED_WITHOUT_APP_START =
            "The app display was reported before an app start was detected, ignoring it."

        internal const val REPORT_APP_DISPLAY_INITIALIZED_BEFORE_APP_START =
            "The app display was reported with a time before the app start, ignoring it."

        internal const val OPERATION_ERROR_INVALID_NAME =
            "Operation name cannot be an empty or blank string but was \"%s\". Vital event won't be sent."

        internal const val OPERATION_ERROR_INVALID_NAME_CHARACTERS =
            "Operation name \"%s\" does not match the backend-accepted " +
                "pattern [\\w.@$-]* (letters, digits, _ . @ $ -). The vital event " +
                "will still be sent and may be rejected by the backend."

        internal const val OPERATION_ERROR_INVALID_OPERATION_KEY =
            "Operation key cannot be an empty or blank string but was \"%s\". " +
                "The vital event will still be sent."

        /**
         * Mirrors the backend's server-side `vital.name` validation regex
         * `[\w.@$-]*`. Names that do not match generate a developer warning
         * but the event is still emitted — the backend is the single source
         * of truth, so client-side drop would force a customer SDK bump if
         * the policy is ever relaxed. `operationKey` is a separate parameter
         * with its own validation.
         *
         * `\w` in `java.util.regex.Pattern` is ASCII-only (`[A-Za-z0-9_]`)
         * unless `UNICODE_CHARACTER_CLASS` is set, which is what the backend
         * regex assumes.
         */
        internal val VALID_OPERATION_NAME_REGEX = Regex("^[\\w.@$-]*$")

        private fun InternalLogger.reportOperationApiUsage(actionType: ActionType) = logApiUsage {
            InternalTelemetryEvent.ApiUsage.AddOperationStepVital(actionType)
        }
    }
}
