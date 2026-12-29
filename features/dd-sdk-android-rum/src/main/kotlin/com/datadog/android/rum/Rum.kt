/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.rum

import android.os.Build
import android.os.Handler
import android.os.Looper
import com.datadog.android.Datadog
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.SdkCore
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.core.InternalSdkCore
import com.datadog.android.core.internal.sampling.DeterministicSampler
import com.datadog.android.core.sampling.RateBasedSampler
import com.datadog.android.internal.sampling.SessionSamplingIdProvider
import com.datadog.android.internal.telemetry.InternalTelemetryEvent
import com.datadog.android.rum.internal.RumAnonymousIdentifierManager
import com.datadog.android.rum.internal.RumFeature
import com.datadog.android.rum.internal.RumFeature.Configuration
import com.datadog.android.rum.internal.applyRemoteConfiguration
import com.datadog.android.rum.internal.domain.scope.RumVitalAppLaunchEventHelper
import com.datadog.android.rum.internal.metric.SessionEndedMetricDispatcher
import com.datadog.android.rum.internal.monitor.DatadogRumMonitor
import com.datadog.android.rum.internal.startup.RumAppStartupTelemetryReporter
import com.datadog.android.rum.internal.startup.RumSessionScopeStartupManager
import com.datadog.android.telemetry.internal.TelemetryEventHandler

/**
 * An entry point to Datadog RUM feature.
 */
object Rum {

    /**
     * Enables a RUM feature based on the configuration provided and registers RUM monitor.
     *
     * @param rumConfiguration Configuration to use for the feature.
     * @param sdkCore SDK instance to register feature in. If not provided, default SDK instance
     * will be used.
     */
    @Suppress("ReturnCount", "LongMethod")
    @JvmOverloads
    @JvmStatic
    fun enable(rumConfiguration: RumConfiguration, sdkCore: SdkCore = Datadog.getInstance()) {
        if (sdkCore !is InternalSdkCore) {
            val logger = (sdkCore as? FeatureSdkCore)?.internalLogger ?: InternalLogger.UNBOUND
            logger.log(
                InternalLogger.Level.ERROR,
                InternalLogger.Target.USER,
                { UNEXPECTED_SDK_CORE_TYPE }
            )
            return
        }

        if (rumConfiguration.applicationId.isBlank()) {
            sdkCore.internalLogger.log(
                InternalLogger.Level.ERROR,
                InternalLogger.Target.USER,
                { INVALID_APPLICATION_ID_ERROR_MESSAGE }
            )
            return
        }

        if (sdkCore.getFeature(Feature.RUM_FEATURE_NAME) != null) {
            sdkCore.internalLogger.log(
                InternalLogger.Level.WARN,
                InternalLogger.Target.USER,
                { RUM_FEATURE_ALREADY_ENABLED }
            )
            return
        }

        val effectiveConfiguration = rumConfiguration.applyRemoteConfiguration(sdkCore.remoteConfiguration)

        val rumFeature = RumFeature(
            sdkCore = sdkCore,
            applicationId = effectiveConfiguration.applicationId,
            configuration = effectiveConfiguration.featureConfiguration
        )

        sdkCore.registerFeature(rumFeature)

        val rumFeatureScope = sdkCore.getFeature(rumFeature.name)
        if (rumFeatureScope == null) {
            sdkCore.internalLogger.log(
                InternalLogger.Level.ERROR,
                InternalLogger.Target.USER,
                { RUM_FEATURE_NOT_REGISTERED }
            )
            return
        }

        RumAnonymousIdentifierManager(rumFeatureScope.dataStore, sdkCore).manageAnonymousId(
            effectiveConfiguration.featureConfiguration.trackAnonymousUser
        )

        val rumMonitor = createMonitor(sdkCore, rumFeature)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // small hack: we need to read last RUM view event file, but we don't want to do on the
            // main thread, but at the same time we want to read it surely before it is updated
            // by the new RUM session, so we will read it on the RUM events thread (once read we
            // will switch to another worker thread, so that RUM events thread is not busy)
            rumFeature.consumeLastFatalAnr(rumMonitor.executorService)
        }

        GlobalRumMonitor.registerIfAbsent(
            monitor = rumMonitor,
            sdkCore
        )

        // When the pre-launch module supplied the startup detector, hand it this feature's listener
        // and replay whatever it buffered before the SDK existed. This has to come after
        // registerIfAbsent(): the replayed events go through GlobalRumMonitor, which is still the
        // no-op monitor during RumFeature.onInitialize().
        rumFeature.attachPreLaunchRumAppStartupDetector()

        // TODO RUM-3794 there is a small chance of application crashing between RUM monitor
        //  registration and the moment SDK init is processed, in this case we will miss this crash
        //  (it won't activate new session). Ideally we should start session when monitor is created
        //  and before it is registered, but with current code (internal RUM scopes using the
        //  `GlobalRumMonitor`) it is impossible to break cycle dependency.
        rumMonitor.start()

        // A cross-platform SDK that reports the first frame itself needs the app start sent here:
        // it goes through GlobalRumMonitor, so it must come after registerIfAbsent(), and it must
        // follow SdkInit so the session exists when the ApplicationLaunch view starts. Otherwise the
        // session starting on the app start would recreate that view at the SDK init time.
        rumFeature.sendManualAppStartEvent()

