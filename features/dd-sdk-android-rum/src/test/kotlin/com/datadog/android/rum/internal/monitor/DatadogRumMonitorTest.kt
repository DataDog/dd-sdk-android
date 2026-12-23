/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.rum.internal.monitor

import android.app.Activity
import android.app.ActivityManager
import android.os.Handler
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.context.DatadogContext
import com.datadog.android.api.context.TimeInfo
import com.datadog.android.api.feature.EventWriteScope
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureScope
import com.datadog.android.api.storage.DataWriter
import com.datadog.android.core.InternalSdkCore
import com.datadog.android.core.feature.event.ThreadDump
import com.datadog.android.core.internal.net.FirstPartyHostHeaderTypeResolver
import com.datadog.android.core.sampling.DeterministicSampler
import com.datadog.android.core.sampling.Sampler
import com.datadog.android.heatmaps.CrossPlatformHeatmapActionData
import com.datadog.android.internal.FeatureContextKeys
import com.datadog.android.internal.attributes.LocalAttribute
import com.datadog.android.internal.attributes.ViewScopeInstrumentationType
import com.datadog.android.internal.rum.RumContext
import com.datadog.android.internal.rum.RumSessionState
import com.datadog.android.internal.telemetry.InternalTelemetryEvent
import com.datadog.android.rum.DdRumContentProvider
import com.datadog.android.rum.ExperimentalRumApi
import com.datadog.android.rum.RumActionType
import com.datadog.android.rum.RumAttributes
import com.datadog.android.rum.RumErrorSource
import com.datadog.android.rum.RumPerformanceMetric
import com.datadog.android.rum.RumResourceKind
import com.datadog.android.rum.RumResourceMethod
import com.datadog.android.rum.RumSessionListener
import com.datadog.android.rum.RumSessionType
import com.datadog.android.rum.configuration.ViewEventWriteConfig
import com.datadog.android.rum.event.ViewEventMapper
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
import com.datadog.android.rum.internal.domain.scope.RumViewManagerScope
import com.datadog.android.rum.internal.domain.scope.RumViewScope
import com.datadog.android.rum.internal.domain.state.ViewUIPerformanceReport
import com.datadog.android.rum.internal.heatmaps.NativeHeatmapActionData
import com.datadog.android.rum.internal.instrumentation.insights.InsightsCollector
import com.datadog.android.rum.internal.metric.SessionMetricDispatcher
import com.datadog.android.rum.internal.metric.slowframes.SlowFramesListener
import com.datadog.android.rum.internal.monitor.DatadogRumMonitor.Companion.OPERATION_ERROR_INVALID_NAME
import com.datadog.android.rum.internal.monitor.DatadogRumMonitor.Companion.OPERATION_ERROR_INVALID_NAME_CHARACTERS
import com.datadog.android.rum.internal.monitor.DatadogRumMonitor.Companion.OPERATION_ERROR_INVALID_OPERATION_KEY
import com.datadog.android.rum.internal.startup.RumStartupScenario
import com.datadog.android.rum.internal.timeseries.NoOpTimeseriesCollector
import com.datadog.android.rum.internal.vitals.VitalMonitor
import com.datadog.android.rum.metric.interactiontonextview.LastInteractionIdentifier
import com.datadog.android.rum.metric.networksettled.InitialResourceIdentifier
import com.datadog.android.rum.model.ActionEvent
import com.datadog.android.rum.model.ErrorEvent
import com.datadog.android.rum.model.ResourceEvent
import com.datadog.android.rum.operations.FailureReason
import com.datadog.android.rum.operations.OperationOptions
import com.datadog.android.rum.resource.ResourceId
import com.datadog.android.rum.utils.forge.Configurator
import com.datadog.android.telemetry.internal.TelemetryEventHandler
import com.datadog.android.utils.verifyApiUsage
import com.datadog.android.utils.verifyLog
import com.datadog.tools.unit.forge.aThrowable
import com.datadog.tools.unit.forge.exhaustiveAttributes
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.AdvancedForgery
import fr.xgouchet.elmyr.annotation.BoolForgery
import fr.xgouchet.elmyr.annotation.DoubleForgery
import fr.xgouchet.elmyr.annotation.FloatForgery
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.annotation.IntForgery
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.annotation.MapForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.annotation.StringForgeryType
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.RepeatedTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.isNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.same
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.lang.ref.WeakReference
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(Configurator::class)
internal class DatadogRumMonitorTest {

    private lateinit var testedMonitor: DatadogRumMonitor

    @Mock
    lateinit var mockApplicationScope: RumApplicationScope

    @Mock
    lateinit var mockWriter: DataWriter<Any>

    @Mock
    lateinit var mockHandler: Handler

    @Mock
    lateinit var mockAccessibilityInfoProvider: InfoProvider<AccessibilityInfo>

    @Mock
    lateinit var mockViewEventMapper: ViewEventMapper

    @Mock
    lateinit var mockBatteryInfoProvider: InfoProvider<BatteryInfo>

    @Mock
    lateinit var mockDisplayInfoProvider: InfoProvider<DisplayInfo>

    @Mock
    private lateinit var mockInsightsCollector: InsightsCollector

    @Mock
    lateinit var mockResolver: FirstPartyHostHeaderTypeResolver

    @Mock
    lateinit var mockCpuVitalMonitor: VitalMonitor

    @Mock
    lateinit var mockMemoryVitalMonitor: VitalMonitor

    @Mock
    lateinit var mockFrameRateVitalMonitor: VitalMonitor

    @Mock
    lateinit var mockSessionListener: RumSessionListener

    @Mock
    lateinit var mockTelemetryEventHandler: TelemetryEventHandler

    @Mock
    lateinit var mockSessionEndedMetricDispatcher: SessionMetricDispatcher

    @Mock
    lateinit var mockSdkCore: InternalSdkCore

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @Mock
    lateinit var mockExecutorService: ExecutorService

    @Mock
    lateinit var mockNetworkSettledResourceIdentifier: InitialResourceIdentifier

    @Mock
    lateinit var mockLastInteractionIdentifier: LastInteractionIdentifier

    @Mock
    lateinit var mockSlowFramesListener: SlowFramesListener

    @Mock
    lateinit var mockRumFeatureScope: FeatureScope

    @Mock
    lateinit var mockEventWriteScope: EventWriteScope

    @Mock
    lateinit var mockSessionSampler: Sampler<String>

    @StringForgery(regex = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    lateinit var fakeApplicationId: String

    @StringForgery
    lateinit var fakeApplicationPackageName: String

    lateinit var fakeAttributes: Map<String, Any?>

    @FloatForgery(min = 0f, max = 100f)
    var fakeSampleRate: Float = 0f

    @LongForgery(TIMESTAMP_MIN, TIMESTAMP_MAX)
    var fakeTimestamp: Long = 0L

    @BoolForgery
    var fakeBackgroundTrackingEnabled: Boolean = false

    @BoolForgery
    var fakeTrackFrustrations: Boolean = true

    @Forgery
    lateinit var fakeTimeInfo: TimeInfo

    @Forgery
    lateinit var fakeBatteryInfo: BatteryInfo

    @Forgery
    lateinit var fakeDisplayInfo: DisplayInfo

    @Forgery
    lateinit var fakeViewUIPerformanceReport: ViewUIPerformanceReport

    @Forgery
    lateinit var fakeDatadogContext: DatadogContext

    private var fakeRumSessionType: RumSessionType? = null

    private var eventTimeMs: Long = 0L

    @BeforeEach
    fun `set up`(forge: Forge) {
        eventTimeMs = forge.aLong(min = 0L)

        whenever(mockExecutorService.execute(any<Runnable>())) doAnswer {
            it.getArgument<Runnable>(0).run()
        }
        whenever(mockExecutorService.submit(any<Runnable>())) doAnswer {
            it.getArgument<Runnable>(0).run()
            mock<Future<*>>()
        }
        whenever(mockExecutorService.submit(any<Callable<RumContext?>>())) doAnswer {
            val rumContext = it.getArgument<Callable<RumContext?>>(0).call()
            mock<Future<RumContext?>>().apply { whenever(get()) doReturn rumContext }
        }

        whenever(mockSdkCore.internalLogger) doReturn mockInternalLogger
        whenever(mockSdkCore.timeProvider) doReturn mock()
        whenever(mockSdkCore.timeProvider.getDeviceTimestampMillis()) doReturn eventTimeMs
        whenever(mockSdkCore.time) doReturn fakeTimeInfo
        whenever(
            mockSlowFramesListener.resolveReport(any(), any(), any())
        ) doReturn fakeViewUIPerformanceReport.snapshot()
        whenever(mockAccessibilityInfoProvider.getState()) doReturn mock()
        whenever(mockBatteryInfoProvider.getState()) doReturn fakeBatteryInfo
        whenever(mockDisplayInfoProvider.getState()) doReturn fakeDisplayInfo

        whenever(mockSdkCore.getFeature(Feature.RUM_FEATURE_NAME)) doReturn mockRumFeatureScope

        whenever(
            mockRumFeatureScope.withWriteContext(
                eq(
                    setOf(
                        Feature.SESSION_REPLAY_FEATURE_NAME,
                        Feature.PROFILING_FEATURE_NAME,
                        Feature.TRACING_FEATURE_NAME
                    )
                ),
                any()
            )
        ) doAnswer {
            val callback = it.getArgument<(DatadogContext, EventWriteScope) -> Unit>(it.arguments.lastIndex)
            callback.invoke(fakeDatadogContext, mockEventWriteScope)
        }
        whenever(
            mockRumFeatureScope.withWriteContextSync(
                any(),
                any()
            )
        ) doAnswer {
            val callback = it.getArgument<(DatadogContext, EventWriteScope) -> Unit>(it.arguments.lastIndex)
            callback.invoke(fakeDatadogContext, mockEventWriteScope)
            true
        }

        fakeAttributes = forge.exhaustiveAttributes()

        fakeRumSessionType = forge.aNullable { aValueFrom(RumSessionType::class.java) }

        whenever(mockSessionSampler.getSampleRate()).thenReturn(fakeSampleRate)
        whenever(mockApplicationScope.getRumContext()) doReturn forge.getForgery<RumContext>()

        testedMonitor = DatadogRumMonitor(
            applicationId = fakeApplicationId,
            sdkCore = mockSdkCore,
            sessionSampler = mockSessionSampler,
            backgroundTrackingEnabled = fakeBackgroundTrackingEnabled,
            trackFrustrations = fakeTrackFrustrations,
            writer = mockWriter,
            handler = mockHandler,
            telemetryEventHandler = mockTelemetryEventHandler,
            sessionEndedMetricDispatcher = mockSessionEndedMetricDispatcher,
            firstPartyHostHeaderTypeResolver = mockResolver,
            cpuVitalMonitor = mockCpuVitalMonitor,
            memoryVitalMonitor = mockMemoryVitalMonitor,
            frameRateVitalMonitor = mockFrameRateVitalMonitor,
            sessionListener = mockSessionListener,
            executorService = mockExecutorService,
            initialResourceIdentifier = mockNetworkSettledResourceIdentifier,
            lastInteractionIdentifier = mockLastInteractionIdentifier,
            slowFramesListener = mockSlowFramesListener,
            rumSessionTypeOverride = fakeRumSessionType,
            accessibilityInfoProvider = mockAccessibilityInfoProvider,
            batteryInfoProvider = mockBatteryInfoProvider,
            displayInfoProvider = mockDisplayInfoProvider,
            rumSessionScopeStartupManagerFactory = mock(),
            insightsCollector = mockInsightsCollector,
            viewEventMapper = mockViewEventMapper,
            viewEventWriteConfig = ViewEventWriteConfig.FullViewOnlyAtStart,
            appPackageName = fakeApplicationPackageName,
            heatmapIdentifierRegistry = null,
            timeseriesCollector = NoOpTimeseriesCollector()
        )
        testedMonitor.rootScope = mockApplicationScope
    }

    @Test
    fun `creates root scope`() {
        // Given
        testedMonitor = DatadogRumMonitor(
            applicationId = fakeApplicationId,
            sdkCore = mockSdkCore,
            sessionSampler = mockSessionSampler,
            backgroundTrackingEnabled = fakeBackgroundTrackingEnabled,
            trackFrustrations = fakeTrackFrustrations,
            writer = mockWriter,
            handler = mockHandler,
            telemetryEventHandler = mockTelemetryEventHandler,
            sessionEndedMetricDispatcher = mockSessionEndedMetricDispatcher,
            firstPartyHostHeaderTypeResolver = mockResolver,
            cpuVitalMonitor = mockCpuVitalMonitor,
            memoryVitalMonitor = mockMemoryVitalMonitor,
            frameRateVitalMonitor = mockFrameRateVitalMonitor,
            sessionListener = mockSessionListener,
            executorService = mockExecutorService,
            initialResourceIdentifier = mockNetworkSettledResourceIdentifier,
            lastInteractionIdentifier = mockLastInteractionIdentifier,
            slowFramesListener = mockSlowFramesListener,
            rumSessionTypeOverride = fakeRumSessionType,
            accessibilityInfoProvider = mockAccessibilityInfoProvider,
            batteryInfoProvider = mockBatteryInfoProvider,
            displayInfoProvider = mockDisplayInfoProvider,
            rumSessionScopeStartupManagerFactory = mock(),
            insightsCollector = mockInsightsCollector,
            viewEventMapper = mockViewEventMapper,
            viewEventWriteConfig = ViewEventWriteConfig.FullViewOnlyAtStart,
            appPackageName = fakeApplicationPackageName,
            heatmapIdentifierRegistry = null,
            timeseriesCollector = NoOpTimeseriesCollector()
        )

        // When
        val rootScope = testedMonitor.rootScope

        // Then
        assertThat(rootScope.sessionSampler).isSameAs(mockSessionSampler)
        assertThat(rootScope.backgroundTrackingEnabled).isEqualTo(fakeBackgroundTrackingEnabled)
    }

    @Test
    fun `M delegate event to rootScope W startView()`(
        @StringForgery(type = StringForgeryType.ASCII) key: String,
        @StringForgery name: String
    ) {
        // When
        testedMonitor.startView(key, name, fakeAttributes)

        // Then
        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.StartView
            assertThat(event.key).isEqualTo(RumScopeKey.from(key, name))
            assertThat(event.attributes).containsAllEntriesOf(fakeAttributes)
            assertThat(event.eventTime.timestamp).isEqualTo(eventTimeMs)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M extract native instrumentation type from attributes W startView()`(
        @StringForgery(type = StringForgeryType.ASCII) key: String,
        @StringForgery name: String,
        @Forgery fakeNativeType: ViewScopeInstrumentationType.Native
    ) {
        // Given
        val attributes = fakeAttributes + (NATIVE_INSTRUMENTATION_TYPE_KEY to fakeNativeType)

        // When
        testedMonitor.startView(key, name, attributes)

        // Then
        val event = captureStartViewEvent()
        assertThat(event.instrumentationType).isEqualTo(fakeNativeType)
        assertThat(event.attributes).isEqualTo(fakeAttributes)
    }

    @Test
    fun `M extract cross-platform instrumentation type from attributes W startView()`(
        @StringForgery(type = StringForgeryType.ASCII) key: String,
        @StringForgery name: String,
        @StringForgery(regex = "[a-z_]+") fakeCrossPlatformType: String,
        @Forgery fakeNativeType: ViewScopeInstrumentationType.Native
    ) {
        // Given
        val attributes = fakeAttributes +
            (RumAttributes.INTERNAL_INSTRUMENTATION_TYPE to fakeCrossPlatformType) +
            (NATIVE_INSTRUMENTATION_TYPE_KEY to fakeNativeType)

        // When
        testedMonitor.startView(key, name, attributes)

        // Then
        val event = captureStartViewEvent()
        assertThat(event.instrumentationType).isInstanceOf(ViewScopeInstrumentationType.Custom::class.java)
        assertThat(event.instrumentationType?.value).isEqualTo(fakeCrossPlatformType)
        assertThat(event.attributes).isEqualTo(fakeAttributes)
    }

    @Test
    fun `M fall back to native instrumentation type W startView() {blank cross-platform type}`(
        @StringForgery(type = StringForgeryType.ASCII) key: String,
        @StringForgery name: String,
        @StringForgery(type = StringForgeryType.WHITESPACE) fakeBlankType: String,
        @Forgery fakeNativeType: ViewScopeInstrumentationType.Native
    ) {
        // Given
        val attributes = fakeAttributes +
            (RumAttributes.INTERNAL_INSTRUMENTATION_TYPE to fakeBlankType) +
            (NATIVE_INSTRUMENTATION_TYPE_KEY to fakeNativeType)

        // When
        testedMonitor.startView(key, name, attributes)

        // Then
        val event = captureStartViewEvent()
        assertThat(event.instrumentationType).isEqualTo(fakeNativeType)
        assertThat(event.attributes).isEqualTo(fakeAttributes)
    }

    @Test
    fun `M send null for current session W getCurrentSessionId { no session started }`() {
        // Given
        val mockCallback = mock<(String?) -> Unit>()

        // When
        testedMonitor.getCurrentSessionId(mockCallback)

        // Then
        verify(mockCallback).invoke(null)
    }

    @Test
    fun `M send correct sessionId W getCurrentSessionId { session started, sampled in }`() {
        // Given
        testedMonitor = DatadogRumMonitor(
            applicationId = fakeApplicationId,
            sdkCore = mockSdkCore,
            sessionSampler = DeterministicSampler({ _ -> 0uL }, 100f),
            backgroundTrackingEnabled = fakeBackgroundTrackingEnabled,
            trackFrustrations = fakeTrackFrustrations,
            writer = mockWriter,
            handler = mockHandler,
            telemetryEventHandler = mockTelemetryEventHandler,
            sessionEndedMetricDispatcher = mockSessionEndedMetricDispatcher,
            firstPartyHostHeaderTypeResolver = mockResolver,
            cpuVitalMonitor = mockCpuVitalMonitor,
            memoryVitalMonitor = mockMemoryVitalMonitor,
            frameRateVitalMonitor = mockFrameRateVitalMonitor,
            sessionListener = mockSessionListener,
            executorService = mockExecutorService,
            initialResourceIdentifier = mockNetworkSettledResourceIdentifier,
            lastInteractionIdentifier = mockLastInteractionIdentifier,
            slowFramesListener = mockSlowFramesListener,
            rumSessionTypeOverride = fakeRumSessionType,
            accessibilityInfoProvider = mockAccessibilityInfoProvider,
            batteryInfoProvider = mockBatteryInfoProvider,
            displayInfoProvider = mockDisplayInfoProvider,
            rumSessionScopeStartupManagerFactory = mock(),
            insightsCollector = mockInsightsCollector,
            viewEventMapper = mockViewEventMapper,
            viewEventWriteConfig = ViewEventWriteConfig.FullViewOnlyAtStart,
            appPackageName = fakeApplicationPackageName,
            heatmapIdentifierRegistry = null,
            timeseriesCollector = NoOpTimeseriesCollector()
        )
        testedMonitor.start()
        val mockCallback = mock<(String?) -> Unit>()

        // When
        testedMonitor.getCurrentSessionId(mockCallback)

        // Then
        argumentCaptor<String> {
            verify(mockSessionListener).onSessionStarted(capture(), any())
            verify(mockCallback).invoke(firstValue)
            assertThat(firstValue).isNotNull()
        }
    }

    @Test
    fun `M send null sessionId W getCurrentSessionId { session started, sampled out }`() {
        // Given
        testedMonitor = DatadogRumMonitor(
            applicationId = fakeApplicationId,
            sdkCore = mockSdkCore,
            sessionSampler = DeterministicSampler({ _ -> 0uL }, 0f),
            backgroundTrackingEnabled = fakeBackgroundTrackingEnabled,
            trackFrustrations = fakeTrackFrustrations,
            writer = mockWriter,
            handler = mockHandler,
            telemetryEventHandler = mockTelemetryEventHandler,
            sessionEndedMetricDispatcher = mockSessionEndedMetricDispatcher,
            firstPartyHostHeaderTypeResolver = mockResolver,
            cpuVitalMonitor = mockCpuVitalMonitor,
            memoryVitalMonitor = mockMemoryVitalMonitor,
            frameRateVitalMonitor = mockFrameRateVitalMonitor,
            sessionListener = mockSessionListener,
            executorService = mockExecutorService,
            initialResourceIdentifier = mockNetworkSettledResourceIdentifier,
            lastInteractionIdentifier = mockLastInteractionIdentifier,
            slowFramesListener = mockSlowFramesListener,
            rumSessionTypeOverride = fakeRumSessionType,
            accessibilityInfoProvider = mockAccessibilityInfoProvider,
            batteryInfoProvider = mockBatteryInfoProvider,
            displayInfoProvider = mockDisplayInfoProvider,
            rumSessionScopeStartupManagerFactory = mock(),
            insightsCollector = mockInsightsCollector,
            viewEventMapper = mockViewEventMapper,
            viewEventWriteConfig = ViewEventWriteConfig.FullViewOnlyAtStart,
            appPackageName = fakeApplicationPackageName,
            heatmapIdentifierRegistry = null,
            timeseriesCollector = NoOpTimeseriesCollector()
        )
        testedMonitor.start()
        val mockCallback = mock<(String?) -> Unit>()

        // When
        testedMonitor.getCurrentSessionId(mockCallback)

        // Then
        verify(mockCallback).invoke(null)
    }

    @Test
    fun `M delegate event to rootScope W stopView()`(
        @StringForgery(type = StringForgeryType.ASCII) key: String
    ) {
        // When
        testedMonitor.stopView(key, fakeAttributes)

        // Then
        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.StopView
            assertThat(event.key).isEqualTo(RumScopeKey.from(key))
            assertThat(event.attributes).containsAllEntriesOf(fakeAttributes)
            assertThat(event.eventTime.timestamp).isEqualTo(eventTimeMs)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M send TTID from the app start scenario W reportAppDisplayInitialized()`(
        @LongForgery(min = 0L, max = 1_000_000_000L) fakeAppStartNs: Long,
        @LongForgery(min = 1L, max = 1_000_000_000L) fakeDurationNs: Long
    ) {
        // Given
        val fakeScenario = RumStartupScenario.Cold(
            hasSavedInstanceStateBundle = false,
            activity = WeakReference(null),
            appStartActivityOnCreateGapNs = 0L,
            initialTime = Time(0L, fakeAppStartNs)
        )
        testedMonitor.sendAppStartEvent(fakeScenario)

        // When
        testedMonitor.reportAppDisplayInitialized(fakeAppStartNs + fakeDurationNs)

        // Then
        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope, times(2)).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = secondValue as RumRawEvent.AppStartTTIDEvent
            assertThat(event.info.scenario).isSameAs(fakeScenario)
            assertThat(event.info.durationNs).isEqualTo(fakeDurationNs)
        }
    }

