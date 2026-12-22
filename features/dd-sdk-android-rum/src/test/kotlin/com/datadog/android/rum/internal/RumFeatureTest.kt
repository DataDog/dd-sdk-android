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
import android.app.MemoryBudgetManager
import android.content.ContentResolver
import android.content.Context
import android.content.res.Resources
import android.os.Handler
import android.view.ViewGroup
import android.widget.LinearLayout
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.feature.FeatureContextUpdateReceiver
import com.datadog.android.api.storage.DataWriter
import com.datadog.android.api.storage.NoOpDataWriter
import com.datadog.android.core.InternalSdkCore
import com.datadog.android.core.feature.event.JvmCrash
import com.datadog.android.core.feature.event.ThreadDump
import com.datadog.android.internal.flags.RumFlagEvaluationMessage
import com.datadog.android.internal.profiling.ProfilingAnrDetectedEvent
import com.datadog.android.internal.system.BuildSdkVersionProvider
import com.datadog.android.internal.telemetry.InternalTelemetryEvent
import com.datadog.android.internal.utils.asString
import com.datadog.android.internal.utils.loggableStackTrace
import com.datadog.android.rum.GlobalRumMonitor
import com.datadog.android.rum.RumAttributes
import com.datadog.android.rum.RumErrorSource
import com.datadog.android.rum.assertj.RumFeatureAssert
import com.datadog.android.rum.configuration.VitalsUpdateFrequency
import com.datadog.android.rum.internal.RumFeature.Companion.SLOW_FRAMES_MONITORING_DISABLED_MESSAGE
import com.datadog.android.rum.internal.RumFeature.Companion.SLOW_FRAMES_MONITORING_ENABLED_MESSAGE
import com.datadog.android.rum.internal.anr.ANRDetectorRunnable
import com.datadog.android.rum.internal.anr.ANRException
import com.datadog.android.rum.internal.domain.InfoProvider
import com.datadog.android.rum.internal.domain.RumDataWriter
import com.datadog.android.rum.internal.domain.accessibility.DefaultAccessibilityReader
import com.datadog.android.rum.internal.domain.accessibility.NoOpAccessibilityReader
import com.datadog.android.rum.internal.domain.battery.DefaultBatteryInfoProvider
import com.datadog.android.rum.internal.domain.display.DefaultDisplayInfoProvider
import com.datadog.android.rum.internal.domain.event.RumEventMapper
import com.datadog.android.rum.internal.domain.event.RumEventSerializer
import com.datadog.android.rum.internal.instrumentation.insights.InsightsCollector
import com.datadog.android.rum.internal.memory.MemoryOverBudgetMonitor
import com.datadog.android.rum.internal.memory.NoOpMemoryOverBudgetMonitor
import com.datadog.android.rum.internal.memory.RumMemoryOverBudgetMonitor
import com.datadog.android.rum.internal.metric.slowframes.SlowFramesListener
import com.datadog.android.rum.internal.monitor.AdvancedRumMonitor
import com.datadog.android.rum.internal.monitor.DatadogRumMonitor
import com.datadog.android.rum.internal.monitor.NoOpAdvancedRumMonitor
import com.datadog.android.rum.internal.startup.RumAppStartupDetector
import com.datadog.android.rum.internal.thread.NoOpScheduledExecutorService
import com.datadog.android.rum.internal.timeseries.CollectedTimeseriesSessionRegistry
import com.datadog.android.rum.internal.timeseries.NoOpTimeseriesCollector
import com.datadog.android.rum.internal.timeseries.PipelineFactory
import com.datadog.android.rum.internal.timeseries.TimeseriesCollector
import com.datadog.android.rum.internal.timeseries.collector.DefaultTimeseriesCollector
import com.datadog.android.rum.internal.timeseries.collector.Looper
import com.datadog.android.rum.internal.tracking.NoOpInteractionPredicate
import com.datadog.android.rum.internal.tracking.NoOpUserActionTrackingStrategy
import com.datadog.android.rum.internal.tracking.UserActionTrackingStrategy
import com.datadog.android.rum.internal.vitals.AggregatingVitalMonitor
import com.datadog.android.rum.internal.vitals.FPSVitalListener
import com.datadog.android.rum.internal.vitals.FrameStateListener
import com.datadog.android.rum.internal.vitals.FrameStatesAggregator
import com.datadog.android.rum.internal.vitals.NoOpVitalMonitor
import com.datadog.android.rum.internal.vitals.VitalReaderRunnable
import com.datadog.android.rum.timeseries.TimeseriesConfiguration
import com.datadog.android.rum.tracking.InteractionPredicate
import com.datadog.android.rum.tracking.NoOpTrackingStrategy
import com.datadog.android.rum.tracking.NoOpViewTrackingStrategy
import com.datadog.android.rum.tracking.TrackingStrategy
import com.datadog.android.rum.tracking.ViewAttributesProvider
import com.datadog.android.rum.tracking.ViewTrackingStrategy
import com.datadog.android.rum.utils.config.ApplicationContextTestConfiguration
import com.datadog.android.rum.utils.config.MainLooperTestConfiguration
import com.datadog.android.rum.utils.forge.Configurator
import com.datadog.android.utils.verifyLog
import com.datadog.tools.unit.annotations.TestConfigurationsProvider
import com.datadog.tools.unit.extensions.TestConfigurationExtension
import com.datadog.tools.unit.extensions.config.TestConfiguration
import com.datadog.tools.unit.forge.aThrowable
import com.datadog.tools.unit.forge.anException
import com.datadog.tools.unit.forge.exhaustiveAttributes
import com.datadog.tools.unit.getFieldValue
import com.google.gson.JsonObject
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.annotation.IntForgery
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doNothing
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.function.Predicate

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class),
    ExtendWith(TestConfigurationExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(Configurator::class)
internal class RumFeatureTest {

    private lateinit var testedFeature: RumFeature

    @Forgery
    lateinit var fakeApplicationId: UUID

    @Forgery
    lateinit var fakeConfiguration: RumFeature.Configuration

    @Mock
    lateinit var mockSdkCore: InternalSdkCore

    @Mock
    lateinit var mockRumMonitor: AdvancedRumMonitor

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @Mock
    lateinit var mockLateCrashReporter: LateCrashReporter

    @Mock
    lateinit var mockScheduledExecutorService: ScheduledExecutorService

    @BeforeEach
    fun `set up`() {
        whenever(mockSdkCore.internalLogger) doReturn mockInternalLogger
        whenever(mockSdkCore.timeProvider) doReturn mock()
        whenever(mockSdkCore.createScheduledExecutorService(any())) doReturn mockScheduledExecutorService

        val mockContentResolver = mock<ContentResolver>()
        whenever(appContext.mockInstance.contentResolver) doReturn mockContentResolver
        doNothing().whenever(appContext.mockInstance).registerComponentCallbacks(any())
        doNothing().whenever(appContext.mockInstance).unregisterComponentCallbacks(any())

        val mockResources = mock<Resources>()
        whenever(appContext.mockInstance.resources) doReturn mockResources
        whenever(mockResources.configuration) doReturn mock()

        testedFeature = RumFeature(
            mockSdkCore,
            fakeApplicationId.toString(),
            fakeConfiguration,
            lateCrashReporterFactory = { mockLateCrashReporter }
        )
        GlobalRumMonitor.registerIfAbsent(mockRumMonitor, mockSdkCore)
    }

    @AfterEach
    fun `tear down`() {
        GlobalRumMonitor.clear()
    }

    @Test
    fun `M initialize persistence strategy W initialize()`() {
        // When
        testedFeature.onInitialize(appContext.mockInstance)

        // Then
        assertThat(testedFeature.dataWriter)
            .isInstanceOf(RumDataWriter::class.java)
    }

    @Test
    fun `M allow 24h storage W init()`() {
        // When
        val config = testedFeature.storageConfiguration

        // Then
        assertThat(config.oldBatchThreshold).isEqualTo(24L * 60L * 60L * 1000L)
    }

    @Test
    fun `M store sample rate W initialize()`() {
        // When
        testedFeature.onInitialize(appContext.mockInstance)

        // Then
        assertThat(testedFeature.sampleRate).isEqualTo(fakeConfiguration.sampleRate)
    }

    @ParameterizedTest
    @EnumSource(VitalsUpdateFrequency::class, names = ["NEVER"], mode = EnumSource.Mode.EXCLUDE)
    fun `M log slow frames disabled message W initialize() {slowFramesConfiguration is null}`(
        fakeFrequency: VitalsUpdateFrequency
    ) {
        // Given
        val configurationWithSlowFramesDisabled = fakeConfiguration.copy(
            vitalsMonitorUpdateFrequency = fakeFrequency,
            slowFramesConfiguration = null

        )

        testedFeature = RumFeature(
            mockSdkCore,
            fakeApplicationId.toString(),
            configurationWithSlowFramesDisabled,
            lateCrashReporterFactory = { mockLateCrashReporter }
        )

        // When
        testedFeature.onInitialize(appContext.mockInstance)

        // Then
        verifySlowFramesListenerLogMessage(SLOW_FRAMES_MONITORING_DISABLED_MESSAGE)
    }

    @ParameterizedTest
    @EnumSource(VitalsUpdateFrequency::class)
    fun `M have SlowFramesListener W initialize() {slowFramesConfiguration is not null}`(
        fakeFrequency: VitalsUpdateFrequency
    ) {
        // Given
        fakeConfiguration = fakeConfiguration.copy(
            vitalsMonitorUpdateFrequency = fakeFrequency
        )
        testedFeature = RumFeature(
            mockSdkCore,
            fakeApplicationId.toString(),
            fakeConfiguration,
            lateCrashReporterFactory = { mockLateCrashReporter }
        )

        // When
        testedFeature.onInitialize(appContext.mockInstance)

        // Then
        verifyFrameStateAggregatorInitialized(anyMatchPredicate = { it is SlowFramesListener })
    }

    @ParameterizedTest
    @EnumSource(VitalsUpdateFrequency::class, names = ["NEVER"], mode = EnumSource.Mode.EXCLUDE)
    fun `M not have SlowFramesListener W initialize() {frequency != NEVER slowFrameConfiguration = null}`(
        fakeFrequency: VitalsUpdateFrequency
    ) {
        // Given
        fakeConfiguration = fakeConfiguration.copy(
            vitalsMonitorUpdateFrequency = fakeFrequency,
            slowFramesConfiguration = null
        )

        testedFeature = RumFeature(
            mockSdkCore,
            fakeApplicationId.toString(),
            fakeConfiguration,
            lateCrashReporterFactory = { mockLateCrashReporter }
        )

        // When
        testedFeature.onInitialize(appContext.mockInstance)

        // Then
        verifyFrameStateAggregatorInitialized(noneMatchPredicate = { it is SlowFramesListener })
    }

    @ParameterizedTest
    @EnumSource(VitalsUpdateFrequency::class, names = ["NEVER"], mode = EnumSource.Mode.EXCLUDE)
    fun `M have FPSVitalListener W initialize { frequency != NEVER, slowFrameConfiguration = null }`(
        fakeFrequency: VitalsUpdateFrequency
    ) {
        // Given
        fakeConfiguration = fakeConfiguration.copy(
            vitalsMonitorUpdateFrequency = fakeFrequency,
            slowFramesConfiguration = null
        )
        testedFeature = RumFeature(
            mockSdkCore,
            fakeApplicationId.toString(),
            fakeConfiguration,
            lateCrashReporterFactory = { mockLateCrashReporter }
        )

        // When
        testedFeature.onInitialize(appContext.mockInstance)

        // Then
        assertThat(testedFeature.configuration.slowFramesConfiguration).isNull()
        assertThat(testedFeature.configuration.vitalsMonitorUpdateFrequency).isNotEqualTo(VitalsUpdateFrequency.NEVER)
        verifyFrameStateAggregatorInitialized(
            anyMatchPredicate = { it is FPSVitalListener }
        )
    }

    @Test
    fun `M frameStatesAggregator = null W initialize { frequency = NEVER, slowFrameConfiguration = null }`() {
        // Given
        fakeConfiguration = fakeConfiguration.copy(
            vitalsMonitorUpdateFrequency = VitalsUpdateFrequency.NEVER,
            slowFramesConfiguration = null
        )
        testedFeature = RumFeature(
            mockSdkCore,
            fakeApplicationId.toString(),
            fakeConfiguration,
            lateCrashReporterFactory = { mockLateCrashReporter }
        )

        // When
        testedFeature.onInitialize(appContext.mockInstance)

        // Then
        assertThat(testedFeature.frameStatesAggregator).isNull()
    }

    @Test
    fun `M frameStatesAggregator != null W initialize { frequency = AVERAGE }`() {
        // Given
        fakeConfiguration = fakeConfiguration.copy(
            vitalsMonitorUpdateFrequency = VitalsUpdateFrequency.AVERAGE
        )
        testedFeature = RumFeature(
            mockSdkCore,
            fakeApplicationId.toString(),
            fakeConfiguration,
            lateCrashReporterFactory = { mockLateCrashReporter }
        )

        // When
        testedFeature.onInitialize(appContext.mockInstance)

        // Then
        assertThat(testedFeature.frameStatesAggregator).isNotNull()
    }

    @Test
    fun `M frameStatesAggregator == null W initialize { frequency = AVERAGE, disableJankStats = true }`() {
        // Given
        fakeConfiguration = fakeConfiguration.copy(
            vitalsMonitorUpdateFrequency = VitalsUpdateFrequency.AVERAGE,
            disableJankStats = true
        )
        testedFeature = RumFeature(
            mockSdkCore,
            fakeApplicationId.toString(),
            fakeConfiguration,
            lateCrashReporterFactory = { mockLateCrashReporter }
        )

        // When
        testedFeature.onInitialize(appContext.mockInstance)

        // Then
        assertThat(testedFeature.frameStatesAggregator).isNull()
    }

    @Test
    fun `M set sample rate to 100 W initialize() {developer mode enabled}`() {
        // Given
        whenever(mockSdkCore.isDeveloperModeEnabled) doReturn true

        // When
        testedFeature.onInitialize(appContext.mockInstance)

        // Then
        assertThat(testedFeature.sampleRate).isEqualTo(RumFeature.ALL_IN_SAMPLE_RATE)
        mockSdkCore.internalLogger.verifyLog(
            InternalLogger.Level.INFO,
            InternalLogger.Target.USER,
            RumFeature.DEVELOPER_MODE_SAMPLE_RATE_CHANGED_MESSAGE,
            mode = atLeastOnce()
        )
    }

    @Test
    fun `M store telemetry sample rate W initialize()`() {
        // When
        testedFeature.onInitialize(appContext.mockInstance)

        // Then
        assertThat(testedFeature.telemetrySampleRate)
            .isEqualTo(fakeConfiguration.telemetrySampleRate)
    }

    @Test
    fun `M store background tracking W initialize()`() {
        // When
        testedFeature.onInitialize(appContext.mockInstance)

        // Then
        assertThat(testedFeature.backgroundEventTracking)
            .isEqualTo(fakeConfiguration.backgroundEventTracking)
    }

    @Test
    fun `M store and register viewTrackingStrategy W initialize()`(
        @Forgery fakeApplicationId: UUID
    ) {
        // Given
        val mockViewTrackingStrategy = mock<ViewTrackingStrategy>()
        fakeConfiguration =
            fakeConfiguration.copy(viewTrackingStrategy = mockViewTrackingStrategy)
        testedFeature = RumFeature(
            mockSdkCore,
            fakeApplicationId.toString(),
            fakeConfiguration,
            lateCrashReporterFactory = { mockLateCrashReporter }
        )

        // When
        testedFeature.onInitialize(appContext.mockInstance)

        // Then
        assertThat(testedFeature.viewTrackingStrategy).isEqualTo(mockViewTrackingStrategy)
        verify(mockViewTrackingStrategy).register(mockSdkCore, appContext.mockInstance)
    }

    @Test
    fun `M set the NoOpUserActionTrackingStrategy W initialize() {userActionTracking = false}`() {
        // Given
        fakeConfiguration =
            fakeConfiguration.copy(userActionTracking = false)
        testedFeature = RumFeature(
            mockSdkCore,
            fakeApplicationId.toString(),
            fakeConfiguration,
            lateCrashReporterFactory = { mockLateCrashReporter }
        )

        // When
        testedFeature.onInitialize(appContext.mockInstance)

        // Then
        RumFeatureAssert.assertThat(testedFeature)
            .hasNoOpUserActionTrackingStrategy()
    }

    @Test
    fun `M bundle the custom attributes providers W initialize()`(
        @IntForgery(0, 10) attributesCount: Int
    ) {
        // Given
        val mockProviders = Array<ViewAttributesProvider>(attributesCount) {
            mock()
        }
        fakeConfiguration = fakeConfiguration.copy(
            userActionTracking = true,
            touchTargetExtraAttributesProviders = mockProviders.toList()
        )
        testedFeature = RumFeature(
            mockSdkCore,
            fakeApplicationId.toString(),
            fakeConfiguration,
            lateCrashReporterFactory = { mockLateCrashReporter }
        )

        // When
        testedFeature.onInitialize(appContext.mockInstance)

        // Then
        RumFeatureAssert.assertThat(testedFeature)
            .hasUserActionTrackingStrategyLegacy()
            .hasActionTargetAttributeProviders(mockProviders)
    }

    @Test
    fun `M bundle only the default providers W initialize { providers not provided }`() {
        // Given
        fakeConfiguration = fakeConfiguration.copy(
            userActionTracking = true
        )
        testedFeature = RumFeature(
            mockSdkCore,
            fakeApplicationId.toString(),
            fakeConfiguration,
            lateCrashReporterFactory = { mockLateCrashReporter }
        )

        // When
        testedFeature.onInitialize(appContext.mockInstance)

        // Then
        RumFeatureAssert.assertThat(testedFeature)
            .hasUserActionTrackingStrategyLegacy()
            .hasDefaultActionTargetAttributeProviders()
    }

    @Test
    fun `M use the custom predicate W initialize()`() {
        // Given
        val mockInteractionPredicate: InteractionPredicate = mock()
        fakeConfiguration = fakeConfiguration.copy(
            userActionTracking = true,
            interactionPredicate = mockInteractionPredicate
        )
        testedFeature = RumFeature(
            mockSdkCore,
            fakeApplicationId.toString(),
            fakeConfiguration,
            lateCrashReporterFactory = { mockLateCrashReporter }
        )

        // When
        testedFeature.onInitialize(appContext.mockInstance)

        // Then
        RumFeatureAssert.assertThat(testedFeature)
            .hasUserActionTrackingStrategyLegacy()
            .hasInteractionPredicate(mockInteractionPredicate)
    }

    @Test
    fun `M use the NoOpInteractionPredicate W initialize() { predicate not provided }`() {
        // Given
        fakeConfiguration = fakeConfiguration.copy(
            userActionTracking = true,
            interactionPredicate = NoOpInteractionPredicate()
        )
        testedFeature = RumFeature(
            mockSdkCore,
            fakeApplicationId.toString(),
            fakeConfiguration,
            lateCrashReporterFactory = { mockLateCrashReporter }
        )

        // When
        testedFeature.onInitialize(appContext.mockInstance)

        // Then
        RumFeatureAssert.assertThat(testedFeature)
            .hasUserActionTrackingStrategyLegacy()
            .hasInteractionPredicateOfType(NoOpInteractionPredicate::class.java)
    }

    @Test
    fun `M build config with gestures enabled W initialize() {Android Q}`(
        @IntForgery(0, 10) attributesCount: Int
    ) {
        // Given
        val mockProviders = Array<ViewAttributesProvider>(attributesCount) {
            mock()
        }
        fakeConfiguration = fakeConfiguration.copy(
            userActionTracking = true,
            touchTargetExtraAttributesProviders = mockProviders.toList()
        )
        val mockBuildSdkVersionProvider = mock<BuildSdkVersionProvider>()
        whenever(mockBuildSdkVersionProvider.isAtLeastQ) doReturn true

        testedFeature = RumFeature(
            mockSdkCore,
            fakeApplicationId.toString(),
            fakeConfiguration,
            lateCrashReporterFactory = { mockLateCrashReporter },
            mockBuildSdkVersionProvider
        )

        // When
        testedFeature.onInitialize(appContext.mockInstance)

        // Then
        RumFeatureAssert.assertThat(testedFeature)
            .hasUserActionTrackingStrategyApi29()
            .hasActionTargetAttributeProviders(mockProviders)
    }

    @Test
    fun `M store longTaskTrackingStrategy W initialize()`() {
        // When
        testedFeature.onInitialize(appContext.mockInstance)

        // Then
        assertThat(testedFeature.longTaskTrackingStrategy)
            .isEqualTo(fakeConfiguration.longTaskTrackingStrategy)
        verify(fakeConfiguration.longTaskTrackingStrategy!!)
            .register(mockSdkCore, appContext.mockInstance)
    }

    @Test
    fun `M use noop viewTrackingStrategy W initialize()`() {
        // Given
        testedFeature = RumFeature(
            mockSdkCore,
            fakeApplicationId.toString(),
            fakeConfiguration.copy(viewTrackingStrategy = null),
            lateCrashReporterFactory = { mockLateCrashReporter }
        )

        // When
        testedFeature.onInitialize(appContext.mockInstance)

        // Then
        assertThat(testedFeature.viewTrackingStrategy)
            .isInstanceOf(NoOpViewTrackingStrategy::class.java)
    }

    @Test
    fun `M use noop userActionTrackingStrategy W initialize()`() {
        // Given
        fakeConfiguration = fakeConfiguration.copy(userActionTracking = false)
        testedFeature = RumFeature(
            mockSdkCore,
            fakeApplicationId.toString(),
            fakeConfiguration,
            lateCrashReporterFactory = { mockLateCrashReporter }
        )

        // When
        testedFeature.onInitialize(appContext.mockInstance)

        // Then
        assertThat(testedFeature.actionTrackingStrategy)
            .isInstanceOf(NoOpUserActionTrackingStrategy::class.java)
    }

    @Test
    fun `M use noop longTaskTrackingStrategy W initialize()`() {
        // Given
        fakeConfiguration = fakeConfiguration.copy(longTaskTrackingStrategy = null)
        testedFeature = RumFeature(
            mockSdkCore,
            fakeApplicationId.toString(),
            fakeConfiguration,
            lateCrashReporterFactory = { mockLateCrashReporter }
        )

        // When
        testedFeature.onInitialize(appContext.mockInstance)

        // Then
        assertThat(testedFeature.longTaskTrackingStrategy)
            .isInstanceOf(NoOpTrackingStrategy::class.java)
    }

    @Test
    fun `M store eventMapper W initialize()`() {
        // Given
        testedFeature = RumFeature(
            mockSdkCore,
            fakeApplicationId.toString(),
            fakeConfiguration,
            lateCrashReporterFactory = { mockLateCrashReporter }
        )

        // When
        testedFeature.onInitialize(appContext.mockInstance)

        // Then
        assertThat(testedFeature.dataWriter).isInstanceOf(RumDataWriter::class.java)
        val rumDataWriter = testedFeature.dataWriter as RumDataWriter
        assertThat(rumDataWriter.eventSerializer).isInstanceOf(RumEventSerializer::class.java)
        val rumEventMapper = rumDataWriter.eventMapper
        assertThat(rumEventMapper).isInstanceOf(RumEventMapper::class.java)
        assertThat(rumEventMapper.actionEventMapper)
            .isSameAs(fakeConfiguration.actionEventMapper)
        assertThat(rumEventMapper.errorEventMapper)
            .isSameAs(fakeConfiguration.errorEventMapper)
        assertThat(rumEventMapper.resourceEventMapper)
            .isSameAs(fakeConfiguration.resourceEventMapper)
        assertThat(rumEventMapper.longTaskEventMapper)
            .isSameAs(fakeConfiguration.longTaskEventMapper)
        assertThat(rumEventMapper.telemetryConfigurationMapper)
            .isSameAs(fakeConfiguration.telemetryConfigurationMapper)
    }

    @ParameterizedTest
    @EnumSource(VitalsUpdateFrequency::class, names = ["NEVER"], mode = EnumSource.Mode.EXCLUDE)
    fun `M setup vital monitors W initialize { frequency != NEVER }`(
        fakeFrequency: VitalsUpdateFrequency,
        forge: Forge
    ) {
        // Given
        fakeConfiguration = fakeConfiguration.copy(
            vitalsMonitorUpdateFrequency = fakeFrequency,
            slowFramesConfiguration = forge.aNullable { getForgery() }
        )

        testedFeature = RumFeature(
            mockSdkCore,
            fakeApplicationId.toString(),
            fakeConfiguration,
            lateCrashReporterFactory = { mockLateCrashReporter }
        )

        // When
        testedFeature.onInitialize(appContext.mockInstance)

        // Then
        assertThat(testedFeature.cpuVitalMonitor)
            .isInstanceOf(AggregatingVitalMonitor::class.java)
        assertThat(testedFeature.memoryVitalMonitor)
            .isInstanceOf(AggregatingVitalMonitor::class.java)
        assertThat(testedFeature.frameRateVitalMonitor)
            .isInstanceOf(AggregatingVitalMonitor::class.java)
        assertThat(testedFeature.frameStatesAggregator)
            .isInstanceOf(FrameStatesAggregator::class.java)
        verifyFrameStateAggregatorInitialized(
            anyMatchPredicate = { it is FPSVitalListener }
        )
        argumentCaptor<FeatureContextUpdateReceiver> {
            verify(mockSdkCore, times(2))
                .setContextUpdateReceiver(capture())
            assertThat(testedFeature.rumContextUpdateReceivers).hasSize(allValues.size)
            assertThat(testedFeature.rumContextUpdateReceivers).isEqualTo(allValues.toSet())
        }
    }

    @Test
    fun `M not initialize the vital monitors W initialize { frequency = NEVER }`() {
        // Given
        fakeConfiguration = fakeConfiguration.copy(
            vitalsMonitorUpdateFrequency = VitalsUpdateFrequency.NEVER,
            timeseriesConfiguration = null
        )
        testedFeature = RumFeature(
            mockSdkCore,
            fakeApplicationId.toString(),
            fakeConfiguration,
            lateCrashReporterFactory = { mockLateCrashReporter }
        )

        // When
        testedFeature.onInitialize(appContext.mockInstance)

        // Then
        assertThat(testedFeature.cpuVitalMonitor)
            .isInstanceOf(NoOpVitalMonitor::class.java)
        assertThat(testedFeature.memoryVitalMonitor)
            .isInstanceOf(NoOpVitalMonitor::class.java)
        assertThat(testedFeature.frameRateVitalMonitor)
            .isInstanceOf(NoOpVitalMonitor::class.java)
        assertThat(testedFeature.schedulerExecutorService)
            .isInstanceOf(NoOpScheduledExecutorService::class.java)
    }

    @Test
    fun `M call onActivityStarted W enableJankStatsTracking()`() {
        // Given
        val activity: Activity = mock()
        testedFeature = RumFeature(
            mockSdkCore,
            fakeApplicationId.toString(),
            fakeConfiguration,
            lateCrashReporterFactory = { mockLateCrashReporter }
        )
        val mockFrameStatesAggregator = mock<FrameStatesAggregator>()
        testedFeature.frameStatesAggregator = mockFrameStatesAggregator

        // When
        testedFeature.enableJankStatsTracking(activity)

        // Then
        verify(mockFrameStatesAggregator).onActivityStarted(activity)
    }

    @Test
    fun `M use noop viewTrackingStrategy W onStop()`() {
        // Given
        testedFeature.onInitialize(appContext.mockInstance)

        // When
        testedFeature.onStop()

        // Then
        assertThat(testedFeature.viewTrackingStrategy)
            .isInstanceOf(NoOpViewTrackingStrategy::class.java)
    }

    @Test
    fun `M use noop userActionTrackingStrategy W onStop()`() {
        // Given
        testedFeature.onInitialize(appContext.mockInstance)

        // When
        testedFeature.onStop()

        // Then
        assertThat(testedFeature.actionTrackingStrategy)
            .isInstanceOf(NoOpUserActionTrackingStrategy::class.java)
    }

    @Test
    fun `M unregister strategies W onStop()`() {
        // Given
        testedFeature.onInitialize(appContext.mockInstance)
        val mockActionTrackingStrategy: UserActionTrackingStrategy = mock()
        val mockViewTrackingStrategy: ViewTrackingStrategy = mock()
        val mockLongTaskTrackingStrategy: TrackingStrategy = mock()
        testedFeature.actionTrackingStrategy = mockActionTrackingStrategy
        testedFeature.viewTrackingStrategy = mockViewTrackingStrategy
        testedFeature.longTaskTrackingStrategy = mockLongTaskTrackingStrategy

        // When
        testedFeature.onStop()

        // Then
        verify(mockActionTrackingStrategy).unregister(appContext.mockInstance)
        verify(mockViewTrackingStrategy).unregister(appContext.mockInstance)
        verify(mockLongTaskTrackingStrategy).unregister(appContext.mockInstance)
    }

    @Test
    fun `M clean up all RUM context update receivers W onStop()`() {
        // Given
        testedFeature.onInitialize(appContext.mockInstance)
        val rumContextUpdateReceivers = testedFeature.rumContextUpdateReceivers.toSet()

        // When
        testedFeature.onStop()

        // Then
        rumContextUpdateReceivers.forEach {
            verify(mockSdkCore).removeContextUpdateReceiver(it)
        }
        assertThat(testedFeature.rumContextUpdateReceivers).isEmpty()
    }

    @Test
    fun `M reset data writer W onStop()`() {
        // Given
        testedFeature.onInitialize(appContext.mockInstance)

        // When
        testedFeature.onStop()

        // Then
        assertThat(testedFeature.dataWriter).isInstanceOf(NoOpDataWriter::class.java)
    }

    @Test
    fun `M stop active timeseries before resetting writer W onStop()`() {
        // Given
        testedFeature.onInitialize(appContext.mockInstance)
        val mockDatadogMonitor = mock<DatadogRumMonitor>()
        GlobalRumMonitor.clear()
        GlobalRumMonitor.registerIfAbsent(mockDatadogMonitor, mockSdkCore)

        var writerAtStopTime: DataWriter<Any>? = null
        doAnswer {
            writerAtStopTime = testedFeature.dataWriter
        }.whenever(mockDatadogMonitor).stop()

        // When
        testedFeature.onStop()

        // Then
        verify(mockDatadogMonitor).stop()
        assertThat(writerAtStopTime).isNotNull
        assertThat(writerAtStopTime).isNotInstanceOf(NoOpDataWriter::class.java)
        assertThat(testedFeature.dataWriter).isInstanceOf(NoOpDataWriter::class.java)
    }

    @Test
    fun `M wire timeseries factory W initialize { timeseries enabled }`(
        @IntForgery(min = 2, max = 128) fakeBufferSize: Int,
        @LongForgery(min = 1L, max = 1000L) fakeIntervalMs: Long
    ) {
        // Given
        fakeConfiguration = fakeConfiguration.copy(
            timeseriesConfiguration = TimeseriesConfiguration(
                TimeseriesConfiguration.DEFAULT.collectTypes,
                bufferSize = fakeBufferSize,
                samplingIntervalMs = fakeIntervalMs,
                viewTransitionDelayMs = TimeseriesConfiguration.BACKGROUND_TRANSITION_DELAY_MS
            )
        )
        testedFeature = RumFeature(
            mockSdkCore,
            fakeApplicationId.toString(),
            fakeConfiguration,
            lateCrashReporterFactory = { mockLateCrashReporter }
        )

        // When
        testedFeature.onInitialize(appContext.mockInstance)

        // Then
        val timeseriesCollector = testedFeature.timeseriesCollector
        check(timeseriesCollector is DefaultTimeseriesCollector)
        val looper = timeseriesCollector
            .getFieldValue<Looper, DefaultTimeseriesCollector>("looper")
        assertThat(
            looper.getFieldValue<ScheduledExecutorService, Looper>("scheduledExecutorService")
        ).isSameAs(testedFeature.schedulerExecutorService)

        val sessionRegistry = timeseriesCollector
            .getFieldValue<CollectedTimeseriesSessionRegistry, DefaultTimeseriesCollector>("sessionRegistry")

        val pipelinesFactory = timeseriesCollector
            .getFieldValue<PipelineFactory, DefaultTimeseriesCollector>("pipelinesFactory")
        assertThat(
            pipelinesFactory.getFieldValue<CollectedTimeseriesSessionRegistry, PipelineFactory>("sessionRegistry")
        ).isSameAs(sessionRegistry)
        assertThat(pipelinesFactory.getFieldValue<InsightsCollector, PipelineFactory>("insightsCollector"))
            .isSameAs(testedFeature.insightsCollector)
        assertThat(pipelinesFactory.getFieldValue<DataWriter<*>, PipelineFactory>("dataWriter"))
            .isSameAs(testedFeature.dataWriter)
        assertThat(pipelinesFactory.getFieldValue<TimeseriesConfiguration, PipelineFactory>("configuration"))
            .isSameAs(fakeConfiguration.timeseriesConfiguration)
        assertThat(
            pipelinesFactory.getFieldValue<InfoProvider<*>, PipelineFactory>("batteryInfoProvider")
        )
            .isSameAs(testedFeature.batteryInfoProvider)
        assertThat(
            pipelinesFactory.getFieldValue<InfoProvider<*>, PipelineFactory>("displayInfoProvider")
        )
            .isSameAs(testedFeature.displayInfoProvider)
    }

    @Test
    fun `M not wire timeseries factory and warn W initialize { timeseries enabled, non-Application context }`() {
        // Given
        fakeConfiguration = fakeConfiguration.copy(
            timeseriesConfiguration = TimeseriesConfiguration.DEFAULT
        )
        testedFeature = RumFeature(
            mockSdkCore,
            fakeApplicationId.toString(),
            fakeConfiguration,
            lateCrashReporterFactory = { mockLateCrashReporter }
        )
        val stubNonApplicationContext = mock<Context>()
        whenever(stubNonApplicationContext.contentResolver) doReturn mock<ContentResolver>()
        val mockResources = mock<Resources>()
        whenever(stubNonApplicationContext.resources) doReturn mockResources
        whenever(mockResources.configuration) doReturn mock()
        whenever(stubNonApplicationContext.applicationContext) doReturn mock<Application>()

        // When
        testedFeature.onInitialize(stubNonApplicationContext)

        // Then
        assertThat(testedFeature.timeseriesCollector).isInstanceOf(NoOpTimeseriesCollector::class.java)
        mockSdkCore.internalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.USER,
            "Rum feature should have been initialized with android.app.Application context, " +
                "but ${stubNonApplicationContext.javaClass.name} is given"
        )
    }

    @Test
    fun `M register process lifecycle monitor W onInitialize() { timeseries disabled }`() {
        // Given
        fakeConfiguration = fakeConfiguration.copy(timeseriesConfiguration = null)
        testedFeature = RumFeature(
            mockSdkCore,
            fakeApplicationId.toString(),
            fakeConfiguration,
            lateCrashReporterFactory = { mockLateCrashReporter }
        )

        // When
        testedFeature.onInitialize(appContext.mockInstance)

        // Then
        val processLifecycleMonitor = checkNotNull(testedFeature.processLifecycleMonitor)
        verify(appContext.mockInstance).registerActivityLifecycleCallbacks(processLifecycleMonitor)
    }

    @Test
    fun `M check session expiry before notifying timeseries W onStarted()`() {
        // Given
        testedFeature.onInitialize(appContext.mockInstance)
        val mockTimeseriesCollector = mock<TimeseriesCollector>()
        testedFeature.timeseriesCollector = mockTimeseriesCollector
        val callback = checkNotNull(testedFeature.processLifecycleMonitor).callback

        // When
        callback.onStarted()

        // Then
        inOrder(mockRumMonitor, mockTimeseriesCollector) {
            verify(mockRumMonitor).checkSessionExpiry()
            verify(mockTimeseriesCollector).onUiVisible()
        }
    }

    @Test
    fun `M notify timeseries W onStarted() { no RUM monitor registered }`() {
        // Given
        testedFeature.onInitialize(appContext.mockInstance)
        GlobalRumMonitor.clear()
        val mockTimeseriesCollector = mock<TimeseriesCollector>()
        testedFeature.timeseriesCollector = mockTimeseriesCollector
        val callback = checkNotNull(testedFeature.processLifecycleMonitor).callback

        // When
        callback.onStarted()

        // Then
        verify(mockTimeseriesCollector).onUiVisible()
    }

    @Test
    fun `M notify timeseries without checking session expiry W onStopped()`() {
        // Given
        testedFeature.onInitialize(appContext.mockInstance)
        val mockTimeseriesCollector = mock<TimeseriesCollector>()
        testedFeature.timeseriesCollector = mockTimeseriesCollector
        val callback = checkNotNull(testedFeature.processLifecycleMonitor).callback

        // When
        callback.onStopped()

        // Then
        verify(mockTimeseriesCollector).onUiHidden()
        verify(mockRumMonitor, never()).checkSessionExpiry()
    }

    @Test
    fun `M unregister process lifecycle monitor W onStop()`() {
        // Given
        testedFeature.onInitialize(appContext.mockInstance)
        val listener = checkNotNull(testedFeature.processLifecycleMonitor)

        // When
        testedFeature.onStop()

        // Then
        verify(appContext.mockInstance).unregisterActivityLifecycleCallbacks(listener)
        assertThat(testedFeature.processLifecycleMonitor).isNull()
    }

    @Test
    fun `M initialize scheduler executor W initialize { frequency = NEVER and timeseries enabled }`() {
        // Given
        fakeConfiguration = fakeConfiguration.copy(
            vitalsMonitorUpdateFrequency = VitalsUpdateFrequency.NEVER,
            slowFramesConfiguration = null,
            timeseriesConfiguration = TimeseriesConfiguration.DEFAULT
        )
        testedFeature = RumFeature(
            mockSdkCore,
            fakeApplicationId.toString(),
            fakeConfiguration,
            lateCrashReporterFactory = { mockLateCrashReporter }
        )

        // When
        testedFeature.onInitialize(appContext.mockInstance)

        // Then: timeseries sampling needs a real executor even when vitals are disabled.
        assertThat(testedFeature.schedulerExecutorService)
            .isNotInstanceOf(NoOpScheduledExecutorService::class.java)
    }

    @Test
    fun `M remove associated monitor W onStop()`() {
        // Given
        testedFeature.onInitialize(appContext.mockInstance)
        GlobalRumMonitor.registerIfAbsent(mockRumMonitor, mockSdkCore)

        // When
        testedFeature.onStop()

        // Then
        assertThat(GlobalRumMonitor.isRegistered(mockSdkCore)).isFalse
        assertThat(GlobalRumMonitor.get(mockSdkCore)).isInstanceOf(NoOpAdvancedRumMonitor::class.java)
    }

    @Test
    fun `M keep heatmap identifier registry instance W onStop()`() {
        // Session Replay holds a direct reference to the registry obtained via unwrap().
        // Resetting the registry on stop would leave SR writing to an orphaned instance.

        // Given
        testedFeature.onInitialize(appContext.mockInstance)
        val registryBeforeStop = testedFeature.heatmapIdentifierRegistry

        // When
        testedFeature.onStop()

        // Then
        assertThat(testedFeature.heatmapIdentifierRegistry)
            .isSameAs(registryBeforeStop)
    }

    @Test
    fun `M keep same heatmap identifier registry instance W onStop() + onInitialize()`() {
        // SR holds a direct reference from the first init. Re-initializing must reuse the
        // same instance so SR's cached reference stays valid.

        // Given
        testedFeature.onInitialize(appContext.mockInstance)
        val registryAfterFirstInit = testedFeature.heatmapIdentifierRegistry

        // When
        testedFeature.onStop()
        testedFeature.onInitialize(appContext.mockInstance)

        // Then
        assertThat(testedFeature.heatmapIdentifierRegistry).isSameAs(registryAfterFirstInit)
    }

    @ParameterizedTest
    @EnumSource(VitalsUpdateFrequency::class, names = ["NEVER"], mode = EnumSource.Mode.EXCLUDE)
    fun `M initialize scheduler executor W initialize { frequency != NEVER }()`(
        fakeFrequency: VitalsUpdateFrequency
    ) {
        // Given
        fakeConfiguration = fakeConfiguration.copy(
            vitalsMonitorUpdateFrequency = fakeFrequency
        )
        testedFeature = RumFeature(
            mockSdkCore,
            fakeApplicationId.toString(),
            fakeConfiguration,
            lateCrashReporterFactory = { mockLateCrashReporter }
        )

        // When
        testedFeature.onInitialize(appContext.mockInstance)

        // Then
        argumentCaptor<Runnable> {
            verify(mockScheduledExecutorService, times(2)).schedule(
                capture(),
                eq(fakeFrequency.periodInMs),
                eq(TimeUnit.MILLISECONDS)
            )
            allValues.forEach {
                assertThat(it).isInstanceOf(VitalReaderRunnable::class.java)
            }
        }
    }

    @Test
    fun `M not initialize scheduler executor W initialize { frequency = NEVER }()`() {
        // Given
        fakeConfiguration = fakeConfiguration.copy(
            vitalsMonitorUpdateFrequency = VitalsUpdateFrequency.NEVER,
            timeseriesConfiguration = null
        )
        testedFeature = RumFeature(
            mockSdkCore,
            fakeApplicationId.toString(),
            fakeConfiguration,
            lateCrashReporterFactory = { mockLateCrashReporter }
        )

        // When
        testedFeature.onInitialize(appContext.mockInstance)

        // Then
        assertThat(testedFeature.schedulerExecutorService)
            .isInstanceOf(NoOpScheduledExecutorService::class.java)
    }

    @Test
    fun `M initialize non-fatal ANR tracking  W initialize { trackNonFatalAnrs = true }()`() {
        // Given
        fakeConfiguration = fakeConfiguration.copy(
            trackNonFatalAnrs = true
        )
        testedFeature = RumFeature(
            mockSdkCore,
            fakeApplicationId.toString(),
            fakeConfiguration,
            lateCrashReporterFactory = { mockLateCrashReporter }
        )

        // When
        testedFeature.onInitialize(appContext.mockInstance)

        // Then
        assertThat(testedFeature.anrDetectorRunnable)
            .isNotNull()
    }

    @Test
    fun `M not initialize non-fatal ANR tracking  W initialize { trackNonFatalAnrs = false }()`() {
        // Given
        fakeConfiguration = fakeConfiguration.copy(
            trackNonFatalAnrs = false
        )
        testedFeature = RumFeature(
            mockSdkCore,
            fakeApplicationId.toString(),
            fakeConfiguration,
            lateCrashReporterFactory = { mockLateCrashReporter }
        )

        // When
        testedFeature.onInitialize(appContext.mockInstance)

        // Then
        assertThat(testedFeature.anrDetectorRunnable)
            .isNull()
    }

    @Test
    fun `M shut down scheduler executor W onStop()`() {
        // Given
        testedFeature.onInitialize(appContext.mockInstance)
        val mockSchedulerExecutorService: ScheduledThreadPoolExecutor = mock()
        testedFeature.schedulerExecutorService = mockSchedulerExecutorService

        // When
        testedFeature.onStop()

        // Then
        verify(mockSchedulerExecutorService).shutdownNow()
    }

    @Test
    fun `M reset scheduler executor W onStop()`() {
        // Given
        testedFeature.onInitialize(appContext.mockInstance)

        // When
        testedFeature.onStop()

        // Then
        assertThat(testedFeature.schedulerExecutorService)
            .isInstanceOf(NoOpScheduledExecutorService::class.java)
    }

    @Test
    fun `M reset vital monitors W onStop()`() {
        // Given
        testedFeature.onInitialize(appContext.mockInstance)

        // When
        testedFeature.onStop()

        // Then
        assertThat(testedFeature.cpuVitalMonitor).isInstanceOf(NoOpVitalMonitor::class.java)
        assertThat(testedFeature.memoryVitalMonitor).isInstanceOf(NoOpVitalMonitor::class.java)
        assertThat(testedFeature.frameRateVitalMonitor).isInstanceOf(NoOpVitalMonitor::class.java)
    }

    @Test
    fun `M enable RUM debugging W enableDebugging()`() {
        // Given
        testedFeature.onInitialize(appContext.mockInstance)

        // When
        testedFeature.enableDebugging(mockRumMonitor)

        // Then
        assertThat(testedFeature.debugActivityLifecycleListener).isNotNull
        verify(testedFeature.appContext as Application)
            .registerActivityLifecycleCallbacks(testedFeature.debugActivityLifecycleListener)
    }

    @Test
    fun `M enable RUM debugging only once W enableDebugging()`() {
        // Given
        testedFeature.onInitialize(appContext.mockInstance)

        // When
        testedFeature.enableDebugging(mockRumMonitor)
        testedFeature.enableDebugging(mockRumMonitor)

        // Then
        assertThat(testedFeature.debugActivityLifecycleListener).isNotNull
        verify(testedFeature.appContext as Application)
            .registerActivityLifecycleCallbacks(testedFeature.debugActivityLifecycleListener)
    }

    @Test
    fun `M enable RUM debugging W enableDebugging(){RUM feature is not yet initialized}`() {
        // When
        testedFeature.enableDebugging(mockRumMonitor)

        // Then
        assertThat(testedFeature.debugActivityLifecycleListener).isNull()
    }

    @Test
    fun `M disable RUM debugging W disableDebugging()`() {
        // Given
        testedFeature.onInitialize(appContext.mockInstance)
        testedFeature.enableDebugging(mockRumMonitor)
        val listener = testedFeature.debugActivityLifecycleListener

        // When
        testedFeature.disableDebugging()

        // Then
        assertThat(testedFeature.debugActivityLifecycleListener).isNull()
        verify(testedFeature.appContext as Application)
            .unregisterActivityLifecycleCallbacks(listener)
    }

    @Test
    fun `M remove debug overlay W disableDebugging() {on main thread}`() {
        // Given
        val mockHandler: Handler = mock()
        testedFeature = RumFeature(
            mockSdkCore,
            fakeApplicationId.toString(),
            fakeConfiguration,
            lateCrashReporterFactory = { mockLateCrashReporter },
            handler = mockHandler
        )
        testedFeature.onInitialize(appContext.mockInstance)
        testedFeature.enableDebugging(mockRumMonitor)
        val mockParent: ViewGroup = mock()
        val mockContainer: LinearLayout = mock()
        whenever(mockContainer.parent) doReturn mockParent
        checkNotNull(testedFeature.debugActivityLifecycleListener).rumViewsContainer = mockContainer

        // When
        testedFeature.disableDebugging()

        // Then
        verify(mockParent).removeView(mockContainer)
        verify(mockRumMonitor).setDebugListener(null)
        verifyNoInteractions(mockHandler)
    }

    @Test
    fun `M post debug overlay removal to handler W disableDebugging() {not on main thread}`() {
        // Given
        val mockHandler: Handler = mock()
        whenever(mockHandler.post(any())) doAnswer {
            it.getArgument(0, Runnable::class.java).run()
            true
        }
        testedFeature = RumFeature(
            mockSdkCore,
            fakeApplicationId.toString(),
            fakeConfiguration,
            lateCrashReporterFactory = { mockLateCrashReporter },
            handler = mockHandler
        )
        testedFeature.onInitialize(appContext.mockInstance)
        testedFeature.enableDebugging(mockRumMonitor)
        val mockParent: ViewGroup = mock()
        val mockContainer: LinearLayout = mock()
        whenever(mockContainer.parent) doReturn mockParent
        checkNotNull(testedFeature.debugActivityLifecycleListener).rumViewsContainer = mockContainer

        // When
        Thread { testedFeature.disableDebugging() }.apply {
            start()
            join()
        }

        // Then
        inOrder(mockRumMonitor, mockHandler, mockParent) {
            verify(mockRumMonitor).setDebugListener(null)
            verify(mockHandler).post(any())
            verify(mockParent).removeView(mockContainer)
        }
    }

    @Test
    fun `M disable RUM debugging W onStop()`() {
        // Given
        testedFeature.onInitialize(appContext.mockInstance)
        testedFeature.enableDebugging(mockRumMonitor)
        val listener = testedFeature.debugActivityLifecycleListener

        // When
        testedFeature.onStop()

        // Then
        assertThat(testedFeature.debugActivityLifecycleListener).isNull()
        verify(testedFeature.appContext as Application)
            .unregisterActivityLifecycleCallbacks(listener)
    }

    // region FeatureEventReceiver#onReceive

    @Test
    fun `M log dev warning and do nothing else W onReceive() { unknown type }`() {
        // When
        testedFeature.onReceive(Any())

        // Then
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.USER,
            RumFeature.UNSUPPORTED_EVENT_TYPE.format(
                Locale.US,
                Any()::class.java.canonicalName
            )
        )

        verifyNoInteractions(mockRumMonitor)
    }

    @Test
    fun `M log dev warning and do nothing else W onReceive() { unknown type property value }`(
        forge: Forge
    ) {
        // Given
        val event = mapOf(
            "type" to forge.anAlphabeticalString()
        )

        // When
        testedFeature.onReceive(event)

        // Then
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.USER,
            RumFeature.UNKNOWN_EVENT_TYPE_PROPERTY_VALUE.format(
                Locale.US,
                event["type"]
            )
        )

        verifyNoInteractions(mockRumMonitor)
    }

    @Test
    fun `M call addError with ANRException using supplied stack W onReceive(ProfilingAnrDetectedEvent)`(
        @Forgery fakeEvent: ProfilingAnrDetectedEvent
    ) {
        // When
        testedFeature.onReceive(fakeEvent)

        // Then
        val throwableCaptor = argumentCaptor<Throwable>()
        val attributesCaptor = argumentCaptor<Map<String, Any?>>()
        verify(mockRumMonitor).addError(
            eq(ANRDetectorRunnable.ANR_MESSAGE),
            eq(RumErrorSource.SOURCE),
            throwableCaptor.capture(),
            attributesCaptor.capture()
        )
        val throwable = throwableCaptor.firstValue
        assertThat(throwable).isInstanceOf(ANRException::class.java)
        assertThat(throwable.stackTrace.toList()).isEqualTo(fakeEvent.anrThreadStack)

        assertThat(attributesCaptor.firstValue[RumAttributes.INTERNAL_TIMESTAMP])
            .isEqualTo(fakeEvent.detectedAtMs)
        assertThat(attributesCaptor.firstValue[RumAttributes.INTERNAL_TRIGGERED_BY_PROFILING] as Boolean)
            .isTrue()

        @Suppress("UNCHECKED_CAST")
        val attached = attributesCaptor.firstValue[RumAttributes.INTERNAL_ALL_THREADS] as List<ThreadDump>
        assertThat(attached).hasSize(fakeEvent.allThreads.size + 1)
        val mainDump = attached.first()
        assertThat(mainDump.name).isEqualTo(fakeEvent.anrThreadName)
        assertThat(mainDump.state).isEqualTo(fakeEvent.anrThreadState.asString())
        assertThat(mainDump.stack).isEqualTo(throwable.loggableStackTrace())
        assertThat(mainDump.crashed).isFalse
        attached.drop(1).zip(fakeEvent.allThreads).forEach { (mapped, original) ->
            assertThat(mapped.name).isEqualTo(original.name)
            assertThat(mapped.state).isEqualTo(original.state.asString())
            assertThat(mapped.stack).isEqualTo(original.stack)
            assertThat(mapped.crashed).isFalse
        }
    }

    @Test
    fun `M include only main thread in _dd_error_threads W onReceive(ProfilingAnrDetectedEvent) {empty allThreads}`(
        @Forgery fakeEvent: ProfilingAnrDetectedEvent
    ) {
        // Given
        val eventWithNoOtherThreads = fakeEvent.copy(allThreads = emptyList())

        // When
        testedFeature.onReceive(eventWithNoOtherThreads)

        // Then
        val throwableCaptor = argumentCaptor<Throwable>()
        val attributesCaptor = argumentCaptor<Map<String, Any?>>()
        verify(mockRumMonitor).addError(
            eq(ANRDetectorRunnable.ANR_MESSAGE),
            eq(RumErrorSource.SOURCE),
            throwableCaptor.capture(),
            attributesCaptor.capture()
        )
        val throwable = throwableCaptor.firstValue

        assertThat(attributesCaptor.firstValue[RumAttributes.INTERNAL_TIMESTAMP])
            .isEqualTo(eventWithNoOtherThreads.detectedAtMs)

        @Suppress("UNCHECKED_CAST")
        val attached = attributesCaptor.firstValue[RumAttributes.INTERNAL_ALL_THREADS] as List<ThreadDump>
        assertThat(attached).hasSize(1)
        val mainDump = attached.first()
        assertThat(mainDump.name).isEqualTo(eventWithNoOtherThreads.anrThreadName)
        assertThat(mainDump.state).isEqualTo(eventWithNoOtherThreads.anrThreadState.asString())
        assertThat(mainDump.stack).isEqualTo(throwable.loggableStackTrace())
        assertThat(mainDump.crashed).isFalse
    }

    // endregion

    // region FeatureEventReceiver#onReceive + JVM crash

    @Test
    fun `M add crash W onReceive() { JVM crash event }`(
        @Forgery fakeThreads: List<ThreadDump>,
        forge: Forge
    ) {
        // Given
        testedFeature.onInitialize(appContext.mockInstance)
        val fakeThrowable = forge.aThrowable()
        val fakeMessage = forge.anAlphabeticalString()
        val event = JvmCrash.Rum(
            message = fakeMessage,
            throwable = fakeThrowable,
            threads = fakeThreads
        )

        // When
        testedFeature.onReceive(event)

        // Then
        verify(mockRumMonitor).addCrash(
            fakeMessage,
            RumErrorSource.SOURCE,
            fakeThrowable,
            fakeThreads
        )
        verifySlowFramesListenerLogMessage()
    }

    // endregion

    @Test
    fun `M forward to RUM NDK crash event handler W onReceive() { NDK crash event }`(
        @LongForgery fakeTimestamp: Long,
        @StringForgery fakeSignalName: String,
        @StringForgery fakeMessage: String,
        @StringForgery fakeStacktrace: String,
        @Forgery fakeViewEventJson: JsonObject
    ) {
        // Given
        testedFeature.onInitialize(appContext.mockInstance)
        val event = mutableMapOf(
            "type" to "ndk_crash",
            "timestamp" to fakeTimestamp,
            "signalName" to fakeSignalName,
            "stacktrace" to fakeStacktrace,
            "message" to fakeMessage,
            "lastViewEvent" to fakeViewEventJson
        )

        // When
        testedFeature.onReceive(event)

        // Then
        verify(mockLateCrashReporter)
            .handleNdkCrashEvent(
                event,
                testedFeature.dataWriter
            )
        verifySlowFramesListenerLogMessage()
        verifyNoInteractions(mockRumMonitor)
    }

    @Test
    fun `M consume last fatal ANR crash W consumeLastFatalAnr()`(
        @Forgery fakeViewEventJson: JsonObject,
        forge: Forge
    ) {
        // Given
        val appExitInfo = forge.anApplicationExitInfoList(mustInclude = ApplicationExitInfo.REASON_ANR)

        val mockActivityManager = mock<ActivityManager>()
        whenever(
            mockActivityManager.getHistoricalProcessExitReasons(null, 0, 0)
        ) doReturn appExitInfo
        whenever(
            appContext.mockInstance.getSystemService(Context.ACTIVITY_SERVICE)
        ) doReturn mockActivityManager
        val mockExecutor = mockSameThreadExecutorService()
        whenever(mockSdkCore.lastViewEvent) doReturn fakeViewEventJson
        testedFeature.onInitialize(appContext.mockInstance)

        // When
        testedFeature.consumeLastFatalAnr(mockExecutor)

        // Then
        verify(mockLateCrashReporter)
            .handleAnrCrash(
                appExitInfo.first { it.reason == ApplicationExitInfo.REASON_ANR },
                fakeViewEventJson,
                testedFeature.dataWriter
            )
    }

    @Test
    fun `M not consume last fatal ANR crash W consumeLastFatalAnr() { no last view event }`(
        forge: Forge
    ) {
        // Given
        val appExitInfo = forge.anApplicationExitInfoList(mustInclude = ApplicationExitInfo.REASON_ANR)

        val mockActivityManager = mock<ActivityManager>()
        whenever(
            mockActivityManager.getHistoricalProcessExitReasons(null, 0, 0)
        ) doReturn appExitInfo
        whenever(
            appContext.mockInstance.getSystemService(Context.ACTIVITY_SERVICE)
        ) doReturn mockActivityManager
        val mockExecutor = mockSameThreadExecutorService()
        whenever(mockSdkCore.lastViewEvent) doReturn null
        testedFeature.onInitialize(appContext.mockInstance)

        // When
        testedFeature.consumeLastFatalAnr(mockExecutor)

        // Then
        verifyNoInteractions(mockLateCrashReporter)
        mockInternalLogger.verifyLog(
            InternalLogger.Level.INFO,
            InternalLogger.Target.USER,
            RumFeature.NO_LAST_RUM_VIEW_EVENT_AVAILABLE,
            mode = atLeastOnce()
        )
    }

    @Test
    fun `M not consume last fatal ANR crash W consumeLastFatalAnr() { no known ANR exit }`(
        @Forgery fakeViewEventJson: JsonObject,
        forge: Forge
    ) {
        // Given
        val appExitInfo = forge.anApplicationExitInfoList()
            .filter { it.reason != ApplicationExitInfo.REASON_ANR }

        val mockActivityManager = mock<ActivityManager>()
        whenever(
            mockActivityManager.getHistoricalProcessExitReasons(null, 0, 0)
        ) doReturn appExitInfo
        whenever(
            appContext.mockInstance.getSystemService(Context.ACTIVITY_SERVICE)
        ) doReturn mockActivityManager
        val mockExecutor = mockSameThreadExecutorService()
        whenever(mockSdkCore.lastViewEvent) doReturn fakeViewEventJson
        testedFeature.onInitialize(appContext.mockInstance)

        // When
        testedFeature.consumeLastFatalAnr(mockExecutor)

        // Then
        verifySlowFramesListenerLogMessage()
        verifyNoInteractions(mockLateCrashReporter)
    }

    @Test
    fun `M log error W consumeLastFatalAnr() { error getting historical exit reasons }`(
        forge: Forge
    ) {
        // Given
        val mockActivityManager = mock<ActivityManager>()
        val exceptionThrown = forge.anException()
        whenever(
            mockActivityManager.getHistoricalProcessExitReasons(null, 0, 0)
        ) doThrow exceptionThrown
        whenever(
            appContext.mockInstance.getSystemService(Context.ACTIVITY_SERVICE)
        ) doReturn mockActivityManager
        val mockExecutor = mockSameThreadExecutorService()
        testedFeature.onInitialize(appContext.mockInstance)

        // When
        testedFeature.consumeLastFatalAnr(mockExecutor)

        // Then
        verifyNoInteractions(mockLateCrashReporter)
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            InternalLogger.Target.MAINTAINER,
            RumFeature.FAILED_TO_GET_HISTORICAL_EXIT_REASONS,
            exceptionThrown
        )
    }

    @Test
    fun `M return true W isTrackNonFatalAnrsEnabledByDefault() { Android Q and below }`() {
        // Given
        val mockBuildSdkVersionProvider = mock<BuildSdkVersionProvider>()
        whenever(mockBuildSdkVersionProvider.isAtLeastR) doReturn false

        // When
        val isEnabled = RumFeature.isTrackNonFatalAnrsEnabledByDefault(mockBuildSdkVersionProvider)

        // Then
        assertThat(isEnabled).isTrue()
    }

    @Test
    fun `M return false W isTrackNonFatalAnrsEnabledByDefault() { Android R and above }`() {
        // Given
        val mockBuildSdkVersionProvider = mock<BuildSdkVersionProvider>()
        whenever(mockBuildSdkVersionProvider.isAtLeastR) doReturn true

        // When
        val isEnabled = RumFeature.isTrackNonFatalAnrsEnabledByDefault(mockBuildSdkVersionProvider)

        // Then
        assertThat(isEnabled).isFalse()
    }

    // region FeatureEventReceiver#onReceive + logger error

    @Test
    fun `M add error W onReceive() { logger error event }`(
        forge: Forge
    ) {
        // Given
        testedFeature.onInitialize(appContext.mockInstance)
        val fakeThrowable = forge.aNullable { forge.aThrowable() }
        val fakeMessage = forge.anAlphabeticalString()
        val fakeAttributes = forge.aNullable { forge.exhaustiveAttributes() }
        val event = mutableMapOf(
            "type" to "logger_error",
            "message" to fakeMessage,
            "throwable" to fakeThrowable,
            "attributes" to fakeAttributes
        )

        // When
        testedFeature.onReceive(event)

        // Then
        verify(mockRumMonitor).addError(
            fakeMessage,
            RumErrorSource.LOGGER,
            fakeThrowable,
            fakeAttributes?.toMap() ?: emptyMap()
        )

        verifySlowFramesListenerLogMessage()
    }

    @Test
    fun `M log dev warning W onReceive() { logger error event + missing message field }`(
        forge: Forge
    ) {
        // Given
        val fakeThrowable = forge.aNullable { forge.aThrowable() }
        val fakeAttributes = forge.aNullable { forge.exhaustiveAttributes() }
        val event = mutableMapOf(
            "type" to "logger_error",
            "throwable" to fakeThrowable,
            "attributes" to fakeAttributes
        )

        // When
        testedFeature.onReceive(event)

        // Then
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            listOf(InternalLogger.Target.USER, InternalLogger.Target.TELEMETRY),
            RumFeature.LOG_ERROR_EVENT_MISSING_MANDATORY_FIELDS
        )

        verifyNoInteractions(mockRumMonitor)
    }

    @Test
    fun `M add error with stacktrace W onReceive() { logger error with stacktrace event }`(
        forge: Forge
    ) {
        // Given
        testedFeature.onInitialize(appContext.mockInstance)
        val fakeStacktrace = forge.aNullable { forge.anAlphabeticalString() }
        val fakeMessage = forge.anAlphabeticalString()
        val fakeAttributes = forge.aNullable { forge.exhaustiveAttributes() }
        val event = mutableMapOf(
            "type" to "logger_error_with_stacktrace",
            "message" to fakeMessage,
            "stacktrace" to fakeStacktrace,
            "attributes" to fakeAttributes
        )

        // When
        testedFeature.onReceive(event)

        // Then
        verify(mockRumMonitor).addErrorWithStacktrace(
            fakeMessage,
            RumErrorSource.LOGGER,
            fakeStacktrace,
            fakeAttributes?.toMap() ?: emptyMap()
        )

        verifySlowFramesListenerLogMessage()
    }

    @Test
    fun `M log dev warning W onReceive() {logger error event with stacktrace + missing message field}`(
        forge: Forge
    ) {
        // Given
        val fakeThrowable = forge.aNullable { forge.aThrowable() }
        val fakeAttributes = forge.aNullable { forge.exhaustiveAttributes() }

        val event = mutableMapOf(
            "type" to "logger_error_with_stacktrace",
            "throwable" to fakeThrowable,
            "attributes" to fakeAttributes
        )

        // When
        testedFeature.onReceive(event)

        // Then
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            listOf(InternalLogger.Target.USER, InternalLogger.Target.TELEMETRY),
            RumFeature.LOG_ERROR_WITH_STACKTRACE_EVENT_MISSING_MANDATORY_FIELDS
        )

        verifyNoInteractions(mockRumMonitor)
    }

    // endregion

    // region FeatureEventReceiver#onReceive + webview notification

    @Test
    fun `M notify webview event received W onReceive() {webview event received}`() {
        // Given
        testedFeature.onInitialize(appContext.mockInstance)
        val event = mapOf(
            "type" to "web_view_ingested_notification"
        )

        // When
        testedFeature.onReceive(event)

        // Then
        verify(mockRumMonitor).sendWebViewEvent()
        verifySlowFramesListenerLogMessage()
    }

    // endregion

    // region FeatureEventReceiver#onReceive + telemetry event

    @Test
    fun `M handle telemetry event W onReceive()`(
        @Forgery fakeInternalTelemetryEvent: InternalTelemetryEvent
    ) {
        // Given
        testedFeature.onInitialize(appContext.mockInstance)

        // When
        testedFeature.onReceive(fakeInternalTelemetryEvent)

        // Then
        verify(mockRumMonitor).sendTelemetryEvent(fakeInternalTelemetryEvent)
        verifyNoMoreInteractions(mockRumMonitor)
        verifySlowFramesListenerLogMessage()
    }

    // endregion

    // region FeatureEventReceiver#onReceive + flag events

    @Test
    fun `M call addFeatureFlagEvaluation W onReceive() { RumFlagEvaluationMessage }`(forge: Forge) {
        // Given
        testedFeature.onInitialize(appContext.mockInstance)
        val fakeFlagKey = forge.anAlphabeticalString()
        val fakeValue = forge.anAsciiString()
        val fakeEvent = RumFlagEvaluationMessage(
            flagKey = fakeFlagKey,
            value = fakeValue
        )

        // When
        testedFeature.onReceive(fakeEvent)

        // Then
        verify(mockRumMonitor).addFeatureFlagEvaluation(
            name = fakeFlagKey,
            value = fakeValue
        )
    }

    // endregion

    // region infoProviders

    @Test
    fun `M have noop accessibility classes W onInitialize { collectAccessibility not set or explicit false }`() {
        // Given
        val configWithoutAccessibility = fakeConfiguration.copy(
            collectAccessibility = false
        )
        testedFeature = RumFeature(
            mockSdkCore,
            fakeApplicationId.toString(),
            configWithoutAccessibility,
            lateCrashReporterFactory = { mockLateCrashReporter }
        )

        // When
        testedFeature.onInitialize(appContext.mockInstance)

        // Then
        assertThat(testedFeature.accessibilityReader).isInstanceOf(NoOpAccessibilityReader::class.java)
    }

    @Test
    fun `M set accessibility classes to implementation W onInitialize { collectAccessibility set true }`() {
        // Given
        val configWithAccessibility = fakeConfiguration.copy(
            collectAccessibility = true
        )
        testedFeature = RumFeature(
            mockSdkCore,
            fakeApplicationId.toString(),
            configWithAccessibility,
            lateCrashReporterFactory = { mockLateCrashReporter }
        )

        // When
        testedFeature.onInitialize(appContext.mockInstance)

        // Then
        assertThat(testedFeature.accessibilityReader).isInstanceOf(DefaultAccessibilityReader::class.java)
    }

    @Test
    fun `M cleanup accessibility classes W onStop`() {
        // Given
        val configWithoutAccessibility = fakeConfiguration.copy(
            collectAccessibility = true
        )
        testedFeature = RumFeature(
            mockSdkCore,
            fakeApplicationId.toString(),
            configWithoutAccessibility,
            lateCrashReporterFactory = { mockLateCrashReporter }
        )

        testedFeature.onInitialize(appContext.mockInstance)

        // When
        testedFeature.onStop()

        // Then
        assertThat(testedFeature.accessibilityReader).isInstanceOf(NoOpAccessibilityReader::class.java)
    }

    @Test
    fun `M setup BatteryInfoProvider W onInitialize`() {
        // When
        testedFeature.onInitialize(appContext.mockInstance)

        // Then
        assertThat(testedFeature.batteryInfoProvider).isInstanceOf(DefaultBatteryInfoProvider::class.java)
    }

    @Test
    fun `M cleanup BatteryInfoProvider W onStop`() {
        // Given
        testedFeature.onInitialize(appContext.mockInstance)

        // When
        testedFeature.onStop()

        // Then
        assertThat(testedFeature.batteryInfoProvider).isInstanceOf(InfoProvider::class.java)
    }

    @Test
    fun `M setup DisplayInfoProvider W onInitialize`() {
        // When
        testedFeature.onInitialize(appContext.mockInstance)

        // Then
        assertThat(testedFeature.displayInfoProvider).isInstanceOf(DefaultDisplayInfoProvider::class.java)
    }

    @Test
    fun `M cleanup DisplayInfoProvider W onStop`() {
        // Given
        testedFeature.onInitialize(appContext.mockInstance)

        // When
        testedFeature.onStop()

        // Then
        assertThat(testedFeature.displayInfoProvider).isInstanceOf(InfoProvider::class.java)
    }

    @Test
    fun `M set initialized to true W onInitialize`() {
        // Before
        assertThat(testedFeature.initialized).isFalse()

        // When
        testedFeature.onInitialize(appContext.mockInstance)

        // Then
        assertThat(testedFeature.initialized).isTrue()
    }

    @Test
    fun `M set initialized to false W onStop`() {
        // When
        testedFeature.onInitialize(appContext.mockInstance)

        // Then
        assertThat(testedFeature.initialized).isTrue()

        // When
        testedFeature.onStop()

        // Then
        assertThat(testedFeature.initialized).isFalse()
    }

    @Test
    fun `M destroy startup detector directly W onStop() {on main thread}`() {
        // Given
        val mockHandler: Handler = mock()
        val mockDetector: RumAppStartupDetector = mock()
        testedFeature = RumFeature(
            mockSdkCore,
            fakeApplicationId.toString(),
            fakeConfiguration,
            lateCrashReporterFactory = { mockLateCrashReporter },
            handler = mockHandler
        )
        testedFeature.onInitialize(appContext.mockInstance)
        testedFeature.rumAppStartupDetector = mockDetector

        // When
        testedFeature.onStop()

        // Then
        verify(mockDetector).destroy()
        verifyNoInteractions(mockHandler)
    }

    @Test
    fun `M post destroy to handler W onStop() {not on main thread}`() {
        // Given
        val mockHandler: Handler = mock()
        whenever(mockHandler.post(any())) doAnswer {
            it.getArgument(0, Runnable::class.java).run()
            true
        }

        val mockDetector: RumAppStartupDetector = mock()
        testedFeature = RumFeature(
            mockSdkCore,
            fakeApplicationId.toString(),
            fakeConfiguration,
            lateCrashReporterFactory = { mockLateCrashReporter },
            handler = mockHandler
        )
        testedFeature.onInitialize(appContext.mockInstance)
        testedFeature.rumAppStartupDetector = mockDetector

        // When
        Thread { testedFeature.onStop() }.apply {
            start()
            join()
        }

        // Then
        inOrder(mockHandler, mockDetector) {
            verify(mockHandler).post(any())
            verify(mockDetector).destroy()
            verifyNoMoreInteractions()
        }
    }

    @Test
    fun `M register memory over-budget monitor W onInitialize() {CinnamonBun2+}`() {
        // Given
        val mockBuildSdkVersionProvider: BuildSdkVersionProvider = mock {
            on { isAtLeastCinnamonBun2 } doReturn true
        }
        val mockMemoryBudgetManager: MemoryBudgetManager = mock()
        whenever(appContext.mockInstance.getSystemService(MemoryBudgetManager::class.java)) doReturn
            mockMemoryBudgetManager
        testedFeature = RumFeature(
            mockSdkCore,
            fakeApplicationId.toString(),
            fakeConfiguration,
            lateCrashReporterFactory = { mockLateCrashReporter },
            buildSdkVersionProvider = mockBuildSdkVersionProvider
        )

        // When
        testedFeature.onInitialize(appContext.mockInstance)

        // Then
        assertThat(testedFeature.memoryOverBudgetMonitor)
            .isInstanceOf(RumMemoryOverBudgetMonitor::class.java)
        val listenerCaptor = argumentCaptor<MemoryBudgetManager.OnOverBudgetListener>()
        verify(mockMemoryBudgetManager).registerProcessOverBudgetListener(any(), listenerCaptor.capture())

        // When
        testedFeature.onStop()

        // Then
        verify(mockMemoryBudgetManager).unregisterProcessOverBudgetListener(listenerCaptor.firstValue)
        assertThat(testedFeature.memoryOverBudgetMonitor)
            .isInstanceOf(NoOpMemoryOverBudgetMonitor::class.java)
    }

    @Test
    fun `M initialize scheduler executor W onInitialize() {CinnamonBun2+, vitals NEVER, timeseries null}`() {
        // Given
        val mockBuildSdkVersionProvider: BuildSdkVersionProvider = mock {
            on { isAtLeastCinnamonBun2 } doReturn true
        }
        val configWithoutVitalsOrTimeseries = fakeConfiguration.copy(
            vitalsMonitorUpdateFrequency = VitalsUpdateFrequency.NEVER,
            timeseriesConfiguration = null
        )
        testedFeature = RumFeature(
            mockSdkCore,
            fakeApplicationId.toString(),
            configWithoutVitalsOrTimeseries,
            lateCrashReporterFactory = { mockLateCrashReporter },
            buildSdkVersionProvider = mockBuildSdkVersionProvider
        )

        // When
        testedFeature.onInitialize(appContext.mockInstance)

        // Then
        assertThat(testedFeature.schedulerExecutorService)
            .isSameAs(mockScheduledExecutorService)
    }

    @Test
    fun `M use noop memory over-budget monitor W onInitialize() {below CinnamonBun2}`() {
        // Given
        val mockBuildSdkVersionProvider: BuildSdkVersionProvider = mock {
            on { isAtLeastCinnamonBun2 } doReturn false
        }
        testedFeature = RumFeature(
            mockSdkCore,
            fakeApplicationId.toString(),
            fakeConfiguration,
            lateCrashReporterFactory = { mockLateCrashReporter },
            buildSdkVersionProvider = mockBuildSdkVersionProvider
        )

        // When
        testedFeature.onInitialize(appContext.mockInstance)

        // Then
        assertThat(testedFeature.memoryOverBudgetMonitor)
            .isInstanceOf(NoOpMemoryOverBudgetMonitor::class.java)
        verify(appContext.mockInstance, never()).getSystemService(MemoryBudgetManager::class.java)
    }

    @Test
    fun `M unregister and reset memory over-budget monitor before stopping monitor W onStop()`() {
        // Given
        val mockMemoryOverBudgetMonitor: MemoryOverBudgetMonitor = mock()
        testedFeature.onInitialize(appContext.mockInstance)
        testedFeature.memoryOverBudgetMonitor = mockMemoryOverBudgetMonitor

        // When
        testedFeature.onStop()

        // Then
        inOrder(mockMemoryOverBudgetMonitor, mockRumMonitor) {
            verify(mockMemoryOverBudgetMonitor).unregister()
            verify(mockRumMonitor).stop()
        }
        assertThat(testedFeature.memoryOverBudgetMonitor)
            .isInstanceOf(NoOpMemoryOverBudgetMonitor::class.java)
    }

    @Test
    fun `M isolate memory over-budget monitors across sdkCore instances W onInitialize() + onStop() {CinnamonBun2+}`(
        @LongForgery(min = 1L) fakeBudgetBytes: Long,
        @LongForgery(min = 1L) fakeUsageBytes: Long
    ) {
        // Given
        val mockBuildSdkVersionProvider: BuildSdkVersionProvider = mock {
            on { isAtLeastCinnamonBun2 } doReturn true
        }
        val mockMemoryBudgetManager: MemoryBudgetManager = mock {
            on { processCurrentUsageBytes } doReturn fakeUsageBytes
        }
        whenever(appContext.mockInstance.getSystemService(MemoryBudgetManager::class.java)) doReturn
            mockMemoryBudgetManager
        whenever(mockScheduledExecutorService.execute(any())) doAnswer {
            it.getArgument<Runnable>(0).run()
        }

        val mockSecondScheduledExecutorService: ScheduledExecutorService = mock {
            on { execute(any()) } doAnswer { invocation ->
                invocation.getArgument<Runnable>(0).run()
            }
        }
        val mockSecondSdkCore: InternalSdkCore = mock {
            on { internalLogger } doReturn mock()
            on { timeProvider } doReturn mock()
            on { createScheduledExecutorService(any()) } doReturn mockSecondScheduledExecutorService
        }
        val mockSecondRumMonitor: AdvancedRumMonitor = mock()
        GlobalRumMonitor.registerIfAbsent(mockSecondRumMonitor, mockSecondSdkCore)

        val firstFeature = RumFeature(
            mockSdkCore,
            fakeApplicationId.toString(),
            fakeConfiguration,
            lateCrashReporterFactory = { mockLateCrashReporter },
            buildSdkVersionProvider = mockBuildSdkVersionProvider
        )
        val secondFeature = RumFeature(
            mockSecondSdkCore,
            fakeApplicationId.toString(),
            fakeConfiguration,
            lateCrashReporterFactory = { mockLateCrashReporter },
            buildSdkVersionProvider = mockBuildSdkVersionProvider
        )

        // When
        firstFeature.onInitialize(appContext.mockInstance)
        secondFeature.onInitialize(appContext.mockInstance)
        val listenerCaptor = argumentCaptor<MemoryBudgetManager.OnOverBudgetListener>()
        verify(mockMemoryBudgetManager, times(2))
            .registerProcessOverBudgetListener(any(), listenerCaptor.capture())

        firstFeature.onStop()
        listenerCaptor.secondValue.onOverBudget(fakeBudgetBytes)

        // Then
        verify(mockMemoryBudgetManager).unregisterProcessOverBudgetListener(listenerCaptor.firstValue)
        verify(mockMemoryBudgetManager, never()).unregisterProcessOverBudgetListener(listenerCaptor.secondValue)
        verify(mockSecondRumMonitor).addError(
            eq(
                "${RumMemoryOverBudgetMonitor.MEMORY_OVER_BUDGET_ERROR_MESSAGE} " +
                    "(usage: $fakeUsageBytes bytes, budget: $fakeBudgetBytes bytes)"
            ),
            eq(RumErrorSource.SOURCE),
            eq(null),
            any()
        )
        verify(mockRumMonitor, never()).addError(any(), any(), any(), any())
    }

    // endregion

    private fun verifyFrameStateAggregatorInitialized(
        anyMatchPredicate: Predicate<FrameStateListener> = Predicate { true },
        noneMatchPredicate: Predicate<FrameStateListener> = Predicate { false }
    ) {
        assertThat(testedFeature.frameStatesAggregator).isNotNull
        val frameStatesAggregator = testedFeature.frameStatesAggregator as FrameStatesAggregator
        verify(appContext.mockInstance).registerActivityLifecycleCallbacks(frameStatesAggregator)
        assertThat(frameStatesAggregator.frameStateListeners).anyMatch(anyMatchPredicate)
        assertThat(frameStatesAggregator.frameStateListeners).noneMatch(noneMatchPredicate)
    }

    private fun verifySlowFramesListenerLogMessage(message: String = SLOW_FRAMES_MONITORING_ENABLED_MESSAGE) {
        mockInternalLogger.verifyLog(
            InternalLogger.Level.INFO,
            InternalLogger.Target.USER,
            message
        )
    }

    private fun Forge.anApplicationExitInfoList(
        mustInclude: Int? = null
    ): List<ApplicationExitInfo> {
        val appExitInfos = aList {
            mock<ApplicationExitInfo>().apply {
                whenever(reason) doReturn anApplicationExitInfoReason()
            }
        }.toMutableList()
        if (mustInclude != null && !appExitInfos.any { it.reason == mustInclude }) {
            appExitInfos[anElementFrom(appExitInfos.indices.toList())] =
                mock<ApplicationExitInfo>().apply {
                    whenever(reason) doReturn mustInclude
                }
        }
        return appExitInfos
    }

    private fun Forge.anApplicationExitInfoReason(): Int {
        return anElementFrom(
            ApplicationExitInfo.REASON_UNKNOWN,
            ApplicationExitInfo.REASON_EXIT_SELF,
            ApplicationExitInfo.REASON_SIGNALED,
            ApplicationExitInfo.REASON_LOW_MEMORY,
            ApplicationExitInfo.REASON_CRASH,
            ApplicationExitInfo.REASON_CRASH_NATIVE,
            ApplicationExitInfo.REASON_ANR,
            ApplicationExitInfo.REASON_INITIALIZATION_FAILURE,
            ApplicationExitInfo.REASON_PERMISSION_CHANGE,
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE,
            ApplicationExitInfo.REASON_USER_REQUESTED,
            ApplicationExitInfo.REASON_USER_STOPPED,
            ApplicationExitInfo.REASON_DEPENDENCY_DIED,
            ApplicationExitInfo.REASON_OTHER,
            ApplicationExitInfo.REASON_FREEZER,
            ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE,
            ApplicationExitInfo.REASON_PACKAGE_UPDATED
        )
    }

    private fun mockSameThreadExecutorService(): ExecutorService {
        return mock<ExecutorService>().apply {
            whenever(execute(any())) doAnswer {
                it.getArgument<Runnable>(0).run()
            }
        }
    }

    companion object {
        val appContext = ApplicationContextTestConfiguration(Application::class.java)
        private val mainLooper = MainLooperTestConfiguration()

        @TestConfigurationsProvider
        @JvmStatic
        fun getTestConfigurations(): List<TestConfiguration> {
            return listOf(appContext, mainLooper)
        }
    }
}
