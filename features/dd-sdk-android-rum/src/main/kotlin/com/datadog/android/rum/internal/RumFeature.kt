/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.rum.internal

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.AnyThread
import androidx.annotation.GuardedBy
import androidx.annotation.MainThread
import androidx.annotation.RequiresApi
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureContextUpdateReceiver
import com.datadog.android.api.feature.FeatureEventReceiver
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.api.feature.StorageBackedFeature
import com.datadog.android.api.logToUser
import com.datadog.android.api.net.RequestFactory
import com.datadog.android.api.storage.DataWriter
import com.datadog.android.api.storage.FeatureStorageConfiguration
import com.datadog.android.api.storage.NoOpDataWriter
import com.datadog.android.core.InternalSdkCore
import com.datadog.android.core.feature.event.JvmCrash
import com.datadog.android.core.feature.event.ThreadDump
import com.datadog.android.core.internal.utils.executeSafe
import com.datadog.android.core.internal.utils.scheduleSafe
import com.datadog.android.event.EventMapper
import com.datadog.android.event.NoOpEventMapper
import com.datadog.android.heatmaps.HeatmapIdentifierRegistryProvider
import com.datadog.android.internal.flags.RumFlagEvaluationMessage
import com.datadog.android.internal.heatmaps.HeatmapIdentifierRegistry
import com.datadog.android.internal.lifecycle.ProcessLifecycleMonitor
import com.datadog.android.internal.profiling.ProfilingAnrDetectedEvent
import com.datadog.android.internal.profiling.ProfilingThreadDump
import com.datadog.android.internal.system.BuildSdkVersionProvider
import com.datadog.android.internal.telemetry.InternalTelemetryEvent
import com.datadog.android.internal.thread.isMainThread
import com.datadog.android.internal.utils.asString
import com.datadog.android.internal.utils.getSystemServiceAs
import com.datadog.android.internal.utils.loggableStackTrace
import com.datadog.android.rum.DdRumContentProvider
import com.datadog.android.rum.GlobalRumMonitor
import com.datadog.android.rum.RumAttributes
import com.datadog.android.rum.RumErrorSource
import com.datadog.android.rum.RumSessionListener
import com.datadog.android.rum.RumSessionType
import com.datadog.android.rum.configuration.SlowFramesConfiguration
import com.datadog.android.rum.configuration.ViewEventWriteConfig
import com.datadog.android.rum.configuration.VitalsUpdateFrequency
import com.datadog.android.rum.event.ViewEventMapper
import com.datadog.android.rum.internal.anr.ANRDetectorRunnable
import com.datadog.android.rum.internal.anr.ANRException
import com.datadog.android.rum.internal.debug.UiRumDebugListener
import com.datadog.android.rum.internal.domain.InfoProvider
import com.datadog.android.rum.internal.domain.RumDataWriter
import com.datadog.android.rum.internal.domain.Time
import com.datadog.android.rum.internal.domain.accessibility.AccessibilityInfo
import com.datadog.android.rum.internal.domain.accessibility.DefaultAccessibilityReader
import com.datadog.android.rum.internal.domain.accessibility.NoOpAccessibilityReader
import com.datadog.android.rum.internal.domain.battery.BatteryInfo
import com.datadog.android.rum.internal.domain.battery.DefaultBatteryInfoProvider
import com.datadog.android.rum.internal.domain.battery.NoOpBatteryInfoProvider
import com.datadog.android.rum.internal.domain.display.DefaultDisplayInfoProvider
import com.datadog.android.rum.internal.domain.display.DisplayInfo
import com.datadog.android.rum.internal.domain.display.NoOpDisplayInfoProvider
import com.datadog.android.rum.internal.domain.event.RumEventMapper
import com.datadog.android.rum.internal.domain.event.RumEventMetaDeserializer
import com.datadog.android.rum.internal.domain.event.RumEventMetaSerializer
import com.datadog.android.rum.internal.domain.event.RumEventSerializer
import com.datadog.android.rum.internal.domain.event.RumViewEventFilter
import com.datadog.android.rum.internal.instrumentation.MainLooperLongTaskStrategy
import com.datadog.android.rum.internal.instrumentation.UserActionTrackingStrategyApi29
import com.datadog.android.rum.internal.instrumentation.UserActionTrackingStrategyLegacy
import com.datadog.android.rum.internal.instrumentation.gestures.DatadogGesturesTracker
import com.datadog.android.rum.internal.instrumentation.insights.InsightsCollector
import com.datadog.android.rum.internal.instrumentation.insights.NoOpInsightsCollector
import com.datadog.android.rum.internal.memory.MemoryOverBudgetMonitor
import com.datadog.android.rum.internal.memory.NoOpMemoryOverBudgetMonitor
import com.datadog.android.rum.internal.memory.RumMemoryOverBudgetMonitor
import com.datadog.android.rum.internal.metric.slowframes.DefaultSlowFramesListener
import com.datadog.android.rum.internal.metric.slowframes.DefaultUISlownessMetricDispatcher
import com.datadog.android.rum.internal.metric.slowframes.SlowFramesListener
import com.datadog.android.rum.internal.monitor.AdvancedRumMonitor
import com.datadog.android.rum.internal.monitor.DatadogRumMonitor
import com.datadog.android.rum.internal.net.RumRequestFactory
import com.datadog.android.rum.internal.startup.DefaultAppStartupActivityPredicate
import com.datadog.android.rum.internal.startup.PreLaunchRumAppStartupDetector
import com.datadog.android.rum.internal.startup.RumAppStartupDetector
import com.datadog.android.rum.internal.startup.RumAppStartupDetectorImpl
import com.datadog.android.rum.internal.startup.RumFirstDrawTimeReporterImpl
import com.datadog.android.rum.internal.startup.RumStartupScenario
import com.datadog.android.rum.internal.startup.RumTTIDInfo
import com.datadog.android.rum.internal.thread.NoOpScheduledExecutorService
import com.datadog.android.rum.internal.timeseries.CollectedTimeseriesSessionRegistry
import com.datadog.android.rum.internal.timeseries.NoOpTimeseriesCollector
import com.datadog.android.rum.internal.timeseries.PipelineFactory
import com.datadog.android.rum.internal.timeseries.TimeseriesCollector
import com.datadog.android.rum.internal.timeseries.collector.DefaultTimeseriesCollector
import com.datadog.android.rum.internal.tracking.JetpackViewAttributesProvider
import com.datadog.android.rum.internal.tracking.NoOpInteractionPredicate
import com.datadog.android.rum.internal.tracking.NoOpUserActionTrackingStrategy
import com.datadog.android.rum.internal.tracking.UserActionTrackingStrategy
import com.datadog.android.rum.internal.utils.window.RumWindowCallbacksRegistryImpl
import com.datadog.android.rum.internal.vitals.AggregatingVitalMonitor
import com.datadog.android.rum.internal.vitals.CPUVitalReader
import com.datadog.android.rum.internal.vitals.CpuStatReader
import com.datadog.android.rum.internal.vitals.FPSVitalListener
import com.datadog.android.rum.internal.vitals.FrameStateListener
import com.datadog.android.rum.internal.vitals.FrameStatesAggregator
import com.datadog.android.rum.internal.vitals.MemoryVitalReader
import com.datadog.android.rum.internal.vitals.NoOpVitalMonitor
import com.datadog.android.rum.internal.vitals.ProcStatusReader
import com.datadog.android.rum.internal.vitals.VitalMonitor
import com.datadog.android.rum.internal.vitals.VitalObserver
import com.datadog.android.rum.internal.vitals.VitalReader
import com.datadog.android.rum.internal.vitals.VitalReaderRunnable
import com.datadog.android.rum.metric.interactiontonextview.LastInteractionIdentifier
import com.datadog.android.rum.metric.interactiontonextview.NoOpLastInteractionIdentifier
import com.datadog.android.rum.metric.interactiontonextview.TimeBasedInteractionIdentifier
import com.datadog.android.rum.metric.networksettled.InitialResourceIdentifier
import com.datadog.android.rum.metric.networksettled.NoOpInitialResourceIdentifier
import com.datadog.android.rum.metric.networksettled.TimeBasedInitialResourceIdentifier
import com.datadog.android.rum.model.ActionEvent
import com.datadog.android.rum.model.ErrorEvent
import com.datadog.android.rum.model.LongTaskEvent
import com.datadog.android.rum.model.ResourceEvent
import com.datadog.android.rum.model.VitalAppLaunchEvent
import com.datadog.android.rum.model.VitalOperationStepEvent
import com.datadog.android.rum.startup.AppStartupActivityPredicate
import com.datadog.android.rum.timeseries.TimeseriesConfiguration
import com.datadog.android.rum.tracking.ActionTrackingStrategy
import com.datadog.android.rum.tracking.ActivityViewTrackingStrategy
import com.datadog.android.rum.tracking.InteractionPredicate
import com.datadog.android.rum.tracking.NoOpActionTrackingStrategy
import com.datadog.android.rum.tracking.NoOpTrackingStrategy
import com.datadog.android.rum.tracking.NoOpViewTrackingStrategy
import com.datadog.android.rum.tracking.TrackingStrategy
import com.datadog.android.rum.tracking.ViewAttributesProvider
import com.datadog.android.rum.tracking.ViewTrackingStrategy
import com.datadog.android.telemetry.model.TelemetryConfigurationEvent
import java.lang.ref.WeakReference
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * RUM feature class, which needs to be registered with Datadog SDK instance.
 */