    @Test
    fun `M not send TTID W reportAppDisplayInitialized() {timestamp before app start}`(
        @LongForgery(min = 1_000_000_000L, max = 2_000_000_000L) fakeAppStartNs: Long,
        @LongForgery(min = 1L, max = 1_000_000_000L) fakeOffsetNs: Long
    ) {
        // Given
        val fakeScenario = RumStartupScenario.Cold(
            hasSavedInstanceStateBundle = false,
            activity = WeakReference(null),
            appStartActivityOnCreateGapNs = 0L,
            initialTime = Time(0L, fakeAppStartNs)
        )
        testedMonitor.sendAppStartEvent(fakeScenario)

        // When
        testedMonitor.reportAppDisplayInitialized(fakeAppStartNs - fakeOffsetNs)

        // Then
        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )
            assertThat(firstValue).isInstanceOf(RumRawEvent.AppStartEvent::class.java)
        }
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.USER,
            DatadogRumMonitor.REPORT_APP_DISPLAY_INITIALIZED_BEFORE_APP_START
        )
    }

    @Test
    fun `M send TTID W reportAppDisplayInitialized() {valid timestamp after a rejected one}`(
        @LongForgery(min = 1_000_000_000L, max = 2_000_000_000L) fakeAppStartNs: Long,
        @LongForgery(min = 1L, max = 1_000_000_000L) fakeOffsetNs: Long,
        @LongForgery(min = 1L, max = 1_000_000_000L) fakeDurationNs: Long
    ) {
        // Given
        val fakeScenario = RumStartupScenario.Cold(
            hasSavedInstanceStateBundle = false,
            activity = WeakReference(null),
            appStartActivityOnCreateGapNs = 0L,
            initialTime = Time(0L, fakeAppStartNs)
        )
        testedMonitor.sendAppStartEvent(fakeScenario)
        testedMonitor.reportAppDisplayInitialized(fakeAppStartNs - fakeOffsetNs)

        // When
        testedMonitor.reportAppDisplayInitialized(fakeAppStartNs + fakeDurationNs)

        // Then
        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope, times(2)).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )
            val event = secondValue as RumRawEvent.AppStartTTIDEvent
            assertThat(event.info.durationNs).isEqualTo(fakeDurationNs)
        }
    }

    @Test
    fun `M not send TTID W reportAppDisplayInitialized() {no app start}`(
        @LongForgery fakeTimestampNs: Long
    ) {
        // When
        testedMonitor.reportAppDisplayInitialized(fakeTimestampNs)

        // Then
        verify(mockApplicationScope, never()).handleEvent(any(), any(), any(), any())
    }

    @Test
    fun `M delegate event to rootScope W addAction()`(
        @Forgery type: RumActionType,
        @StringForgery name: String
    ) {
        // When
        testedMonitor.addAction(type, name, fakeAttributes)

        // Then
        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.StartAction
            assertThat(event.type).isEqualTo(type)
            assertThat(event.name).isEqualTo(name)
            assertThat(event.waitForStop).isFalse
            assertThat(event.attributes).containsAllEntriesOf(fakeAttributes)
            assertThat(event.eventTime.timestamp).isEqualTo(eventTimeMs)
            assertThat(event.nativeHeatmapActionData).isNull()
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M enqueue StartAction with heatmapData set W addActionWithHeatmap() {heatmapData non-null}`(
        @Forgery type: RumActionType,
        @StringForgery name: String,
        @Forgery fakeHeatmapData: NativeHeatmapActionData
    ) {
        // When
        testedMonitor.addActionWithHeatmap(
            type = type,
            name = name,
            nativeHeatmapActionData = fakeHeatmapData,
            attributes = fakeAttributes
        )

        // Then
        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.StartAction
            assertThat(event.type).isEqualTo(type)
            assertThat(event.name).isEqualTo(name)
            assertThat(event.waitForStop).isFalse
            assertThat(event.attributes).containsAllEntriesOf(fakeAttributes)
            assertThat(event.eventTime.timestamp).isEqualTo(eventTimeMs)
            assertThat(event.nativeHeatmapActionData).isEqualTo(fakeHeatmapData)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M enqueue StartAction with crossPlatformHeatmapActionData set W addActionWithHeatmapAttributes()`(
        @Forgery type: RumActionType,
        @StringForgery name: String,
        @Forgery fakeHeatmapAttributes: CrossPlatformHeatmapActionData
    ) {
        // When
        testedMonitor.addActionWithHeatmapAttributes(
            type = type,
            name = name,
            crossPlatformHeatmapActionData = fakeHeatmapAttributes,
            attributes = fakeAttributes
        )

        // Then
        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.StartAction
            assertThat(event.type).isEqualTo(type)
            assertThat(event.name).isEqualTo(name)
            assertThat(event.waitForStop).isFalse
            assertThat(event.attributes).containsAllEntriesOf(fakeAttributes)
            assertThat(event.nativeHeatmapActionData).isNull()
            assertThat(event.crossPlatformHeatmapActionData).isEqualTo(fakeHeatmapAttributes)
            assertThat(event.appPackageName).isEqualTo(fakeApplicationPackageName)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M return current view URL W getCurrentViewUrl()`(
        @Forgery fakeRumContext: RumContext,
        @Forgery type: RumActionType,
        @StringForgery name: String
    ) {
        // Given
        val fakeContextWithSession = fakeRumContext.copy(
            sessionId = UUID.randomUUID().toString(),
            sessionState = RumSessionState.TRACKED
        )
        val mockSessionScope = mock<RumSessionScope>()
        val mockViewScope = mock<RumViewScope>()
        whenever(mockApplicationScope.activeSession) doReturn mockSessionScope
        whenever(mockSessionScope.activeView) doReturn mockViewScope
        whenever(mockViewScope.getRumContext()) doReturn fakeContextWithSession
        testedMonitor.startAction(type, name, fakeAttributes)

        // When
        val result = testedMonitor.getCurrentViewUrl()

        // Then
        assertThat(result).isEqualTo(fakeContextWithSession.viewUrl)
    }

    @Test
    fun `M return null W getCurrentViewUrl() { no active session }`(
        @Forgery fakeRumContext: RumContext,
        @Forgery type: RumActionType,
        @StringForgery name: String
    ) {
        // Given
        val primeContext = fakeRumContext.copy(
            sessionId = UUID.randomUUID().toString(),
            sessionState = RumSessionState.TRACKED
        )
        val mockSessionScope = mock<RumSessionScope>()
        val mockViewScope = mock<RumViewScope>()
        whenever(mockApplicationScope.activeSession) doReturn mockSessionScope
        whenever(mockSessionScope.activeView) doReturn mockViewScope
        whenever(mockViewScope.getRumContext()) doReturn primeContext
        testedMonitor.startAction(type, name, fakeAttributes)
        whenever(mockApplicationScope.activeSession) doReturn null
        testedMonitor.startAction(type, name, fakeAttributes)

        // When
        val result = testedMonitor.getCurrentViewUrl()

        // Then
        assertThat(result).isNull()
    }

    @Test
    fun `M return null W getCurrentViewUrl() { session exists but has NULL_UUID, not yet sampled in }`(
        @Forgery fakeRumContext: RumContext,
        @Forgery type: RumActionType,
        @StringForgery name: String
    ) {
        // Given
        val primeContext = fakeRumContext.copy(
            sessionId = UUID.randomUUID().toString(),
            sessionState = RumSessionState.TRACKED
        )
        val mockSessionScope = mock<RumSessionScope>()
        val mockViewScope = mock<RumViewScope>()
        whenever(mockApplicationScope.activeSession) doReturn mockSessionScope
        whenever(mockSessionScope.activeView) doReturn mockViewScope
        whenever(mockViewScope.getRumContext()) doReturn primeContext
        testedMonitor.startAction(type, name, fakeAttributes)
        whenever(mockSessionScope.activeView) doReturn null
        whenever(mockSessionScope.getRumContext()) doReturn RumContext(sessionId = RumContext.NULL_UUID)
        testedMonitor.startAction(type, name, fakeAttributes)

        // When
        val result = testedMonitor.getCurrentViewUrl()

        // Then
        assertThat(result).isNull()
    }

    @Test
    fun `M return null W getCurrentViewUrl() { view stopped with no new view started }`(
        @Forgery fakeRumContext: RumContext,
        @Forgery type: RumActionType,
        @StringForgery name: String
    ) {
        // Given
        val primeContext = fakeRumContext.copy(
            sessionId = UUID.randomUUID().toString(),
            sessionState = RumSessionState.TRACKED
        )
        val mockSessionScope = mock<RumSessionScope>()
        val mockViewScope = mock<RumViewScope>()
        whenever(mockApplicationScope.activeSession) doReturn mockSessionScope
        whenever(mockSessionScope.activeView) doReturn mockViewScope
        whenever(mockViewScope.getRumContext()) doReturn primeContext
        testedMonitor.startAction(type, name, fakeAttributes)
        whenever(mockSessionScope.activeView) doReturn null
        whenever(mockSessionScope.getRumContext()) doReturn primeContext.copy(viewUrl = null)
        testedMonitor.startAction(type, name, fakeAttributes)

        // When
        val result = testedMonitor.getCurrentViewUrl()

        // Then
        assertThat(result).isNull()
    }

    @Test
    fun `M delegate event to rootScope W startAction()`(
        @Forgery type: RumActionType,
        @StringForgery name: String
    ) {
        // When
        testedMonitor.startAction(type, name, fakeAttributes)

        // Then
        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.StartAction
            assertThat(event.type).isEqualTo(type)
            assertThat(event.name).isEqualTo(name)
            assertThat(event.waitForStop).isTrue
            assertThat(event.attributes).containsAllEntriesOf(fakeAttributes)
            assertThat(event.eventTime.timestamp).isEqualTo(eventTimeMs)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope W stopAction()`(
        @Forgery type: RumActionType,
        @StringForgery name: String
    ) {
        // When
        testedMonitor.stopAction(type, name, fakeAttributes)

        // Then
        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.StopAction
            assertThat(event.type).isEqualTo(type)
            assertThat(event.name).isEqualTo(name)
            assertThat(event.attributes).containsAllEntriesOf(fakeAttributes)
            assertThat(event.eventTime.timestamp).isEqualTo(eventTimeMs)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope W startResource()`(
        @StringForgery key: String,
        @Forgery method: RumResourceMethod,
        @StringForgery(regex = "http(s?)://[a-z]+\\.com/[a-z]+") url: String
    ) {
        // When
        testedMonitor.startResource(key, method, url, fakeAttributes)

        // Then
        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.StartResource
            assertThat(event.key).isEqualTo(key)
            assertThat(event.method).isEqualTo(method)
            assertThat(event.url).isEqualTo(url)
            assertThat(event.attributes).containsAllEntriesOf(fakeAttributes)
            assertThat(event.eventTime.timestamp).isEqualTo(eventTimeMs)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope W stopResource()`(
        @StringForgery key: String,
        @IntForgery(200, 600) statusCode: Int,
        @LongForgery(0, 1024) size: Long,
        @Forgery kind: RumResourceKind
    ) {
        // When
        testedMonitor.stopResource(key, statusCode, size, kind, fakeAttributes)

        // Then
        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.StopResource
            assertThat(event.key).isEqualTo(key)
            assertThat(event.statusCode).isEqualTo(statusCode.toLong())
            assertThat(event.kind).isEqualTo(kind)
            assertThat(event.size).isEqualTo(size)
            assertThat(event.attributes).containsAllEntriesOf(fakeAttributes)
            assertThat(event.eventTime.timestamp).isEqualTo(eventTimeMs)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope W stopResource() {without status code nor size}`(
        @StringForgery key: String,
        @Forgery kind: RumResourceKind
    ) {
        // When
        testedMonitor.stopResource(key, null, null, kind, fakeAttributes)

        // Then
        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.StopResource
            assertThat(event.key).isEqualTo(key)
            assertThat(event.statusCode).isNull()
            assertThat(event.kind).isEqualTo(kind)
            assertThat(event.size).isNull()
            assertThat(event.attributes).containsAllEntriesOf(fakeAttributes)
            assertThat(event.eventTime.timestamp).isEqualTo(eventTimeMs)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M pass cache delivery out of attributes W stopResource() {cache delivery attributes}`(
        @StringForgery key: String,
        @Forgery kind: RumResourceKind,
        @LongForgery(min = 0) fakeTransferSize: Long,
        forge: Forge
    ) {
        // Given
        val fakeDeliveryType = forge.aValueFrom(ResourceEvent.DeliveryType::class.java)
        val fakeCacheAttributes = mapOf(
            RumAttributes.INTERNAL_RESOURCE_DELIVERY_TYPE to fakeDeliveryType.toJson().asString,
            RumAttributes.INTERNAL_RESOURCE_TRANSFER_SIZE to fakeTransferSize
        )

        // When
        testedMonitor.stopResource(key, null, null, kind, fakeAttributes + fakeCacheAttributes)

        // Then
        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.StopResource
            val cacheDelivery = checkNotNull(event.cacheDelivery) { "Expected a cache delivery" }
            assertThat(cacheDelivery.deliveryType).isEqualTo(fakeDeliveryType)
            assertThat(cacheDelivery.transferSize).isEqualTo(fakeTransferSize)
            assertThat(event.attributes).isEqualTo(fakeAttributes)
        }
    }

    @Test
    fun `M delegate event to rootScope W stopResourceWithError() {throwable}`(
        @StringForgery key: String,
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @IntForgery(200, 600) statusCode: Int,
        @Forgery throwable: Throwable
    ) {
        // When
        testedMonitor.stopResourceWithError(
            key,
            statusCode,
            message,
            source,
            throwable,
            fakeAttributes
        )

        // Then
        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.StopResourceWithError
            assertThat(event.key).isEqualTo(key)
            assertThat(event.statusCode).isEqualTo(statusCode.toLong())
            assertThat(event.message).isEqualTo(message)
            assertThat(event.source).isEqualTo(source)
            assertThat(event.throwable).isEqualTo(throwable)
            assertThat(event.attributes).containsAllEntriesOf(fakeAttributes)
            assertThat(event.eventTime.timestamp).isEqualTo(eventTimeMs)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope W stopResourceWithError() {stacktrace}`(
        @StringForgery key: String,
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @IntForgery(200, 600) statusCode: Int,
        @StringForgery(type = StringForgeryType.ASCII_EXTENDED) stackTrace: String,
        @StringForgery errorType: String
    ) {
        // When
        testedMonitor.stopResourceWithError(
            key,
            statusCode,
            message,
            source,
            stackTrace,
            errorType,
            fakeAttributes
        )

        // Then
        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.StopResourceWithStackTrace
            assertThat(event.key).isEqualTo(key)
            assertThat(event.statusCode).isEqualTo(statusCode.toLong())
            assertThat(event.message).isEqualTo(message)
            assertThat(event.source).isEqualTo(source)
            assertThat(event.stackTrace).isEqualTo(stackTrace)
            assertThat(event.errorType).isEqualTo(errorType)
            assertThat(event.attributes).containsAllEntriesOf(fakeAttributes)
            assertThat(event.eventTime.timestamp).isEqualTo(eventTimeMs)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope W stopResourceWithError() {without status code}`(
        @StringForgery key: String,
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @Forgery throwable: Throwable
    ) {
        // When
        testedMonitor.stopResourceWithError(key, null, message, source, throwable, fakeAttributes)

        // Then
        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.StopResourceWithError
            assertThat(event.key).isEqualTo(key)
            assertThat(event.statusCode).isNull()
            assertThat(event.message).isEqualTo(message)
            assertThat(event.source).isEqualTo(source)
            assertThat(event.throwable).isEqualTo(throwable)
            assertThat(event.attributes).containsAllEntriesOf(fakeAttributes)
            assertThat(event.eventTime.timestamp).isEqualTo(eventTimeMs)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope W startResource()`(
        @Forgery key: ResourceId,
        @Forgery method: RumResourceMethod,
        @StringForgery(regex = "http(s?)://[a-z]+\\.com/[a-z]+") url: String
    ) {
        // When
        testedMonitor.startResource(key, method, url, fakeAttributes)

        // Then
        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.StartResource
            assertThat(event.key).isEqualTo(key)
            assertThat(event.method).isEqualTo(method)
            assertThat(event.url).isEqualTo(url)
            assertThat(event.attributes).containsAllEntriesOf(fakeAttributes)
            assertThat(event.eventTime.timestamp).isEqualTo(eventTimeMs)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope W stopResource()`(
        @Forgery key: ResourceId,
        @IntForgery(200, 600) statusCode: Int,
        @LongForgery(0, 1024) size: Long,
        @Forgery kind: RumResourceKind
    ) {
        // When
        testedMonitor.stopResource(key, statusCode, size, kind, fakeAttributes)

        // Then
        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.StopResource
            assertThat(event.key).isEqualTo(key)
            assertThat(event.statusCode).isEqualTo(statusCode.toLong())
            assertThat(event.kind).isEqualTo(kind)
            assertThat(event.size).isEqualTo(size)
            assertThat(event.attributes).containsAllEntriesOf(fakeAttributes)
            assertThat(event.eventTime.timestamp).isEqualTo(eventTimeMs)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope W stopResource() {without status code nor size}`(
        @Forgery key: ResourceId,
        @Forgery kind: RumResourceKind
    ) {
        // When
        testedMonitor.stopResource(key, null, null, kind, fakeAttributes)

        // Then
        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.StopResource
            assertThat(event.key).isEqualTo(key)
            assertThat(event.statusCode).isNull()
            assertThat(event.kind).isEqualTo(kind)
            assertThat(event.size).isNull()
            assertThat(event.attributes).containsAllEntriesOf(fakeAttributes)
            assertThat(event.eventTime.timestamp).isEqualTo(eventTimeMs)
            assertThat(event.eventTime.timestamp).isEqualTo(eventTimeMs)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M pass cache delivery out of attributes W stopResource() {cache delivery attributes}`(
        @Forgery key: ResourceId,
        @Forgery kind: RumResourceKind,
        @LongForgery(min = 0) fakeTransferSize: Long,
        forge: Forge
    ) {
        // Given
        val fakeDeliveryType = forge.aValueFrom(ResourceEvent.DeliveryType::class.java)
        val fakeCacheAttributes = mapOf(
            RumAttributes.INTERNAL_RESOURCE_DELIVERY_TYPE to fakeDeliveryType.toJson().asString,
            RumAttributes.INTERNAL_RESOURCE_TRANSFER_SIZE to fakeTransferSize
        )

        // When
        testedMonitor.stopResource(key, null, null, kind, fakeAttributes + fakeCacheAttributes)

        // Then
        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.StopResource
            val cacheDelivery = checkNotNull(event.cacheDelivery) { "Expected a cache delivery" }
            assertThat(cacheDelivery.deliveryType).isEqualTo(fakeDeliveryType)
            assertThat(cacheDelivery.transferSize).isEqualTo(fakeTransferSize)
            assertThat(event.attributes).isEqualTo(fakeAttributes)
        }
    }

    @Test
    fun `M delegate event to rootScope W stopResourceWithError() {throwable}`(
        @Forgery key: ResourceId,
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @IntForgery(200, 600) statusCode: Int,
        @Forgery throwable: Throwable
    ) {
        // When
        testedMonitor.stopResourceWithError(
            key,
            statusCode,
            message,
            source,
            throwable,
            fakeAttributes
        )

        // Then
        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.StopResourceWithError
            assertThat(event.key).isEqualTo(key)
            assertThat(event.statusCode).isEqualTo(statusCode.toLong())
            assertThat(event.message).isEqualTo(message)
            assertThat(event.source).isEqualTo(source)
            assertThat(event.throwable).isEqualTo(throwable)
            assertThat(event.attributes).containsAllEntriesOf(fakeAttributes)
            assertThat(event.eventTime.timestamp).isEqualTo(eventTimeMs)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope W stopResourceWithError() {stacktrace}`(
        @Forgery key: ResourceId,
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @IntForgery(200, 600) statusCode: Int,
        @StringForgery(type = StringForgeryType.ASCII_EXTENDED) stackTrace: String,
        @StringForgery errorType: String
    ) {
        // When
        testedMonitor.stopResourceWithError(
            key,
            statusCode,
            message,
            source,
            stackTrace,
            errorType,
            fakeAttributes
        )

        // Then
        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.StopResourceWithStackTrace
            assertThat(event.key).isEqualTo(key)
            assertThat(event.statusCode).isEqualTo(statusCode.toLong())
            assertThat(event.message).isEqualTo(message)
            assertThat(event.source).isEqualTo(source)
            assertThat(event.stackTrace).isEqualTo(stackTrace)
            assertThat(event.errorType).isEqualTo(errorType)
            assertThat(event.attributes).containsAllEntriesOf(fakeAttributes)
            assertThat(event.eventTime.timestamp).isEqualTo(eventTimeMs)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope W stopResourceWithError() {without status code}`(
        @Forgery key: ResourceId,
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @Forgery throwable: Throwable
    ) {
        // When
        testedMonitor.stopResourceWithError(key, null, message, source, throwable, fakeAttributes)

        // Then
        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.StopResourceWithError
            assertThat(event.key).isEqualTo(key)
            assertThat(event.statusCode).isNull()
            assertThat(event.message).isEqualTo(message)
            assertThat(event.source).isEqualTo(source)
            assertThat(event.throwable).isEqualTo(throwable)
            assertThat(event.attributes).containsAllEntriesOf(fakeAttributes)
            assertThat(event.eventTime.timestamp).isEqualTo(eventTimeMs)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope W addError`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @Forgery throwable: Throwable
    ) {
        // When
        testedMonitor.addError(message, source, throwable, fakeAttributes)

        // Then
        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.AddError
            assertThat(event.message).isEqualTo(message)
            assertThat(event.source).isEqualTo(source)
            assertThat(event.throwable).isEqualTo(throwable)
            assertThat(event.stacktrace).isNull()
            assertThat(event.isFatal).isFalse
            assertThat(event.sourceType).isEqualTo(RumErrorSourceType.ANDROID)
            assertThat(event.timeSinceAppStartNs).isNull()
            assertThat(event.attributes).containsAllEntriesOf(fakeAttributes)
            assertThat(event.eventTime.timestamp).isEqualTo(eventTimeMs)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope W addErrorWithStacktrace`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @StringForgery stacktrace: String
    ) {
        // When
        testedMonitor.addErrorWithStacktrace(message, source, stacktrace, fakeAttributes)

        // Then
        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.AddError
            assertThat(event.message).isEqualTo(message)
            assertThat(event.source).isEqualTo(source)
            assertThat(event.throwable).isNull()
            assertThat(event.stacktrace).isEqualTo(stacktrace)
            assertThat(event.isFatal).isFalse
            assertThat(event.sourceType).isEqualTo(RumErrorSourceType.ANDROID)
            assertThat(event.timeSinceAppStartNs).isNull()
            assertThat(event.attributes).containsAllEntriesOf(fakeAttributes)
            assertThat(event.eventTime.timestamp).isEqualTo(eventTimeMs)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope W waitForResourceTiming()`(
        @StringForgery key: String
    ) {
        // When
        testedMonitor.waitForResourceTiming(key)

        // Then
        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue
            check(event is RumRawEvent.WaitForResourceTiming)
            assertThat(event.key).isEqualTo(key)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope W addResourceTiming()`(
        @StringForgery key: String,
        @Forgery timing: ResourceTiming
    ) {
        // When
        testedMonitor.addResourceTiming(key, timing)

        // Then
        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue
            check(event is RumRawEvent.AddResourceTiming)
            assertThat(event.key).isEqualTo(key)
            assertThat(event.timing).isEqualTo(timing)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope W addTiming()`(
        @StringForgery name: String
    ) {
        // When
        testedMonitor.addTiming(name)

        // Then
        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue
            check(event is RumRawEvent.AddCustomTiming)
            assertThat(event.name).isEqualTo(name)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    @OptIn(ExperimentalRumApi::class)
    fun `M delegate event to rootScope W addViewLoadingTime()`(
        @BoolForgery fakeOverwrite: Boolean
    ) {
        testedMonitor.addViewLoadingTime(fakeOverwrite)

        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )
            val event = firstValue
            check(event is RumRawEvent.AddViewLoadingTime)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope W addViewAttributes()`(
        @MapForgery(
            key = AdvancedForgery(string = [StringForgery(StringForgeryType.ALPHABETICAL)]),
            value = AdvancedForgery(string = [StringForgery()])
        ) fakeAttributes: Map<String, String>
    ) {
        testedMonitor.addViewAttributes(fakeAttributes)

        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )
            val event = firstValue
            check(event is RumRawEvent.AddViewAttributes)
            assertThat(event.attributes).isSameAs(fakeAttributes)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope W removeViewAttributes()`(
        @StringForgery fakeAttributes: List<String>
    ) {
        testedMonitor.removeViewAttributes(fakeAttributes)

        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )
            val event = firstValue
            check(event is RumRawEvent.RemoveViewAttributes)
            assertThat(event.attributes).isSameAs(fakeAttributes)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope W addCrash()`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @Forgery throwable: Throwable,
        forge: Forge
    ) {
        // Given
        // the fatal event is handled without the RUM pipeline, so a drained executor changes nothing
        testedMonitor.drainExecutorService()
        val now = System.nanoTime()
        val appStartTimeNs = forge.aLong(min = 0L, max = now)
        whenever(mockSdkCore.appStartTimeNs) doReturn appStartTimeNs

        // When
        testedMonitor.addCrash(message, source, throwable, threads = emptyList())

        // Then
        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.AddError
            assertThat(event.message).isEqualTo(message)
            assertThat(event.source).isEqualTo(source)
            assertThat(event.throwable).isEqualTo(throwable)
            assertThat(event.isFatal).isTrue
            assertThat(event.sourceType).isEqualTo(RumErrorSourceType.ANDROID)
            assertThat(event.timeSinceAppStartNs).isEqualTo(event.eventTime.nanoTime - appStartTimeNs)
            assertThat(event.attributes).isEmpty()
            assertThat(event.eventTime.timestamp).isEqualTo(eventTimeMs)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M include profiling feature context W addCrash() { fatal OutOfMemoryError }`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @StringForgery fakeOomMessage: String
    ) {
        // Given
        val fakeThrowable = OutOfMemoryError(fakeOomMessage)

        // When
        testedMonitor.addCrash(message, source, fakeThrowable, threads = emptyList())

        // Then
        verify(mockRumFeatureScope).withWriteContextSync(
            eq(setOf(Feature.SESSION_REPLAY_FEATURE_NAME, Feature.PROFILING_FEATURE_NAME)),
            any()
        )
    }

    @Test
    fun `M include profiling feature context W addCrash() { fatal wrapped OutOfMemoryError }`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @StringForgery fakeOuterMessage: String,
        @StringForgery fakeOomMessage: String
    ) {
        // Given
        val fakeThrowable = RuntimeException(fakeOuterMessage, OutOfMemoryError(fakeOomMessage))

        // When
        testedMonitor.addCrash(message, source, fakeThrowable, threads = emptyList())

        // Then
        verify(mockRumFeatureScope).withWriteContextSync(
            eq(setOf(Feature.SESSION_REPLAY_FEATURE_NAME, Feature.PROFILING_FEATURE_NAME)),
            any()
        )
    }

    @Test
    fun `M not include profiling feature context W addCrash() { fatal non-OOM error }`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @StringForgery fakeErrorMessage: String
    ) {
        // Given
        val fakeThrowable = RuntimeException(fakeErrorMessage)

        // When
        testedMonitor.addCrash(message, source, fakeThrowable, threads = emptyList())

        // Then
        verify(mockRumFeatureScope).withWriteContextSync(
            eq(setOf(Feature.SESSION_REPLAY_FEATURE_NAME)),
            any()
        )
    }

    @Test
    fun `M delegate crash to rootScope W addCrash() { fatal error whose getCause throws }`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @StringForgery fakeErrorMessage: String,
        @StringForgery fakeCauseErrorMessage: String
    ) {
        // Given
        val fakeThrowable: Throwable = object : RuntimeException(fakeErrorMessage) {
            override val cause: Throwable
                get() = error(fakeCauseErrorMessage)
        }

        // When
        testedMonitor.addCrash(message, source, fakeThrowable, threads = emptyList())

        // Then
        verify(mockRumFeatureScope).withWriteContextSync(
            eq(setOf(Feature.SESSION_REPLAY_FEATURE_NAME)),
            any()
        )
        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )
            val event = firstValue as RumRawEvent.AddError
            assertThat(event.throwable).isSameAs(fakeThrowable)
            assertThat(event.isFatal).isTrue()
        }
    }

    @Test
    fun `M log warning W addCrash() { cannot get write context }`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @Forgery throwable: Throwable
    ) {
        // Given
        whenever(
            mockRumFeatureScope.withWriteContextSync(
                any(),
                any()
            )
        ) doReturn false

        // When
        testedMonitor.addCrash(message, source, throwable, threads = emptyList())

        // Then
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.USER,
            DatadogRumMonitor.CANNOT_WRITE_CRASH_WRITE_CONTEXT_IS_NOT_AVAILABLE
        )
        verifyNoInteractions(mockApplicationScope, mockWriter)
    }

    @Test
    fun `M not hold rootScope lock W addCrash() { fatal error }`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @Forgery throwable: Throwable
    ) {
        // Given
        var rootScopeHeldWhileWaiting = true
        whenever(
            mockRumFeatureScope.withWriteContextSync(
                any(),
                any()
            )
        ) doAnswer {
            rootScopeHeldWhileWaiting = Thread.holdsLock(testedMonitor.rootScope)
            val callback = it.getArgument<(DatadogContext, EventWriteScope) -> Unit>(it.arguments.lastIndex)
            callback.invoke(fakeDatadogContext, mockEventWriteScope)
            true
        }

        // When
        testedMonitor.addCrash(message, source, throwable, threads = emptyList())

        // Then
        assertThat(rootScopeHeldWhileWaiting)
            .withFailMessage(
                "The crashing thread must not hold the rootScope lock while waiting on the context" +
                    " thread — lock-ordering inversion causes a deadlock (RUM-17619)"
            )
            .isFalse()
    }

    @Test
    fun `M not delegate to the RUM executor W addCrash() { fatal error }`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @Forgery throwable: Throwable
    ) {
        // When
        testedMonitor.addCrash(message, source, throwable, threads = emptyList())

        // Then
        // the crash is handled on the context thread: the extra hop would only add latency and expose the
        // event to the RUM executor back-pressure, and ordering is already guaranteed by the context thread
        verify(mockExecutorService, never()).submit(any<Callable<RumContext?>>())
        verify(mockApplicationScope).handleEvent(
            any(),
            same(fakeDatadogContext),
            same(mockEventWriteScope),
            same(mockWriter)
        )
    }

    @Test
    fun `M delegate event to rootScope W start() { application is in foreground }`() {
        // Given
        DdRumContentProvider.processImportance =
            ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND

        // When
        testedMonitor.start()

        // Then
        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            assertThat(firstValue).isInstanceOf(RumRawEvent.SdkInit::class.java)
            with(firstValue as RumRawEvent.SdkInit) {
                assertThat(isAppInForeground).isTrue()
            }
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope W start() { application is not in foreground }`(
        forge: Forge
    ) {
        // Given
        DdRumContentProvider.processImportance = forge.anElementFrom(
            ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE,
            ActivityManager.RunningAppProcessInfo.IMPORTANCE_TOP_SLEEPING,
            @Suppress("DEPRECATION")
            ActivityManager.RunningAppProcessInfo.IMPORTANCE_TOP_SLEEPING_PRE_28,
            ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE,
            ActivityManager.RunningAppProcessInfo.IMPORTANCE_PERCEPTIBLE,
            ActivityManager.RunningAppProcessInfo.IMPORTANCE_PERCEPTIBLE_PRE_26,
            ActivityManager.RunningAppProcessInfo.IMPORTANCE_CANT_SAVE_STATE,
            ActivityManager.RunningAppProcessInfo.IMPORTANCE_SERVICE,
            ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED,
            ActivityManager.RunningAppProcessInfo.IMPORTANCE_GONE
        )

        // When
        testedMonitor.start()

        // Then
        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            assertThat(firstValue).isInstanceOf(RumRawEvent.SdkInit::class.java)
            with(firstValue as RumRawEvent.SdkInit) {
                assertThat(isAppInForeground).isFalse()
            }
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope with timestamp W startView()`(
        @StringForgery(type = StringForgeryType.ASCII) key: String,
        @StringForgery name: String
    ) {
        val attributes = fakeAttributes + (RumAttributes.INTERNAL_TIMESTAMP to fakeTimestamp)

        testedMonitor.startView(key, name, attributes)

        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.StartView
            assertThat(event.eventTime.timestamp).isEqualTo(fakeTimestamp)
            assertThat(event.key).isEqualTo(RumScopeKey.from(key, name))
            assertThat(event.attributes).containsAllEntriesOf(fakeAttributes)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope with timestamp W stopView()`(
        @StringForgery(type = StringForgeryType.ASCII) key: String
    ) {
        val attributes = fakeAttributes + (RumAttributes.INTERNAL_TIMESTAMP to fakeTimestamp)

        testedMonitor.stopView(key, attributes)

        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.StopView
            assertThat(event.eventTime.timestamp).isEqualTo(fakeTimestamp)
            assertThat(event.key).isEqualTo(RumScopeKey.from(key))
            assertThat(event.attributes).containsAllEntriesOf(fakeAttributes)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope with timestamp W addAction()`(
        @Forgery type: RumActionType,
        @StringForgery name: String
    ) {
        val attributes = fakeAttributes + (RumAttributes.INTERNAL_TIMESTAMP to fakeTimestamp)

        testedMonitor.addAction(type, name, attributes)

        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.StartAction
            assertThat(event.eventTime.timestamp).isEqualTo(fakeTimestamp)
            assertThat(event.type).isEqualTo(type)
            assertThat(event.name).isEqualTo(name)
            assertThat(event.waitForStop).isFalse
            assertThat(event.attributes).containsAllEntriesOf(fakeAttributes)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope with timestamp W startAction()`(
        @Forgery type: RumActionType,
        @StringForgery name: String
    ) {
        val attributes = fakeAttributes + (RumAttributes.INTERNAL_TIMESTAMP to fakeTimestamp)

        testedMonitor.startAction(type, name, attributes)

        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.StartAction
            assertThat(event.eventTime.timestamp).isEqualTo(fakeTimestamp)
            assertThat(event.type).isEqualTo(type)
            assertThat(event.name).isEqualTo(name)
            assertThat(event.waitForStop).isTrue
            assertThat(event.attributes).containsAllEntriesOf(fakeAttributes)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope with timestamp W stopAction()`(
        @Forgery type: RumActionType,
        @StringForgery name: String
    ) {
        val attributes = fakeAttributes + (RumAttributes.INTERNAL_TIMESTAMP to fakeTimestamp)

        testedMonitor.stopAction(type, name, attributes)

        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.StopAction
            assertThat(event.eventTime.timestamp).isEqualTo(fakeTimestamp)
            assertThat(event.type).isEqualTo(type)
            assertThat(event.name).isEqualTo(name)
            assertThat(event.attributes).containsAllEntriesOf(fakeAttributes)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope with timestamp W startResource()`(
        @StringForgery key: String,
        @Forgery method: RumResourceMethod,
        @StringForgery(regex = "http(s?)://[a-z]+\\.com/[a-z]+") url: String
    ) {
        val attributes = fakeAttributes + (RumAttributes.INTERNAL_TIMESTAMP to fakeTimestamp)

        testedMonitor.startResource(key, method, url, attributes)

        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.StartResource
            assertThat(event.eventTime.timestamp).isEqualTo(fakeTimestamp)
            assertThat(event.key).isEqualTo(key)
            assertThat(event.method).isEqualTo(method)
            assertThat(event.url).isEqualTo(url)
            assertThat(event.attributes).containsAllEntriesOf(fakeAttributes)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope with timestamp W stopResource()`(
        @StringForgery key: String,
        @IntForgery(200, 600) statusCode: Int,
        @LongForgery(0, 1024) size: Long,
        @Forgery kind: RumResourceKind
    ) {
        val attributes = fakeAttributes + (RumAttributes.INTERNAL_TIMESTAMP to fakeTimestamp)

        testedMonitor.stopResource(key, statusCode, size, kind, attributes)

        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.StopResource
            assertThat(event.eventTime.timestamp).isEqualTo(fakeTimestamp)
            assertThat(event.key).isEqualTo(key)
            assertThat(event.statusCode).isEqualTo(statusCode.toLong())
            assertThat(event.kind).isEqualTo(kind)
            assertThat(event.size).isEqualTo(size)
            assertThat(event.attributes).containsAllEntriesOf(fakeAttributes)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope with all threads W addError`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @Forgery throwable: Throwable,
        @Forgery allThreads: List<ThreadDump>
    ) {
        val attributes = fakeAttributes + (RumAttributes.INTERNAL_ALL_THREADS to allThreads)

        testedMonitor.addError(message, source, throwable, attributes)

        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.AddError
            assertThat(event.message).isEqualTo(message)
            assertThat(event.source).isEqualTo(source)
            assertThat(event.throwable).isEqualTo(throwable)
            assertThat(event.stacktrace).isNull()
            assertThat(event.isFatal).isFalse
            assertThat(event.sourceType).isEqualTo(RumErrorSourceType.ANDROID)
            assertThat(event.threads).isEqualTo(allThreads)
            assertThat(event.timeSinceAppStartNs).isNull()
            assertThat(event.attributes).containsExactlyEntriesOf(fakeAttributes)
            assertThat(event.eventTime.timestamp).isEqualTo(eventTimeMs)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope with category W addError`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @Forgery category: ErrorEvent.Category,
        @LongForgery(min = 1L) fakeBudgetBytes: Long,
        @LongForgery(min = 1L) fakeUsageBytes: Long
    ) {
        // Given
        val attributes = fakeAttributes + mapOf(
            RumAttributes.INTERNAL_ERROR_CATEGORY to category,
            RumAttributes.INTERNAL_ERROR_MEMORY_BUDGET_BYTES to fakeBudgetBytes,
            RumAttributes.INTERNAL_ERROR_MEMORY_USAGE_BYTES to fakeUsageBytes
        )
        val expectedAttributes = fakeAttributes + mapOf(
            RumAttributes.INTERNAL_ERROR_MEMORY_BUDGET_BYTES to fakeBudgetBytes,
            RumAttributes.INTERNAL_ERROR_MEMORY_USAGE_BYTES to fakeUsageBytes
        )

        // When
        testedMonitor.addError(message, source, null, attributes)

        // Then
        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.AddError
            assertThat(event.message).isEqualTo(message)
            assertThat(event.source).isEqualTo(source)
            assertThat(event.throwable).isNull()
            assertThat(event.stacktrace).isNull()
            assertThat(event.isFatal).isFalse()
            assertThat(event.category).isEqualTo(category)
            assertThat(event.attributes).containsExactlyEntriesOf(expectedAttributes)
            assertThat(event.attributes).doesNotContainKey(RumAttributes.INTERNAL_ERROR_CATEGORY)
            assertThat(event.eventTime.timestamp).isEqualTo(eventTimeMs)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M ignore invalid category attribute W addError`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @StringForgery fakeInvalidCategory: String
    ) {
        // Given
        val attributes = fakeAttributes + (RumAttributes.INTERNAL_ERROR_CATEGORY to fakeInvalidCategory)

        // When
        testedMonitor.addError(message, source, null, attributes)

        // Then
        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.AddError
            assertThat(event.category).isNull()
            assertThat(event.attributes).containsExactlyEntriesOf(fakeAttributes)
            assertThat(event.attributes).doesNotContainKey(RumAttributes.INTERNAL_ERROR_CATEGORY)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope with timestamp W addError`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @Forgery throwable: Throwable
    ) {
        val attributes = fakeAttributes + (RumAttributes.INTERNAL_TIMESTAMP to fakeTimestamp)

        testedMonitor.addError(message, source, throwable, attributes)

        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.AddError
            assertThat(event.eventTime.timestamp).isEqualTo(fakeTimestamp)
            assertThat(event.message).isEqualTo(message)
            assertThat(event.source).isEqualTo(source)
            assertThat(event.throwable).isEqualTo(throwable)
            assertThat(event.stacktrace).isNull()
            assertThat(event.isFatal).isFalse
            assertThat(event.sourceType).isEqualTo(RumErrorSourceType.ANDROID)
            assertThat(event.timeSinceAppStartNs).isNull()
            assertThat(event.attributes).containsAllEntriesOf(fakeAttributes)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope with timestamp W addErrorWithStacktrace`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @StringForgery stacktrace: String
    ) {
        val attributes = fakeAttributes + (RumAttributes.INTERNAL_TIMESTAMP to fakeTimestamp)

        testedMonitor.addErrorWithStacktrace(message, source, stacktrace, attributes)

        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.AddError
            assertThat(event.eventTime.timestamp).isEqualTo(fakeTimestamp)
            assertThat(event.message).isEqualTo(message)
            assertThat(event.source).isEqualTo(source)
            assertThat(event.throwable).isNull()
            assertThat(event.stacktrace).isEqualTo(stacktrace)
            assertThat(event.isFatal).isFalse
            assertThat(event.sourceType).isEqualTo(RumErrorSourceType.ANDROID)
            assertThat(event.timeSinceAppStartNs).isNull()
            assertThat(event.attributes).containsAllEntriesOf(fakeAttributes)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope with error type W addError`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @Forgery throwable: Throwable,
        @StringForgery errorType: String
    ) {
        val fakeAttributesWithErrorType =
            fakeAttributes + (RumAttributes.INTERNAL_ERROR_TYPE to errorType)
        testedMonitor.addError(message, source, throwable, fakeAttributesWithErrorType)

        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.AddError
            assertThat(event.message).isEqualTo(message)
            assertThat(event.source).isEqualTo(source)
            assertThat(event.throwable).isEqualTo(throwable)
            assertThat(event.stacktrace).isNull()
            assertThat(event.isFatal).isFalse
            assertThat(event.type).isEqualTo(errorType)
            assertThat(event.sourceType).isEqualTo(RumErrorSourceType.ANDROID)
            assertThat(event.timeSinceAppStartNs).isNull()
            assertThat(event.attributes).containsAllEntriesOf(fakeAttributesWithErrorType)
            assertThat(event.eventTime.timestamp).isEqualTo(eventTimeMs)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope W error type addErrorWithStacktrace`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @StringForgery stacktrace: String,
        @StringForgery errorType: String
    ) {
        val fakeAttributesWithErrorType =
            fakeAttributes + (RumAttributes.INTERNAL_ERROR_TYPE to errorType)
        testedMonitor.addErrorWithStacktrace(
            message,
            source,
            stacktrace,
            fakeAttributesWithErrorType
        )

        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.AddError
            assertThat(event.message).isEqualTo(message)
            assertThat(event.source).isEqualTo(source)
            assertThat(event.throwable).isNull()
            assertThat(event.stacktrace).isEqualTo(stacktrace)
            assertThat(event.isFatal).isFalse
            assertThat(event.attributes).containsAllEntriesOf(fakeAttributesWithErrorType)
            assertThat(event.type).isEqualTo(errorType)
            assertThat(event.timeSinceAppStartNs).isNull()
            assertThat(event.sourceType).isEqualTo(RumErrorSourceType.ANDROID)
            assertThat(event.eventTime.timestamp).isEqualTo(eventTimeMs)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @RepeatedTest(10)
    fun `M delegate event to rootScope W error source type addErrorWithStacktrace`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @StringForgery stacktrace: String,
        forge: Forge
    ) {
        val nonSupportedValue = forge.aString()
        val sourceTypeExpectations = mapOf(
            "android" to RumErrorSourceType.ANDROID,
            "browser" to RumErrorSourceType.BROWSER,
            "react-native" to RumErrorSourceType.REACT_NATIVE,
            "flutter" to RumErrorSourceType.FLUTTER,
            "ndk" to RumErrorSourceType.NDK,
            "ndk+il2cpp" to RumErrorSourceType.NDK_IL2CPP,
            "maui" to RumErrorSourceType.MAUI,
            "unreal" to RumErrorSourceType.UNREAL,
            nonSupportedValue to RumErrorSourceType.ANDROID,
            null to RumErrorSourceType.ANDROID
        )

        val sourceType = forge.anElementFrom(sourceTypeExpectations.keys)

        val fakeAttributesWithErrorSourceType =
            fakeAttributes + (RumAttributes.INTERNAL_ERROR_SOURCE_TYPE to sourceType)
        testedMonitor.addErrorWithStacktrace(
            message,
            source,
            stacktrace,
            fakeAttributesWithErrorSourceType
        )

        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.AddError
            assertThat(event.message).isEqualTo(message)
            assertThat(event.source).isEqualTo(source)
            assertThat(event.throwable).isNull()
            assertThat(event.stacktrace).isEqualTo(stacktrace)
            assertThat(event.isFatal).isFalse
            assertThat(event.sourceType).isEqualTo(sourceTypeExpectations[sourceType])
            assertThat(event.timeSinceAppStartNs).isNull()
            assertThat(event.attributes).containsAllEntriesOf(fakeAttributesWithErrorSourceType)
            assertThat(event.eventTime.timestamp).isEqualTo(eventTimeMs)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M snapshot attributes W addLongTask() {input map mutated after call}`(
        @LongForgery duration: Long,
        @StringForgery target: String,
        @StringForgery fakeKey: String,
        @StringForgery fakeValue: String,
        @StringForgery fakeMutatedValue: String
    ) {
        // Given
        val fakeLongTaskAttributes = mutableMapOf<String, Any?>(fakeKey to fakeValue)

        // When
        testedMonitor.addLongTask(duration, target, fakeLongTaskAttributes)
        fakeLongTaskAttributes[fakeKey] = fakeMutatedValue
        fakeLongTaskAttributes["$fakeKey-added"] = fakeMutatedValue

        // Then
        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )
            val event = firstValue as RumRawEvent.AddLongTask
            assertThat(event.attributes).containsExactlyEntriesOf(mapOf(fakeKey to fakeValue))
        }
    }

    @Test
    fun `M delegate event to rootScope W addLongTask`(
        @LongForgery duration: Long,
        @StringForgery target: String,
        forge: Forge
    ) {
        val fakeLongTaskAttributes = forge.exhaustiveAttributes()
        testedMonitor.addLongTask(duration, target, fakeLongTaskAttributes)

        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.AddLongTask
            assertThat(event.durationNs).isEqualTo(duration)
            assertThat(event.target).isEqualTo(target)
            assertThat(event.attributes).isEqualTo(fakeLongTaskAttributes)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope W eventSent {action}`(
        @StringForgery viewId: String,
        @IntForgery(0) frustrationCount: Int,
        @LongForgery(0) eventEndTimestamp: Long,
        @Forgery actionType: ActionEvent.ActionEventActionType
    ) {
        testedMonitor.eventSent(viewId, StorageEvent.Action(frustrationCount, actionType, eventEndTimestamp))

        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.ActionSent
            assertThat(event.viewId).isEqualTo(viewId)
            assertThat(event.frustrationCount).isEqualTo(frustrationCount)
            assertThat(event.type).isEqualTo(actionType)
            assertThat(event.eventEndTimestampInNanos).isEqualTo(eventEndTimestamp)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope W eventSent {resource}`(
        @StringForgery viewId: String,
        @StringForgery resourceId: String,
        @LongForgery(0) resourceEndTimestampInNanos: Long
    ) {
        testedMonitor.eventSent(viewId, StorageEvent.Resource(resourceId, resourceEndTimestampInNanos))

        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.ResourceSent
            assertThat(event.viewId).isEqualTo(viewId)
            assertThat(event.resourceId).isEqualTo(resourceId)
            assertThat(event.resourceEndTimestampInNanos).isEqualTo(resourceEndTimestampInNanos)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope W eventSent {error}`(
        @StringForgery viewId: String
    ) {
        testedMonitor.eventSent(viewId, StorageEvent.Error())

        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.ErrorSent
            assertThat(event.viewId).isEqualTo(viewId)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope W eventSent {longTask}`(
        @StringForgery viewId: String
    ) {
        testedMonitor.eventSent(viewId, StorageEvent.LongTask)

        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.LongTaskSent
            assertThat(event.viewId).isEqualTo(viewId)
            assertThat(event.isFrozenFrame).isFalse()
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope W eventSent {frozenFrame}`(
        @StringForgery viewId: String
    ) {
        testedMonitor.eventSent(viewId, StorageEvent.FrozenFrame)

        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.LongTaskSent
            assertThat(event.viewId).isEqualTo(viewId)
            assertThat(event.isFrozenFrame).isTrue()
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope W eventDropped {action}`(
        @StringForgery viewId: String,
        @IntForgery(0) frustrationCount: Int,
        @LongForgery(0) eventEndTimestamp: Long,
        @Forgery actionType: ActionEvent.ActionEventActionType
    ) {
        testedMonitor.eventDropped(viewId, StorageEvent.Action(frustrationCount, actionType, eventEndTimestamp))

        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.ActionDropped
            assertThat(event.viewId).isEqualTo(viewId)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope W eventDropped {resource}`(
        @StringForgery viewId: String,
        @StringForgery resourceId: String,
        @LongForgery(0) resourceEndTimestampInNanos: Long
    ) {
        testedMonitor.eventDropped(viewId, StorageEvent.Resource(resourceId, resourceEndTimestampInNanos))

        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.ResourceDropped
            assertThat(event.viewId).isEqualTo(viewId)
            assertThat(event.resourceId).isEqualTo(resourceId)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope W eventDropped {error}`(@StringForgery viewId: String) {
        testedMonitor.eventDropped(viewId, StorageEvent.Error())

        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.ErrorDropped
            assertThat(event.viewId).isEqualTo(viewId)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope W eventDropped {longTask}`(
        @StringForgery viewId: String
    ) {
        testedMonitor.eventDropped(viewId, StorageEvent.LongTask)

        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.LongTaskDropped
            assertThat(event.viewId).isEqualTo(viewId)
            assertThat(event.isFrozenFrame).isFalse()
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope W eventDropped {frozenFrame}`(
        @StringForgery viewId: String
    ) {
        testedMonitor.eventDropped(viewId, StorageEvent.FrozenFrame)

        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.LongTaskDropped
            assertThat(event.viewId).isEqualTo(viewId)
            assertThat(event.isFrozenFrame).isTrue()
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope W addFeatureFlagEvaluation`(
        @StringForgery name: String,
        @StringForgery value: String
    ) {
        testedMonitor.addFeatureFlagEvaluation(name, value)

        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.AddFeatureFlagEvaluation
            assertThat(event.name).isEqualTo(name)
            assertThat(event.value).isEqualTo(value)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M delegate event to rootScope W addFeatureFlagEvaluations`(
        @StringForgery name: String,
        @StringForgery value: String
    ) {
        val batch: Map<String, Any> = mapOf(name to value)
        testedMonitor.addFeatureFlagEvaluations(batch)

        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )

            val event = firstValue as RumRawEvent.AddFeatureFlagEvaluations
            assertThat(event.featureFlags).isSameAs(batch)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M drain the executor queue W drainExecutorService()`(forge: Forge) {
        // Given
        val blockingQueue = LinkedBlockingQueue<Runnable>(forge.aList { mock() })
        val mockExecutor: ScheduledThreadPoolExecutor = mock()
        whenever(mockExecutor.queue).thenReturn(blockingQueue)
        testedMonitor = DatadogRumMonitor(
            applicationId = fakeApplicationId,
            sdkCore = mockSdkCore,
            sessionSampler = mockSessionSampler,
            backgroundTrackingEnabled = fakeBackgroundTrackingEnabled,
            trackFrustrations = fakeTrackFrustrations,
            writer = mockWriter,
            handler = mockHandler,
            telemetryEventHandler = mockTelemetryEventHandler,
            sessionEndedMetricDispatcher = mockSessionEndedMetricDispatcher,
            firstPartyHostHeaderTypeResolver = mockResolver,
            cpuVitalMonitor = mockCpuVitalMonitor,
            memoryVitalMonitor = mockMemoryVitalMonitor,
            frameRateVitalMonitor = mockFrameRateVitalMonitor,
            sessionListener = mockSessionListener,
            executorService = mockExecutor,
            initialResourceIdentifier = mockNetworkSettledResourceIdentifier,
            lastInteractionIdentifier = mockLastInteractionIdentifier,
            slowFramesListener = mockSlowFramesListener,
            rumSessionTypeOverride = fakeRumSessionType,
            accessibilityInfoProvider = mockAccessibilityInfoProvider,
            batteryInfoProvider = mockBatteryInfoProvider,
            displayInfoProvider = mockDisplayInfoProvider,
            rumSessionScopeStartupManagerFactory = mock(),
            insightsCollector = mockInsightsCollector,
            viewEventMapper = mockViewEventMapper,
            viewEventWriteConfig = ViewEventWriteConfig.FullViewOnlyAtStart,
            appPackageName = fakeApplicationPackageName,
            heatmapIdentifierRegistry = null,
            timeseriesCollector = NoOpTimeseriesCollector()
        )

        // When
        testedMonitor.drainExecutorService()

        // Then
        blockingQueue.forEach {
            verify(it).run()
        }
    }

    @Test
    fun `M shutdown with wait the persistence executor W drainExecutorService()`() {
        // Given
        val mockExecutorService: ExecutorService = mock()
        testedMonitor = DatadogRumMonitor(
            applicationId = fakeApplicationId,
            sdkCore = mockSdkCore,
            sessionSampler = mockSessionSampler,
            backgroundTrackingEnabled = fakeBackgroundTrackingEnabled,
            trackFrustrations = fakeTrackFrustrations,
            writer = mockWriter,
            handler = mockHandler,
            telemetryEventHandler = mockTelemetryEventHandler,
            sessionEndedMetricDispatcher = mockSessionEndedMetricDispatcher,
            firstPartyHostHeaderTypeResolver = mockResolver,
            cpuVitalMonitor = mockCpuVitalMonitor,
            memoryVitalMonitor = mockMemoryVitalMonitor,
            frameRateVitalMonitor = mockFrameRateVitalMonitor,
            sessionListener = mockSessionListener,
            executorService = mockExecutorService,
            initialResourceIdentifier = mockNetworkSettledResourceIdentifier,
            lastInteractionIdentifier = mockLastInteractionIdentifier,
            slowFramesListener = mockSlowFramesListener,
            rumSessionTypeOverride = fakeRumSessionType,
            accessibilityInfoProvider = mockAccessibilityInfoProvider,
            batteryInfoProvider = mockBatteryInfoProvider,
            displayInfoProvider = mockDisplayInfoProvider,
            rumSessionScopeStartupManagerFactory = mock(),
            insightsCollector = mockInsightsCollector,
            viewEventMapper = mockViewEventMapper,
            viewEventWriteConfig = ViewEventWriteConfig.FullViewOnlyAtStart,
            appPackageName = fakeApplicationPackageName,
            heatmapIdentifierRegistry = null,
            timeseriesCollector = NoOpTimeseriesCollector()
        )

        // When
        testedMonitor.drainExecutorService()

        // Then
        inOrder(mockExecutorService) {
            verify(mockExecutorService).shutdown()
            verify(mockExecutorService).awaitTermination(10, TimeUnit.SECONDS)
        }
    }

    @Test
    fun `M not schedule any task W executor service shutdown()`() {
        // Given
        val mockExecutorService: ExecutorService = mock()
        testedMonitor = DatadogRumMonitor(
            applicationId = fakeApplicationId,
            sdkCore = mockSdkCore,
            sessionSampler = mockSessionSampler,
            backgroundTrackingEnabled = fakeBackgroundTrackingEnabled,
            trackFrustrations = fakeTrackFrustrations,
            writer = mockWriter,
            handler = mockHandler,
            telemetryEventHandler = mockTelemetryEventHandler,
            sessionEndedMetricDispatcher = mockSessionEndedMetricDispatcher,
            firstPartyHostHeaderTypeResolver = mockResolver,
            cpuVitalMonitor = mockCpuVitalMonitor,
            memoryVitalMonitor = mockMemoryVitalMonitor,
            frameRateVitalMonitor = mockFrameRateVitalMonitor,
            sessionListener = mockSessionListener,
            executorService = mockExecutorService,
            initialResourceIdentifier = mockNetworkSettledResourceIdentifier,
            lastInteractionIdentifier = mockLastInteractionIdentifier,
            slowFramesListener = mockSlowFramesListener,
            accessibilityInfoProvider = mockAccessibilityInfoProvider,
            batteryInfoProvider = mockBatteryInfoProvider,
            displayInfoProvider = mockDisplayInfoProvider,
            rumSessionTypeOverride = null,
            rumSessionScopeStartupManagerFactory = mock(),
            insightsCollector = mockInsightsCollector,
            viewEventMapper = mockViewEventMapper,
            viewEventWriteConfig = ViewEventWriteConfig.FullViewOnlyAtStart,
            appPackageName = fakeApplicationPackageName,
            heatmapIdentifierRegistry = null,
            timeseriesCollector = NoOpTimeseriesCollector()
        )
        whenever(mockExecutorService.isShutdown).thenReturn(true)

        // When
        testedMonitor.handleEvent(mock())

        // Then
        verify(mockExecutorService, never()).execute(any())
    }

    @Test
    fun `M set debug listener W setDebugListener()`() {
        // Given
        val listener = mock<RumDebugListener>()

        // When
        testedMonitor.setDebugListener(listener)

        // Then
        assertThat(testedMonitor.debugListener).isNotNull
    }

    @Test
    fun `M notify debug listener with active RUM views W notifyDebugListenerWithState()`(
        forge: Forge
    ) {
        // Given
        val mockRumApplicationScope = mock<RumApplicationScope>()
        testedMonitor.rootScope = mockRumApplicationScope
        val mockSessionScope = mock<RumSessionScope>()
        val mockViewManagerScope = mock<RumViewManagerScope>()

        val listener = mock<RumDebugListener>()
        testedMonitor.debugListener = listener

        val viewScopes = forge.aList {
            mock<RumViewScope>().apply {
                whenever(getRumContext()) doReturn
                    RumContext(viewName = forge.aNullable { forge.anAlphaNumericalString() })

                whenever(isActive()) doReturn true
            }
        }
        val expectedViewNames = viewScopes.mapNotNull { it.getRumContext().viewName }
        whenever(mockRumApplicationScope.activeSession) doReturn mockSessionScope
        whenever(mockSessionScope.childScope) doReturn mockViewManagerScope
        whenever(mockViewManagerScope.childrenScopes)
            .thenReturn(viewScopes.toMutableList())

        // When
        testedMonitor.notifyDebugListenerWithState()

        // Then
        verify(listener).onReceiveRumActiveViews(expectedViewNames)
    }

    @Test
    fun `M notify debug listener with empty list W notifyDebugListenerWithState() {inactive}`(
        forge: Forge
    ) {
        // Given
        val mockRumApplicationScope = mock<RumApplicationScope>()
        testedMonitor.rootScope = mockRumApplicationScope
        val mockSessionScope = mock<RumSessionScope>()
        val mockViewManagerScope = mock<RumViewManagerScope>()

        val listener = mock<RumDebugListener>()
        testedMonitor.debugListener = listener
        val viewScopes = forge.aList {
            mock<RumViewScope>().apply {
                whenever(getRumContext()) doReturn
                    RumContext(viewName = forge.aNullable { forge.anAlphaNumericalString() })

                whenever(isActive()) doReturn false
            }
        }
        val expectedViewNames = emptyList<String>()
        whenever(mockRumApplicationScope.activeSession) doReturn mockSessionScope
        whenever(mockSessionScope.childScope) doReturn mockViewManagerScope
        whenever(mockViewManagerScope.childrenScopes)
            .thenReturn(viewScopes.toMutableList())

        // When
        testedMonitor.notifyDebugListenerWithState()

        // Then
        verify(listener).onReceiveRumActiveViews(expectedViewNames)
    }

    @Test
    fun `M not notify debug listener W notifyDebugListenerWithState(){no session scope}`() {
        // Given
        val mockRumApplicationScope = mock<RumApplicationScope>()
        testedMonitor.rootScope = mockRumApplicationScope

        val listener = mock<RumDebugListener>()
        testedMonitor.debugListener = listener

        whenever(mockRumApplicationScope.activeSession) doReturn null

        // When
        testedMonitor.notifyDebugListenerWithState()

        // Then
        verifyNoInteractions(listener)
    }

    @Test
    fun `M handle telemetry event W sendTelemetryEvent()`(@Forgery fakeInternalTelemetryEvent: InternalTelemetryEvent) {
        // When
        testedMonitor.sendTelemetryEvent(fakeInternalTelemetryEvent)

        // Then
        argumentCaptor<RumRawEvent.TelemetryEventWrapper> {
            verify(mockTelemetryEventHandler).handleEvent(
                capture(),
                eq(mockWriter)
            )
            assertThat(lastValue.event).isEqualTo(fakeInternalTelemetryEvent)
        }
    }

    @Test
    fun `M handle NetworkInstrumentation telemetry W reportNetworkingLibraryType()`(
        @Forgery fakeLibraryType: InternalTelemetryEvent.ApiUsage.NetworkInstrumentation.LibraryType
    ) {
        // When
        testedMonitor.reportNetworkingLibraryType(fakeLibraryType)

        // Then
        mockSdkCore.internalLogger.verifyApiUsage(
            apiUsage = InternalTelemetryEvent.ApiUsage.NetworkInstrumentation(fakeLibraryType),
            samplingRate = 15f
        )
    }

    @Test
    fun `M forward each event W reportNetworkingLibraryType() {called multiple times}`(
        @Forgery fakeLibraryType: InternalTelemetryEvent.ApiUsage.NetworkInstrumentation.LibraryType
    ) {
        // When
        testedMonitor.reportNetworkingLibraryType(fakeLibraryType)
        testedMonitor.reportNetworkingLibraryType(fakeLibraryType)

        // Then
        mockSdkCore.internalLogger.verifyApiUsage(
            apiUsage = InternalTelemetryEvent.ApiUsage.NetworkInstrumentation(fakeLibraryType),
            samplingRate = 15f,
            verificationMode = times(2)
        )
    }

    @Test
    fun `M handle ResourceHeadersTrackingConfigured telemetry W notifyResourceHeadersTrackingConfigured()`(
        @Forgery fakeMode: InternalTelemetryEvent.ResourceHeadersTrackingConfigured.Mode
    ) {
        // When
        testedMonitor.notifyResourceHeadersTrackingConfigured(fakeMode)

        // Then
        argumentCaptor<RumRawEvent.TelemetryEventWrapper> {
            verify(mockTelemetryEventHandler).handleEvent(
                capture(),
                eq(mockWriter)
            )
            val event = lastValue.event
            assertThat(event).isInstanceOf(InternalTelemetryEvent.ResourceHeadersTrackingConfigured::class.java)
            assertThat((event as InternalTelemetryEvent.ResourceHeadersTrackingConfigured).mode)
                .isEqualTo(fakeMode)
        }
    }

    @Test
    fun `M call enableJankStatsTracking on RUM feature W enableJankStatsTracking`() {
        // Given
        val mockActivity = mock<Activity>()
        val mockRumScope = mock<FeatureScope>()
        whenever(mockSdkCore.getFeature(Feature.RUM_FEATURE_NAME)) doReturn mockRumScope
        val mockRumFeature = mock<RumFeature>()
        whenever(mockRumScope.unwrap<RumFeature>()) doReturn mockRumFeature

        // When
        testedMonitor.enableJankStatsTracking(mockActivity)

        // Then
        verify(mockRumFeature).enableJankStatsTracking(mockActivity)
    }

    @Test
    fun `M call sessionEndedMetricDispatcher W addSessionReplaySkippedFrame`(
        @IntForgery(min = 0, max = 100) count: Int,
        @StringForgery(type = StringForgeryType.ASCII) key: String,
        @StringForgery name: String
    ) {
        val attributes = fakeAttributes + (RumAttributes.INTERNAL_TIMESTAMP to fakeTimestamp)

        testedMonitor.startView(key, name, attributes)
        // Given
        testedMonitor = DatadogRumMonitor(
            applicationId = fakeApplicationId,
            sdkCore = mockSdkCore,
            sessionSampler = DeterministicSampler({ _ -> 0uL }, 100f),
            backgroundTrackingEnabled = fakeBackgroundTrackingEnabled,
            trackFrustrations = fakeTrackFrustrations,
            writer = mockWriter,
            handler = mockHandler,
            telemetryEventHandler = mockTelemetryEventHandler,
            sessionEndedMetricDispatcher = mockSessionEndedMetricDispatcher,
            firstPartyHostHeaderTypeResolver = mockResolver,
            cpuVitalMonitor = mockCpuVitalMonitor,
            memoryVitalMonitor = mockMemoryVitalMonitor,
            frameRateVitalMonitor = mockFrameRateVitalMonitor,
            sessionListener = mockSessionListener,
            executorService = mockExecutorService,
            initialResourceIdentifier = mockNetworkSettledResourceIdentifier,
            lastInteractionIdentifier = mockLastInteractionIdentifier,
            slowFramesListener = mockSlowFramesListener,
            rumSessionTypeOverride = fakeRumSessionType,
            accessibilityInfoProvider = mockAccessibilityInfoProvider,
            batteryInfoProvider = mockBatteryInfoProvider,
            displayInfoProvider = mockDisplayInfoProvider,
            rumSessionScopeStartupManagerFactory = mock(),
            insightsCollector = mockInsightsCollector,
            viewEventMapper = mockViewEventMapper,
            viewEventWriteConfig = ViewEventWriteConfig.FullViewOnlyAtStart,
            appPackageName = fakeApplicationPackageName,
            heatmapIdentifierRegistry = null,
            timeseriesCollector = NoOpTimeseriesCollector()
        )
        testedMonitor.startView(key, name, attributes)
        // When
        repeat(count) {
            testedMonitor.addSessionReplaySkippedFrame()
        }

        // Then
        verify(mockSessionEndedMetricDispatcher, times(count)).onSessionReplaySkippedFrameTracked(any())
    }

    @Test
    fun `M delegate event to rootScope W sendWebViewEvent()`() {
        // When
        testedMonitor.sendWebViewEvent()

        // Then
        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )
            assertThat(firstValue).isInstanceOf(RumRawEvent.WebViewEvent::class.java)
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M check session expiry immediately W checkSessionExpiry()`() {
        // Given
        val mockChecker = mock<SessionExpirationChecker>()
        testedMonitor.sessionExpirationChecker = mockChecker

        // When
        testedMonitor.checkSessionExpiry()

        // Then
        verify(mockChecker).checkNow()
    }

    @Test
    fun `M stop expiration checker W stop()`() {
        // Given
        val mockChecker = mock<SessionExpirationChecker>()
        testedMonitor.sessionExpirationChecker = mockChecker

        // When
        testedMonitor.stop()

        // Then
        verify(mockChecker).onSdkStopped()
    }

    @Test
    fun `M stop expiration checker under rootScope lock W stop()`() {
        // Given
        val mockChecker = mock<SessionExpirationChecker>()
        testedMonitor.sessionExpirationChecker = mockChecker
        var rootScopeHeld = false
        whenever(mockChecker.onSdkStopped()) doAnswer {
            rootScopeHeld = Thread.holdsLock(testedMonitor.rootScope)
        }

        // When
        testedMonitor.stop()

        // Then
        assertThat(rootScopeHeld)
            .withFailMessage(
                "onSdkStopped() must run under the rootScope lock, like onEventHandled(), so that no" +
                    " expiry check is posted after the SDK is stopped"
            )
            .isTrue()
    }

    @Test
    fun `M stop the active session timeseries under rootScope lock W stop()`() {
        // Given
        val mockSessionScope = mock<RumSessionScope>()
        whenever(mockApplicationScope.activeSession) doReturn mockSessionScope
        var rootScopeHeld = false
        whenever(mockSessionScope.stopTimeseries()) doAnswer {
            rootScopeHeld = Thread.holdsLock(testedMonitor.rootScope)
        }

        // When
        testedMonitor.stop()

        // Then
        assertThat(rootScopeHeld).isTrue()
    }

    @Test
    fun `M stop the active session timeseries W stop()`() {
        // Given
        val mockSessionScope = mock<RumSessionScope>()
        whenever(mockApplicationScope.activeSession) doReturn mockSessionScope

        // When
        testedMonitor.stop()

        // Then
        verify(mockSessionScope).stopTimeseries()
    }

    @Test
    fun `M notify expiration checker W start() {no active session}`() {
        // Given
        val mockChecker = mock<SessionExpirationChecker>()
        testedMonitor.sessionExpirationChecker = mockChecker

        // When
        testedMonitor.start()

        // Then
        verify(mockChecker).onEventHandled(null)
    }

    @ParameterizedTest
    @EnumSource(RumSessionState::class)
    fun `M notify expiration checker with session state W addAction()`(
        fakeState: RumSessionState,
        @Forgery fakeRumContext: RumContext,
        @Forgery fakeType: RumActionType,
        @StringForgery fakeName: String
    ) {
        // Given
        val mockChecker = mock<SessionExpirationChecker>()
        testedMonitor.sessionExpirationChecker = mockChecker
        val mockSessionScope = mock<RumSessionScope>()
        whenever(mockApplicationScope.activeSession) doReturn mockSessionScope
        whenever(mockSessionScope.getRumContext()) doReturn fakeRumContext.copy(
            sessionId = UUID.randomUUID().toString(),
            sessionState = fakeState
        )

        // When
        testedMonitor.addAction(fakeType, fakeName, fakeAttributes)

        // Then
        verify(mockChecker).onEventHandled(fakeState)
    }

    @Test
    fun `M notify expiration checker W addAction() {no active session}`(
        @Forgery fakeType: RumActionType,
        @StringForgery fakeName: String
    ) {
        // Given
        val mockChecker = mock<SessionExpirationChecker>()
        testedMonitor.sessionExpirationChecker = mockChecker
        whenever(mockApplicationScope.activeSession) doReturn null

        // When
        testedMonitor.addAction(fakeType, fakeName, fakeAttributes)

        // Then
        verify(mockChecker).onEventHandled(null)
    }

    @Test
    fun `M not notify expiration checker W sendTelemetryEvent()`(
        @Forgery fakeInternalTelemetryEvent: InternalTelemetryEvent
    ) {
        // Given
        val mockChecker = mock<SessionExpirationChecker>()
        testedMonitor.sessionExpirationChecker = mockChecker

        // When
        testedMonitor.sendTelemetryEvent(fakeInternalTelemetryEvent)

        // Then
        verifyNoInteractions(mockChecker)
    }

    @Test
    fun `M check expiry every third of session inactivity W constructor()`() {
        // When / Then
        assertThat(testedMonitor.sessionExpirationChecker.checkIntervalMs)
            .isEqualTo(TimeUnit.NANOSECONDS.toMillis(RumSessionScope.DEFAULT_SESSION_INACTIVITY_NS) / 3)
    }

    @Test
    fun `M handle performance metric update W updatePerformanceMetric()`(
        forge: Forge
    ) {
        // Given
        val metric = forge.aValueFrom(RumPerformanceMetric::class.java)
        val value = forge.aDouble()

        // When
        testedMonitor.updatePerformanceMetric(metric, value)

        // Then
        argumentCaptor<RumRawEvent.UpdatePerformanceMetric> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )
            assertThat(lastValue.metric).isEqualTo(metric)
            assertThat(lastValue.value).isEqualTo(value)
        }
    }

    @Test
    fun `M handle external refresh rate update W updateExternalRefreshRate()`(
        forge: Forge
    ) {
        // Given
        val frameTimeSeconds = forge.aDouble(min = 0.001, max = 1.0)

        // When
        testedMonitor.updateExternalRefreshRate(frameTimeSeconds)
        Thread.sleep(PROCESSING_DELAY)

        // Then
        argumentCaptor<RumRawEvent.UpdateExternalRefreshRate> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                any(),
                any<EventWriteScope>(),
                eq(mockWriter)
            )
            assertThat(lastValue.frameTimeSeconds).isEqualTo(frameTimeSeconds)
        }
    }

    @Test
    fun `M delegate internal view attributes W setInternalViewAttribute()`(
        forge: Forge
    ) {
        // Given
        val key = forge.aString()
        val value = forge.anInt()

        // When
        testedMonitor.setInternalViewAttribute(key, value)

        // Then
        argumentCaptor<RumRawEvent.SetInternalViewAttribute> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )
            assertThat(lastValue.key).isEqualTo(key)
            assertThat(lastValue.value).isEqualTo(value)
        }
    }

    @Test
    fun `M handle synthetics test attributes W setSyntheticsAttribute()`(
        @StringForgery fakeTestId: String,
        @StringForgery fakeResultId: String
    ) {
        // When
        testedMonitor.setSyntheticsAttribute(fakeTestId, fakeResultId)

        // Then
        argumentCaptor<RumRawEvent.SetSyntheticsTestAttribute> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                same(fakeDatadogContext),
                same(mockEventWriteScope),
                same(mockWriter)
            )
            assertThat(lastValue.testId).isEqualTo(fakeTestId)
            assertThat(lastValue.resultId).isEqualTo(fakeResultId)
        }
    }

    @Test
    fun `M allow only one thread inside rootScope#handleEvent at the time W handleEvent()`(
        forge: Forge
    ) {
        // Given
        var isMethodOccupied = false
        val mockRootScope = mock<RumApplicationScope>().apply {
            whenever(getRumContext()) doReturn forge.getForgery<RumContext>()
            whenever(handleEvent(any(), any(), any(), any())) doAnswer {
                check(!isMethodOccupied) {
                    "Only one thread should" +
                        " be allowed to enter rootScope at the time."
                }
                isMethodOccupied = true
                Thread.sleep(100)
                isMethodOccupied = false
                null
            }
        }
        testedMonitor.rootScope = mockRootScope
        // this is another executor, to imitate a bunch of external concurrent
        // calls to DatadogRumMonitor
        val executor = Executors.newFixedThreadPool(10)
        val futures = mutableListOf<Future<*>>()

        // When
        repeat(10) {
            futures += executor.submit {
                // we are not going to generate all set of the events, only AddError + fatal
                // which has a special handling + few simple others
                val event = forge.anElementFrom(
                    RumRawEvent.AddError(
                        message = forge.anAlphaNumericalString(),
                        source = forge.aValueFrom(RumErrorSource::class.java),
                        isFatal = true,
                        throwable = forge.aThrowable(),
                        stacktrace = forge.anAlphaNumericalString(),
                        threads = emptyList(),
                        attributes = emptyMap(),
                        eventTime = forge.getForgery()
                    ),
                    RumRawEvent.StartAction(
                        type = forge.aValueFrom(RumActionType::class.java),
                        name = forge.anAlphaNumericalString(),
                        waitForStop = forge.aBool(),
                        attributes = emptyMap(),
                        eventTime = forge.getForgery()
                    ),
                    RumRawEvent.StartView(
                        key = forge.getForgery(),
                        attributes = emptyMap(),
                        eventTime = forge.getForgery(),
                        instrumentationType = null
                    )
                )
                testedMonitor.handleEvent(event)
            }
        }

        // Then
        assertDoesNotThrow {
            futures.forEach {
                // none of these should throw
                it.get()
            }
        }
    }

    @Test
    fun `M return map with attribute W addAttribute() + getAttributes()`(
        @StringForgery key: String,
        @StringForgery value: String
    ) {
        // Given
        testedMonitor.addAttribute(key, value)

        // When
        val result = testedMonitor.getAttributes()

        // Then
        assertThat(result).containsEntry(key, value)
    }

    @Test
    fun `M return map with updated attribute W addAttribute() twice + getAttributes()`(
        @StringForgery key: String,
        @StringForgery value: String,
        @DoubleForgery value2: Double
    ) {
        // Given
        testedMonitor.addAttribute(key, value)

        // When
        testedMonitor.addAttribute(key, value2)
        val result = testedMonitor.getAttributes()

        // Then
        assertThat(result).containsEntry(key, value2)
    }

    @Test
    fun `M return empty map W addAttribute() + addAttribute() {null value} + getAttributes()`(
        @StringForgery key: String,
        @StringForgery value: String
    ) {
        // Given
        testedMonitor.addAttribute(key, value)

        // When
        testedMonitor.addAttribute(key, null)
        val result = testedMonitor.getAttributes()

        // Then
        assertThat(result).isEmpty()
    }

    @Test
    fun `M return empty map W addAttribute() + removeAttribute() + getAttributes()`(
        @StringForgery key: String,
        @StringForgery value: String
    ) {
        // Given
        testedMonitor.addAttribute(key, value)

        // When
        testedMonitor.removeAttribute(key)
        val result = testedMonitor.getAttributes()

        // Then
        assertThat(result).isEmpty()
    }

    @Test
    fun `M return empty map W addAttribute()++ + clearAttributes() + getAttributes()`(
        forge: Forge
    ) {
        // Given
        forge.exhaustiveAttributes().forEach { (k, v) ->
            testedMonitor.addAttribute(k, v)
        }

        // When
        testedMonitor.clearAttributes()
        val result = testedMonitor.getAttributes()

        // Then
        assertThat(result).isEmpty()
    }

    @Test
    fun `M enable RUM debugging W debug = true`() {
        // Given
        val mockRumScope = mock<FeatureScope>()
        whenever(mockSdkCore.getFeature(Feature.RUM_FEATURE_NAME)) doReturn mockRumScope
        val mockRumFeature = mock<RumFeature>()
        whenever(mockRumScope.unwrap<RumFeature>()) doReturn mockRumFeature

        // When
        testedMonitor.debug = true

        // Then
        verify(mockRumFeature).enableDebugging(testedMonitor)
    }

    @Test
    fun `M disable RUM debugging W debug = false`() {
        // Given
        val mockRumScope = mock<FeatureScope>()
        whenever(mockSdkCore.getFeature(Feature.RUM_FEATURE_NAME)) doReturn mockRumScope
        val mockRumFeature = mock<RumFeature>()
        whenever(mockRumScope.unwrap<RumFeature>()) doReturn mockRumFeature
        testedMonitor.debug = true

        // When
        testedMonitor.debug = false

        // Then
        verify(mockRumFeature).disableDebugging()
    }

    @Test
    fun `M log warn message W debug = true() { no RUM feature registered }`() {
        whenever(mockSdkCore.getFeature(Feature.RUM_FEATURE_NAME)) doReturn null

        // When
        testedMonitor.debug = true

        // Then
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.USER,
            DatadogRumMonitor.RUM_DEBUG_RUM_NOT_ENABLED_WARNING
        )
    }

    // region update feature context

    @Test
    fun `M update feature context W handleEvent() { active view exists }`(
        @Forgery fakeRumEvent: RumRawEvent,
        @Forgery fakeRumContext: RumContext
    ) {
        // Given
        val mockApplicationScope = mock<RumApplicationScope>()
        val mockSessionScope = mock<RumSessionScope>()
        val mockViewScope = mock<RumViewScope>()
        whenever(mockViewScope.getRumContext()) doReturn fakeRumContext
        whenever(mockSessionScope.activeView) doReturn mockViewScope
        whenever(mockApplicationScope.activeSession) doReturn mockSessionScope
        testedMonitor.rootScope = mockApplicationScope

        // When
        testedMonitor.handleEvent(fakeRumEvent)

        // Then
        argumentCaptor<(MutableMap<String, Any?>) -> Unit> {
            verify(mockSdkCore).updateFeatureContext(eq(Feature.RUM_FEATURE_NAME), any(), capture())
            val acc = mutableMapOf<String, Any?>()
            firstValue.invoke(acc)
            assertThat(acc[FeatureContextKeys.RUM_CONTEXT]).isSameAs(fakeRumContext)
        }
    }

    @Test
    fun `M update feature context W handleEvent() { no active view, but active session }`(
        @Forgery fakeRumEvent: RumRawEvent,
        @Forgery fakeRumContext: RumContext
    ) {
        // Given
        val mockApplicationScope = mock<RumApplicationScope>()
        val mockSessionScope = mock<RumSessionScope>()
        whenever(mockSessionScope.activeView) doReturn null
        whenever(mockSessionScope.getRumContext()) doReturn fakeRumContext
        whenever(mockApplicationScope.activeSession) doReturn mockSessionScope
        testedMonitor.rootScope = mockApplicationScope

        // When
        testedMonitor.handleEvent(fakeRumEvent)

        // Then
        argumentCaptor<(MutableMap<String, Any?>) -> Unit> {
            verify(mockSdkCore).updateFeatureContext(eq(Feature.RUM_FEATURE_NAME), any(), capture())
            val acc = mutableMapOf<String, Any?>()
            firstValue.invoke(acc)
            assertThat(acc[FeatureContextKeys.RUM_CONTEXT]).isSameAs(fakeRumContext)
        }
    }

    @Test
    fun `M clear feature context W handleEvent() { no active session }`(
        @Forgery fakeRumEvent: RumRawEvent
    ) {
        // Given
        val mockApplicationScope = mock<RumApplicationScope>()
        whenever(mockApplicationScope.activeSession) doReturn null
        testedMonitor.rootScope = mockApplicationScope

        // When
        testedMonitor.handleEvent(fakeRumEvent)

        // Then
        argumentCaptor<(MutableMap<String, Any?>) -> Unit> {
            verify(mockSdkCore).updateFeatureContext(eq(Feature.RUM_FEATURE_NAME), any(), capture())
            val acc = mutableMapOf<String, Any?>("stale_key" to "stale_value")
            firstValue.invoke(acc)
            assertThat(acc).isEmpty()
        }
    }

    @Test
    fun `M clear feature context W handleEvent() { event processing failed }`(
        @Forgery fakeTime: Time,
        forge: Forge
    ) {
        // Given
        whenever(mockExecutorService.submit(any<Callable<RumContext?>>())) doAnswer {
            mock<Future<RumContext?>>().apply {
                whenever(get()) doThrow ExecutionException(forge.aThrowable())
            }
        }

        // When
        testedMonitor.handleEvent(RumRawEvent.StopSession(fakeTime))

        // Then
        argumentCaptor<(MutableMap<String, Any?>) -> Unit> {
            verify(mockSdkCore).updateFeatureContext(eq(Feature.RUM_FEATURE_NAME), any(), capture())
            val acc = mutableMapOf<String, Any?>("stale_key" to "stale_value")
            firstValue.invoke(acc)
            assertThat(acc).isEmpty()
        }
    }

    @Test
    fun `M clear feature context W handleEvent() { session id is NULL_UUID }`(
        @Forgery fakeRumEvent: RumRawEvent,
        @Forgery fakeRumContext: RumContext
    ) {
        // Given
        whenever(mockApplicationScope.getRumContext()) doReturn fakeRumContext.copy(
            sessionId = RumContext.NULL_UUID
        )

        // When
        testedMonitor.handleEvent(fakeRumEvent)

        // Then
        argumentCaptor<(MutableMap<String, Any?>) -> Unit> {
            verify(mockSdkCore).updateFeatureContext(eq(Feature.RUM_FEATURE_NAME), any(), capture())
            val acc = mutableMapOf<String, Any?>("stale_key" to "stale_value")
            firstValue.invoke(acc)
            assertThat(acc).isEmpty()
        }
    }

    @Test
    fun `M not update feature context W handleEvent() { task dropped under backpressure }`(
        @Forgery fakeTime: Time
    ) {
        // Given
        whenever(mockExecutorService.submit(any<Callable<RumContext?>>())) doAnswer {
            mock<Future<RumContext?>>().apply {
                whenever(get()) doThrow CancellationException()
                whenever(isCancelled) doReturn true
            }
        }

        // When
        testedMonitor.handleEvent(RumRawEvent.StopSession(fakeTime))

        // Then
        verify(mockSdkCore, never()).updateFeatureContext(eq(Feature.RUM_FEATURE_NAME), any(), any())
    }

    @Test
    fun `M not update feature context W handleEvent() { task rejected }`(
        @Forgery fakeTime: Time
    ) {
        // Given
        whenever(mockExecutorService.submit(any<Callable<RumContext?>>())) doThrow RejectedExecutionException()

        // When
        testedMonitor.handleEvent(RumRawEvent.StopSession(fakeTime))

        // Then
        verify(mockSdkCore, never()).updateFeatureContext(eq(Feature.RUM_FEATURE_NAME), any(), any())
    }

    // endregion

    @OptIn(ExperimentalRumApi::class)
    @Test
    fun `M produce StartOperation event W startOperation`(
        @StringForgery key: String,
        @StringForgery name: String,
        forge: Forge
    ) {
        val operationKey = forge.aNullable { key }
        val attributes = fakeAttributes + (RumAttributes.INTERNAL_TIMESTAMP to fakeTimestamp)

        assertMethodCallProducesValidEvent<RumRawEvent.StartOperation>(
            whenCalled = {
                testedMonitor.startOperation(name, operationKey, OperationOptions.Empty, attributes)
            },
            then = { event ->
                assertThat(event.name).isEqualTo(name)
                assertThat(event.operationKey).isEqualTo(operationKey)
                assertThat(event.eventTime.timestamp).isEqualTo(fakeTimestamp)
                assertThat(event.attributes).containsAllEntriesOf(attributes)
            }
        )
    }

    @OptIn(ExperimentalRumApi::class)
    @Test
    fun `M produce StopOperation event W succeedOperation { successful }`(
        @StringForgery key: String,
        @StringForgery name: String,
        forge: Forge
    ) {
        val operationKey = forge.aNullable { key }
        val attributes = fakeAttributes + (RumAttributes.INTERNAL_TIMESTAMP to fakeTimestamp)

        assertMethodCallProducesValidEvent<RumRawEvent.StopOperation>(
            whenCalled = {
                testedMonitor.succeedOperation(name, operationKey, attributes)
            },
            then = { event ->
                assertThat(event.name).isEqualTo(name)
                assertThat(event.operationKey).isEqualTo(operationKey)
                assertThat(event.eventTime.timestamp).isEqualTo(fakeTimestamp)
                assertThat(event.attributes).containsAllEntriesOf(attributes)
                assertThat(event.failureReason).isNull()
            }
        )
    }

    @OptIn(ExperimentalRumApi::class)
    @Test
    fun `M produce StopOperation event W failOperation { failed }`(
        @StringForgery key: String,
        @StringForgery name: String,
        forge: Forge
    ) {
        val operationKey = forge.aNullable { key }
        val failureReason = forge.aValueFrom(FailureReason::class.java)
        val attributes = fakeAttributes + (RumAttributes.INTERNAL_TIMESTAMP to fakeTimestamp)

        assertMethodCallProducesValidEvent<RumRawEvent.StopOperation>(
            whenCalled = {
                testedMonitor.failOperation(name, operationKey, failureReason, attributes)
            },
            then = { event ->
                assertThat(event.name).isEqualTo(name)
                assertThat(event.operationKey).isEqualTo(operationKey)
                assertThat(event.eventTime.timestamp).isEqualTo(fakeTimestamp)
                assertThat(event.attributes).containsAllEntriesOf(attributes)
                assertThat(event.failureReason).isEqualTo(failureReason)
            }
        )
    }

    @OptIn(ExperimentalRumApi::class)
    @Test
    fun `M log user message W startOperation`(
        @StringForgery key: String,
        @StringForgery name: String,
        forge: Forge
    ) {
        // Given
        val operationKey = forge.aNullable { key }
        val attributes = fakeAttributes + (RumAttributes.INTERNAL_TIMESTAMP to fakeTimestamp)

        // When
        testedMonitor.startOperation(name, operationKey, OperationOptions.Empty, attributes)

        // Then
        mockInternalLogger.verifyLog(
            InternalLogger.Level.DEBUG,
            InternalLogger.Target.USER,
            "Operation `$name` (operationKey `$operationKey`) started."
        )
    }

    @OptIn(ExperimentalRumApi::class)
    @Test
    fun `M log user message W succeedOperation`(
        @StringForgery key: String,
        @StringForgery name: String,
        forge: Forge
    ) {
        // Given
        val operationKey = forge.aNullable { key }

        // When
        testedMonitor.succeedOperation(name, operationKey, fakeAttributes)

        // Then
        mockInternalLogger.verifyLog(
            InternalLogger.Level.DEBUG,
            InternalLogger.Target.USER,
            "Operation `$name` (operationKey `$operationKey`) successfully ended."
        )
    }

    @OptIn(ExperimentalRumApi::class)
    @Test
    fun `M log user message W failOperation`(
        @StringForgery key: String,
        @StringForgery name: String,
        forge: Forge
    ) {
        // Given
        val operationKey = forge.aNullable { key }
        val failureReason = forge.aValueFrom(FailureReason::class.java)

        // When
        testedMonitor.failOperation(name, operationKey, failureReason, fakeAttributes)

        // Then
        mockInternalLogger.verifyLog(
            InternalLogger.Level.DEBUG,
            InternalLogger.Target.USER,
            "Operation `$name` (operationKey `$operationKey`) unsuccessfully " +
                "ended with the following failure reason: $failureReason."
        )
    }

    @OptIn(ExperimentalRumApi::class)
    @Test
    fun `M log telemetry message W startOperation`(
        @StringForgery key: String,
        @StringForgery name: String,
        forge: Forge
    ) {
        // Given
        val operationKey = forge.aNullable { key }

        // When
        testedMonitor.startOperation(name, operationKey, OperationOptions.Empty, fakeAttributes)

        // Then
        mockInternalLogger.verifyApiUsage(
            InternalTelemetryEvent.ApiUsage.AddOperationStepVital(
                InternalTelemetryEvent.ApiUsage.AddOperationStepVital.ActionType.START
            ),
            samplingRate = DEFAULT_API_USAGE_SAMPLING_RATE
        )
    }

    @OptIn(ExperimentalRumApi::class)
    @Test
    fun `M log telemetry message W succeedOperation`(
        @StringForgery key: String,
        @StringForgery name: String,
        forge: Forge
    ) {
        // Given
        val operationKey = forge.aNullable { key }

        // When
        testedMonitor.succeedOperation(name, operationKey, fakeAttributes)

        // Then
        mockInternalLogger.verifyApiUsage(
            InternalTelemetryEvent.ApiUsage.AddOperationStepVital(
                InternalTelemetryEvent.ApiUsage.AddOperationStepVital.ActionType.SUCCEED
            ),
            samplingRate = DEFAULT_API_USAGE_SAMPLING_RATE
        )
    }

    @OptIn(ExperimentalRumApi::class)
    @Test
    fun `M log telemetry message W failOperation`(
        @StringForgery key: String,
        @StringForgery name: String,
        forge: Forge
    ) {
        // Given
        val operationKey = forge.aNullable { key }
        val failureReason = forge.aValueFrom(FailureReason::class.java)

        // When
        testedMonitor.failOperation(name, operationKey, failureReason, fakeAttributes)

        // Then
        mockInternalLogger.verifyApiUsage(
            InternalTelemetryEvent.ApiUsage.AddOperationStepVital(
                InternalTelemetryEvent.ApiUsage.AddOperationStepVital.ActionType.FAIL
            ),
            samplingRate = DEFAULT_API_USAGE_SAMPLING_RATE
        )
    }

    @OptIn(ExperimentalRumApi::class)
    @Test
    fun `M log user message W startOperation { operation name is blank }`(
        @StringForgery(StringForgeryType.WHITESPACE) name: String
    ) {
        // When
        testedMonitor.startOperation(name, null, OperationOptions.Empty, fakeAttributes)

        // Then
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.USER,
            OPERATION_ERROR_INVALID_NAME.format(Locale.US, name)
        )

        verifyNoInteractions(mockApplicationScope)
        verifyNoMoreInteractions(mockInternalLogger)
    }

    @OptIn(ExperimentalRumApi::class)
    @Test
    fun `M warn but still emit W startOperation { operation name contains invalid character }`() {
        // vital.name is documented in _vital-common-schema.json as restricted to
        // letters, digits, and - _ . @ $. Names outside that set are warned
        // about but still emitted — the backend is the source of truth on the
        // policy, so client-side drop would force a customer SDK bump if the
        // rule were ever relaxed.
        val invalidName = "user login"
        val attributes = fakeAttributes + (RumAttributes.INTERNAL_TIMESTAMP to fakeTimestamp)

        assertMethodCallProducesValidEvent<RumRawEvent.StartOperation>(
            whenCalled = {
                testedMonitor.startOperation(invalidName, null, OperationOptions.Empty, attributes)
            },
            then = { event ->
                assertThat(event.name).isEqualTo(invalidName)
            }
        )

        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.USER,
            OPERATION_ERROR_INVALID_NAME_CHARACTERS.format(Locale.US, invalidName)
        )
    }

    @OptIn(ExperimentalRumApi::class)
    @Test
    fun `M warn but still emit W startOperation { operation name contains non-ASCII character }`() {
        // Pins the ASCII-only semantics of Java Pattern's `\w` (no
        // UNICODE_CHARACTER_CLASS flag). Non-ASCII letters must fail the
        // character-set regex. If this test ever starts failing because
        // "ログイン" is accepted, the regex has gained Unicode semantics — that
        // would be a silent behavior change and is caught here.
        val invalidName = "ログイン"
        val attributes = fakeAttributes + (RumAttributes.INTERNAL_TIMESTAMP to fakeTimestamp)

        assertMethodCallProducesValidEvent<RumRawEvent.StartOperation>(
            whenCalled = {
                testedMonitor.startOperation(invalidName, null, OperationOptions.Empty, attributes)
            },
            then = { event ->
                assertThat(event.name).isEqualTo(invalidName)
            }
        )

        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.USER,
            OPERATION_ERROR_INVALID_NAME_CHARACTERS.format(Locale.US, invalidName)
        )
    }

    @OptIn(ExperimentalRumApi::class)
    @Test
    fun `M warn but still emit W startOperation { operation name contains emoji }`() {
        // Like the non-ASCII case above, an emoji must fail the `[\w.@$-]*`
        // regex. This additionally pins surrogate-pair / multibyte handling
        // (mirrors iOS PR #2864 / Browser PR #4525, spec test VAL-09).
        val invalidName = "login🔐"
        val attributes = fakeAttributes + (RumAttributes.INTERNAL_TIMESTAMP to fakeTimestamp)

        assertMethodCallProducesValidEvent<RumRawEvent.StartOperation>(
            whenCalled = {
                testedMonitor.startOperation(invalidName, null, OperationOptions.Empty, attributes)
            },
            then = { event ->
                assertThat(event.name).isEqualTo(invalidName)
            }
        )

        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.USER,
            OPERATION_ERROR_INVALID_NAME_CHARACTERS.format(Locale.US, invalidName)
        )
    }

    @OptIn(ExperimentalRumApi::class)
    @Test
    fun `M accept name W startOperation { name only uses schema-allowed characters }`() {
        val validNames = listOf(
            "login",
            "step42",
            "login-v2",
            "user_login",
            "login.v2",
            "login@prod",
            "login$1",
            "LoginV2",
            "login-v2@1.0.0_step$1"
        )

        validNames.forEach { validName ->
            // When
            testedMonitor.startOperation(validName, null, OperationOptions.Empty, fakeAttributes)
        }

        // Then — no user-facing WARN was logged (character-set path never fired)
        verify(mockInternalLogger, never()).log(
            eq(InternalLogger.Level.WARN),
            eq(InternalLogger.Target.USER),
            any(),
            isNull(),
            any(),
            isNull()
        )
    }

    @OptIn(ExperimentalRumApi::class)
    @Test
    fun `M not restrict operationKey to name character set W startOperation`() {
        // operation_key has no character-set restriction in the schema.
        testedMonitor.startOperation("login", "session 42 / user foo", OperationOptions.Empty, fakeAttributes)

        verify(mockInternalLogger, never()).log(
            eq(InternalLogger.Level.WARN),
            eq(InternalLogger.Target.USER),
            any(),
            isNull(),
            any(),
            isNull()
        )
    }

    @OptIn(ExperimentalRumApi::class)
    @Test
    fun `M warn but still emit W startOperation { operation key is blank }`(
        @StringForgery name: String,
        @StringForgery(StringForgeryType.WHITESPACE) operationKey: String
    ) {
        // operationKey is optional, so a blank / whitespace-only value is
        // malformed but must NOT drop the event (v1.10 cross-SDK contract).
        // The developer is warned and the event is still emitted.
        val attributes = fakeAttributes + (RumAttributes.INTERNAL_TIMESTAMP to fakeTimestamp)

        // When / Then — the event is still produced
        assertMethodCallProducesValidEvent<RumRawEvent.StartOperation>(
            whenCalled = {
                testedMonitor.startOperation(name, operationKey, OperationOptions.Empty, attributes)
            },
            then = { event ->
                assertThat(event.name).isEqualTo(name)
                assertThat(event.operationKey).isEqualTo(operationKey)
            }
        )

        // And — the developer is warned
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.USER,
            OPERATION_ERROR_INVALID_OPERATION_KEY.format(Locale.US, operationKey)
        )
    }

    @OptIn(ExperimentalRumApi::class)
    @Test
    fun `M log user message W succeedOperation { operation name is blank }`(
        @StringForgery(StringForgeryType.WHITESPACE) name: String
    ) {
        // When
        testedMonitor.succeedOperation(name, null, fakeAttributes)

        // Then
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.USER,
            OPERATION_ERROR_INVALID_NAME.format(Locale.US, name)
        )

        verifyNoInteractions(mockApplicationScope)
        verifyNoMoreInteractions(mockInternalLogger)
    }

    @OptIn(ExperimentalRumApi::class)
    @Test
    fun `M warn but still emit W succeedOperation { operation key is blank }`(
        @StringForgery name: String,
        @StringForgery(StringForgeryType.WHITESPACE) operationKey: String
    ) {
        // operationKey is optional, so a blank / whitespace-only value is
        // malformed but must NOT drop the event (v1.10 cross-SDK contract).
        val attributes = fakeAttributes + (RumAttributes.INTERNAL_TIMESTAMP to fakeTimestamp)

        // When / Then — the event is still produced
        assertMethodCallProducesValidEvent<RumRawEvent.StopOperation>(
            whenCalled = {
                testedMonitor.succeedOperation(name, operationKey, attributes)
            },
            then = { event ->
                assertThat(event.name).isEqualTo(name)
                assertThat(event.operationKey).isEqualTo(operationKey)
                assertThat(event.failureReason).isNull()
            }
        )

        // And — the developer is warned
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.USER,
            OPERATION_ERROR_INVALID_OPERATION_KEY.format(Locale.US, operationKey)
        )
    }

    @OptIn(ExperimentalRumApi::class)
    @Test
    fun `M log user message W failOperation { operation name is blank }`(
        @StringForgery(StringForgeryType.WHITESPACE) name: String,
        forge: Forge
    ) {
        val failureReason = forge.aValueFrom(FailureReason::class.java)

        // When
        testedMonitor.failOperation(name, null, failureReason, fakeAttributes)

        // Then
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.USER,
            OPERATION_ERROR_INVALID_NAME.format(Locale.US, name)
        )

        verifyNoInteractions(mockApplicationScope)
        verifyNoMoreInteractions(mockInternalLogger)
    }

    @OptIn(ExperimentalRumApi::class)
    @Test
    fun `M warn but still emit W failOperation { operation key is blank }`(
        @StringForgery name: String,
        @StringForgery(StringForgeryType.WHITESPACE) operationKey: String,
        forge: Forge
    ) {
        // operationKey is optional, so a blank / whitespace-only value is
        // malformed but must NOT drop the event (v1.10 cross-SDK contract).
        val failureReason = forge.aValueFrom(FailureReason::class.java)
        val attributes = fakeAttributes + (RumAttributes.INTERNAL_TIMESTAMP to fakeTimestamp)

        // When / Then — the event is still produced
        assertMethodCallProducesValidEvent<RumRawEvent.StopOperation>(
            whenCalled = {
                testedMonitor.failOperation(name, operationKey, failureReason, attributes)
            },
            then = { event ->
                assertThat(event.name).isEqualTo(name)
                assertThat(event.operationKey).isEqualTo(operationKey)
                assertThat(event.failureReason).isEqualTo(failureReason)
            }
        )

        // And — the developer is warned
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.USER,
            OPERATION_ERROR_INVALID_OPERATION_KEY.format(Locale.US, operationKey)
        )
    }

    private inline fun <reified T : RumRawEvent> assertMethodCallProducesValidEvent(
        whenCalled: () -> Unit,
        then: (T) -> Unit
    ) {
        whenCalled()
        Thread.sleep(PROCESSING_DELAY)

        argumentCaptor<RumRawEvent> {
            verify(mockApplicationScope).handleEvent(
                capture(),
                eq(fakeDatadogContext),
                eq(mockEventWriteScope),
                same(mockWriter)
            )
            val event = firstValue as T
            assertThat(event.eventTime.timestamp).isEqualTo(fakeTimestamp)
            then(event)
        }

        verifyNoMoreInteractions(mockWriter)
    }

    private fun captureStartViewEvent(): RumRawEvent.StartView {
        val captor = argumentCaptor<RumRawEvent>()
        verify(mockApplicationScope).handleEvent(
            captor.capture(),
            same(fakeDatadogContext),
            same(mockEventWriteScope),
            same(mockWriter)
        )
        return captor.firstValue as RumRawEvent.StartView
    }

    companion object {
        const val TIMESTAMP_MIN = 1000000000000
        const val TIMESTAMP_MAX = 2000000000000
        const val PROCESSING_DELAY = 100L
        const val DEFAULT_API_USAGE_SAMPLING_RATE = 15f
        val NATIVE_INSTRUMENTATION_TYPE_KEY = LocalAttribute.Key.VIEW_SCOPE_INSTRUMENTATION_TYPE.toString()
    }
}