        // Reported here and not in RumFeature.onInitialize: telemetry events are dropped while the
        // global RUM monitor is not registered yet (see RumFeature.handleTelemetryEvent).
        if (rumConfiguration.featureConfiguration.isTimeseriesConfigured()) {
            sdkCore.internalLogger.logApiUsage { InternalTelemetryEvent.ApiUsage.Timeseries() }
        }
    }

    // region private

    @Suppress("LongMethod")
    private fun createMonitor(
        sdkCore: InternalSdkCore,
        rumFeature: RumFeature
    ): DatadogRumMonitor {
        val sessionEndedMetricDispatcher = SessionEndedMetricDispatcher(
            internalLogger = sdkCore.internalLogger,
            sessionSamplingRate = rumFeature.configuration.sampleRate
        )

        val rumVitalAppLaunchEventHelper = RumVitalAppLaunchEventHelper(
            rumSessionTypeOverride = rumFeature.configuration.rumSessionTypeOverride,
            batteryInfoProvider = rumFeature.batteryInfoProvider,
            displayInfoProvider = rumFeature.displayInfoProvider,
            sampleRate = rumFeature.sampleRate,
            internalLogger = sdkCore.internalLogger
        )

        val rumAppStartupTelemetryReporter = RumAppStartupTelemetryReporter.create(sdkCore = sdkCore)

        val sessionSampler = DeterministicSampler(
            idConverter = SessionSamplingIdProvider::provideId,
            sampleRate = rumFeature.sampleRate
        )

        return DatadogRumMonitor(
            applicationId = rumFeature.applicationId,
            sdkCore = sdkCore,
            appPackageName = rumFeature.appContext.packageName,
            sessionEndedMetricDispatcher = sessionEndedMetricDispatcher,
            sessionSampler = sessionSampler,
            writer = rumFeature.dataWriter,
            handler = Handler(Looper.getMainLooper()),
            telemetryEventHandler = createTelemetryEventHandler(sdkCore, rumFeature, sessionEndedMetricDispatcher),
            firstPartyHostHeaderTypeResolver = sdkCore.firstPartyHostResolver,
            cpuVitalMonitor = rumFeature.cpuVitalMonitor,
            memoryVitalMonitor = rumFeature.memoryVitalMonitor,
            frameRateVitalMonitor = rumFeature.frameRateVitalMonitor,
            backgroundTrackingEnabled = rumFeature.backgroundEventTracking,
            trackFrustrations = rumFeature.trackFrustrations,
            sessionListener = rumFeature.sessionListener,
            executorService = sdkCore.createSingleThreadExecutorService("rum-pipeline"),
            initialResourceIdentifier = rumFeature.initialResourceIdentifier,
            lastInteractionIdentifier = rumFeature.lastInteractionIdentifier,
            slowFramesListener = rumFeature.slowFramesListener,
            rumSessionTypeOverride = rumFeature.configuration.rumSessionTypeOverride,
            accessibilityInfoProvider = rumFeature.accessibilityReader,
            batteryInfoProvider = rumFeature.batteryInfoProvider,
            displayInfoProvider = rumFeature.displayInfoProvider,
            rumSessionScopeStartupManagerFactory = {
                RumSessionScopeStartupManager.create(
                    rumVitalAppLaunchEventHelper = rumVitalAppLaunchEventHelper,
                    sdkCore = sdkCore,
                    rumAppStartupTelemetryReporter = rumAppStartupTelemetryReporter
                )
            },
            insightsCollector = rumFeature.insightsCollector,
            viewEventMapper = rumFeature.configuration.viewEventMapper,
            viewEventWriteConfig = rumFeature.configuration.viewEventWriteConfig,
            heatmapIdentifierRegistry = rumFeature.heatmapIdentifierRegistry,
            timeseriesCollector = rumFeature.timeseriesCollector
        )
    }

    private fun createTelemetryEventHandler(
        sdkCore: InternalSdkCore,
        rumFeature: RumFeature,
        sessionEndedMetricDispatcher: SessionEndedMetricDispatcher
    ) = TelemetryEventHandler(
        sdkCore = sdkCore,
        eventSampler = RateBasedSampler(rumFeature.telemetrySampleRate),
        sessionEndedMetricDispatcher = sessionEndedMetricDispatcher,
        configurationExtraSampler = RateBasedSampler(
            rumFeature.telemetryConfigurationSampleRate
        )
    )

    // endregion

    // region Constants

    internal const val UNEXPECTED_SDK_CORE_TYPE =
        "SDK instance provided doesn't implement InternalSdkCore."

    internal const val INVALID_APPLICATION_ID_ERROR_MESSAGE =
        "You're trying to create a RumMonitor instance, " +
            "but the RUM application id was empty. No RUM data will be sent."

    internal const val RUM_FEATURE_ALREADY_ENABLED =
        "RUM Feature is already enabled in this SDK core, ignoring the call to enable it."

    internal const val RUM_FEATURE_NOT_REGISTERED =
        "RUM feature could not be registered: the SDK instance is not initialized. " +
            "No RUM data will be sent."

    private fun Configuration.isTimeseriesConfigured(): Boolean {
        return timeseriesConfiguration?.collectTypes?.isNotEmpty() == true
    }

    // endregion
}