@Suppress("TooManyFunctions", "LargeClass")
internal class RumFeature(
    private val sdkCore: FeatureSdkCore,
    internal val applicationId: String,
    internal val configuration: Configuration,
    lateCrashReporterFactory: (InternalSdkCore) -> LateCrashReporter = {
        DatadogLateCrashReporter(it)
    },
    private val buildSdkVersionProvider: BuildSdkVersionProvider = BuildSdkVersionProvider.DEFAULT,
    private val handler: Handler = Handler(Looper.getMainLooper())
) : StorageBackedFeature, FeatureEventReceiver, HeatmapIdentifierRegistryProvider {

    internal var dataWriter: DataWriter<Any> = NoOpDataWriter()
    internal val initialized = AtomicBoolean(false)

    internal var sampleRate: Float = 0f
    internal var telemetrySampleRate: Float = 0f
    internal var telemetryConfigurationSampleRate: Float = 0f
    internal var backgroundEventTracking: Boolean = false
    internal var trackFrustrations: Boolean = false

    internal var viewTrackingStrategy: ViewTrackingStrategy = NoOpViewTrackingStrategy()

    // Set by initRumAppStartupDetector() when the pre-launch module supplied the detector, in
    // which case attachPreLaunchRumAppStartupDetector() takes over from Rum.enable() instead of
    // this feature owning a detector of its own.
    internal var usePreLaunchDetector: Boolean = false
    internal var actionTrackingStrategy: UserActionTrackingStrategy =
        NoOpUserActionTrackingStrategy()
    internal var longTaskTrackingStrategy: TrackingStrategy = NoOpTrackingStrategy()

    internal var cpuVitalMonitor: VitalMonitor = NoOpVitalMonitor()
    internal var memoryVitalMonitor: VitalMonitor = NoOpVitalMonitor()
    internal var frameRateVitalMonitor: VitalMonitor = NoOpVitalMonitor()

    private val debugListenerLock = Any()

    @GuardedBy("debugListenerLock")
    internal var debugActivityLifecycleListener: UiRumDebugListener? = null
    internal var frameStatesAggregator: Application.ActivityLifecycleCallbacks? = null
    internal var processLifecycleMonitor: ProcessLifecycleMonitor? = null
    internal var sessionListener: RumSessionListener = NoOpRumSessionListener()

    internal var schedulerExecutorService: ScheduledExecutorService = NoOpScheduledExecutorService()
    private var anrDetectorExecutorService: ExecutorService? = null
    internal var anrDetectorRunnable: ANRDetectorRunnable? = null
    internal var memoryOverBudgetMonitor: MemoryOverBudgetMonitor = NoOpMemoryOverBudgetMonitor()
    internal lateinit var appContext: Context
    internal var initialResourceIdentifier: InitialResourceIdentifier = NoOpInitialResourceIdentifier()
    internal var lastInteractionIdentifier: LastInteractionIdentifier? = NoOpLastInteractionIdentifier()
    internal var slowFramesListener: SlowFramesListener? = null
    internal var accessibilityReader: InfoProvider<AccessibilityInfo> = NoOpAccessibilityReader()
    internal var batteryInfoProvider: InfoProvider<BatteryInfo> = NoOpBatteryInfoProvider()
    internal var displayInfoProvider: InfoProvider<DisplayInfo> = NoOpDisplayInfoProvider()
    internal val rumContextUpdateReceivers = mutableSetOf<FeatureContextUpdateReceiver>()
    internal var insightsCollector: InsightsCollector = NoOpInsightsCollector()
    override val heatmapIdentifierRegistry: HeatmapIdentifierRegistry = HeatmapIdentifierRegistry.create()
    internal var timeseriesCollector: TimeseriesCollector = NoOpTimeseriesCollector()

    private val lateCrashEventHandler by lazy { lateCrashReporterFactory(sdkCore as InternalSdkCore) }
    internal var rumAppStartupDetector: RumAppStartupDetector? = null

    // The listener this feature handed to the process-scoped PreLaunchRumAppStartupDetector, kept
    // so onStop() can detach exactly this one and leave any other SDK core's listener attached.
    internal var preLaunchRumAppStartupListener: RumAppStartupDetector.Listener? = null

    // region Feature

    override val name: String = Feature.RUM_FEATURE_NAME

    @Suppress("LongMethod")
    override fun onInitialize(appContext: Context) {
        this.appContext = appContext

        if (configuration.collectAccessibility) {
            accessibilityReader = DefaultAccessibilityReader(
                internalLogger = sdkCore.internalLogger,
                applicationContext = appContext,
                timeProvider = sdkCore.timeProvider
            )
        }

        initialResourceIdentifier = configuration.initialResourceIdentifier
        lastInteractionIdentifier = configuration.lastInteractionIdentifier
        insightsCollector = configuration.insightsCollector
        insightsCollector.bindSdkCore(sdkCore)

        dataWriter = createDataWriter(
            configuration,
            sdkCore as InternalSdkCore
        )

        sampleRate = if (sdkCore.isDeveloperModeEnabled) {
            sdkCore.internalLogger.log(
                InternalLogger.Level.INFO,
                InternalLogger.Target.USER,
                { DEVELOPER_MODE_SAMPLE_RATE_CHANGED_MESSAGE }
            )
            ALL_IN_SAMPLE_RATE
        } else {
            configuration.sampleRate
        }
        telemetrySampleRate = configuration.telemetrySampleRate
        telemetryConfigurationSampleRate = configuration.telemetryConfigurationSampleRate
        backgroundEventTracking = configuration.backgroundEventTracking
        trackFrustrations = configuration.trackFrustrations
        batteryInfoProvider = DefaultBatteryInfoProvider(
            applicationContext = appContext,
            timeProvider = sdkCore.timeProvider,
            internalLogger = sdkCore.internalLogger
        )
        displayInfoProvider = DefaultDisplayInfoProvider(
            applicationContext = appContext,
            internalLogger = sdkCore.internalLogger
        )

        configuration.viewTrackingStrategy?.let { viewTrackingStrategy = it }
        actionTrackingStrategy = if (configuration.userActionTracking) {
            provideUserTrackingStrategy(
                configuration.touchTargetExtraAttributesProviders.toTypedArray(),
                configuration.interactionPredicate,
                composeActionTrackingStrategy = configuration.composeActionTrackingStrategy,
                buildSdkVersionProvider,
                sdkCore.internalLogger
            )
        } else {
            NoOpUserActionTrackingStrategy()
        }
        configuration.longTaskTrackingStrategy?.let { longTaskTrackingStrategy = it }

        val frequency = configuration.vitalsMonitorUpdateFrequency
        val vitalsUpdatesRequired = frequency != VitalsUpdateFrequency.NEVER

        // The scheduler executor backs the CPU/memory vital monitors, timeseries sampling,
        // and memory over-budget callbacks.
        if (isSchedulerExecutorRequired(vitalsUpdatesRequired)) {
            initializeSchedulerExecutorService()
        }

        if (vitalsUpdatesRequired) {
            // CPU/memory monitors schedule on the scheduler executor, so they are only set up when vitals
            // are enabled (the executor is ensured above by isSchedulerExecutorRequired).
            initializeCpuVitalMonitor(frequency)
            initializeMemoryVitalMonitor(frequency)
        }

        val fpsVitalMonitor = initializeFPSVitalMonitor(frequency)
        val slowFrameListener = initializeSlowFrameListener(configuration.slowFramesConfiguration)
        if (fpsVitalMonitor != null || slowFrameListener != null) {
            // The aggregator feeds two Choreographer-based listeners (no executor needed): the
            // FPS frame-rate vital - gated on the vitals frequency, hence vitalsUpdatesRequired - and
            // the slow-frames listener, gated on its own config.
            (appContext as? Application)?.initializeFrameStatesAggregator(
                listOfNotNull(slowFrameListener, fpsVitalMonitor)
            )
        }

        if (configuration.trackNonFatalAnrs) {
            initializeANRDetector()
        }

        initializeMemoryOverBudgetMonitor(appContext)

        registerTrackingStrategies(appContext)

        sessionListener = configuration.sessionListener

        configuration.timeseriesConfiguration?.let {
            if (appContext is Application) {
                initializeTimeseriesCollection(it)
            } else {
                sdkCore.internalLogger.logToUser(InternalLogger.Level.WARN) {
                    "Rum feature should have been initialized with android.app.Application context, " +
                        "but ${appContext.javaClass.name} is given"
                }
            }
        }

        (appContext as? Application)?.registerProcessLifecycleMonitor()

        initRumAppStartupDetector()

        sdkCore.setEventReceiver(name, this)

        initialized.set(true)
    }

    private fun isSchedulerExecutorRequired(vitalsUpdatesRequired: Boolean): Boolean {
        return vitalsUpdatesRequired ||
            configuration.timeseriesConfiguration != null ||
            buildSdkVersionProvider.isAtLeastCinnamonBun2
    }

    private fun initializeMemoryOverBudgetMonitor(appContext: Context) {
        if (buildSdkVersionProvider.isAtLeastCinnamonBun2) {
            memoryOverBudgetMonitor = RumMemoryOverBudgetMonitor(
                sdkCore = sdkCore,
                callbackLooper = handler.looper,
                executorService = schedulerExecutorService
            )
            memoryOverBudgetMonitor.register(appContext)
        }
    }

    private fun initializeTimeseriesCollection(timeseriesConfiguration: TimeseriesConfiguration) {
        val sessionRegistry = CollectedTimeseriesSessionRegistry()

        val pipelinesFactory = PipelineFactory(
            sdkCore = sdkCore,
            dataWriter = dataWriter,
            insightsCollector = insightsCollector,
            configuration = timeseriesConfiguration,
            batteryInfoProvider = batteryInfoProvider,
            displayInfoProvider = displayInfoProvider,
            sessionRegistry = sessionRegistry
        )

        timeseriesCollector = DefaultTimeseriesCollector(
            sdkCore = sdkCore,
            sessionRegistry = sessionRegistry,
            pipelinesFactory = pipelinesFactory,
            scheduledExecutorService = schedulerExecutorService,
            viewTransitionDelayMs = timeseriesConfiguration.viewTransitionDelayMs
        )
    }

    private fun Application.registerProcessLifecycleMonitor() {
        processLifecycleMonitor = ProcessLifecycleMonitor(
            object : ProcessLifecycleMonitor.Callback {
                @MainThread
                override fun onStarted() {
                    (GlobalRumMonitor.get(sdkCore) as? AdvancedRumMonitor)?.checkSessionExpiry()
                    timeseriesCollector.onUiVisible()
                }

                @MainThread
                override fun onStopped() = timeseriesCollector.onUiHidden()

                override fun onResumed() = Unit
                override fun onPaused() = Unit
            }
        ).also { registerActivityLifecycleCallbacks(it) }
    }

    private fun Application.initializeFrameStatesAggregator(listeners: List<FrameStateListener>) {
        frameStatesAggregator = FrameStatesAggregator(listeners, sdkCore.internalLogger)
        registerActivityLifecycleCallbacks(frameStatesAggregator)
    }

    private fun initializeSlowFrameListener(slowFramesConfiguration: SlowFramesConfiguration?): FrameStateListener? {
        slowFramesListener = if (slowFramesConfiguration != null && !configuration.disableJankStats) {
            sdkCore.internalLogger.log(
                InternalLogger.Level.INFO,
                InternalLogger.Target.USER,
                { SLOW_FRAMES_MONITORING_ENABLED_MESSAGE }
            )
            DefaultSlowFramesListener(
                configuration = slowFramesConfiguration,
                metricDispatcher = DefaultUISlownessMetricDispatcher(
                    slowFramesConfiguration,
                    sdkCore.internalLogger
                ),
                insightsCollector = insightsCollector
            )
        } else {
            sdkCore.internalLogger.log(
                InternalLogger.Level.INFO,
                InternalLogger.Target.USER,
                { SLOW_FRAMES_MONITORING_DISABLED_MESSAGE }
            )
            null
        }

        return slowFramesListener
    }

    override val requestFactory: RequestFactory by lazy {
        RumRequestFactory(
            customEndpointUrl = configuration.customEndpointUrl,
            viewEventFilter = RumViewEventFilter(
                eventMetaDeserializer = RumEventMetaDeserializer(sdkCore.internalLogger)
            ),
            internalLogger = sdkCore.internalLogger
        )
    }

    override val storageConfiguration: FeatureStorageConfiguration = FeatureStorageConfiguration.DEFAULT.copy(
        oldBatchThreshold = RUM_TTL_24H
    )

    override fun onStop() {
        sdkCore.removeEventReceiver(name)

        rumContextUpdateReceivers.forEach {
            sdkCore.removeContextUpdateReceiver(it)
        }
        rumContextUpdateReceivers.clear()
        insightsCollector.unbindSdkCore(sdkCore)

        memoryOverBudgetMonitor.unregister()
        memoryOverBudgetMonitor = NoOpMemoryOverBudgetMonitor()

        unregisterTrackingStrategies(appContext)

        timeseriesCollector = NoOpTimeseriesCollector()
        processLifecycleMonitor?.let {
            (appContext as? Application)?.unregisterActivityLifecycleCallbacks(it)
        }
        processLifecycleMonitor = null
        disableDebugging()
        (GlobalRumMonitor.get(sdkCore) as? AdvancedRumMonitor)?.stop()

        dataWriter = NoOpDataWriter()

        viewTrackingStrategy = NoOpViewTrackingStrategy()
        actionTrackingStrategy = NoOpUserActionTrackingStrategy()
        longTaskTrackingStrategy = NoOpTrackingStrategy()

        cpuVitalMonitor = NoOpVitalMonitor()
        memoryVitalMonitor = NoOpVitalMonitor()
        frameRateVitalMonitor = NoOpVitalMonitor()

        schedulerExecutorService.shutdownNow()
        anrDetectorExecutorService?.shutdownNow()
        anrDetectorRunnable?.stop()
        schedulerExecutorService = NoOpScheduledExecutorService()
        sessionListener = NoOpRumSessionListener()

        cleanupInfoProviders()

        val detector = rumAppStartupDetector
        if (isMainThread()) {
            @Suppress("ThreadSafety") // just verified we are on the main thread
            tearDownRumAppStartupDetection(detector)
        } else {
            handler.post {
                @Suppress("ThreadSafety") // handler posts to the main looper
                tearDownRumAppStartupDetection(detector)
            }
        }

        rumAppStartupDetector = null

        GlobalRumMonitor.unregister(sdkCore)
        initialized.set(false)
    }

    // endregion

    private fun cleanupInfoProviders() {
        if (configuration.collectAccessibility) {
            accessibilityReader.cleanup()
            accessibilityReader = NoOpAccessibilityReader()
        }

        batteryInfoProvider.cleanup()
        batteryInfoProvider = NoOpBatteryInfoProvider()
        displayInfoProvider.cleanup()
        displayInfoProvider = NoOpDisplayInfoProvider()
    }

    private fun createDataWriter(
        configuration: Configuration,
        sdkCore: InternalSdkCore
    ): DataWriter<Any> {
        return RumDataWriter(
            eventMapper = RumEventMapper(
                viewEventMapper = configuration.viewEventMapper,
                errorEventMapper = configuration.errorEventMapper,
                resourceEventMapper = configuration.resourceEventMapper,
                actionEventMapper = configuration.actionEventMapper,
                longTaskEventMapper = configuration.longTaskEventMapper,
                vitalOperationStepEventMapper = configuration.vitalOperationStepEventMapper,
                vitalAppLaunchEventMapper = configuration.vitalAppLaunchEventMapper,
                telemetryConfigurationMapper = configuration.telemetryConfigurationMapper,
                internalLogger = sdkCore.internalLogger
            ),
            eventSerializer = RumEventSerializer(sdkCore.internalLogger),
            eventMetaSerializer = RumEventMetaSerializer(),
            sdkCore = sdkCore
        )
    }

    // region FeatureEventReceiver

    override fun onReceive(event: Any) {
        when (event) {
            is Map<*, *> -> handleMapLikeEvent(event)
            is JvmCrash.Rum -> addJvmCrash(event)
            is InternalTelemetryEvent -> handleTelemetryEvent(event)
            is RumFlagEvaluationMessage -> handleFlagEvaluationEvent(event)
            is ProfilingAnrDetectedEvent -> handleProfilingAnrDetectedEvent(event)
            else -> {
                sdkCore.internalLogger.log(
                    InternalLogger.Level.WARN,
                    InternalLogger.Target.USER,
                    { UNSUPPORTED_EVENT_TYPE.format(Locale.US, event::class.java.canonicalName) }
                )
            }
        }
    }

    // endregion

    // region Internal
    private fun handleFlagEvaluationEvent(event: RumFlagEvaluationMessage) {
        (GlobalRumMonitor.get(sdkCore) as? AdvancedRumMonitor)?.addFeatureFlagEvaluation(
            name = event.flagKey,
            value = event.value
        )
    }

    private fun handleProfilingAnrDetectedEvent(event: ProfilingAnrDetectedEvent) {
        val anrException = ANRException(event.anrThreadStack.toTypedArray())
        val mainThreadDump = ThreadDump(
            name = event.anrThreadName,
            state = event.anrThreadState.asString(),
            stack = anrException.loggableStackTrace(),
            crashed = false
        )
        val allThreads = listOf(mainThreadDump) + event.allThreads.map { it.toThreadDump() }
        GlobalRumMonitor.get(sdkCore).addError(
            ANRDetectorRunnable.ANR_MESSAGE,
            RumErrorSource.SOURCE,
            anrException,
            mapOf(
                RumAttributes.INTERNAL_TIMESTAMP to event.detectedAtMs,
                RumAttributes.INTERNAL_ALL_THREADS to allThreads,
                RumAttributes.INTERNAL_TRIGGERED_BY_PROFILING to true
            )
        )
    }

    private fun ProfilingThreadDump.toThreadDump(): ThreadDump =
        ThreadDump(name = name, state = state.asString(), stack = stack, crashed = false)

    private fun handleMapLikeEvent(event: Map<*, *>) {
        when (event["type"]) {
            NDK_CRASH_BUS_MESSAGE_TYPE ->
                lateCrashEventHandler.handleNdkCrashEvent(event, dataWriter)

            LOGGER_ERROR_BUS_MESSAGE_TYPE -> addLoggerError(event)
            LOGGER_ERROR_WITH_STACK_TRACE_MESSAGE_TYPE -> addLoggerErrorWithStacktrace(event)
            WEB_VIEW_INGESTED_NOTIFICATION_MESSAGE_TYPE -> {
                (GlobalRumMonitor.get(sdkCore) as? AdvancedRumMonitor)?.sendWebViewEvent()
            }

            TELEMETRY_SESSION_REPLAY_SKIP_FRAME -> addSessionReplaySkippedFrame()
            FLUSH_AND_STOP_MONITOR_MESSAGE_TYPE -> {
                (GlobalRumMonitor.get(sdkCore) as? DatadogRumMonitor)?.drainExecutorService()
            }

            else -> {
                sdkCore.internalLogger.log(
                    InternalLogger.Level.WARN,
                    InternalLogger.Target.USER,
                    { UNKNOWN_EVENT_TYPE_PROPERTY_VALUE.format(Locale.US, event["type"]) }
                )
            }
        }
    }

    private fun handleTelemetryEvent(event: InternalTelemetryEvent) {
        val advancedRumMonitor = GlobalRumMonitor.get(sdkCore) as? AdvancedRumMonitor ?: return
        advancedRumMonitor.sendTelemetryEvent(event)
    }

    @AnyThread
    internal fun enableDebugging(advancedRumMonitor: AdvancedRumMonitor) {
        if (!initialized.get()) {
            InternalLogger.UNBOUND.log(
                InternalLogger.Level.WARN,
                InternalLogger.Target.USER,
                { "$RUM_FEATURE_NOT_YET_INITIALIZED Cannot enable RUM debugging." }
            )
            return
        }
        val context = appContext
        synchronized(debugListenerLock) {
            if (context is Application && debugActivityLifecycleListener == null) {
                val listener = UiRumDebugListener(sdkCore, advancedRumMonitor)
                debugActivityLifecycleListener = listener
                context.registerActivityLifecycleCallbacks(listener)
            }
        }
    }

    @AnyThread
    internal fun disableDebugging() {
        val context = appContext
        synchronized(debugListenerLock) {
            val listener = debugActivityLifecycleListener
            if (listener != null && context is Application) {
                context.unregisterActivityLifecycleCallbacks(listener)
                // unsubscribe before a replacement listener can be registered
                listener.unsubscribe()
                debugActivityLifecycleListener = null
                detachDebugListener(listener)
            }
        }
    }

    private fun detachDebugListener(listener: UiRumDebugListener) {
        if (isMainThread()) {
            @Suppress("ThreadSafety") // just verified we are on the main thread
            listener.detach()
        } else {
            handler.post {
                @Suppress("ThreadSafety") // handler posts to the main looper
                listener.detach()
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    internal fun consumeLastFatalAnr(rumEventsExecutorService: ExecutorService) {
        val activityManager = appContext.getSystemServiceAs<ActivityManager>(Context.ACTIVITY_SERVICE)
        val lastKnownAnr = try {
            activityManager?.getHistoricalProcessExitReasons(null, 0, 0)
                // from docs: Returns: a list of ApplicationExitInfo records matching the criteria,
                // sorted in the order from most recent to least recent.
                ?.firstOrNull { it.reason == ApplicationExitInfo.REASON_ANR }
        } catch (@Suppress("TooGenericExceptionCaught") e: RuntimeException) {
            sdkCore.internalLogger.log(
                InternalLogger.Level.ERROR,
                InternalLogger.Target.MAINTAINER,
                { FAILED_TO_GET_HISTORICAL_EXIT_REASONS },
                e
            )
            null
        } ?: return

        rumEventsExecutorService.executeSafe("Send fatal ANR", sdkCore.internalLogger) {
            val lastRumViewEvent = (sdkCore as InternalSdkCore).lastViewEvent
            if (lastRumViewEvent != null) {
                lateCrashEventHandler.handleAnrCrash(
                    lastKnownAnr,
                    lastRumViewEvent,
                    dataWriter
                )
            } else {
                sdkCore.internalLogger.log(
                    InternalLogger.Level.INFO,
                    InternalLogger.Target.USER,
                    { NO_LAST_RUM_VIEW_EVENT_AVAILABLE }
                )
            }
        }
    }

    /**
     * Enables the tracking of JankStats for the given activity. This should only be necessary for the
     * initial activity of an application if Datadog is initialized after that activity is created.
     * @param activity the activity to track
     */
    internal fun enableJankStatsTracking(activity: Activity) {
        try {
            @Suppress("UnsafeThirdPartyFunctionCall")
            frameStatesAggregator?.onActivityStarted(activity)
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            sdkCore.internalLogger.log(
                InternalLogger.Level.ERROR,
                InternalLogger.Target.TELEMETRY,
                { FAILED_TO_ENABLE_JANK_STATS_TRACKING_MANUALLY },
                e
            )
        }
    }

    private fun registerTrackingStrategies(appContext: Context) {
        actionTrackingStrategy.register(sdkCore, appContext)
        viewTrackingStrategy.register(sdkCore, appContext)
        longTaskTrackingStrategy.register(sdkCore, appContext)
    }

    private fun unregisterTrackingStrategies(appContext: Context?) {
        actionTrackingStrategy.unregister(appContext)
        viewTrackingStrategy.unregister(appContext)
        longTaskTrackingStrategy.unregister(appContext)
    }

    private fun initializeSchedulerExecutorService() {
        @Suppress("UnsafeThirdPartyFunctionCall") // pool size can't be <= 0
        schedulerExecutorService = sdkCore.createScheduledExecutorService("rum-scheduler")
    }

    private fun initializeCpuVitalMonitor(frequency: VitalsUpdateFrequency) {
        if (frequency == VitalsUpdateFrequency.NEVER) return

        cpuVitalMonitor = AggregatingVitalMonitor()
        initializeVitalMonitor(
            CPUVitalReader(CpuStatReader(internalLogger = sdkCore.internalLogger)),
            cpuVitalMonitor,
            frequency.periodInMs
        )
    }

    private fun initializeMemoryVitalMonitor(frequency: VitalsUpdateFrequency) {
        if (frequency == VitalsUpdateFrequency.NEVER) return

        memoryVitalMonitor = AggregatingVitalMonitor()
        initializeVitalMonitor(
            MemoryVitalReader(ProcStatusReader(internalLogger = sdkCore.internalLogger)),
            memoryVitalMonitor,
            frequency.periodInMs
        )
    }

    private fun initializeFPSVitalMonitor(frequency: VitalsUpdateFrequency): FPSVitalListener? {
        if (frequency == VitalsUpdateFrequency.NEVER || configuration.disableJankStats) return null

        frameRateVitalMonitor = AggregatingVitalMonitor()
        return FPSVitalListener(frameRateVitalMonitor)
    }

    private fun initializeVitalMonitor(
        vitalReader: VitalReader,
        vitalObserver: VitalObserver,
        periodInMs: Long
    ) {
        val readerRunnable = VitalReaderRunnable(
            sdkCore,
            vitalReader,
            vitalObserver,
            schedulerExecutorService,
            periodInMs
        ).apply {
            sdkCore.setContextUpdateReceiver(this)
            rumContextUpdateReceivers += this
        }
        schedulerExecutorService.scheduleSafe(
            "Vitals monitoring",
            periodInMs,
            TimeUnit.MILLISECONDS,
            sdkCore.internalLogger,
            readerRunnable
        )
    }

    private fun initializeANRDetector() {
        val detectorRunnable = ANRDetectorRunnable(sdkCore, Handler(Looper.getMainLooper()))
        anrDetectorExecutorService = sdkCore.createSingleThreadExecutorService("rum-anr-detection")
        anrDetectorExecutorService?.executeSafe(
            "ANR detection",
            sdkCore.internalLogger,
            detectorRunnable
        )
        anrDetectorRunnable = detectorRunnable
    }

    private fun addJvmCrash(crashEvent: JvmCrash.Rum) {
        (GlobalRumMonitor.get(sdkCore) as? AdvancedRumMonitor)?.addCrash(
            crashEvent.message,
            RumErrorSource.SOURCE,
            crashEvent.throwable,
            crashEvent.threads
        )
    }

    private fun addLoggerError(loggerErrorEvent: Map<*, *>) {
        val throwable = loggerErrorEvent[EVENT_THROWABLE_PROPERTY] as? Throwable
        val message = loggerErrorEvent[EVENT_MESSAGE_PROPERTY] as? String

        @Suppress("UNCHECKED_CAST")
        val attributes = loggerErrorEvent[EVENT_ATTRIBUTES_PROPERTY] as? Map<String, Any?>

        if (message == null) {
            sdkCore.internalLogger.log(
                InternalLogger.Level.WARN,
                listOf(InternalLogger.Target.USER, InternalLogger.Target.TELEMETRY),
                { LOG_ERROR_EVENT_MISSING_MANDATORY_FIELDS }
            )
            return
        }

        (GlobalRumMonitor.get(sdkCore) as? AdvancedRumMonitor)?.addError(
            message,
            RumErrorSource.LOGGER,
            throwable,
            attributes ?: emptyMap()
        )
    }

    private fun addLoggerErrorWithStacktrace(loggerErrorEvent: Map<*, *>) {
        val stacktrace = loggerErrorEvent[EVENT_STACKTRACE_PROPERTY] as? String
        val message = loggerErrorEvent[EVENT_MESSAGE_PROPERTY] as? String

        @Suppress("UNCHECKED_CAST")
        val attributes = loggerErrorEvent[EVENT_ATTRIBUTES_PROPERTY] as? Map<String, Any?>

        if (message == null) {
            sdkCore.internalLogger.log(
                InternalLogger.Level.WARN,
                listOf(InternalLogger.Target.USER, InternalLogger.Target.TELEMETRY),
                { LOG_ERROR_WITH_STACKTRACE_EVENT_MISSING_MANDATORY_FIELDS }
            )
            return
        }

        (GlobalRumMonitor.get(sdkCore) as? AdvancedRumMonitor)?.addErrorWithStacktrace(
            message,
            RumErrorSource.LOGGER,
            stacktrace,
            attributes ?: emptyMap()
        )
    }

    private fun addSessionReplaySkippedFrame() {
        (GlobalRumMonitor.get(sdkCore) as? AdvancedRumMonitor)?.addSessionReplaySkippedFrame()
    }

    /**
     * Wires up app-startup (AppStart + TTID) detection.
     *
     * When the `dd-sdk-android-rum-prelaunch` module is on the classpath, a
     * [RumAppStartupDetectorImpl] was already created inside a ContentProvider before this SDK
     * initialized, and it buffered whatever it observed. In that case we reuse it rather than
     * creating a second detector — [attachPreLaunchRumAppStartupDetector] drains the buffer once
     * the real monitor is registered. Otherwise we create the detector here as usual.
     *
     * `appStartupActivityPredicate` does not apply on this path: the launch was already captured
     * before this core existed, too late for a predicate whose job is to move the measurement on
     * to the next Activity. See `PreLaunchRumAppStartupDetector.install()`.
     */
    private fun initRumAppStartupDetector() {
        if (configuration.reportsAppDisplayInitializedManually) {
            // A cross-platform SDK reports the first frame: see sendManualAppStartEvent().
            return
        }

        if (!PreLaunchRumAppStartupDetector.isInstalled) {
            createDefaultRumAppStartupDetector()
            return
        }

        usePreLaunchDetector = true
        sdkCore.internalLogger.log(
            InternalLogger.Level.DEBUG,
            InternalLogger.Target.MAINTAINER,
            { "TTID: reusing pre-launch RumAppStartupDetector" }
        )
    }

    private fun createDefaultRumAppStartupDetector() {
        val internalSdkCore = sdkCore as InternalSdkCore
        rumAppStartupDetector = RumAppStartupDetectorImpl(
            application = appContext.applicationContext as Application,
            buildSdkVersionProvider = buildSdkVersionProvider,
            appStartupTime = {
                Time.fromNanoTime(internalSdkCore.appStartTimeNs, internalSdkCore.timeProvider)
            },
            currentTime = { Time.now(internalSdkCore.timeProvider) },
            listener = createRumAppStartupListener(),
            appStartupActivityPredicate = {
                configuration.appStartupActivityPredicate.shouldTrackStartup(it)
            },
            rumFirstDrawTimeReporter = RumFirstDrawTimeReporterImpl(
                internalLogger = sdkCore.internalLogger,
                timeProviderNs = { internalSdkCore.timeProvider.getDeviceElapsedTimeNanos() },
                windowCallbacksRegistry = RumWindowCallbacksRegistryImpl(),
                handler = Handler(Looper.getMainLooper())
            )
        )
    }

    private fun createRumAppStartupListener(): RumAppStartupDetector.Listener =
        object : RumAppStartupDetector.Listener {
            override fun onAppStartupDetected(scenario: RumStartupScenario) {
                val rumMonitor = GlobalRumMonitor.get(sdkCore) as? AdvancedRumMonitor
                if (rumMonitor == null) {
                    return
                }
                rumMonitor.sendAppStartEvent(scenario)
            }

            override fun onTTIDComputed(
                scenario: RumStartupScenario,
                durationNs: Long,
                wasForwarded: Boolean
            ) {
                val rumMonitor = GlobalRumMonitor.get(sdkCore) as? AdvancedRumMonitor
                if (rumMonitor == null) {
                    return
                }
                rumMonitor.sendTTIDEvent(
                    RumTTIDInfo(
                        scenario = scenario,
                        durationNs = durationNs,
                        wasForwarded = wasForwarded
                    )
                )
            }
        }

    /**
     * Sends a cold app start, measured from the process start, when a cross-platform SDK reports
     * the app's first frame itself ([Configuration.reportsAppDisplayInitializedManually]).
     *
     * Only launches that start the process in the foreground are measured, like user launches on
     * iOS. Called from [com.datadog.android.rum.Rum.enable] once the RUM monitor is registered.
     */
    internal fun sendManualAppStartEvent() {
        val isForegroundLaunch = DdRumContentProvider.processImportance ==
            ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
        val rumMonitor = GlobalRumMonitor.get(sdkCore) as? AdvancedRumMonitor
        if (!configuration.reportsAppDisplayInitializedManually || !isForegroundLaunch || rumMonitor == null) {
            return
        }
        val internalSdkCore = sdkCore as InternalSdkCore
        rumMonitor.sendAppStartEvent(
            RumStartupScenario.Cold(
                hasSavedInstanceStateBundle = false,
                activity = WeakReference(null),
                appStartActivityOnCreateGapNs = 0L,
                initialTime = Time.fromNanoTime(
                    internalSdkCore.appStartTimeNs,
                    internalSdkCore.timeProvider
                )
            )
        )
    }

    /**
     * Hands this feature's listener to the pre-launch detector and drains its buffered events.
     *
     * Called from [com.datadog.android.rum.Rum.enable] after `GlobalRumMonitor.registerIfAbsent()`,
     * so the real monitor is available when the buffered events are replayed.
     */
    internal fun attachPreLaunchRumAppStartupDetector() {
        if (!usePreLaunchDetector) {
            return
        }

        val listener = createRumAppStartupListener()
        preLaunchRumAppStartupListener = listener
        PreLaunchRumAppStartupDetector.attach(listener)
    }

    /**
     * Tears down whichever form of app-startup detection this feature was using.
     *
     * Only this feature's listener is detached; another SDK core may still be using the detector.
     */
    @MainThread
    private fun tearDownRumAppStartupDetection(detector: RumAppStartupDetector?) {
        detector?.destroy()
        preLaunchRumAppStartupListener?.let { PreLaunchRumAppStartupDetector.detach(it) }
        preLaunchRumAppStartupListener = null
    }

    // endregion

    internal data class Configuration(
        val customEndpointUrl: String?,
        val sampleRate: Float,
        val telemetrySampleRate: Float,
        val telemetryConfigurationSampleRate: Float,
        val userActionTracking: Boolean,
        val touchTargetExtraAttributesProviders: List<ViewAttributesProvider>,
        val interactionPredicate: InteractionPredicate,
        val viewTrackingStrategy: ViewTrackingStrategy?,
        val longTaskTrackingStrategy: TrackingStrategy?,
        val viewEventMapper: ViewEventMapper,
        val errorEventMapper: EventMapper<ErrorEvent>,
        val resourceEventMapper: EventMapper<ResourceEvent>,
        val actionEventMapper: EventMapper<ActionEvent>,
        val longTaskEventMapper: EventMapper<LongTaskEvent>,
        val vitalOperationStepEventMapper: EventMapper<VitalOperationStepEvent>,
        val vitalAppLaunchEventMapper: EventMapper<VitalAppLaunchEvent>,
        val telemetryConfigurationMapper: EventMapper<TelemetryConfigurationEvent>,
        val backgroundEventTracking: Boolean,
        val trackFrustrations: Boolean,
        val trackNonFatalAnrs: Boolean,
        val vitalsMonitorUpdateFrequency: VitalsUpdateFrequency,
        val sessionListener: RumSessionListener,
        val initialResourceIdentifier: InitialResourceIdentifier,
        val lastInteractionIdentifier: LastInteractionIdentifier?,
        val slowFramesConfiguration: SlowFramesConfiguration?,
        val composeActionTrackingStrategy: ActionTrackingStrategy,
        val additionalConfig: Map<String, Any>,
        val trackAnonymousUser: Boolean,
        val rumSessionTypeOverride: RumSessionType?,
        val collectAccessibility: Boolean,
        val disableJankStats: Boolean,
        val insightsCollector: InsightsCollector,
        val appStartupActivityPredicate: AppStartupActivityPredicate,
        val viewEventWriteConfig: ViewEventWriteConfig,
        val timeseriesConfiguration: TimeseriesConfiguration?,
        val reportsAppDisplayInitializedManually: Boolean
    )

    internal companion object {

        internal const val NDK_CRASH_BUS_MESSAGE_TYPE = "ndk_crash"
        internal const val LOGGER_ERROR_BUS_MESSAGE_TYPE = "logger_error"
        internal const val LOGGER_ERROR_WITH_STACK_TRACE_MESSAGE_TYPE = "logger_error_with_stacktrace"
        internal const val WEB_VIEW_INGESTED_NOTIFICATION_MESSAGE_TYPE = "web_view_ingested_notification"
        internal const val TELEMETRY_SESSION_REPLAY_SKIP_FRAME = "sr_skipped_frame"
        internal const val FLUSH_AND_STOP_MONITOR_MESSAGE_TYPE = "flush_and_stop_monitor"

        internal val RUM_TTL_24H = TimeUnit.HOURS.toMillis(24)
        internal const val ALL_IN_SAMPLE_RATE: Float = 100f
        internal const val DEFAULT_SAMPLE_RATE: Float = 100f
        internal const val DEFAULT_TELEMETRY_SAMPLE_RATE: Float = 20f
        internal const val DEFAULT_TELEMETRY_CONFIGURATION_SAMPLE_RATE: Float = 20f
        internal const val DEFAULT_LONG_TASK_THRESHOLD_MS = 100L
        internal const val DD_TELEMETRY_CONFIG_SAMPLE_RATE_TAG =
            "_dd.telemetry.configuration_sample_rate"

        internal val DEFAULT_RUM_CONFIG = Configuration(
            customEndpointUrl = null,
            sampleRate = DEFAULT_SAMPLE_RATE,
            telemetrySampleRate = DEFAULT_TELEMETRY_SAMPLE_RATE,
            telemetryConfigurationSampleRate = DEFAULT_TELEMETRY_CONFIGURATION_SAMPLE_RATE,
            userActionTracking = true,
            touchTargetExtraAttributesProviders = emptyList(),
            interactionPredicate = NoOpInteractionPredicate(),
            viewTrackingStrategy = ActivityViewTrackingStrategy(false),
            longTaskTrackingStrategy = MainLooperLongTaskStrategy(DEFAULT_LONG_TASK_THRESHOLD_MS),
            viewEventMapper = ViewEventMapper { event -> event },
            errorEventMapper = NoOpEventMapper(),
            resourceEventMapper = NoOpEventMapper(),
            actionEventMapper = NoOpEventMapper(),
            longTaskEventMapper = NoOpEventMapper(),
            vitalOperationStepEventMapper = NoOpEventMapper(),
            vitalAppLaunchEventMapper = NoOpEventMapper(),
            telemetryConfigurationMapper = NoOpEventMapper(),
            backgroundEventTracking = false,
            trackFrustrations = true,
            trackNonFatalAnrs = isTrackNonFatalAnrsEnabledByDefault(),
            vitalsMonitorUpdateFrequency = VitalsUpdateFrequency.AVERAGE,
            sessionListener = NoOpRumSessionListener(),
            initialResourceIdentifier = TimeBasedInitialResourceIdentifier(),
            lastInteractionIdentifier = TimeBasedInteractionIdentifier(),
            composeActionTrackingStrategy = NoOpActionTrackingStrategy(),
            additionalConfig = emptyMap(),
            trackAnonymousUser = true,
            slowFramesConfiguration = SlowFramesConfiguration.DEFAULT,
            rumSessionTypeOverride = null,
            collectAccessibility = false,
            disableJankStats = false,
            insightsCollector = NoOpInsightsCollector(),
            appStartupActivityPredicate = DefaultAppStartupActivityPredicate,
            viewEventWriteConfig = ViewEventWriteConfig.FullViewOnlyAtStart,
            timeseriesConfiguration = null,
            reportsAppDisplayInitializedManually = false
        )

        internal const val EVENT_MESSAGE_PROPERTY = "message"
        internal const val EVENT_THROWABLE_PROPERTY = "throwable"
        internal const val EVENT_ATTRIBUTES_PROPERTY = "attributes"
        internal const val EVENT_STACKTRACE_PROPERTY = "stacktrace"

        internal const val UNSUPPORTED_EVENT_TYPE =
            "RUM feature receive an event of unsupported type=%s."
        internal const val UNKNOWN_EVENT_TYPE_PROPERTY_VALUE =
            "RUM feature received an event with unknown value of \"type\" property=%s."
        internal const val FAILED_TO_GET_HISTORICAL_EXIT_REASONS =
            "Couldn't get historical exit reasons"
        internal const val NO_LAST_RUM_VIEW_EVENT_AVAILABLE =
            "No last known RUM view event found, skipping fatal ANR reporting."
        internal const val LOG_ERROR_EVENT_MISSING_MANDATORY_FIELDS =
            "RUM feature received a log event" +
                " where mandatory message field is either missing or has a wrong type."
        internal const val LOG_ERROR_WITH_STACKTRACE_EVENT_MISSING_MANDATORY_FIELDS =
            "RUM feature received a log event with stacktrace" +
                " where mandatory message field is either missing or has a wrong type."
        internal const val DEVELOPER_MODE_SAMPLE_RATE_CHANGED_MESSAGE =
            "Developer mode enabled, setting RUM sample rate to 100%."
        internal const val SLOW_FRAMES_MONITORING_ENABLED_MESSAGE =
            "Slow frames monitoring enabled."
        internal const val SLOW_FRAMES_MONITORING_DISABLED_MESSAGE =
            "Slow frames monitoring disabled."
        internal const val RUM_FEATURE_NOT_YET_INITIALIZED =
            "RUM feature is not initialized yet, you need to register it with a" +
                " SDK instance by calling SdkCore#registerFeature method."
        internal const val FAILED_TO_ENABLE_JANK_STATS_TRACKING_MANUALLY =
            "Manually enabling JankStats tracking threw an exception."

        private fun provideUserTrackingStrategy(
            touchTargetExtraAttributesProviders: Array<ViewAttributesProvider>,
            interactionPredicate: InteractionPredicate,
            composeActionTrackingStrategy: ActionTrackingStrategy,
            buildSdkVersionProvider: BuildSdkVersionProvider,
            internalLogger: InternalLogger
        ): UserActionTrackingStrategy {
            val gesturesTracker =
                provideGestureTracker(
                    customProviders = touchTargetExtraAttributesProviders,
                    interactionPredicate = interactionPredicate,
                    composeActionTrackingStrategy = composeActionTrackingStrategy,
                    internalLogger = internalLogger
                )
            return if (buildSdkVersionProvider.isAtLeastQ) {
                UserActionTrackingStrategyApi29(gesturesTracker)
            } else {
                UserActionTrackingStrategyLegacy(gesturesTracker)
            }
        }

        private fun provideGestureTracker(
            customProviders: Array<ViewAttributesProvider>,
            interactionPredicate: InteractionPredicate,
            composeActionTrackingStrategy: ActionTrackingStrategy,
            internalLogger: InternalLogger
        ): DatadogGesturesTracker {
            val defaultProviders = arrayOf(JetpackViewAttributesProvider())
            val providers = customProviders + defaultProviders
            return DatadogGesturesTracker(
                providers,
                interactionPredicate,
                composeActionsTrackingStrategy = composeActionTrackingStrategy,
                internalLogger = internalLogger
            )
        }

        internal fun isTrackNonFatalAnrsEnabledByDefault(
            buildSdkVersionProvider: BuildSdkVersionProvider = BuildSdkVersionProvider.DEFAULT
        ): Boolean {
            return !buildSdkVersionProvider.isAtLeastR
        }
    }
}
