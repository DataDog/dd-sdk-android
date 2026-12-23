/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.rum.internal.domain.scope

import com.datadog.android.api.InternalLogger
import com.datadog.android.api.context.DatadogContext
import com.datadog.android.api.context.NetworkInfo
import com.datadog.android.api.context.TimeInfo
import com.datadog.android.api.feature.EventWriteScope
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureScope
import com.datadog.android.api.storage.DataWriter
import com.datadog.android.api.storage.EventBatchWriter
import com.datadog.android.api.storage.EventType
import com.datadog.android.api.storage.NoOpDataWriter
import com.datadog.android.core.InternalSdkCore
import com.datadog.android.core.feature.event.ThreadDump
import com.datadog.android.core.internal.net.FirstPartyHostHeaderTypeResolver
import com.datadog.android.core.internal.utils.DdTagsUtils
import com.datadog.android.internal.heatmaps.HeatmapIdentifierRegistry
import com.datadog.android.internal.profiling.ProfilerEvent
import com.datadog.android.internal.profiling.ProfilingContext
import com.datadog.android.internal.profiling.ProfilingRumContext
import com.datadog.android.internal.profiling.quota.QuotaReason
import com.datadog.android.internal.rum.RumContext
import com.datadog.android.internal.rum.RumViewType
import com.datadog.android.internal.telemetry.InternalTelemetryEvent
import com.datadog.android.internal.utils.loggableStackTrace
import com.datadog.android.rum.RumActionType
import com.datadog.android.rum.RumAttributes
import com.datadog.android.rum.RumErrorSource
import com.datadog.android.rum.RumPerformanceMetric
import com.datadog.android.rum.RumResourceMethod
import com.datadog.android.rum.RumSessionType
import com.datadog.android.rum.assertj.ActionEventAssert.Companion.assertThat
import com.datadog.android.rum.assertj.ErrorEventAssert.Companion.assertThat
import com.datadog.android.rum.assertj.LongTaskEventAssert.Companion.assertThat
import com.datadog.android.rum.assertj.ViewEventAssert.Companion.assertThat
import com.datadog.android.rum.assertj.VitalOperationPropertiesAssert
import com.datadog.android.rum.assertj.VitalOperationStepEventAssert.Companion.assertThat
import com.datadog.android.rum.event.ViewEventMapper
import com.datadog.android.rum.internal.FeaturesContextResolver
import com.datadog.android.rum.internal.RumErrorSourceType
import com.datadog.android.rum.internal.anr.ANRDetectorRunnable
import com.datadog.android.rum.internal.anr.ANRException
import com.datadog.android.rum.internal.domain.InfoProvider
import com.datadog.android.rum.internal.domain.Time
import com.datadog.android.rum.internal.domain.accessibility.AccessibilityInfo
import com.datadog.android.rum.internal.domain.battery.BatteryInfo
import com.datadog.android.rum.internal.domain.display.DisplayInfo
import com.datadog.android.rum.internal.domain.state.SlowFrameRecord
import com.datadog.android.rum.internal.domain.state.ViewUIPerformanceReport
import com.datadog.android.rum.internal.heatmaps.HeatmapActionResolver
import com.datadog.android.rum.internal.heatmaps.NativeHeatmapActionData
import com.datadog.android.rum.internal.instrumentation.insights.InsightsCollector
import com.datadog.android.rum.internal.metric.NoValueReason
import com.datadog.android.rum.internal.metric.SessionMetricDispatcher
import com.datadog.android.rum.internal.metric.ViewEndedMetricDispatcher
import com.datadog.android.rum.internal.metric.ViewInitializationMetricsConfig
import com.datadog.android.rum.internal.metric.ViewInitializationMetricsState
import com.datadog.android.rum.internal.metric.ViewMetricDispatcher
import com.datadog.android.rum.internal.metric.interactiontonextview.InteractionToNextViewMetricResolver
import com.datadog.android.rum.internal.metric.interactiontonextview.InternalInteractionContext
import com.datadog.android.rum.internal.metric.networksettled.InternalResourceContext
import com.datadog.android.rum.internal.metric.networksettled.NetworkSettledMetricResolver
import com.datadog.android.rum.internal.metric.slowframes.SlowFramesListener
import com.datadog.android.rum.internal.monitor.AdvancedRumMonitor
import com.datadog.android.rum.internal.monitor.StorageEvent
import com.datadog.android.rum.internal.toAction
import com.datadog.android.rum.internal.toError
import com.datadog.android.rum.internal.toLongTask
import com.datadog.android.rum.internal.toView
import com.datadog.android.rum.internal.toVital
import com.datadog.android.rum.internal.vitals.VitalInfo
import com.datadog.android.rum.internal.vitals.VitalListener
import com.datadog.android.rum.internal.vitals.VitalMonitor
import com.datadog.android.rum.model.ActionEvent
import com.datadog.android.rum.model.ErrorEvent
import com.datadog.android.rum.model.LongTaskEvent
import com.datadog.android.rum.model.ViewEvent
import com.datadog.android.rum.model.VitalOperationStepEvent
import com.datadog.android.rum.operations.FailureReason
import com.datadog.android.rum.utils.config.GlobalRumMonitorTestConfiguration
import com.datadog.android.rum.utils.forge.Configurator
import com.datadog.android.rum.utils.withProfilingContext
import com.datadog.android.utils.verifyApiUsage
import com.datadog.android.utils.verifyLog
import com.datadog.tools.unit.annotations.TestConfigurationsProvider
import com.datadog.tools.unit.extensions.TestConfigurationExtension
import com.datadog.tools.unit.extensions.config.TestConfiguration
import com.datadog.tools.unit.forge.aFilteredMap
import com.datadog.tools.unit.forge.anException
import com.datadog.tools.unit.forge.exhaustiveAttributes
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.BoolForgery
import fr.xgouchet.elmyr.annotation.DoubleForgery
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.annotation.IntForgery
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.annotation.StringForgeryType
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.MethodSource
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.isA
import org.mockito.kotlin.isNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.Arrays
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class),
    ExtendWith(TestConfigurationExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(Configurator::class)
internal class RumViewScopeTest {

    lateinit var testedScope: RumViewScope

    @Mock
    lateinit var mockParentScope: RumScope

    @Mock
    lateinit var mockChildScope: RumScope

    @Mock
    lateinit var mockActionScope: RumActionScope

    @Mock
    lateinit var mockWriter: DataWriter<Any>

    @Mock
    lateinit var mockResolver: FirstPartyHostHeaderTypeResolver

    @Mock
    lateinit var mockCpuVitalMonitor: VitalMonitor

    @Mock
    lateinit var mockAccessibilityInfoProvider: InfoProvider<AccessibilityInfo>

    @Mock
    lateinit var mockViewEventMapper: ViewEventMapper

    @Mock
    lateinit var mockRumViewEventWriter: RumViewEventWriter

    @Mock
    lateinit var mockBatteryInfoProvider: InfoProvider<BatteryInfo>

    @Mock
    lateinit var mockDisplayInfoProvider: InfoProvider<DisplayInfo>

    @Mock
    private lateinit var mockInsightsCollector: InsightsCollector

    @Mock
    lateinit var mockMemoryVitalMonitor: VitalMonitor

    @Mock
    lateinit var mockFrameRateVitalMonitor: VitalMonitor

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @Mock
    lateinit var mockEventBatchWriter: EventBatchWriter

    @Mock
    lateinit var mockEventWriteScope: EventWriteScope

    @StringForgery(regex = "[a-f0-9]{8}-([a-f0-9]{4}-){3}[a-f0-9]{12}")
    lateinit var fakeActionId: String

    lateinit var fakeUrl: String

    @Forgery
    lateinit var fakeKey: RumScopeKey

    lateinit var fakeAttributes: Map<String, Any?>

    @Forgery
    lateinit var fakeParentContext: RumContext

    lateinit var fakeEventTime: Time

    lateinit var fakeEvent: RumRawEvent

    @Forgery
    lateinit var fakeTimeInfoAtScopeStart: TimeInfo

    @Forgery
    lateinit var fakeNetworkInfoAtScopeStart: NetworkInfo

    @Forgery
    lateinit var fakeDatadogContext: DatadogContext

    @Forgery
    lateinit var fakeViewType: RumViewType
    var fakeSourceViewEvent: ViewEvent.ViewEventSource? = null
    var fakeSourceErrorEvent: ErrorEvent.ErrorEventSource? = null
    var fakeSourceActionEvent: ActionEvent.ActionEventSource? = null
    var fakeSourceLongTaskEvent: LongTaskEvent.LongTaskEventSource? = null
    var fakeVitalSourceEvent: VitalOperationStepEvent.VitalOperationStepEventSource? = null

    @BoolForgery
    var fakeHasReplay: Boolean = false

    @LongForgery(min = 0)
    var fakeReplayRecordsCount: Long = 0

    @Mock
    lateinit var mockProfilingFeatureScope: FeatureScope

    @Mock
    lateinit var mockFeaturesContextResolver: FeaturesContextResolver

    @Mock
    lateinit var mockViewChangedListener: RumViewChangedListener

    @Mock
    private lateinit var mockSessionEndedMetricDispatcher: SessionMetricDispatcher

    @Mock
    private lateinit var mockNetworkSettledMetricResolver: NetworkSettledMetricResolver

    @Mock
    private lateinit var mockInteractionToNextViewMetricResolver: InteractionToNextViewMetricResolver

    @Mock
    private lateinit var mockViewEndedMetricDispatcher: ViewEndedMetricDispatcher

    @Mock
    private lateinit var mockViewUIPerformanceReportSnapshot: ViewUIPerformanceReport.Snapshot

    @Mock
    lateinit var mockSlowFramesListener: SlowFramesListener

    @Forgery
    private lateinit var fakeTnsState: ViewInitializationMetricsState

    @Forgery
    private lateinit var fakeInvState: ViewInitializationMetricsState

    private var fakeNetworkSettledMetricValue: Long? = null
    private var fakeInteractionToNextViewMetricValue: Long? = null

    @BoolForgery
    var fakeTrackFrustrations: Boolean = true

    @LongForgery(min = 1L)
    var fakeViewDurationNs: Long = 0

    lateinit var fakeReplayStats: ViewEvent.ReplayStats

    private var fakeSampleRate: Float = 0.0f

    @DoubleForgery(min = 0.0, max = 1.0)
    var fakeSlownessRate: Double = 0.0

    @DoubleForgery(min = 0.0, max = 1.0)
    private var fakeFreezeRate: Double = 0.0
    private lateinit var fakeSlowRecords: List<ViewEvent.SlowFrame>

    private var fakeRumSessionType: RumSessionType? = null

    @BeforeEach
    fun `set up`(forge: Forge) {
        fakeRumSessionType = forge.aNullable { aValueFrom(RumSessionType::class.java) }
        fakeNetworkSettledMetricValue = forge.aNullable { aPositiveLong() }
        fakeInteractionToNextViewMetricValue = forge.aNullable { aPositiveLong() }
        whenever(mockNetworkSettledMetricResolver.resolveMetric()) doReturn fakeNetworkSettledMetricValue
        whenever(mockNetworkSettledMetricResolver.getState()) doReturn fakeTnsState
        whenever(mockInteractionToNextViewMetricResolver.getState(any())) doReturn fakeInvState
        whenever(mockInteractionToNextViewMetricResolver.resolveMetric(any())) doReturn
            fakeInteractionToNextViewMetricValue
        val isValidSource = forge.aBool()
        whenever(mockAccessibilityInfoProvider.getState()) doReturn mock()

        val fakeSource = if (isValidSource) {
            forge.anElementFrom(
                ViewEvent.ViewEventSource.entries.map { it.toJson().asString }
            )
        } else {
            forge.anAlphabeticalString()
        }

        fakeSourceViewEvent = if (isValidSource) {
            ViewEvent.ViewEventSource.fromJson(fakeSource)
        } else {
            null
        }
        fakeSourceErrorEvent = if (isValidSource) {
            ErrorEvent.ErrorEventSource.fromJson(fakeSource)
        } else {
            null
        }
        fakeSourceActionEvent = if (isValidSource) {
            ActionEvent.ActionEventSource.fromJson(fakeSource)
        } else {
            null
        }
        fakeSourceLongTaskEvent = if (isValidSource) {
            LongTaskEvent.LongTaskEventSource.fromJson(fakeSource)
        } else {
            null
        }
        fakeVitalSourceEvent = if (isValidSource) {
            VitalOperationStepEvent.VitalOperationStepEventSource.fromJson(fakeSource)
        } else {
            null
        }

        fakeDatadogContext = fakeDatadogContext.copy(
            source = fakeSource
        )

        fakeParentContext = fakeParentContext.copy(syntheticsTestId = null, syntheticsResultId = null)

        val fakeOffset = -forge.aLong(1000, 50000)
        val fakeTimestamp = System.currentTimeMillis() + fakeOffset
        val fakeNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(fakeOffset)
        val maxLimit = max(Long.MAX_VALUE - fakeTimestamp, Long.MAX_VALUE)
        val minLimit = min(-fakeTimestamp, maxLimit)
        val fakeBrightness = forge.aFloat(0f, 255f)
        val fakeBatteryLevel = forge.aFloat(0f, 100f)
        val fakeLowPowerMode = forge.aBool()
        fakeSampleRate = forge.aFloat(min = 0.0f, max = 100.0f)

        fakeDatadogContext = fakeDatadogContext.copy(
            time = fakeTimeInfoAtScopeStart.copy(
                serverTimeOffsetMs = forge.aLong(min = minLimit, max = maxLimit)
            )
        )
        fakeEventTime = Time(fakeTimestamp, fakeNanos)
        fakeAttributes = forge.exhaustiveAttributes()
        fakeKey = forge.getForgery()
        fakeEvent = RumRawEvent.WebViewEvent(fakeEventTime)
        fakeUrl = fakeKey.url.replace('.', '/')

        fakeSlowRecords = forge.aList {
            ViewEvent.SlowFrame(
                start = aLong(min = 0, max = MAX_DURATION_VALUE_NS),
                duration = aLong(min = 0, max = MAX_DURATION_VALUE_NS)
            )
        }
        whenever(mockViewUIPerformanceReportSnapshot.freezeFramesRate(any())) doReturn fakeFreezeRate
        whenever(mockViewUIPerformanceReportSnapshot.slowFramesRate(any())) doReturn fakeSlownessRate
        whenever(mockViewUIPerformanceReportSnapshot.slowFramesRecords) doReturn fakeSlowRecords
            .map {
                SlowFrameRecord(
                    startTimestampNs = fakeEventTime.nanoTime + it.start,
                    durationNs = it.duration
                )
            }

        whenever(mockSlowFramesListener.resolveReport(any(), any(), any())) doReturn mockViewUIPerformanceReportSnapshot
        whenever(mockParentScope.getRumContext()) doReturn fakeParentContext
        whenever(mockChildScope.handleEvent(any(), any(), any(), any())) doReturn mockChildScope
        whenever(mockActionScope.handleEvent(any(), any(), any(), any())) doReturn mockActionScope
        whenever(mockActionScope.actionId) doReturn fakeActionId
        whenever(rumMonitorConfiguration.mockSdkCore.time) doReturn fakeTimeInfoAtScopeStart
        whenever(rumMonitorConfiguration.mockSdkCore.networkInfo) doReturn fakeNetworkInfoAtScopeStart
        whenever(rumMonitorConfiguration.mockSdkCore.internalLogger) doReturn mockInternalLogger
        whenever(rumMonitorConfiguration.mockSdkCore.timeProvider) doReturn mock()
        whenever(rumMonitorConfiguration.mockSdkCore.getFeature(Feature.PROFILING_FEATURE_NAME)) doReturn
            mockProfilingFeatureScope
        whenever(mockEventWriteScope.invoke(any())) doAnswer {
            val callback = it.getArgument<(EventBatchWriter) -> Unit>(0)
            callback.invoke(mockEventBatchWriter)
        }
        whenever(mockWriter.write(eq(mockEventBatchWriter), any(), eq(EventType.DEFAULT))) doReturn true
        whenever(mockRumViewEventWriter.writeViewEvent(any(), any(), any(), any(), any())) doAnswer {
            val viewEvent = it.getArgument<ViewEvent>(0)
            val writer = it.getArgument<DataWriter<Any>>(3)
            val eventType = it.getArgument<EventType>(4)
            writer.write(mockEventBatchWriter, viewEvent, eventType)
            Unit
        }
        fakeReplayStats = ViewEvent.ReplayStats(recordsCount = fakeReplayRecordsCount)

        // Mock battery and brightness providers
        whenever(mockBatteryInfoProvider.getState()) doReturn BatteryInfo(
            batteryLevel = fakeBatteryLevel,
            lowPowerMode = fakeLowPowerMode
        )
        whenever(mockDisplayInfoProvider.getState()) doReturn DisplayInfo(
            screenBrightness = fakeBrightness
        )

        testedScope = newRumViewScope(trackFrustrations = true)
        mockSessionReplayContext(testedScope)
    }

    // region Context

    @Test
    fun `M return valid RumContext W getRumContext()`() {
        // When
        val context = testedScope.getRumContext()

        // Then
        assertThat(context.applicationId).isEqualTo(fakeParentContext.applicationId)
        assertThat(context.sessionId).isEqualTo(fakeParentContext.sessionId)
        assertThat(context.viewId).isEqualTo(testedScope.viewId)
        assertThat(context.viewName).isEqualTo(fakeKey.name)
        assertThat(context.viewUrl).isEqualTo(fakeUrl)
        assertThat(context.viewType).isEqualTo(fakeViewType)
        assertThat(context.viewTimestamp)
            .isEqualTo(fakeEventTime.timestamp + fakeTimeInfoAtScopeStart.serverTimeOffsetMs)
        assertThat(context.viewTimestampOffset).isEqualTo(fakeTimeInfoAtScopeStart.serverTimeOffsetMs)
        assertThat(context.actionId).isNull()
        assertThat(context.hasReplay).isEqualTo(false)
    }

    @Test
    fun `M return active actionId W getRumContext() with child ActionScope`() {
        // Given
        testedScope.activeActionScope = mockActionScope

        // When
        val context = testedScope.getRumContext()

        // Then
        assertThat(context.actionId).isEqualTo(fakeActionId)
        assertThat(context.applicationId).isEqualTo(fakeParentContext.applicationId)
        assertThat(context.sessionId).isEqualTo(fakeParentContext.sessionId)
        assertThat(context.viewId).isEqualTo(testedScope.viewId)
        assertThat(context.viewName).isEqualTo(fakeKey.name)
        assertThat(context.viewUrl).isEqualTo(fakeUrl)
        assertThat(context.applicationId).isEqualTo(fakeParentContext.applicationId)
        assertThat(context.sessionId).isEqualTo(fakeParentContext.sessionId)
        assertThat(context.viewType).isEqualTo(fakeViewType)
        assertThat(context.viewTimestamp)
            .isEqualTo(fakeEventTime.timestamp + fakeTimeInfoAtScopeStart.serverTimeOffsetMs)
        assertThat(context.viewTimestampOffset).isEqualTo(fakeTimeInfoAtScopeStart.serverTimeOffsetMs)
        assertThat(context.hasReplay).isEqualTo(false)
    }

    @Test
    fun `M update the context with viewType NONE W handleEvent(StopView)`(
        forge: Forge
    ) {
        // Given
        val fakeEvent = RumRawEvent.StopView(fakeKey, forge.exhaustiveAttributes(), eventTime = fakeEventTime)
        testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // When
        val context = testedScope.getRumContext()

        // Then
        assertThat(context.applicationId).isEqualTo(fakeParentContext.applicationId)
        assertThat(context.sessionId).isEqualTo(fakeParentContext.sessionId)
        assertThat(context.viewId).isEqualTo(testedScope.viewId)
        assertThat(context.viewName).isEqualTo(fakeKey.name)
        assertThat(context.viewUrl).isEqualTo(fakeUrl)
        assertThat(context.viewType).isEqualTo(fakeViewType)
        assertThat(context.viewTimestamp)
            .isEqualTo(fakeEventTime.timestamp + fakeTimeInfoAtScopeStart.serverTimeOffsetMs)
        assertThat(context.viewTimestampOffset).isEqualTo(fakeTimeInfoAtScopeStart.serverTimeOffsetMs)
        assertThat(context.actionId).isNull()
        assertThat(context.hasReplay).isEqualTo(fakeHasReplay)
    }

    @Test
    fun `M keep hasReplay=true flag if set W getRumContext() { events processed }`(
        forge: Forge
    ) {
        // Given
        val fakeEvent = forge.anElementFrom(
            forge.addLongTaskEvent(),
            forge.addErrorEvent(),
            forge.addCustomTimingEvent()
        )
        val datadogContextWithReplay = fakeDatadogContext.copy(
            featuresContext = fakeDatadogContext.featuresContext +
                mapOf(Feature.SESSION_REPLAY_FEATURE_NAME to mapOf("has_replay" to fakeHasReplay))
        )
        whenever(
            mockFeaturesContextResolver.resolveViewHasReplay(
                datadogContextWithReplay,
                testedScope.viewId
            )
        ) doReturn fakeHasReplay
        testedScope.handleEvent(fakeEvent, datadogContextWithReplay, mockEventWriteScope, mockWriter)
        val fakeStopEvent = RumRawEvent.StopView(fakeKey, forge.exhaustiveAttributes(), eventTime = fakeEventTime)
        val stopViewContext = fakeDatadogContext.copy(
            featuresContext = fakeDatadogContext.featuresContext +
                mapOf(Feature.SESSION_REPLAY_FEATURE_NAME to mapOf("has_replay" to false))
        )
        whenever(
            mockFeaturesContextResolver.resolveViewHasReplay(
                stopViewContext,
                testedScope.viewId
            )
        ) doReturn false
        testedScope.handleEvent(fakeStopEvent, stopViewContext, mockEventWriteScope, mockWriter)

        // When
        val context = testedScope.getRumContext()

        // Then
        assertThat(context.applicationId).isEqualTo(fakeParentContext.applicationId)
        assertThat(context.sessionId).isEqualTo(fakeParentContext.sessionId)
        assertThat(context.viewId).isEqualTo(testedScope.viewId)
        assertThat(context.viewName).isEqualTo(fakeKey.name)
        assertThat(context.viewUrl).isEqualTo(fakeUrl)
        assertThat(context.viewType).isEqualTo(fakeViewType)
        assertThat(context.viewTimestamp)
            .isEqualTo(fakeEventTime.timestamp + fakeTimeInfoAtScopeStart.serverTimeOffsetMs)
        assertThat(context.viewTimestampOffset).isEqualTo(fakeTimeInfoAtScopeStart.serverTimeOffsetMs)
        assertThat(context.actionId).isNull()
        assertThat(context.hasReplay).isEqualTo(fakeHasReplay)
    }

    // endregion

    // region isActive

    @Test
    fun `M return true W isActive() {not stopped}`() {
        // Given
        testedScope.stopped = false

        // When
        val isActive = testedScope.isActive()

        // Then
        assertThat(isActive).isTrue()
    }

    @Test
    fun `M return false W isActive() {stopped}`() {
        // Given
        testedScope.stopped = true

        // When
        val isActive = testedScope.isActive()

        // Then
        assertThat(isActive).isFalse()
    }

    // endregion

    // region View

    @Test
    fun `M do nothing W handleEvent(StartView) on stopped view`(
        @Forgery key: RumScopeKey
    ) {
        // Given
        testedScope.stopped = true

        // When
        val result = testedScope.handleEvent(
            RumRawEvent.StartView(key, emptyMap(), eventTime = fakeEventTime, instrumentationType = null),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        verifyNoInteractions(mockWriter)
        assertThat(result).isNull()
    }

    @Test
    fun `M send event W handleEvent(StartView) on active view`(
        @Forgery key: RumScopeKey
    ) {
        // When
        val result = testedScope.handleEvent(
            RumRawEvent.StartView(key, emptyMap(), eventTime = laterEventTime(), instrumentationType = null),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue).apply {
                hasTimestamp(resolveExpectedTimestamp(fakeEventTime.timestamp))
                hasName(fakeKey.name)
                hasUrl(fakeUrl)
                hasDurationGreaterThan(1)
                hasVersion(2)
                hasErrorCount(0)
                hasCrashCount(0)
                hasResourceCount(0)
                hasActionCount(0)
                hasFrustrationCount(0)
                hasLongTaskCount(0)
                hasFrozenFrameCount(0)
                hasCpuMetric(null)
                hasMemoryMetric(null, null)
                hasRefreshRateMetric(null, null)
                isActive(false)
                isSlowRendered(false)
                hasNoCustomTimings()
                hasUserInfo(fakeDatadogContext.userInfo)
                hasAccountInfo(fakeDatadogContext.accountInfo)
                hasViewId(testedScope.viewId)
                hasApplicationId(fakeParentContext.applicationId)
                hasSessionId(fakeParentContext.sessionId)
                hasIsMainProcess(fakeDatadogContext.processInfo.isMainProcess)
                hasSessionTimeseries(fakeParentContext.hasTimeseries)
                hasSessionType(fakeRumSessionType?.toView() ?: ViewEvent.ViewEventSessionType.USER)
                hasNoSyntheticsTest()
                hasStartReason(fakeParentContext.sessionStartReason)
                hasReplay(fakeHasReplay)
                hasReplayStats(fakeReplayStats)
                hasSource(fakeSourceViewEvent)
                containsExactlyContextAttributes(fakeAttributes)
                hasDeviceInfo(
                    fakeDatadogContext.deviceInfo.deviceName,
                    fakeDatadogContext.deviceInfo.deviceModel,
                    fakeDatadogContext.deviceInfo.deviceBrand,
                    fakeDatadogContext.deviceInfo.deviceType.toViewSchemaType(),
                    fakeDatadogContext.deviceInfo.architecture,
                    fakeDatadogContext.deviceInfo.logicalCpuCount,
                    fakeDatadogContext.deviceInfo.totalRam,
                    fakeDatadogContext.deviceInfo.isLowRam
                )
                hasOsInfo(
                    fakeDatadogContext.deviceInfo.osName,
                    fakeDatadogContext.deviceInfo.osVersion,
                    fakeDatadogContext.deviceInfo.osMajorVersion
                )
                hasSlownessInfo(
                    fakeSlowRecords,
                    fakeSlownessRate,
                    fakeFreezeRate
                )
                hasConnectivityInfo(fakeDatadogContext.networkInfo)
                hasServiceName(fakeDatadogContext.service)
                hasVersion(fakeDatadogContext.version)
                hasBuildVersion(fakeDatadogContext.versionCode)
                hasBuildId(fakeDatadogContext.appBuildId)
                hasSessionActive(fakeParentContext.isSessionActive)
                hasSampleRate(fakeSampleRate)
            }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isNull()
    }

    @Test
    fun `M send event once W handleEvent(StartView) twice on active view`(
        @Forgery key: RumScopeKey,
        @Forgery key2: RumScopeKey
    ) {
        // When
        val result = testedScope.handleEvent(
            RumRawEvent.StartView(key, emptyMap(), eventTime = laterEventTime(), instrumentationType = null),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )
        val result2 = testedScope.handleEvent(
            RumRawEvent.StartView(key2, emptyMap(), eventTime = fakeEventTime, instrumentationType = null),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .apply {
                    hasTimestamp(resolveExpectedTimestamp(fakeEventTime.timestamp))
                    hasName(fakeKey.name)
                    hasUrl(fakeUrl)
                    hasDurationGreaterThan(1)
                    hasVersion(2)
                    hasErrorCount(0)
                    hasCrashCount(0)
                    hasResourceCount(0)
                    hasActionCount(0)
                    hasFrustrationCount(0)
                    hasLongTaskCount(0)
                    hasFrozenFrameCount(0)
                    hasCpuMetric(null)
                    hasMemoryMetric(null, null)
                    hasRefreshRateMetric(null, null)
                    isActive(false)
                    isSlowRendered(false)
                    hasNoCustomTimings()
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasViewId(testedScope.viewId)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasSessionType(fakeRumSessionType?.toView() ?: ViewEvent.ViewEventSessionType.USER)
                    hasNoSyntheticsTest()
                    containsExactlyContextAttributes(fakeAttributes)
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasReplayStats(fakeReplayStats)
                    hasSource(fakeSourceViewEvent)
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toViewSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam,
                        fakeDatadogContext.deviceInfo.isLowRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasSlownessInfo(
                        fakeSlowRecords,
                        fakeSlownessRate,
                        fakeFreezeRate
                    )
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSessionActive(fakeParentContext.isSessionActive)
                    hasSampleRate(fakeSampleRate)
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isNull()
        assertThat(result2).isNull()
    }

    @Test
    fun `M send event W handleEvent(StopView) on active view`(
        forge: Forge
    ) {
        // Given
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)

        // When
        val result = testedScope.handleEvent(
            RumRawEvent.StopView(fakeKey, attributes, eventTime = laterEventTime()),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .apply {
                    hasTimestamp(resolveExpectedTimestamp(fakeEventTime.timestamp))
                    hasName(fakeKey.name)
                    hasUrl(fakeUrl)
                    hasDurationGreaterThan(1)
                    hasVersion(2)
                    hasErrorCount(0)
                    hasCrashCount(0)
                    hasResourceCount(0)
                    hasActionCount(0)
                    hasFrustrationCount(0)
                    hasLongTaskCount(0)
                    hasFrozenFrameCount(0)
                    hasCpuMetric(null)
                    hasMemoryMetric(null, null)
                    hasRefreshRateMetric(null, null)
                    isActive(false)
                    isSlowRendered(false)
                    hasNoCustomTimings()
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasViewId(testedScope.viewId)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasSessionType(fakeRumSessionType?.toView() ?: ViewEvent.ViewEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasReplayStats(fakeReplayStats)
                    hasSource(fakeSourceViewEvent)
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toViewSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam,
                        fakeDatadogContext.deviceInfo.isLowRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasSlownessInfo(
                        fakeSlowRecords,
                        fakeSlownessRate,
                        fakeFreezeRate
                    )
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSessionActive(fakeParentContext.isSessionActive)
                    hasSampleRate(fakeSampleRate)
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isNull()
    }

    @Test
    fun `M send view event with sessionReplaySampleRate W handleEvent(StopView) { SR enabled }`(
        forge: Forge
    ) {
        // Given
        val fakeSrSampleRate = forge.aLong(min = 0L, max = 100L)
        val contextWithSr = fakeDatadogContext.copy(
            featuresContext = fakeDatadogContext.featuresContext +
                mapOf(
                    Feature.SESSION_REPLAY_FEATURE_NAME to mapOf(
                        RumViewScope.SESSION_REPLAY_SAMPLE_RATE_KEY to fakeSrSampleRate
                    )
                )
        )

        // When
        testedScope.handleEvent(
            RumRawEvent.StopView(fakeKey, emptyMap(), eventTime = fakeEventTime),
            contextWithSr,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .apply {
                    hasSessionReplaySampleRate(fakeSrSampleRate)
                    hasSampleRate(fakeSampleRate)
                }
        }
    }

    @Test
    fun `M send view event with traceSampleRate W handleEvent(StopView) { tracing enabled }`(
        forge: Forge
    ) {
        // Given
        val fakeTraceSampleRate = forge.aFloat(min = 0f, max = 100f)
        val contextWithTracing = fakeDatadogContext.copy(
            featuresContext = fakeDatadogContext.featuresContext +
                mapOf(
                    Feature.TRACING_FEATURE_NAME to mapOf(
                        RumViewScope.TRACE_SAMPLE_RATE to fakeTraceSampleRate
                    )
                )
        )

        // When
        testedScope.handleEvent(
            RumRawEvent.StopView(fakeKey, emptyMap(), eventTime = fakeEventTime),
            contextWithTracing,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .apply {
                    hasTraceSampleRate(fakeTraceSampleRate)
                    hasSampleRate(fakeSampleRate)
                }
        }
    }

    @Test
    fun `M send view event with null sample rates W handleEvent(StopView) { no SR or tracing }`() {
        // Given - fakeDatadogContext has no SR or tracing feature context

        // When
        testedScope.handleEvent(
            RumRawEvent.StopView(fakeKey, emptyMap(), eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .apply {
                    hasSessionReplaySampleRate(null)
                    hasTraceSampleRate(null)
                    hasSampleRate(fakeSampleRate)
                }
        }
    }

    @Test
    fun `M send view event with null sessionReplaySampleRate W handleEvent(StopView) { SR key present but null }`() {
        // Given
        val contextWithNullSrRate = fakeDatadogContext.copy(
            featuresContext = fakeDatadogContext.featuresContext +
                mapOf(
                    Feature.SESSION_REPLAY_FEATURE_NAME to mapOf(
                        RumViewScope.SESSION_REPLAY_SAMPLE_RATE_KEY to null
                    )
                )
        )

        // When
        testedScope.handleEvent(
            RumRawEvent.StopView(fakeKey, emptyMap(), eventTime = fakeEventTime),
            contextWithNullSrRate,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .apply {
                    hasSessionReplaySampleRate(null)
                    hasSampleRate(fakeSampleRate)
                }
        }
    }

    @Test
    fun `M send view event with null traceSampleRate W handleEvent(StopView) { trace key present but null }`() {
        // Given
        val contextWithNullTraceRate = fakeDatadogContext.copy(
            featuresContext = fakeDatadogContext.featuresContext +
                mapOf(
                    Feature.TRACING_FEATURE_NAME to mapOf(
                        RumViewScope.TRACE_SAMPLE_RATE to null
                    )
                )
        )

        // When
        testedScope.handleEvent(
            RumRawEvent.StopView(fakeKey, emptyMap(), eventTime = fakeEventTime),
            contextWithNullTraceRate,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .apply {
                    hasTraceSampleRate(null)
                    hasSampleRate(fakeSampleRate)
                }
        }
    }

    @Test
    fun `M send view event with remoteConfigurationId W handleEvent(StopView) { RC ID configured }`(
        @StringForgery fakeRcId: String
    ) {
        // Given
        val contextWithRcId = fakeDatadogContext.copy(remoteConfigurationId = fakeRcId)

        // When
        testedScope.handleEvent(
            RumRawEvent.StopView(fakeKey, emptyMap(), eventTime = fakeEventTime),
            contextWithRcId,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue).hasRemoteConfigurationId(fakeRcId)
        }
    }

    @Test
    fun `M send view event with null remoteConfigurationId W handleEvent(StopView) { no RC ID }`() {
        // Given
        val contextWithoutRcId = fakeDatadogContext.copy(remoteConfigurationId = null)

        // When
        testedScope.handleEvent(
            RumRawEvent.StopView(fakeKey, emptyMap(), eventTime = fakeEventTime),
            contextWithoutRcId,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue).hasRemoteConfigurationId(null)
        }
    }

    @Test
    fun `M send event W handleEvent(StopView) on active view { pending attributes are negative }`(
        forge: Forge
    ) {
        // Given
        testedScope.pendingActionCount = forge.aLong(min = 0, max = 100) * (-1)
        testedScope.pendingResourceCount = forge.aLong(min = 0, max = 100) * (-1)
        testedScope.pendingErrorCount = forge.aLong(min = 0, max = 100) * (-1)
        testedScope.pendingLongTaskCount = forge.aLong(min = 0, max = 100) * (-1)

        // we limit it to 100 to avoid overflow and when we add those and end up with a positive
        // number
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        val expectedAttributes = mutableMapOf<String, Any?>()
        expectedAttributes.putAll(fakeAttributes)
        expectedAttributes.putAll(attributes)

        // When
        val result = testedScope.handleEvent(
            RumRawEvent.StopView(fakeKey, attributes, eventTime = laterEventTime()),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .apply {
                    hasTimestamp(resolveExpectedTimestamp(fakeEventTime.timestamp))
                    hasName(fakeKey.name)
                    hasUrl(fakeUrl)
                    hasDurationGreaterThan(1)
                    hasVersion(2)
                    hasErrorCount(0)
                    hasCrashCount(0)
                    hasResourceCount(0)
                    hasActionCount(0)
                    hasFrustrationCount(0)
                    hasLongTaskCount(0)
                    hasFrozenFrameCount(0)
                    hasCpuMetric(null)
                    hasMemoryMetric(null, null)
                    hasRefreshRateMetric(null, null)
                    isActive(false)
                    isSlowRendered(false)
                    hasNoCustomTimings()
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasViewId(testedScope.viewId)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasSessionType(fakeRumSessionType?.toView() ?: ViewEvent.ViewEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasStartReason(fakeParentContext.sessionStartReason)
                    containsExactlyContextAttributes(expectedAttributes)
                    hasReplay(fakeHasReplay)
                    hasReplayStats(fakeReplayStats)
                    hasSource(fakeSourceViewEvent)
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toViewSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam,
                        fakeDatadogContext.deviceInfo.isLowRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasSlownessInfo(
                        fakeSlowRecords,
                        fakeSlownessRate,
                        fakeFreezeRate
                    )
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSessionActive(fakeParentContext.isSessionActive)
                    hasSampleRate(fakeSampleRate)
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isNull()
    }

    @Test
    fun `M send event W handleEvent(StopView) on active view { pending attributes are positive }`(
        forge: Forge
    ) {
        // Given
        testedScope.pendingActionCount = forge.aLong(min = 0, max = 100)
        testedScope.pendingResourceCount = forge.aLong(min = 0, max = 100)
        testedScope.pendingErrorCount = forge.aLong(min = 0, max = 100)
        testedScope.pendingLongTaskCount = forge.aLong(min = 0, max = 100)
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        val expectedAttributes = mutableMapOf<String, Any?>()
        expectedAttributes.putAll(fakeAttributes)
        expectedAttributes.putAll(attributes)

        // When
        val result = testedScope.handleEvent(
            RumRawEvent.StopView(fakeKey, attributes, eventTime = laterEventTime()),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .apply {
                    hasTimestamp(resolveExpectedTimestamp(fakeEventTime.timestamp))
                    hasName(fakeKey.name)
                    hasUrl(fakeUrl)
                    hasDurationGreaterThan(1)
                    hasVersion(2)
                    hasErrorCount(0)
                    hasCrashCount(0)
                    hasResourceCount(0)
                    hasActionCount(0)
                    hasFrustrationCount(0)
                    hasLongTaskCount(0)
                    hasFrozenFrameCount(0)
                    hasCpuMetric(null)
                    hasMemoryMetric(null, null)
                    hasRefreshRateMetric(null, null)
                    isActive(true)
                    isSlowRendered(false)
                    hasNoCustomTimings()
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasViewId(testedScope.viewId)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasSessionType(fakeRumSessionType?.toView() ?: ViewEvent.ViewEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasStartReason(fakeParentContext.sessionStartReason)
                    containsExactlyContextAttributes(expectedAttributes)
                    hasReplay(fakeHasReplay)
                    hasReplayStats(fakeReplayStats)
                    hasSource(fakeSourceViewEvent)
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toViewSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam,
                        fakeDatadogContext.deviceInfo.isLowRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasSlownessInfo(fakeSlowRecords)
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSessionActive(fakeParentContext.isSessionActive)
                    hasSampleRate(fakeSampleRate)
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M send event W handleEvent(StopView) on active view { still has ongoing resources }`(
        forge: Forge,
        @StringForgery key: String
    ) {
        // Given
        val mockResourceScope: RumScope = mock()
        whenever(mockResourceScope.handleEvent(any(), any(), any(), any())) doReturn mockResourceScope
        testedScope.activeResourceScopes[key] = mockResourceScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        val expectedAttributes = mutableMapOf<String, Any?>()
        expectedAttributes.putAll(fakeAttributes)
        expectedAttributes.putAll(attributes)

        // When
        val result = testedScope.handleEvent(
            RumRawEvent.StopView(fakeKey, attributes, eventTime = laterEventTime()),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .apply {
                    hasTimestamp(resolveExpectedTimestamp(fakeEventTime.timestamp))
                    hasName(fakeKey.name)
                    hasUrl(fakeUrl)
                    hasDurationGreaterThan(1)
                    hasVersion(2)
                    hasErrorCount(0)
                    hasCrashCount(0)
                    hasResourceCount(0)
                    hasActionCount(0)
                    hasFrustrationCount(0)
                    hasLongTaskCount(0)
                    hasFrozenFrameCount(0)
                    hasCpuMetric(null)
                    hasMemoryMetric(null, null)
                    hasRefreshRateMetric(null, null)
                    isActive(true)
                    isSlowRendered(false)
                    hasNoCustomTimings()
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasViewId(testedScope.viewId)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasSessionType(fakeRumSessionType?.toView() ?: ViewEvent.ViewEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasStartReason(fakeParentContext.sessionStartReason)
                    containsExactlyContextAttributes(expectedAttributes)
                    hasReplay(fakeHasReplay)
                    hasReplayStats(fakeReplayStats)
                    hasSource(fakeSourceViewEvent)
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toViewSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam,
                        fakeDatadogContext.deviceInfo.isLowRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasSlownessInfo(fakeSlowRecords)
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSessionActive(fakeParentContext.isSessionActive)
                    hasSampleRate(fakeSampleRate)
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M send event with user extra attributes W handleEvent(StopView) on active view`() {
        // When
        val result = testedScope.handleEvent(
            RumRawEvent.StopView(fakeKey, emptyMap(), eventTime = laterEventTime()),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .apply {
                    hasTimestamp(resolveExpectedTimestamp(fakeEventTime.timestamp))
                    hasName(fakeKey.name)
                    hasUrl(fakeUrl)
                    hasDurationGreaterThan(1)
                    hasVersion(2)
                    hasErrorCount(0)
                    hasCrashCount(0)
                    hasResourceCount(0)
                    hasActionCount(0)
                    hasFrustrationCount(0)
                    hasLongTaskCount(0)
                    hasFrozenFrameCount(0)
                    hasCpuMetric(null)
                    hasMemoryMetric(null, null)
                    hasRefreshRateMetric(null, null)
                    isActive(false)
                    isSlowRendered(false)
                    hasNoCustomTimings()
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasViewId(testedScope.viewId)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasSessionType(fakeRumSessionType?.toView() ?: ViewEvent.ViewEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasReplayStats(fakeReplayStats)
                    hasSource(fakeSourceViewEvent)
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toViewSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam,
                        fakeDatadogContext.deviceInfo.isLowRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasSlownessInfo(
                        fakeSlowRecords,
                        fakeSlownessRate,
                        fakeFreezeRate
                    )
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSessionActive(fakeParentContext.isSessionActive)
                    hasSampleRate(fakeSampleRate)
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isNull()
    }

    @Test
    fun `M not take into account global attribute removal W handleEvent(StopView) on active view`(
        forge: Forge
    ) {
        // Given
        val fakeGlobalAttributeKey = forge.anAlphabeticalString()
        val fakeGlobalAttributeValue = forge.anAlphabeticalString()
        whenever(rumMonitorConfiguration.mockInstance.getAttributes())
            .doReturn(mapOf(fakeGlobalAttributeKey to fakeGlobalAttributeValue))

        testedScope = newRumViewScope()
        mockSessionReplayContext(testedScope)

        // When
        val result = testedScope.handleEvent(
            RumRawEvent.StopView(fakeKey, emptyMap(), eventTime = laterEventTime()),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .apply {
                    hasTimestamp(resolveExpectedTimestamp(fakeEventTime.timestamp))
                    hasName(fakeKey.name)
                    hasUrl(fakeUrl)
                    hasDurationGreaterThan(1)
                    hasVersion(2)
                    hasErrorCount(0)
                    hasCrashCount(0)
                    hasResourceCount(0)
                    hasActionCount(0)
                    hasFrustrationCount(0)
                    hasLongTaskCount(0)
                    hasFrozenFrameCount(0)
                    hasCpuMetric(null)
                    hasMemoryMetric(null, null)
                    hasRefreshRateMetric(null, null)
                    isActive(false)
                    isSlowRendered(false)
                    hasNoCustomTimings()
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasViewId(testedScope.viewId)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasSessionType(fakeRumSessionType?.toView() ?: ViewEvent.ViewEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasReplayStats(fakeReplayStats)
                    hasSource(fakeSourceViewEvent)
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toViewSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam,
                        fakeDatadogContext.deviceInfo.isLowRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasSlownessInfo(
                        fakeSlowRecords,
                        fakeSlownessRate,
                        fakeFreezeRate
                    )
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSessionActive(fakeParentContext.isSessionActive)
                    hasSampleRate(fakeSampleRate)
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isNull()
    }

    @Test
    fun `M take into account global attribute update W handleEvent(StopView) on active view`(
        forge: Forge
    ) {
        // Given
        val fakeGlobalAttributeKey = forge.anAlphabeticalString()
        val fakeGlobalAttributeValue = forge.anAlphabeticalString()
        val fakeGlobalAttributeNewValue =
            fakeGlobalAttributeValue + forge.anAlphabeticalString(size = 2)
        whenever(rumMonitorConfiguration.mockInstance.getAttributes())
            .doReturn(mapOf(fakeGlobalAttributeKey to fakeGlobalAttributeValue))

        testedScope = newRumViewScope()
        mockSessionReplayContext(testedScope)
        val expectedAttributes = mutableMapOf<String, Any?>()
        expectedAttributes.putAll(fakeAttributes)
        expectedAttributes[fakeGlobalAttributeKey] = fakeGlobalAttributeNewValue
        whenever(rumMonitorConfiguration.mockInstance.getAttributes())
            .doReturn(mapOf(fakeGlobalAttributeKey to fakeGlobalAttributeNewValue))

        // When
        val result = testedScope.handleEvent(
            RumRawEvent.StopView(fakeKey, emptyMap(), eventTime = laterEventTime()),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .apply {
                    hasTimestamp(resolveExpectedTimestamp(fakeEventTime.timestamp))
                    hasName(fakeKey.name)
                    hasUrl(fakeUrl)
                    hasDurationGreaterThan(1)
                    hasVersion(2)
                    hasErrorCount(0)
                    hasCrashCount(0)
                    hasResourceCount(0)
                    hasActionCount(0)
                    hasFrustrationCount(0)
                    hasLongTaskCount(0)
                    hasFrozenFrameCount(0)
                    hasCpuMetric(null)
                    hasMemoryMetric(null, null)
                    hasRefreshRateMetric(null, null)
                    isActive(false)
                    isSlowRendered(false)
                    hasNoCustomTimings()
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasViewId(testedScope.viewId)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasSessionType(fakeRumSessionType?.toView() ?: ViewEvent.ViewEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasReplayStats(fakeReplayStats)
                    hasSource(fakeSourceViewEvent)
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toViewSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam,
                        fakeDatadogContext.deviceInfo.isLowRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasSlownessInfo(
                        fakeSlowRecords,
                        fakeSlownessRate,
                        fakeFreezeRate
                    )
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSessionActive(fakeParentContext.isSessionActive)
                    hasSampleRate(fakeSampleRate)
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isNull()
    }

    @Test
    fun `M send event once W handleEvent(StopView) twice on active view`(
        forge: Forge
    ) {
        // Given
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        val expectedAttributes = mutableMapOf<String, Any?>()
        expectedAttributes.putAll(fakeAttributes)
        expectedAttributes.putAll(attributes)

        // When
        val result = testedScope.handleEvent(
            RumRawEvent.StopView(fakeKey, attributes, eventTime = laterEventTime()),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )
        val result2 = testedScope.handleEvent(
            RumRawEvent.StopView(fakeKey, attributes, eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .apply {
                    hasTimestamp(resolveExpectedTimestamp(fakeEventTime.timestamp))
                    hasName(fakeKey.name)
                    hasUrl(fakeUrl)
                    hasDurationGreaterThan(1)
                    hasVersion(2)
                    hasErrorCount(0)
                    hasCrashCount(0)
                    hasResourceCount(0)
                    hasActionCount(0)
                    hasFrustrationCount(0)
                    hasLongTaskCount(0)
                    hasFrozenFrameCount(0)
                    hasCpuMetric(null)
                    hasMemoryMetric(null, null)
                    hasRefreshRateMetric(null, null)
                    isActive(false)
                    isSlowRendered(false)
                    hasNoCustomTimings()
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasViewId(testedScope.viewId)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasSessionType(fakeRumSessionType?.toView() ?: ViewEvent.ViewEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasReplayStats(fakeReplayStats)
                    hasSource(fakeSourceViewEvent)
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toViewSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam,
                        fakeDatadogContext.deviceInfo.isLowRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasSlownessInfo(
                        fakeSlowRecords,
                        fakeSlownessRate,
                        fakeFreezeRate
                    )
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSessionActive(fakeParentContext.isSessionActive)
                    hasSampleRate(fakeSampleRate)
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isNull()
        assertThat(result2).isNull()
    }

    @Test
    fun `M returns not null W handleEvent(StopView) and a resource is still active`(
        @StringForgery key: String,
        forge: Forge
    ) {
        // Given
        testedScope.activeResourceScopes[key] = mockChildScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        val expectedAttributes = mutableMapOf<String, Any?>()
        expectedAttributes.putAll(fakeAttributes)
        expectedAttributes.putAll(attributes)

        // When
        val result = testedScope.handleEvent(
            RumRawEvent.StopView(fakeKey, attributes, eventTime = laterEventTime()),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .apply {
                    hasTimestamp(resolveExpectedTimestamp(fakeEventTime.timestamp))
                    hasName(fakeKey.name)
                    hasUrl(fakeUrl)
                    hasDurationGreaterThan(1)
                    hasVersion(2)
                    hasErrorCount(0)
                    hasCrashCount(0)
                    hasResourceCount(0)
                    hasActionCount(0)
                    hasFrustrationCount(0)
                    hasLongTaskCount(0)
                    hasFrozenFrameCount(0)
                    hasCpuMetric(null)
                    hasMemoryMetric(null, null)
                    hasRefreshRateMetric(null, null)
                    isActive(true)
                    isSlowRendered(false)
                    hasNoCustomTimings()
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasViewId(testedScope.viewId)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasSessionType(fakeRumSessionType?.toView() ?: ViewEvent.ViewEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasReplayStats(fakeReplayStats)
                    hasSource(fakeSourceViewEvent)
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toViewSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam,
                        fakeDatadogContext.deviceInfo.isLowRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasSlownessInfo(fakeSlowRecords)
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSessionActive(fakeParentContext.isSessionActive)
                    hasSampleRate(fakeSampleRate)
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M do nothing W handleEvent(StopView) on active view without matching key`(
        @Forgery key: RumScopeKey,
        forge: Forge
    ) {
        // Given
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        val expectedAttributes = mutableMapOf<String, Any?>()
        expectedAttributes.putAll(fakeAttributes)
        expectedAttributes.putAll(attributes)

        // When
        val result = testedScope.handleEvent(
            RumRawEvent.StopView(key, attributes, eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        verifyNoInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M do nothing W handleEvent(StopView) on stopped view`(
        forge: Forge
    ) {
        // Given
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        val expectedAttributes = mutableMapOf<String, Any?>()
        expectedAttributes.putAll(fakeAttributes)
        expectedAttributes.putAll(attributes)
        testedScope.stopped = true

        // When
        val result = testedScope.handleEvent(
            RumRawEvent.StopView(fakeKey, attributes, eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        verifyNoInteractions(mockWriter)
        assertThat(result).isNull()
    }

    @Test
    fun `M send event W handleEvent(ErrorSent) on active view`(
        @LongForgery(1) pending: Long
    ) {
        // Given
        fakeEvent = RumRawEvent.ErrorSent(testedScope.viewId, eventTime = laterEventTime())
        testedScope.pendingErrorCount = pending

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .apply {
                    hasTimestamp(resolveExpectedTimestamp(fakeEventTime.timestamp))
                    hasName(fakeKey.name)
                    hasUrl(fakeUrl)
                    hasDurationGreaterThan(1)
                    hasVersion(2)
                    hasErrorCount(1)
                    hasCrashCount(0)
                    hasResourceCount(0)
                    hasActionCount(0)
                    hasFrustrationCount(0)
                    hasLongTaskCount(0)
                    hasFrozenFrameCount(0)
                    hasCpuMetric(null)
                    hasMemoryMetric(null, null)
                    hasRefreshRateMetric(null, null)
                    isActive(true)
                    isSlowRendered(false)
                    hasNoCustomTimings()
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasViewId(testedScope.viewId)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasSessionType(fakeRumSessionType?.toView() ?: ViewEvent.ViewEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasReplayStats(fakeReplayStats)
                    containsExactlyContextAttributes(fakeAttributes)
                    hasSource(fakeSourceViewEvent)
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toViewSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam,
                        fakeDatadogContext.deviceInfo.isLowRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasSlownessInfo(fakeSlowRecords)
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSessionActive(fakeParentContext.isSessionActive)
                    hasSampleRate(fakeSampleRate)
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
        assertThat(testedScope.pendingErrorCount).isEqualTo(pending - 1)
    }

    @Test
    fun `M do nothing W handleEvent(ErrorSent) on active view {unknown viewId}`(
        @Forgery viewUuid: UUID,
        @LongForgery(1) pending: Long
    ) {
        // Given
        val viewId = viewUuid.toString()
        assumeTrue(viewId != testedScope.viewId)
        fakeEvent = RumRawEvent.ErrorSent(viewId, eventTime = fakeEventTime)
        testedScope.pendingErrorCount = pending

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verifyNoInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
        assertThat(testedScope.pendingErrorCount).isEqualTo(pending)
    }

    @Test
    fun `M send event W handleEvent(ResourceSent) on active view`(
        @LongForgery(1) pending: Long,
        forge: Forge

    ) {
        // Given
        testedScope.pendingResourceCount = pending
        val fakeResourceEvent = forge.getForgery<RumRawEvent.ResourceSent>().copy(viewId = testedScope.viewId)

        // When
        val result = testedScope.handleEvent(fakeResourceEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .apply {
                    hasTimestamp(resolveExpectedTimestamp(fakeEventTime.timestamp))
                    hasName(fakeKey.name)
                    hasUrl(fakeUrl)
                    hasDurationGreaterThan(1)
                    hasVersion(2)
                    hasErrorCount(0)
                    hasCrashCount(0)
                    hasResourceCount(1)
                    hasActionCount(0)
                    hasFrustrationCount(0)
                    hasLongTaskCount(0)
                    hasFrozenFrameCount(0)
                    hasCpuMetric(null)
                    hasMemoryMetric(null, null)
                    hasRefreshRateMetric(null, null)
                    isActive(true)
                    isSlowRendered(false)
                    hasNoCustomTimings()
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasViewId(testedScope.viewId)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasSessionType(fakeRumSessionType?.toView() ?: ViewEvent.ViewEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasReplayStats(fakeReplayStats)
                    containsExactlyContextAttributes(fakeAttributes)
                    hasSource(fakeSourceViewEvent)
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toViewSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam,
                        fakeDatadogContext.deviceInfo.isLowRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasSlownessInfo(fakeSlowRecords)
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSessionActive(fakeParentContext.isSessionActive)
                    hasSampleRate(fakeSampleRate)
                }
        }
        verifyNoMoreInteractions(mockWriter)
        verify(mockNetworkSettledMetricResolver).resourceWasStopped(
            InternalResourceContext(
                fakeResourceEvent.resourceId,
                fakeResourceEvent.resourceEndTimestampInNanos
            )
        )
        assertThat(result).isSameAs(testedScope)
        assertThat(testedScope.pendingResourceCount).isEqualTo(pending - 1)
    }

    @Test
    fun `M do nothing W handleEvent(ResourceSent) on active view {unknown viewId}`(
        @Forgery viewUuid: UUID,
        @LongForgery(1) pending: Long,
        forge: Forge
    ) {
        // Given
        testedScope.pendingResourceCount = pending
        val viewId = viewUuid.toString()
        assumeTrue(viewId != testedScope.viewId)
        fakeEvent = forge.getForgery<RumRawEvent.ResourceSent>().copy(viewId = viewId)

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verifyNoInteractions(mockWriter)
        verify(mockNetworkSettledMetricResolver, never()).resourceWasStopped(any())
        assertThat(result).isSameAs(testedScope)
        assertThat(testedScope.pendingResourceCount).isEqualTo(pending)
    }

    @Test
    fun `M send event W handleEvent(ActionSent) on active view`(
        @LongForgery(1) pending: Long,
        @IntForgery(0) frustrationCount: Int,
        @Forgery actionType: ActionEvent.ActionEventActionType,
        @LongForgery(0) actionEventTimestamp: Long
    ) {
        // Given
        fakeEvent = RumRawEvent.ActionSent(
            testedScope.viewId,
            frustrationCount,
            actionType,
            actionEventTimestamp,
            eventTime = laterEventTime()
        )
        testedScope.pendingActionCount = pending

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .apply {
                    hasTimestamp(resolveExpectedTimestamp(fakeEventTime.timestamp))
                    hasName(fakeKey.name)
                    hasUrl(fakeUrl)
                    hasDurationGreaterThan(1)
                    hasVersion(2)
                    hasErrorCount(0)
                    hasCrashCount(0)
                    hasResourceCount(0)
                    hasActionCount(1)
                    hasFrustrationCount(frustrationCount.toLong())
                    hasLongTaskCount(0)
                    hasFrozenFrameCount(0)
                    hasCpuMetric(null)
                    hasMemoryMetric(null, null)
                    hasRefreshRateMetric(null, null)
                    isActive(true)
                    isSlowRendered(false)
                    hasNoCustomTimings()
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasViewId(testedScope.viewId)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasSessionType(fakeRumSessionType?.toView() ?: ViewEvent.ViewEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasReplayStats(fakeReplayStats)
                    containsExactlyContextAttributes(fakeAttributes)
                    hasSource(fakeSourceViewEvent)
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toViewSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam,
                        fakeDatadogContext.deviceInfo.isLowRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasSlownessInfo(fakeSlowRecords)
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSessionActive(fakeParentContext.isSessionActive)
                    hasSampleRate(fakeSampleRate)
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
        assertThat(testedScope.pendingActionCount).isEqualTo(pending - 1)
    }

    @Test
    fun `M do nothing W handleEvent(ActionSent) on active view {unknown viewId}`(
        @Forgery viewUuid: UUID,
        @LongForgery(1) pending: Long,
        @IntForgery(0) frustrationCount: Int,
        @Forgery actionType: ActionEvent.ActionEventActionType,
        @LongForgery(0) actionEventTimestamp: Long
    ) {
        // Given
        val viewId = viewUuid.toString()
        assumeTrue(viewId != testedScope.viewId)
        fakeEvent =
            RumRawEvent.ActionSent(
                viewId,
                frustrationCount,
                actionType,
                actionEventTimestamp,
                eventTime = fakeEventTime
            )
        testedScope.pendingActionCount = pending

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verifyNoInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
        assertThat(testedScope.pendingActionCount).isEqualTo(pending)
    }

    @Test
    fun `M send event W handleEvent(LongTaskSent) on active view {not frozen}`(
        @LongForgery(1) pendingLongTask: Long,
        @LongForgery(1) pendingFrozenFrame: Long
    ) {
        // Given
        fakeEvent = RumRawEvent.LongTaskSent(testedScope.viewId, eventTime = laterEventTime())
        testedScope.pendingLongTaskCount = pendingLongTask
        testedScope.pendingFrozenFrameCount = pendingFrozenFrame

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .apply {
                    hasTimestamp(resolveExpectedTimestamp(fakeEventTime.timestamp))
                    hasName(fakeKey.name)
                    hasUrl(fakeUrl)
                    hasDurationGreaterThan(1)
                    hasVersion(2)
                    hasErrorCount(0)
                    hasCrashCount(0)
                    hasResourceCount(0)
                    hasActionCount(0)
                    hasFrustrationCount(0)
                    hasLongTaskCount(1)
                    hasFrozenFrameCount(0)
                    hasCpuMetric(null)
                    hasMemoryMetric(null, null)
                    hasRefreshRateMetric(null, null)
                    isActive(true)
                    isSlowRendered(false)
                    hasNoCustomTimings()
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasViewId(testedScope.viewId)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasIsMainProcess(fakeDatadogContext.processInfo.isMainProcess)
                    hasSessionTimeseries(fakeParentContext.hasTimeseries)
                    hasSessionType(fakeRumSessionType?.toView() ?: ViewEvent.ViewEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasReplayStats(fakeReplayStats)
                    containsExactlyContextAttributes(fakeAttributes)
                    hasSource(fakeSourceViewEvent)
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toViewSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam,
                        fakeDatadogContext.deviceInfo.isLowRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasSlownessInfo(fakeSlowRecords)
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSessionActive(fakeParentContext.isSessionActive)
                    hasSampleRate(fakeSampleRate)
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
        assertThat(testedScope.pendingLongTaskCount).isEqualTo(pendingLongTask - 1)
        assertThat(testedScope.pendingFrozenFrameCount).isEqualTo(pendingFrozenFrame)
    }

    @Test
    fun `M send event W handleEvent(LongTaskSent) on active view {frozen}`(
        @LongForgery(1) pendingLongTask: Long,
        @LongForgery(1) pendingFrozenFrame: Long
    ) {
        // Given
        fakeEvent = RumRawEvent.LongTaskSent(testedScope.viewId, eventTime = laterEventTime(), isFrozenFrame = true)
        testedScope.pendingLongTaskCount = pendingLongTask
        testedScope.pendingFrozenFrameCount = pendingFrozenFrame

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .apply {
                    hasTimestamp(resolveExpectedTimestamp(fakeEventTime.timestamp))
                    hasName(fakeKey.name)
                    hasUrl(fakeUrl)
                    hasDurationGreaterThan(1)
                    hasVersion(2)
                    hasErrorCount(0)
                    hasCrashCount(0)
                    hasResourceCount(0)
                    hasActionCount(0)
                    hasFrustrationCount(0)
                    hasLongTaskCount(1)
                    hasFrozenFrameCount(1)
                    hasCpuMetric(null)
                    hasMemoryMetric(null, null)
                    hasRefreshRateMetric(null, null)
                    isActive(true)
                    isSlowRendered(false)
                    hasNoCustomTimings()
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasViewId(testedScope.viewId)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasSessionType(fakeRumSessionType?.toView() ?: ViewEvent.ViewEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasReplayStats(fakeReplayStats)
                    containsExactlyContextAttributes(fakeAttributes)
                    hasSource(fakeSourceViewEvent)
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toViewSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam,
                        fakeDatadogContext.deviceInfo.isLowRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasSlownessInfo(fakeSlowRecords)
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSessionActive(fakeParentContext.isSessionActive)
                    hasSampleRate(fakeSampleRate)
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
        assertThat(testedScope.pendingLongTaskCount).isEqualTo(pendingLongTask - 1)
        assertThat(testedScope.pendingFrozenFrameCount).isEqualTo(pendingFrozenFrame - 1)
    }

    @Test
    fun `M do nothing W handleEvent(LongTaskSent) on active view {unknown viewId}`(
        @Forgery viewUuid: UUID,
        @LongForgery(1) pending: Long
    ) {
        // Given
        val viewId = viewUuid.toString()
        assumeTrue(viewId != testedScope.viewId)
        fakeEvent = RumRawEvent.LongTaskSent(viewId, eventTime = fakeEventTime)
        testedScope.pendingLongTaskCount = pending

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verifyNoInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
        assertThat(testedScope.pendingLongTaskCount).isEqualTo(pending)
    }

    @Test
    fun `M send event W handleEvent(ErrorSent) on stopped view`(
        @LongForgery(1L, 500_000_000L) durationNs: Long
    ) {
        // Given
        testedScope.stopped = true
        testedScope.stoppedNanos = fakeEventTime.nanoTime + durationNs
        testedScope.pendingErrorCount = 1
        fakeEvent = RumRawEvent.ErrorSent(testedScope.viewId, eventTime = fakeEventTime)

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .apply {
                    hasTimestamp(resolveExpectedTimestamp(fakeEventTime.timestamp))
                    hasName(fakeKey.name)
                    hasUrl(fakeUrl)
                    hasDuration(durationNs)
                    hasVersion(2)
                    hasErrorCount(1)
                    hasCrashCount(0)
                    hasResourceCount(0)
                    hasActionCount(0)
                    hasFrustrationCount(0)
                    hasLongTaskCount(0)
                    hasFrozenFrameCount(0)
                    hasCpuMetric(null)
                    hasMemoryMetric(null, null)
                    hasRefreshRateMetric(null, null)
                    isActive(false)
                    isSlowRendered(false)
                    hasNoCustomTimings()
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasViewId(testedScope.viewId)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasSessionType(fakeRumSessionType?.toView() ?: ViewEvent.ViewEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasReplayStats(fakeReplayStats)
                    containsExactlyContextAttributes(fakeAttributes)
                    hasSource(fakeSourceViewEvent)
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toViewSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam,
                        fakeDatadogContext.deviceInfo.isLowRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasSlownessInfo(
                        fakeSlowRecords,
                        fakeSlownessRate,
                        fakeFreezeRate
                    )
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSessionActive(fakeParentContext.isSessionActive)
                    hasSampleRate(fakeSampleRate)
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isNull()
        assertThat(testedScope.pendingErrorCount).isEqualTo(0)
    }

    @Test
    fun `M do nothing W handleEvent(ErrorSent) on stopped view {unknown viewId}`(
        @Forgery viewUuid: UUID,
        @LongForgery(1) pending: Long
    ) {
        // Given
        testedScope.stopped = true
        testedScope.pendingErrorCount = pending
        val viewId = viewUuid.toString()
        assumeTrue(viewId != testedScope.viewId)
        fakeEvent = RumRawEvent.ErrorSent(viewId, eventTime = fakeEventTime)

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verifyNoInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
        assertThat(testedScope.pendingErrorCount).isEqualTo(pending)
    }

    @Test
    fun `M send event W handleEvent(ResourceSent) on stopped view`(
        forge: Forge,
        @LongForgery(0L, 500_000_000L) durationNs: Long
    ) {
        // Given
        testedScope.stopped = true
        testedScope.stoppedNanos = fakeEventTime.nanoTime + durationNs
        testedScope.pendingResourceCount = 1
        val fakeResourceSent = forge.getForgery<RumRawEvent.ResourceSent>().copy(viewId = testedScope.viewId)

        // When
        val result = testedScope.handleEvent(fakeResourceSent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .apply {
                    hasTimestamp(resolveExpectedTimestamp(fakeEventTime.timestamp))
                    hasName(fakeKey.name)
                    hasUrl(fakeUrl)
                    hasDuration(durationNs)
                    hasVersion(2)
                    hasErrorCount(0)
                    hasCrashCount(0)
                    hasResourceCount(1)
                    hasActionCount(0)
                    hasFrustrationCount(0)
                    hasLongTaskCount(0)
                    hasFrozenFrameCount(0)
                    hasCpuMetric(null)
                    hasMemoryMetric(null, null)
                    hasRefreshRateMetric(null, null)
                    isActive(false)
                    isSlowRendered(false)
                    hasNoCustomTimings()
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasViewId(testedScope.viewId)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasSessionType(fakeRumSessionType?.toView() ?: ViewEvent.ViewEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasReplayStats(fakeReplayStats)
                    containsExactlyContextAttributes(fakeAttributes)
                    hasSource(fakeSourceViewEvent)
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toViewSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam,
                        fakeDatadogContext.deviceInfo.isLowRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasSlownessInfo(
                        fakeSlowRecords,
                        fakeSlownessRate,
                        fakeFreezeRate
                    )
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSessionActive(fakeParentContext.isSessionActive)
                    hasSampleRate(fakeSampleRate)
                }
        }
        verifyNoMoreInteractions(mockWriter)
        verify(mockNetworkSettledMetricResolver).resourceWasStopped(
            InternalResourceContext(
                resourceId = fakeResourceSent.resourceId,
                eventCreatedAtNanos = fakeResourceSent.resourceEndTimestampInNanos
            )
        )
        assertThat(result).isNull()
        assertThat(testedScope.pendingResourceCount).isEqualTo(0)
    }

    @Test
    fun `M do nothing W handleEvent(ResourceSent) on stopped view {unknown viewId}`(
        @Forgery viewUuid: UUID,
        @LongForgery(1) pending: Long,
        forge: Forge
    ) {
        // Given
        testedScope.stopped = true
        testedScope.pendingResourceCount = pending
        val viewId = viewUuid.toString()
        assumeTrue(viewId != testedScope.viewId)
        fakeEvent = forge.getForgery<RumRawEvent.ResourceSent>().copy(viewId = viewId)

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verifyNoInteractions(mockWriter)
        verify(mockNetworkSettledMetricResolver, never()).resourceWasStopped(any())
        assertThat(result).isSameAs(testedScope)
        assertThat(testedScope.pendingResourceCount).isEqualTo(pending)
    }

    @Test
    fun `M send event W handleEvent(ActionSent) on stopped view`(
        @IntForgery(0) frustrationCount: Int,
        @Forgery actionType: ActionEvent.ActionEventActionType,
        @LongForgery(0L) actionEventTimestamp: Long,
        @LongForgery(0L, 500_000_000L) durationNs: Long
    ) {
        // Given
        testedScope.stopped = true
        testedScope.stoppedNanos = fakeEventTime.nanoTime + durationNs
        testedScope.pendingActionCount = 1
        fakeEvent = RumRawEvent.ActionSent(
            testedScope.viewId,
            frustrationCount,
            actionType,
            actionEventTimestamp,
            eventTime = fakeEventTime
        )

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .apply {
                    hasTimestamp(resolveExpectedTimestamp(fakeEventTime.timestamp))
                    hasName(fakeKey.name)
                    hasUrl(fakeUrl)
                    hasDurationGreaterThan(1)
                    hasVersion(2)
                    hasErrorCount(0)
                    hasCrashCount(0)
                    hasResourceCount(0)
                    hasActionCount(1)
                    hasFrustrationCount(frustrationCount.toLong())
                    hasLongTaskCount(0)
                    hasFrozenFrameCount(0)
                    hasCpuMetric(null)
                    hasMemoryMetric(null, null)
                    hasRefreshRateMetric(null, null)
                    isActive(false)
                    isSlowRendered(false)
                    hasNoCustomTimings()
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasViewId(testedScope.viewId)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasSessionType(fakeRumSessionType?.toView() ?: ViewEvent.ViewEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasReplayStats(fakeReplayStats)
                    containsExactlyContextAttributes(fakeAttributes)
                    hasSource(fakeSourceViewEvent)
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toViewSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam,
                        fakeDatadogContext.deviceInfo.isLowRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasSlownessInfo(
                        fakeSlowRecords,
                        fakeSlownessRate,
                        fakeFreezeRate
                    )
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSessionActive(fakeParentContext.isSessionActive)
                    hasSampleRate(fakeSampleRate)
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isNull()
        assertThat(testedScope.pendingActionCount).isEqualTo(0)
    }

    @Test
    fun `M do nothing W handleEvent(ActionSent) on stopped view {unknown viewId}`(
        @Forgery viewUuid: UUID,
        @LongForgery(1) pending: Long,
        @IntForgery(0) frustrationCount: Int,
        @Forgery actionType: ActionEvent.ActionEventActionType,
        @LongForgery(0) actionEventTimestamp: Long
    ) {
        // Given
        testedScope.stopped = true
        testedScope.pendingActionCount = pending
        val viewId = viewUuid.toString()
        assumeTrue(viewId != testedScope.viewId)
        fakeEvent =
            RumRawEvent.ActionSent(
                viewId,
                frustrationCount,
                actionType,
                actionEventTimestamp,
                eventTime = fakeEventTime
            )

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verifyNoInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
        assertThat(testedScope.pendingActionCount).isEqualTo(pending)
    }

    @Test
    fun `M send event W handleEvent(LongTaskSent) on stopped view`(
        @LongForgery(0L, 500_000_000L) durationNs: Long
    ) {
        // Given
        testedScope.stopped = true
        testedScope.stoppedNanos = fakeEventTime.nanoTime + durationNs
        testedScope.pendingLongTaskCount = 1
        fakeEvent = RumRawEvent.LongTaskSent(testedScope.viewId, eventTime = fakeEventTime)

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .apply {
                    hasTimestamp(resolveExpectedTimestamp(fakeEventTime.timestamp))
                    hasName(fakeKey.name)
                    hasUrl(fakeUrl)
                    hasDurationGreaterThan(1)
                    hasVersion(2)
                    hasErrorCount(0)
                    hasCrashCount(0)
                    hasResourceCount(0)
                    hasActionCount(0)
                    hasFrustrationCount(0)
                    hasLongTaskCount(1)
                    hasFrozenFrameCount(0)
                    hasCpuMetric(null)
                    hasMemoryMetric(null, null)
                    hasRefreshRateMetric(null, null)
                    isActive(false)
                    isSlowRendered(false)
                    hasNoCustomTimings()
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasViewId(testedScope.viewId)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasSessionType(fakeRumSessionType?.toView() ?: ViewEvent.ViewEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasReplayStats(fakeReplayStats)
                    containsExactlyContextAttributes(fakeAttributes)
                    hasSource(fakeSourceViewEvent)
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toViewSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam,
                        fakeDatadogContext.deviceInfo.isLowRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasSlownessInfo(
                        fakeSlowRecords,
                        fakeSlownessRate,
                        fakeFreezeRate
                    )
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSessionActive(fakeParentContext.isSessionActive)
                    hasSampleRate(fakeSampleRate)
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isNull()
        assertThat(testedScope.pendingLongTaskCount).isEqualTo(0)
    }

    @Test
    fun `M do nothing W handleEvent(LongTaskSent) on stopped view {unknown viewId}`(
        @Forgery viewUuid: UUID,
        @LongForgery(1) pending: Long
    ) {
        // Given
        testedScope.stopped = true
        testedScope.pendingLongTaskCount = pending
        val viewId = viewUuid.toString()
        assumeTrue(viewId != testedScope.viewId)
        fakeEvent = RumRawEvent.LongTaskSent(viewId, eventTime = fakeEventTime)

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verifyNoInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
        assertThat(testedScope.pendingLongTaskCount).isEqualTo(pending)
    }

    @Test
    fun `M returns null W handleEvent(any) on stopped view {no pending event}`() {
        // Given
        testedScope.stopped = true

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verifyNoInteractions(mockWriter)
        assertThat(result).isNull()
    }

    @Test
    fun `M remove the hasReplay entry W handleEvent(any) on stopped view {no pending event}`(
        forge: Forge
    ) {
        // Given
        val argumentCaptor = argumentCaptor<(MutableMap<String, Any?>) -> Unit>()
        val fakeSessionReplayContext = forge.exhaustiveAttributes()
            .apply { put(testedScope.viewId, forge.aBool()) }
        testedScope.stopped = true

        // When
        testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verify(rumMonitorConfiguration.mockSdkCore).updateFeatureContext(
            eq(Feature.SESSION_REPLAY_FEATURE_NAME),
            eq(true),
            argumentCaptor.capture()
        )
        argumentCaptor.firstValue.invoke(fakeSessionReplayContext)
        assertThat(fakeSessionReplayContext).doesNotContainKey(testedScope.viewId)
    }

    @Test
    fun `M returns self W handleEvent(any) on stopped view {pending action event}`(
        @LongForgery(1, 32) pendingEvents: Long
    ) {
        // Given
        testedScope.stopped = true
        testedScope.pendingActionCount = pendingEvents

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verifyNoInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
        verify(rumMonitorConfiguration.mockSdkCore, never()).updateFeatureContext(
            eq(Feature.SESSION_REPLAY_FEATURE_NAME),
            any(),
            any()
        )
    }

    @Test
    fun `M returns self W handleEvent(any) on stopped view {pending resource event}`(
        @LongForgery(1, 32) pendingEvents: Long
    ) {
        // Given
        testedScope.stopped = true
        testedScope.pendingResourceCount = pendingEvents

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verifyNoInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
        verify(rumMonitorConfiguration.mockSdkCore, never()).updateFeatureContext(
            eq(Feature.SESSION_REPLAY_FEATURE_NAME),
            any(),
            any()
        )
    }

    @Test
    fun `M returns self W handleEvent(any) on stopped view {pending error event}`(
        @LongForgery(1, 32) pendingEvents: Long
    ) {
        // Given
        testedScope.stopped = true
        testedScope.pendingErrorCount = pendingEvents

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verifyNoInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
        verify(rumMonitorConfiguration.mockSdkCore, never()).updateFeatureContext(
            eq(Feature.SESSION_REPLAY_FEATURE_NAME),
            any(),
            any()
        )
    }

    @Test
    fun `M returns self W handleEvent(any) on stopped view {pending long task event}`(
        @LongForgery(1, 32) pendingEvents: Long
    ) {
        // Given
        testedScope.stopped = true
        testedScope.pendingLongTaskCount = pendingEvents

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verifyNoInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
        verify(rumMonitorConfiguration.mockSdkCore, never()).updateFeatureContext(
            eq(Feature.SESSION_REPLAY_FEATURE_NAME),
            any(),
            any()
        )
    }

    @Test
    fun `M send event with synthetics info W handleEvent(StopView) on active view`(
        @StringForgery fakeTestId: String,
        @StringForgery fakeResultId: String,
        forge: Forge
    ) {
        // Given
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        val expectedAttributes = mutableMapOf<String, Any?>()
        expectedAttributes.putAll(fakeAttributes)
        expectedAttributes.putAll(attributes)
        fakeParentContext = fakeParentContext.copy(
            syntheticsTestId = fakeTestId,
            syntheticsResultId = fakeResultId
        )
        whenever(mockParentScope.getRumContext()) doReturn fakeParentContext

        // When
        val result = testedScope.handleEvent(
            RumRawEvent.StopView(fakeKey, attributes, eventTime = laterEventTime()),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .apply {
                    hasTimestamp(resolveExpectedTimestamp(fakeEventTime.timestamp))
                    hasName(fakeKey.name)
                    hasUrl(fakeUrl)
                    hasDurationGreaterThan(1)
                    hasVersion(2)
                    hasErrorCount(0)
                    hasCrashCount(0)
                    hasResourceCount(0)
                    hasActionCount(0)
                    hasFrustrationCount(0)
                    hasLongTaskCount(0)
                    hasFrozenFrameCount(0)
                    hasCpuMetric(null)
                    hasMemoryMetric(null, null)
                    hasRefreshRateMetric(null, null)
                    isActive(false)
                    isSlowRendered(false)
                    hasNoCustomTimings()
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasViewId(testedScope.viewId)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasSessionType(fakeRumSessionType?.toView() ?: ViewEvent.ViewEventSessionType.SYNTHETICS)
                    hasSyntheticsTest(fakeTestId, fakeResultId)
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasReplayStats(fakeReplayStats)
                    hasSource(fakeSourceViewEvent)
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toViewSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam,
                        fakeDatadogContext.deviceInfo.isLowRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasSlownessInfo(
                        fakeSlowRecords,
                        fakeSlownessRate,
                        fakeFreezeRate
                    )
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSessionActive(fakeParentContext.isSessionActive)
                    hasSampleRate(fakeSampleRate)
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isNull()
    }

    // endregion

    // region Action

    @ParameterizedTest
    @EnumSource(RumActionType::class, names = ["CUSTOM"], mode = EnumSource.Mode.EXCLUDE)
    fun `M create ActionScope W handleEvent(StartAction+!CUSTOM)`(
        type: RumActionType,
        @StringForgery name: String,
        @BoolForgery waitForStop: Boolean,
        forge: Forge
    ) {
        // Given
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)

        // When
        val fakeStartActionEvent = RumRawEvent.StartAction(
            type = type,
            name = name,
            waitForStop = waitForStop,
            eventTime = fakeEventTime,
            attributes = attributes
        )
        val result = testedScope.handleEvent(
            fakeStartActionEvent,
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        verifyNoInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
        assertThat(testedScope.activeActionScope).isInstanceOf(RumActionScope::class.java)
        val actionScope = testedScope.activeActionScope as RumActionScope
        assertThat(actionScope.name).isEqualTo(name)
        assertThat(actionScope.eventTimestamp)
            .isEqualTo(resolveExpectedTimestamp(fakeStartActionEvent.eventTime.timestamp))
        assertThat(actionScope.waitForStop).isEqualTo(waitForStop)
        assertThat(actionScope.actionAttributes).containsAllEntriesOf(attributes)
        assertThat(actionScope.parentScope).isSameAs(testedScope)
        assertThat(actionScope.sampleRate).isCloseTo(fakeSampleRate, Assertions.offset(0.001f))
    }

    @ParameterizedTest
    @EnumSource(RumActionType::class, names = ["CUSTOM"], mode = EnumSource.Mode.EXCLUDE)
    fun `M pass heatmapData through W handleEvent(StartAction) {heatmapData set}`(
        type: RumActionType,
        @StringForgery name: String,
        @BoolForgery waitForStop: Boolean,
        @Forgery fakeHeatmapData: NativeHeatmapActionData,
        forge: Forge
    ) {
        // Given
        val mockHeatmapRegistry: HeatmapIdentifierRegistry = mock()
        testedScope = newRumViewScope(heatmapIdentifierRegistry = mockHeatmapRegistry)
        val fakeStartActionEvent = RumRawEvent.StartAction(
            type = type,
            name = name,
            waitForStop = waitForStop,
            eventTime = fakeEventTime,
            nativeHeatmapActionData = fakeHeatmapData,
            attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        )

        // When
        testedScope.handleEvent(fakeStartActionEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        val actionScope = testedScope.activeActionScope as RumActionScope
        assertThat(actionScope.heatmapResolver).isInstanceOf(HeatmapActionResolver.Native::class.java)
    }

    @Test
    fun `M create ActionScope W handleEvent(StartAction+CUSTOM+cont)`(
        @StringForgery name: String,
        forge: Forge
    ) {
        // Given
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)

        // When
        val fakeStartActionEvent =
            RumRawEvent.StartAction(
                RumActionType.CUSTOM,
                name,
                waitForStop = true,
                eventTime = fakeEventTime,
                attributes = attributes
            )
        val result = testedScope.handleEvent(
            fakeStartActionEvent,
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        verifyNoInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
        assertThat(testedScope.activeActionScope).isInstanceOf(RumActionScope::class.java)
        val actionScope = testedScope.activeActionScope as RumActionScope
        assertThat(actionScope.name).isEqualTo(name)
        assertThat(actionScope.eventTimestamp)
            .isEqualTo(resolveExpectedTimestamp(fakeStartActionEvent.eventTime.timestamp))
        assertThat(actionScope.waitForStop).isTrue()
        assertThat(actionScope.actionAttributes).containsAllEntriesOf(attributes)
        assertThat(actionScope.parentScope).isSameAs(testedScope)
        assertThat(actionScope.sampleRate).isCloseTo(fakeSampleRate, Assertions.offset(0.001f))
    }

    @Test
    fun `M send action immediately W handleEvent(StartAction+CUSTOM+instant) + no active ActionScope`(
        @StringForgery name: String,
        forge: Forge
    ) {
        // Given
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent =
            RumRawEvent.StartAction(
                RumActionType.CUSTOM,
                name,
                false,
                eventTime = fakeEventTime,
                attributes = attributes
            )

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<ActionEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(firstValue)
                .apply {
                    hasNonNullId()
                    hasType(RumActionType.CUSTOM)
                    hasTargetName(name)
                    hasResourceCount(0)
                    hasErrorCount(0)
                    hasCrashCount(0)
                    hasLongTaskCount(0)
                    hasView(testedScope.getRumContext())
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasSampleRate(fakeSampleRate)
                }
        }
        verifyNoMoreInteractions(mockWriter)

        assertThat(result).isSameAs(testedScope)
        assertThat(testedScope.activeActionScope).isNull()
        assertThat(testedScope.pendingActionCount).isEqualTo(1)
    }

    @ParameterizedTest
    @EnumSource(RumActionType::class, names = ["CUSTOM"], mode = EnumSource.Mode.EXCLUDE)
    fun `M do nothing + log warning W handleEvent(StartAction+!CUSTOM)+active child ActionScope`(
        actionType: RumActionType,
        @StringForgery name: String,
        @BoolForgery waitForStop: Boolean,
        forge: Forge
    ) {
        // Given
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        testedScope.activeActionScope = mockChildScope
        fakeEvent = RumRawEvent.StartAction(
            type = actionType,
            name = name,
            waitForStop = waitForStop,
            eventTime = fakeEventTime,
            attributes = attributes
        )
        whenever(
            mockChildScope.handleEvent(
                fakeEvent,
                fakeDatadogContext,
                mockEventWriteScope,
                mockWriter
            )
        ) doReturn mockChildScope

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verify(mockChildScope).handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)
        verifyNoInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
        assertThat(testedScope.activeActionScope).isSameAs(mockChildScope)

        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.USER,
            RumViewScope.ACTION_DROPPED_WARNING.format(
                Locale.US,
                (fakeEvent as RumRawEvent.StartAction).type,
                (fakeEvent as RumRawEvent.StartAction).name
            )
        )
    }

    @Test
    fun `M do nothing + log warning W handleEvent(StartAction+CUSTOM+cont) + child ActionScope`(
        @StringForgery name: String,
        forge: Forge
    ) {
        // Given
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        testedScope.activeActionScope = mockChildScope
        fakeEvent =
            RumRawEvent.StartAction(
                type = RumActionType.CUSTOM,
                name = name,
                waitForStop = true,
                eventTime = fakeEventTime,
                attributes = attributes
            )
        whenever(
            mockChildScope.handleEvent(
                fakeEvent,
                fakeDatadogContext,
                mockEventWriteScope,
                mockWriter
            )
        ) doReturn mockChildScope

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verify(mockChildScope).handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)
        verifyNoInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
        assertThat(testedScope.activeActionScope).isSameAs(mockChildScope)

        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.USER,
            RumViewScope.ACTION_DROPPED_WARNING.format(
                Locale.US,
                (fakeEvent as RumRawEvent.StartAction).type,
                (fakeEvent as RumRawEvent.StartAction).name
            )
        )
    }

    @Test
    fun `M send action W handleEvent(StartAction+CUSTOM+instant) + active child ActionScope`(
        @StringForgery name: String,
        forge: Forge
    ) {
        // Given
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        testedScope.activeActionScope = mockChildScope
        fakeEvent = RumRawEvent.StartAction(
            type = RumActionType.CUSTOM,
            name = name,
            waitForStop = false,
            eventTime = fakeEventTime,
            attributes = attributes
        )
        whenever(
            mockChildScope.handleEvent(
                fakeEvent,
                fakeDatadogContext,
                mockEventWriteScope,
                mockWriter
            )
        ) doReturn mockChildScope

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<ActionEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(firstValue)
                .apply {
                    hasNonNullId()
                    hasType(RumActionType.CUSTOM)
                    hasTargetName(name)
                    hasDuration(1)
                    hasResourceCount(0)
                    hasErrorCount(0)
                    hasCrashCount(0)
                    hasLongTaskCount(0)
                    hasView(testedScope.getRumContext())
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasSessionType(fakeRumSessionType?.toAction() ?: ActionEvent.ActionEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasSource(fakeSourceActionEvent)
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toActionSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.isLowRam,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasConnectivityInfo(fakeNetworkInfoAtScopeStart)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSampleRate(fakeSampleRate)
                }
        }
        verifyNoMoreInteractions(mockWriter)

        assertThat(result).isSameAs(testedScope)
        assertThat(testedScope.activeActionScope).isSameAs(mockChildScope)
        assertThat(testedScope.pendingActionCount).isEqualTo(1)
    }

    @Test
    fun `M send action with synthetics W handleEvent(StartAction+CUSTOM+instant) + active child ActionScope`(
        @StringForgery name: String,
        @StringForgery fakeTestId: String,
        @StringForgery fakeResultId: String,
        forge: Forge
    ) {
        // Given
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        testedScope.activeActionScope = mockChildScope
        fakeEvent = RumRawEvent.StartAction(
            type = RumActionType.CUSTOM,
            name = name,
            waitForStop = false,
            eventTime = fakeEventTime,
            attributes = attributes
        )
        whenever(
            mockChildScope.handleEvent(
                fakeEvent,
                fakeDatadogContext,
                mockEventWriteScope,
                mockWriter
            )
        ) doReturn mockChildScope
        fakeParentContext = fakeParentContext.copy(
            syntheticsTestId = fakeTestId,
            syntheticsResultId = fakeResultId
        )
        whenever(mockParentScope.getRumContext()) doReturn fakeParentContext

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<ActionEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(firstValue)
                .apply {
                    hasNonNullId()
                    hasType(RumActionType.CUSTOM)
                    hasTargetName(name)
                    hasDuration(1)
                    hasResourceCount(0)
                    hasErrorCount(0)
                    hasCrashCount(0)
                    hasLongTaskCount(0)
                    hasView(testedScope.getRumContext())
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasSessionType(fakeRumSessionType?.toAction() ?: ActionEvent.ActionEventSessionType.SYNTHETICS)
                    hasSyntheticsTest(fakeTestId, fakeResultId)
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasSource(fakeSourceActionEvent)
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toActionSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.isLowRam,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasConnectivityInfo(fakeNetworkInfoAtScopeStart)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSampleRate(fakeSampleRate)
                }
        }
        verifyNoMoreInteractions(mockWriter)

        assertThat(result).isSameAs(testedScope)
        assertThat(testedScope.activeActionScope).isSameAs(mockChildScope)
        assertThat(testedScope.pendingActionCount).isEqualTo(1)
    }

    @Test
    fun `M do nothing W handleEvent(StartAction) on stopped view`(
        @Forgery type: RumActionType,
        @StringForgery name: String,
        @BoolForgery waitForStop: Boolean,
        forge: Forge
    ) {
        // Given
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        testedScope.stopped = true
        fakeEvent = RumRawEvent.StartAction(
            type = type,
            name = name,
            waitForStop = waitForStop,
            eventTime = fakeEventTime,
            attributes = attributes
        )

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verifyNoInteractions(mockWriter)
        assertThat(result).isNull()
        assertThat(testedScope.activeActionScope).isNull()
    }

    @Test
    fun `M send event to child ActionScope W handleEvent(StartView) on active view`() {
        // Given
        testedScope.activeActionScope = mockChildScope

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verify(mockChildScope).handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)
        verifyNoInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M send event to child ActionScope W handleEvent() on stopped view`() {
        // Given
        testedScope.stopped = true
        testedScope.activeActionScope = mockChildScope

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verify(mockChildScope).handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)
        verifyNoInteractions(mockWriter)
        assertThat(result).isNull()
    }

    @Test
    fun `M remove child ActionScope W handleEvent() returns null`() {
        // Given
        testedScope.activeActionScope = mockChildScope
        whenever(
            mockChildScope.handleEvent(
                fakeEvent,
                fakeDatadogContext,
                mockEventWriteScope,
                mockWriter
            )
        ) doReturn null

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verify(mockChildScope).handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)
        verifyNoInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
        assertThat(testedScope.activeActionScope).isNull()
    }

    @Test
    fun `M wait for pending W handleEvent(StartAction) on active view`(
        @Forgery type: RumActionType,
        @StringForgery name: String,
        @BoolForgery waitForStop: Boolean
    ) {
        // Given
        testedScope.activeActionScope = null
        testedScope.pendingActionCount = 0
        fakeEvent = RumRawEvent.StartAction(
            type = type,
            name = name,
            waitForStop = waitForStop,
            eventTime = fakeEventTime,
            attributes = emptyMap()
        )

        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        assertThat(testedScope.pendingActionCount).isEqualTo(1)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M decrease pending Action W handleEvent(ActionDropped) on active view`(
        @LongForgery(1) pending: Long
    ) {
        // Given
        testedScope.pendingActionCount = pending
        fakeEvent = RumRawEvent.ActionDropped(testedScope.viewId, eventTime = fakeEventTime)

        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        assertThat(testedScope.pendingActionCount).isEqualTo(pending - 1)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M decrease pending Action W handleEvent(ActionDropped) on stopped view`() {
        // Given
        testedScope.pendingActionCount = 1
        fakeEvent = RumRawEvent.ActionDropped(testedScope.viewId, eventTime = fakeEventTime)
        testedScope.stopped = true

        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        assertThat(testedScope.pendingActionCount).isEqualTo(0)
        assertThat(result).isNull()
    }

    @Test
    fun `M do nothing W handleEvent(ActionDropped) on active view {unknown viewId}`(
        @LongForgery(1) pending: Long,
        @Forgery viewUuid: UUID
    ) {
        // Given
        val viewId = viewUuid.toString()
        assumeTrue(viewId != testedScope.viewId)
        testedScope.pendingActionCount = pending
        fakeEvent = RumRawEvent.ActionDropped(viewId, eventTime = fakeEventTime)

        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        assertThat(testedScope.pendingActionCount).isEqualTo(pending)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M do nothing W handleEvent(ActionDropped) on stopped view {unknown viewId}`(
        @LongForgery(1) pending: Long,
        @Forgery viewUuid: UUID
    ) {
        // Given
        val viewId = viewUuid.toString()
        assumeTrue(viewId != testedScope.viewId)
        testedScope.pendingActionCount = pending
        fakeEvent = RumRawEvent.ActionDropped(viewId, eventTime = fakeEventTime)
        testedScope.stopped = true

        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        assertThat(testedScope.pendingActionCount).isEqualTo(pending)
        assertThat(result).isSameAs(testedScope)
    }

    // endregion

    // region Resource

    @Test
    fun `M create ResourceScope W handleEvent(StartResource)`(
        @StringForgery key: String,
        @Forgery method: RumResourceMethod,
        @StringForgery(regex = "http(s?)://[a-z]+\\.com/[a-z]+") url: String,
        forge: Forge
    ) {
        // Given
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)

        // When
        val fakeEvent = RumRawEvent.StartResource(key, url, method, attributes, eventTime = fakeEventTime)
        val result = testedScope.handleEvent(
            fakeEvent,
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        verifyNoInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
        assertThat(testedScope.activeResourceScopes).isNotEmpty()
        val entry = testedScope.activeResourceScopes.entries.first()
        assertThat(entry.key).isEqualTo(key)
        assertThat(entry.value).isInstanceOf(RumResourceScope::class.java)
        val resourceScope = entry.value as RumResourceScope
        assertThat(resourceScope.parentScope).isSameAs(testedScope)
        assertThat(resourceScope.resourceAttributes).containsAllEntriesOf(attributes)
        assertThat(resourceScope.key).isSameAs(key)
        assertThat(resourceScope.url).isEqualTo(url)
        assertThat(resourceScope.method).isSameAs(method)
        assertThat(resourceScope.eventTimestamp)
            .isEqualTo(resolveExpectedTimestamp(fakeEvent.eventTime.timestamp))
        assertThat(resourceScope.firstPartyHostHeaderTypeResolver).isSameAs(mockResolver)
        assertThat(resourceScope.sampleRate).isCloseTo(fakeSampleRate, Assertions.offset(0.001f))
    }

    @Test
    fun `M create ResourceScope with active actionId W handleEvent(StartResource)`(
        @StringForgery key: String,
        @Forgery method: RumResourceMethod,
        @StringForgery(regex = "http(s?)://[a-z]+\\.com/[a-z]+") url: String,
        forge: Forge
    ) {
        // Given
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.StartResource(key, url, method, attributes, eventTime = fakeEventTime)

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verify(mockActionScope).handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)
        verifyNoInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
        assertThat(testedScope.activeResourceScopes).isNotEmpty()
        val entry = testedScope.activeResourceScopes.entries.first()
        assertThat(entry.key).isEqualTo(key)
        val resourceScope = entry.value as RumResourceScope
        assertThat(resourceScope.parentScope).isSameAs(testedScope)
        assertThat(resourceScope.resourceAttributes).containsAllEntriesOf(attributes)
        assertThat(resourceScope.key).isSameAs(key)
        assertThat(resourceScope.url).isEqualTo(url)
        assertThat(resourceScope.method).isSameAs(method)
        assertThat(resourceScope.eventTimestamp)
            .isEqualTo(resolveExpectedTimestamp(fakeEvent.eventTime.timestamp))
        assertThat(resourceScope.firstPartyHostHeaderTypeResolver).isSameAs(mockResolver)
        assertThat(resourceScope.sampleRate).isCloseTo(fakeSampleRate, Assertions.offset(0.001f))
    }

    @Test
    fun `M send event to children ResourceScopes W handleEvent(StartView) on active view`(
        @StringForgery key: String
    ) {
        // Given
        testedScope.activeResourceScopes[key] = mockChildScope
        whenever(
            mockChildScope.handleEvent(
                fakeEvent,
                fakeDatadogContext,
                mockEventWriteScope,
                mockWriter
            )
        ) doReturn mockChildScope

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verify(mockChildScope).handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)
        verifyNoInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M send event to children ResourceScopes W handleEvent(StartView) on stopped view`(
        @StringForgery key: String
    ) {
        // Given
        testedScope.stopped = true
        testedScope.activeResourceScopes[key] = mockChildScope
        whenever(
            mockChildScope.handleEvent(
                fakeEvent,
                fakeDatadogContext,
                mockEventWriteScope,
                mockWriter
            )
        ) doReturn mockChildScope

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verify(mockChildScope).handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)
        verifyNoInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M remove child ResourceScope W handleEvent() returns null`(
        @StringForgery key: String
    ) {
        // Given
        testedScope.activeResourceScopes[key] = mockChildScope
        whenever(
            mockChildScope.handleEvent(
                fakeEvent,
                fakeDatadogContext,
                mockEventWriteScope,
                mockWriter
            )
        ) doReturn null

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verify(mockChildScope).handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
        assertThat(testedScope.activeResourceScopes).isEmpty()
    }

    @Test
    fun `M wait for pending Resource W handleEvent(StartResource) on active view`(
        @StringForgery key: String,
        @Forgery method: RumResourceMethod,
        @StringForgery(regex = "http(s?)://[a-z]+\\.com/[a-z]+") url: String
    ) {
        // Given
        testedScope.pendingResourceCount = 0
        fakeEvent = RumRawEvent.StartResource(key, url, method, emptyMap(), eventTime = fakeEventTime)

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        assertThat(testedScope.pendingResourceCount).isEqualTo(1)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M drop previous Resource W handleEvent(StartResource) {same key}`(
        @StringForgery key: String,
        @Forgery method: RumResourceMethod,
        @StringForgery(regex = "http(s?)://[a-z]+\\.com/[a-z]+") url: String
    ) {
        // Given
        testedScope.pendingResourceCount = 0
        val fakeStartResource = RumRawEvent.StartResource(key, url, method, emptyMap(), eventTime = fakeEventTime)
        testedScope.handleEvent(fakeStartResource, fakeDatadogContext, mockEventWriteScope, mockWriter)
        val previousResourceScope = testedScope.activeResourceScopes[key] as RumResourceScope

        // When
        val result = testedScope.handleEvent(fakeStartResource, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        assertThat(result).isSameAs(testedScope)
        assertThat(testedScope.pendingResourceCount).isEqualTo(1)
        assertThat(testedScope.activeResourceScopes).hasSize(1)
        assertThat(testedScope.activeResourceScopes[key]).isNotSameAs(previousResourceScope)
        verify(mockNetworkSettledMetricResolver).resourceWasDropped(previousResourceScope.resourceId)
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.USER,
            RumViewScope.DUPLICATE_RESOURCE_KEY_WARNING.format(Locale.US, url)
        )
    }

    @Test
    fun `M complete stopped view W handleEvent(ResourceSent) {resource started twice with same key}`(
        @StringForgery key: String,
        @Forgery method: RumResourceMethod,
        @StringForgery(regex = "http(s?)://[a-z]+\\.com/[a-z]+") url: String,
        forge: Forge
    ) {
        // Given
        testedScope.pendingResourceCount = 0
        val fakeStartResource = RumRawEvent.StartResource(key, url, method, emptyMap(), eventTime = fakeEventTime)
        repeat(2) {
            testedScope.handleEvent(fakeStartResource, fakeDatadogContext, mockEventWriteScope, mockWriter)
        }
        testedScope.activeResourceScopes.clear()
        testedScope.stopped = true
        val fakeResourceSent = forge.getForgery<RumRawEvent.ResourceSent>().copy(viewId = testedScope.viewId)

        // When
        val result = testedScope.handleEvent(fakeResourceSent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        assertThat(testedScope.pendingResourceCount).isEqualTo(0)
        assertThat(result).isNull()
    }

    @Test
    fun `M decrease pending Resource W handleEvent(ResourceDropped) on active view`(
        @LongForgery(1) pending: Long,
        forge: Forge
    ) {
        // Given
        testedScope.pendingResourceCount = pending
        val fakeResourceDrooped = forge.getForgery<RumRawEvent.ResourceDropped>().copy(viewId = testedScope.viewId)

        // When
        val result = testedScope.handleEvent(fakeResourceDrooped, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        assertThat(testedScope.pendingResourceCount).isEqualTo(pending - 1)
        assertThat(result).isSameAs(testedScope)
        verify(mockNetworkSettledMetricResolver).resourceWasDropped(fakeResourceDrooped.resourceId)
    }

    @Test
    fun `M decrease pending Resource W handleEvent(ResourceDropped) on stopped view`(
        forge: Forge
    ) {
        // Given
        testedScope.pendingResourceCount = 1
        val fakeResourceDropped = forge.getForgery<RumRawEvent.ResourceDropped>().copy(viewId = testedScope.viewId)
        testedScope.stopped = true

        // When
        val result = testedScope.handleEvent(fakeResourceDropped, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        assertThat(testedScope.pendingResourceCount).isEqualTo(0)
        assertThat(result).isNull()
        verify(mockNetworkSettledMetricResolver).resourceWasDropped(fakeResourceDropped.resourceId)
    }

    @Test
    fun `M do nothing W handleEvent(ResourceDropped) on active view {unknown viewId}`(
        @LongForgery(1) pending: Long,
        @Forgery viewUuid: UUID,
        forge: Forge
    ) {
        // Given
        val viewId = viewUuid.toString()
        assumeTrue(viewId != testedScope.viewId)
        testedScope.pendingResourceCount = pending
        fakeEvent = forge.getForgery<RumRawEvent.ResourceDropped>().copy(viewId = viewId)

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        assertThat(testedScope.pendingResourceCount).isEqualTo(pending)
        assertThat(result).isSameAs(testedScope)
        verify(mockNetworkSettledMetricResolver, never()).resourceWasDropped(any())
    }

    @Test
    fun `M do nothing W handleEvent(ResourceDropped) on stopped view {unknown viewId}`(
        @LongForgery(1) pending: Long,
        @Forgery viewUuid: UUID,
        forge: Forge
    ) {
        // Given
        val viewId = viewUuid.toString()
        assumeTrue(viewId != testedScope.viewId)
        testedScope.pendingResourceCount = pending
        fakeEvent = forge.getForgery<RumRawEvent.ResourceDropped>().copy(viewId = viewId)
        testedScope.stopped = true

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        assertThat(testedScope.pendingResourceCount).isEqualTo(pending)
        assertThat(result).isSameAs(testedScope)
        verify(mockNetworkSettledMetricResolver, never()).resourceWasDropped(any())
    }

    @Test
    fun `M convert pending resource to error W handleEvent() {resource stopped by error}`(
        @LongForgery(1) pendingResources: Long,
        @LongForgery(min = 0, max = Long.MAX_VALUE - 1) pendingErrors: Long,
        forge: Forge
    ) {
        // Given
        testedScope.pendingErrorCount = pendingErrors
        testedScope.pendingResourceCount = pendingResources
        val fakeEvent = forge.stopResourceWithErrorEvent()
        testedScope.activeResourceScopes[fakeEvent.key] = mock()

        // When
        testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        assertThat(testedScope.pendingResourceCount).isEqualTo(pendingResources - 1)
        assertThat(testedScope.pendingErrorCount).isEqualTo(pendingErrors + 1)
    }

    @Test
    fun `M convert pending resource to error W handleEvent() {resource stopped by error with stacktrace}`(
        @LongForgery(1) pendingResources: Long,
        @LongForgery(min = 0, max = Long.MAX_VALUE - 1) pendingErrors: Long,
        forge: Forge
    ) {
        // Given
        testedScope.pendingErrorCount = pendingErrors
        testedScope.pendingResourceCount = pendingResources
        val fakeEvent = forge.stopResourceWithStacktraceEvent()
        testedScope.activeResourceScopes[fakeEvent.key] = mock()

        // When
        testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        assertThat(testedScope.pendingResourceCount).isEqualTo(pendingResources - 1)
        assertThat(testedScope.pendingErrorCount).isEqualTo(pendingErrors + 1)
    }

    // endregion

    // region Error

    @Test
    fun `M send event W handleEvent(AddError) on active view`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @Forgery throwable: Throwable,
        @StringForgery stacktrace: String,
        forge: Forge
    ) {
        // Given
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable,
            stacktrace,
            isFatal = false,
            eventTime = fakeEventTime,
            threads = emptyList(),
            attributes = attributes
        )

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        val expectedMessage = "$message: ${throwable.message}"
        argumentCaptor<ErrorEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))

            assertThat(firstValue)
                .apply {
                    hasErrorId()
                    hasTimestamp(resolveExpectedTimestamp(fakeEvent.eventTime.timestamp))
                    hasMessage(expectedMessage)
                    hasErrorSource(source)
                    hasErrorCategory(ErrorEvent.Category.EXCEPTION)
                    hasTimeSinceAppStart(null)
                    hasStackTrace(stacktrace)
                    isCrash(false)
                    hasNoThreads()
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasView(testedScope.viewId, testedScope.key.name, testedScope.url)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasActionId(fakeActionId)
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasSessionType(fakeRumSessionType?.toError() ?: ErrorEvent.ErrorEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toErrorSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.isLowRam,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSampleRate(fakeSampleRate)
                    hasBuildId(fakeDatadogContext.appBuildId)
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M send event with synthetics info W handleEvent(AddError) on active view`(
        @StringForgery fakeTestId: String,
        @StringForgery fakeResultId: String,
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @Forgery throwable: Throwable,
        @StringForgery stacktrace: String,
        forge: Forge
    ) {
        // Given
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable,
            stacktrace,
            isFatal = false,
            eventTime = fakeEventTime,
            threads = emptyList(),
            attributes = attributes
        )
        fakeParentContext = fakeParentContext.copy(
            syntheticsTestId = fakeTestId,
            syntheticsResultId = fakeResultId
        )
        whenever(mockParentScope.getRumContext()) doReturn fakeParentContext

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        val expectedMessage = "$message: ${throwable.message}"
        argumentCaptor<ErrorEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))

            assertThat(firstValue)
                .apply {
                    hasErrorId()
                    hasTimestamp(resolveExpectedTimestamp(fakeEvent.eventTime.timestamp))
                    hasMessage(expectedMessage)
                    hasErrorSource(source)
                    hasErrorCategory(ErrorEvent.Category.EXCEPTION)
                    hasTimeSinceAppStart(null)
                    hasStackTrace(stacktrace)
                    isCrash(false)
                    hasNoThreads()
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasView(testedScope.viewId, testedScope.key.name, testedScope.url)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasActionId(fakeActionId)
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasSessionType(fakeRumSessionType?.toError() ?: ErrorEvent.ErrorEventSessionType.SYNTHETICS)
                    hasSyntheticsTest(fakeTestId, fakeResultId)
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toErrorSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.isLowRam,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSampleRate(fakeSampleRate)
                    hasBuildId(fakeDatadogContext.appBuildId)
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M send event W handleEvent(AddError) on active view {throwable_message == null}`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @StringForgery stacktrace: String,
        forge: Forge
    ) {
        // Given
        val throwable = RuntimeException()
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable,
            stacktrace,
            isFatal = false,
            eventTime = fakeEventTime,
            threads = emptyList(),
            attributes = attributes
        )

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<ErrorEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))

            assertThat(firstValue)
                .apply {
                    hasErrorId()
                    hasTimestamp(resolveExpectedTimestamp(fakeEvent.eventTime.timestamp))
                    hasMessage(message)
                    hasErrorSource(source)
                    hasErrorCategory(ErrorEvent.Category.EXCEPTION)
                    hasTimeSinceAppStart(null)
                    hasStackTrace(stacktrace)
                    isCrash(false)
                    hasNoThreads()
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasView(testedScope.viewId, testedScope.key.name, testedScope.url)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasActionId(fakeActionId)
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasSource(fakeSourceErrorEvent)
                    hasSessionType(fakeRumSessionType?.toError() ?: ErrorEvent.ErrorEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toErrorSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.isLowRam,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSampleRate(fakeSampleRate)
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M send event W handleEvent(AddError) on active view {throwable is ANR}`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @StringForgery stacktrace: String,
        forge: Forge
    ) {
        // Given
        val throwable = ANRException(Thread.currentThread())
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable,
            stacktrace,
            isFatal = false,
            eventTime = fakeEventTime,
            threads = emptyList(),
            attributes = attributes
        )

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<ErrorEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))

            assertThat(firstValue)
                .apply {
                    hasErrorId()
                    hasTimestamp(resolveExpectedTimestamp(fakeEvent.eventTime.timestamp))
                    hasMessage(message)
                    hasErrorSource(source)
                    hasErrorCategory(ErrorEvent.Category.ANR)
                    hasTimeSinceAppStart(null)
                    hasStackTrace(stacktrace)
                    isCrash(false)
                    hasNoThreads()
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasView(testedScope.viewId, testedScope.key.name, testedScope.url)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasActionId(fakeActionId)
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasSource(fakeSourceErrorEvent)
                    hasSessionType(fakeRumSessionType?.toError() ?: ErrorEvent.ErrorEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toErrorSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.isLowRam,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSampleRate(fakeSampleRate)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasNoProfiling()
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M persist lastFatalAnrSent W handleEvent(AddError) {throwable is ANRException, write succeeds}`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @StringForgery stacktrace: String,
        forge: Forge
    ) {
        // Given
        val throwable = ANRException(Thread.currentThread())
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable,
            stacktrace,
            isFatal = false,
            threads = emptyList(),
            attributes = attributes,
            eventTime = fakeEventTime
        )
        val persistenceExecutor = sameThreadExecutorService()
        whenever(rumMonitorConfiguration.mockSdkCore.getPersistenceExecutorService())
            .doReturn(persistenceExecutor)

        // When
        testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verify(rumMonitorConfiguration.mockSdkCore).writeLastFatalAnrSent(fakeEvent.eventTime.timestamp)
    }

    @Test
    fun `M not persist lastFatalAnrSent W handleEvent(AddError) {throwable is not ANRException}`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @StringForgery stacktrace: String,
        @Forgery throwable: Throwable,
        forge: Forge
    ) {
        // Given
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable,
            stacktrace,
            isFatal = false,
            threads = emptyList(),
            attributes = attributes,
            eventTime = fakeEventTime
        )
        val persistenceExecutor = sameThreadExecutorService()
        whenever(rumMonitorConfiguration.mockSdkCore.getPersistenceExecutorService())
            .doReturn(persistenceExecutor)

        // When
        testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verify(rumMonitorConfiguration.mockSdkCore, never()).writeLastFatalAnrSent(any())
    }

    @Test
    fun `M not persist lastFatalAnrSent W handleEvent(AddError) {throwable is ANRException, write fails}`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @StringForgery stacktrace: String,
        forge: Forge
    ) {
        // Given
        val throwable = ANRException(Thread.currentThread())
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable,
            stacktrace,
            isFatal = false,
            threads = emptyList(),
            attributes = attributes,
            eventTime = fakeEventTime
        )
        whenever(mockWriter.write(eq(mockEventBatchWriter), any(), eq(EventType.DEFAULT))) doReturn false
        val persistenceExecutor = sameThreadExecutorService()
        whenever(rumMonitorConfiguration.mockSdkCore.getPersistenceExecutorService())
            .doReturn(persistenceExecutor)

        // When
        testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verify(rumMonitorConfiguration.mockSdkCore, never()).writeLastFatalAnrSent(any())
    }

    @Test
    fun `M send RumAnrEvent to profiling W handleEvent(AddError) {throwable is ANRException}`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @StringForgery stacktrace: String,
        forge: Forge
    ) {
        // Given
        val throwable = ANRException(Thread.currentThread())
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable,
            stacktrace,
            isFatal = false,
            threads = emptyList(),
            attributes = attributes,
            eventTime = fakeEventTime
        )
        val expectedDurationNs = TimeUnit.MILLISECONDS.toNanos(ANRDetectorRunnable.ANR_THRESHOLD_MS)
        val expectedStartMs = resolveExpectedTimestamp(fakeEvent.eventTime.timestamp) -
            ANRDetectorRunnable.ANR_THRESHOLD_MS

        // When
        testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<ProfilerEvent.RumAnrEvent> {
            verify(mockProfilingFeatureScope).sendEvent(capture())
            assertThat(firstValue.id).isNotEmpty()
            assertThat(firstValue.startMs).isEqualTo(expectedStartMs)
            assertThat(firstValue.durationNs).isEqualTo(expectedDurationNs)
            assertThat(firstValue.rumContext).isEqualTo(
                ProfilingRumContext(
                    applicationId = fakeParentContext.applicationId,
                    sessionId = fakeParentContext.sessionId,
                    viewId = testedScope.viewId,
                    viewName = fakeKey.name
                )
            )
        }
    }

    @Test
    fun `M not send RumAnrEvent to profiling W handleEvent(AddError) {throwable is not ANRException}`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @StringForgery stacktrace: String,
        forge: Forge
    ) {
        // Given
        val throwable = RuntimeException("not an ANR")
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable,
            stacktrace,
            isFatal = false,
            threads = emptyList(),
            attributes = attributes,
            eventTime = fakeEventTime
        )

        // When
        testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verify(mockProfilingFeatureScope, never()).sendEvent(isA<ProfilerEvent.RumAnrEvent>())
    }

    @Test
    fun `M not send RumAnrEvent to profiling W handleEvent(AddError) {ANRException but write fails}`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @StringForgery stacktrace: String,
        forge: Forge
    ) {
        // Given
        val throwable = ANRException(Thread.currentThread())
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable,
            stacktrace,
            isFatal = false,
            threads = emptyList(),
            attributes = attributes,
            eventTime = fakeEventTime
        )
        // The RUM error write does not succeed (e.g. dropped by the errorEventMapper or a storage failure).
        whenever(mockWriter.write(eq(mockEventBatchWriter), any(), eq(EventType.DEFAULT))) doReturn false

        // When
        testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then — the profile must not reference an ANR error id that RUM never ingested.
        verify(mockWriter).write(eq(mockEventBatchWriter), any(), eq(EventType.DEFAULT))
        verify(mockProfilingFeatureScope, never()).sendEvent(isA<ProfilerEvent.RumAnrEvent>())
    }

    @Test
    fun `M send RumOomErrorEvent to profiling W handleEvent(AddError) {fatal OutOfMemoryError}`(
        @Forgery fakeSource: RumErrorSource,
        @StringForgery fakeStacktrace: String,
        forge: Forge
    ) {
        // Given
        val fakeThrowable = OutOfMemoryError()
        testedScope.activeActionScope = mockActionScope
        val fakeErrorAttributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            "OutOfMemoryError",
            fakeSource,
            fakeThrowable,
            fakeStacktrace,
            isFatal = true,
            threads = emptyList(),
            attributes = fakeErrorAttributes,
            eventTime = fakeEventTime
        )
        val expectedTimestamp = resolveExpectedTimestamp(fakeEvent.eventTime.timestamp)

        // When
        testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then — best-effort signal sent immediately (fatal crash has no onSuccess callback)
        argumentCaptor<ProfilerEvent.RumOomErrorEvent> {
            verify(mockProfilingFeatureScope).sendEvent(capture())
            assertThat(firstValue.id).isNotEmpty()
            assertThat(firstValue.timestamp).isEqualTo(expectedTimestamp)
            assertThat(firstValue.rumContext).isEqualTo(
                ProfilingRumContext(
                    applicationId = fakeParentContext.applicationId,
                    sessionId = fakeParentContext.sessionId,
                    viewId = testedScope.viewId,
                    viewName = fakeKey.name
                )
            )
        }
    }

    @Test
    fun `M send RumOomErrorEvent to profiling W handleEvent(AddError) {fatal wrapped OutOfMemoryError}`(
        @Forgery fakeSource: RumErrorSource,
        @StringForgery fakeStacktrace: String,
        @StringForgery fakeOuterMessage: String,
        forge: Forge
    ) {
        // Given
        val fakeThrowable = RuntimeException(fakeOuterMessage, OutOfMemoryError())
        testedScope.activeActionScope = mockActionScope
        val fakeErrorAttributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            fakeOuterMessage,
            fakeSource,
            fakeThrowable,
            fakeStacktrace,
            isFatal = true,
            threads = emptyList(),
            attributes = fakeErrorAttributes,
            eventTime = fakeEventTime
        )
        val expectedTimestamp = resolveExpectedTimestamp(fakeEvent.eventTime.timestamp)

        // When
        testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<ProfilerEvent.RumOomErrorEvent> {
            verify(mockProfilingFeatureScope).sendEvent(capture())
            assertThat(firstValue.id).isNotEmpty()
            assertThat(firstValue.timestamp).isEqualTo(expectedTimestamp)
            assertThat(firstValue.rumContext).isEqualTo(
                ProfilingRumContext(
                    applicationId = fakeParentContext.applicationId,
                    sessionId = fakeParentContext.sessionId,
                    viewId = testedScope.viewId,
                    viewName = fakeKey.name
                )
            )
        }
    }

    @Test
    fun `M not send RumOomErrorEvent to profiling W handleEvent(AddError) {fatal but not OutOfMemoryError}`(
        @StringForgery fakeMessage: String,
        @Forgery fakeSource: RumErrorSource,
        @StringForgery fakeStacktrace: String,
        forge: Forge
    ) {
        // Given
        val fakeThrowable = RuntimeException("not an OOM")
        testedScope.activeActionScope = mockActionScope
        val fakeErrorAttributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            fakeMessage,
            fakeSource,
            fakeThrowable,
            fakeStacktrace,
            isFatal = true,
            threads = emptyList(),
            attributes = fakeErrorAttributes,
            eventTime = fakeEventTime
        )

        // When
        testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verify(mockProfilingFeatureScope, never()).sendEvent(isA<ProfilerEvent.RumOomErrorEvent>())
    }

    @Test
    fun `M send RumMemoryWarningEvent to profiling W handleEvent(AddError) {non-fatal Memory Warning}`(
        @StringForgery fakeMessage: String,
        @Forgery fakeSource: RumErrorSource,
        forge: Forge
    ) {
        // Given
        testedScope.activeActionScope = mockActionScope
        val fakeErrorAttributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message = fakeMessage,
            source = fakeSource,
            throwable = null,
            stacktrace = null,
            isFatal = false,
            eventTime = fakeEventTime,
            threads = emptyList(),
            attributes = fakeErrorAttributes,
            category = ErrorEvent.Category.MEMORY_WARNING
        )
        val expectedTimestampMs = resolveExpectedTimestamp(fakeEvent.eventTime.timestamp)

        // When
        testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        val errorEventCaptor = argumentCaptor<ErrorEvent>()
        verify(mockWriter).write(eq(mockEventBatchWriter), errorEventCaptor.capture(), eq(EventType.DEFAULT))
        val writtenErrorEvent = errorEventCaptor.firstValue
        assertThat(writtenErrorEvent.dd.profiling).isNull()
        argumentCaptor<ProfilerEvent.RumMemoryWarningEvent> {
            verify(mockProfilingFeatureScope).sendEvent(capture())
            assertThat(firstValue.id).isEqualTo(writtenErrorEvent.error.id)
            assertThat(firstValue.timestampMs).isEqualTo(expectedTimestampMs)
            assertThat(firstValue.rumContext).isEqualTo(
                ProfilingRumContext(
                    applicationId = fakeParentContext.applicationId,
                    sessionId = fakeParentContext.sessionId,
                    viewId = testedScope.viewId,
                    viewName = fakeKey.name
                )
            )
        }
    }

    @Test
    fun `M not send RumMemoryWarningEvent to profiling W handleEvent(AddError) {Memory Warning, write fails}`(
        @StringForgery fakeMessage: String,
        @Forgery fakeSource: RumErrorSource,
        forge: Forge
    ) {
        // Given
        testedScope.activeActionScope = mockActionScope
        val fakeErrorAttributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message = fakeMessage,
            source = fakeSource,
            throwable = null,
            stacktrace = null,
            isFatal = false,
            eventTime = fakeEventTime,
            threads = emptyList(),
            attributes = fakeErrorAttributes,
            category = ErrorEvent.Category.MEMORY_WARNING
        )
        whenever(mockWriter.write(eq(mockEventBatchWriter), any(), eq(EventType.DEFAULT))) doReturn false

        // When
        testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verify(mockWriter).write(eq(mockEventBatchWriter), any(), eq(EventType.DEFAULT))
        verify(mockProfilingFeatureScope, never()).sendEvent(isA<ProfilerEvent.RumMemoryWarningEvent>())
    }

    @Test
    fun `M not send RumMemoryWarningEvent to profiling W handleEvent(AddError) {Memory Warning, session not tracked}`(
        @StringForgery fakeMessage: String,
        @Forgery fakeSource: RumErrorSource,
        forge: Forge
    ) {
        // Given
        testedScope.activeActionScope = mockActionScope
        val fakeErrorAttributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message = fakeMessage,
            source = fakeSource,
            throwable = null,
            stacktrace = null,
            isFatal = false,
            eventTime = fakeEventTime,
            threads = emptyList(),
            attributes = fakeErrorAttributes,
            category = ErrorEvent.Category.MEMORY_WARNING
        )

        // When
        testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, NoOpDataWriter())

        // Then
        verify(mockProfilingFeatureScope, never()).sendEvent(isA<ProfilerEvent.RumMemoryWarningEvent>())
    }

    @Test
    fun `M not send RumMemoryWarningEvent to profiling W handleEvent(AddError) {non-fatal, not Memory Warning}`(
        @StringForgery fakeMessage: String,
        @Forgery fakeSource: RumErrorSource,
        @StringForgery fakeStacktrace: String,
        forge: Forge
    ) {
        // Given
        val fakeCategory = forge.aNullable {
            anElementFrom(
                ErrorEvent.Category.ANR,
                ErrorEvent.Category.EXCEPTION,
                ErrorEvent.Category.WATCHDOG_TERMINATION
            )
        }
        testedScope.activeActionScope = mockActionScope
        val fakeErrorAttributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message = fakeMessage,
            source = fakeSource,
            throwable = RuntimeException("not a memory warning"),
            stacktrace = fakeStacktrace,
            isFatal = false,
            eventTime = fakeEventTime,
            threads = emptyList(),
            attributes = fakeErrorAttributes,
            category = fakeCategory
        )

        // When
        testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verify(mockProfilingFeatureScope, never()).sendEvent(isA<ProfilerEvent.RumMemoryWarningEvent>())
    }

    @Test
    fun `M not send RumAnrEvent to profiling W handleEvent(AddError) {ANRException, session not tracked}`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @StringForgery stacktrace: String,
        forge: Forge
    ) {
        // Given
        val throwable = ANRException(Thread.currentThread())
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable,
            stacktrace,
            isFatal = false,
            threads = emptyList(),
            attributes = attributes,
            eventTime = fakeEventTime
        )

        // When
        testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, NoOpDataWriter())

        // Then
        verify(mockProfilingFeatureScope, never()).sendEvent(isA<ProfilerEvent.RumAnrEvent>())
    }

    @Test
    fun `M send event W handleEvent(AddError) on active view {throwable_message == blank}`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @StringForgery(StringForgeryType.WHITESPACE) blankMessage: String,
        @StringForgery stacktrace: String,
        forge: Forge
    ) {
        // Given
        val throwable = RuntimeException(blankMessage)
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable,
            stacktrace,
            isFatal = false,
            eventTime = fakeEventTime,
            threads = emptyList(),
            attributes = attributes
        )

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<ErrorEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))

            assertThat(firstValue)
                .apply {
                    hasErrorId()
                    hasTimestamp(resolveExpectedTimestamp(fakeEvent.eventTime.timestamp))
                    hasMessage(message)
                    hasErrorSource(source)
                    hasErrorCategory(ErrorEvent.Category.EXCEPTION)
                    hasTimeSinceAppStart(null)
                    hasStackTrace(stacktrace)
                    isCrash(false)
                    hasNoThreads()
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasView(testedScope.viewId, testedScope.key.name, testedScope.url)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasActionId(fakeActionId)
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasSource(fakeSourceErrorEvent)
                    hasSessionType(fakeRumSessionType?.toError() ?: ErrorEvent.ErrorEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toErrorSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.isLowRam,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSampleRate(fakeSampleRate)
                    hasBuildId(fakeDatadogContext.appBuildId)
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M send event W handleEvent(AddError) on active view {message = throwable_message}`(
        @Forgery source: RumErrorSource,
        @Forgery throwable: Throwable,
        @StringForgery stacktrace: String,
        forge: Forge
    ) {
        // Given
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        val throwableMessage = throwable.message
        check(!throwableMessage.isNullOrBlank()) {
            "Expected throwable to have a non-null, non blank message"
        }
        fakeEvent = RumRawEvent.AddError(
            throwableMessage,
            source,
            throwable,
            stacktrace,
            isFatal = false,
            eventTime = fakeEventTime,
            threads = emptyList(),
            attributes = attributes
        )

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<ErrorEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))

            assertThat(firstValue)
                .apply {
                    hasErrorId()
                    hasTimestamp(resolveExpectedTimestamp(fakeEvent.eventTime.timestamp))
                    hasMessage(throwableMessage)
                    hasErrorSource(source)
                    hasErrorCategory(ErrorEvent.Category.EXCEPTION)
                    hasTimeSinceAppStart(null)
                    hasStackTrace(stacktrace)
                    isCrash(false)
                    hasNoThreads()
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasView(testedScope.viewId, testedScope.key.name, testedScope.url)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasActionId(fakeActionId)
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasSource(fakeSourceErrorEvent)
                    hasSessionType(fakeRumSessionType?.toError() ?: ErrorEvent.ErrorEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toErrorSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.isLowRam,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSampleRate(fakeSampleRate)
                    hasBuildId(fakeDatadogContext.appBuildId)
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M send event W AddError {throwable=null}`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @StringForgery stacktrace: String,
        forge: Forge
    ) {
        // Given
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable = null,
            stacktrace,
            isFatal = false,
            eventTime = fakeEventTime,
            threads = emptyList(),
            attributes = attributes
        )

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<ErrorEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))

            assertThat(firstValue)
                .apply {
                    hasErrorId()
                    hasTimestamp(resolveExpectedTimestamp(fakeEvent.eventTime.timestamp))
                    hasMessage(message)
                    hasErrorSource(source)
                    hasStackTrace(stacktrace)
                    hasErrorCategory(ErrorEvent.Category.EXCEPTION)
                    hasTimeSinceAppStart(null)
                    isCrash(false)
                    hasNoThreads()
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasView(testedScope.viewId, testedScope.key.name, testedScope.url)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasActionId(fakeActionId)
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasSource(fakeSourceErrorEvent)
                    hasSessionType(fakeRumSessionType?.toError() ?: ErrorEvent.ErrorEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasSampleRate(fakeSampleRate)
                    hasBuildId(fakeDatadogContext.appBuildId)
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M send event W AddError {stacktrace=null}`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @Forgery throwable: Throwable,
        @Forgery sourceType: RumErrorSourceType,
        forge: Forge
    ) {
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable,
            stacktrace = null,
            isFatal = false,
            eventTime = fakeEventTime,
            threads = emptyList(),
            attributes = attributes,
            sourceType = sourceType
        )

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        val expectedMessage = "$message: ${throwable.message}"
        argumentCaptor<ErrorEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))

            assertThat(firstValue)
                .apply {
                    hasErrorId()
                    hasTimestamp(resolveExpectedTimestamp(fakeEvent.eventTime.timestamp))
                    hasMessage(expectedMessage)
                    hasErrorSource(source)
                    hasErrorCategory(ErrorEvent.Category.EXCEPTION)
                    hasTimeSinceAppStart(null)
                    hasStackTrace(throwable.loggableStackTrace())
                    isCrash(false)
                    hasNoThreads()
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasView(testedScope.viewId, testedScope.key.name, testedScope.url)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasActionId(fakeActionId)
                    hasErrorType(throwable.javaClass.canonicalName)
                    hasErrorSourceType(sourceType.toSchemaSourceType())
                    hasSessionType(fakeRumSessionType?.toError() ?: ErrorEvent.ErrorEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasSource(fakeSourceErrorEvent)
                    hasSessionType(fakeRumSessionType?.toError() ?: ErrorEvent.ErrorEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toErrorSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.isLowRam,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSampleRate(fakeSampleRate)
                    hasBuildId(fakeDatadogContext.appBuildId)
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M send event W handleEvent(AddError) {throwable=null, stacktrace=null, fatal=false}`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @Forgery sourceType: RumErrorSourceType,
        forge: Forge
    ) {
        // Given
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable = null,
            stacktrace = null,
            isFatal = false,
            eventTime = fakeEventTime,
            threads = emptyList(),
            attributes = attributes,
            sourceType = sourceType
        )

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<ErrorEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))

            assertThat(firstValue)
                .apply {
                    hasErrorId()
                    hasTimestamp(resolveExpectedTimestamp(fakeEvent.eventTime.timestamp))
                    hasMessage(message)
                    hasErrorSource(source)
                    hasErrorCategory(null)
                    hasTimeSinceAppStart(null)
                    hasStackTrace(null)
                    isCrash(false)
                    hasNoThreads()
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasView(testedScope.viewId, testedScope.key.name, testedScope.url)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasActionId(fakeActionId)
                    hasErrorType(null)
                    hasErrorSourceType(sourceType.toSchemaSourceType())
                    hasSessionType(fakeRumSessionType?.toError() ?: ErrorEvent.ErrorEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasSource(fakeSourceErrorEvent)
                    hasSessionType(fakeRumSessionType?.toError() ?: ErrorEvent.ErrorEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toErrorSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.isLowRam,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSampleRate(fakeSampleRate)
                    hasBuildId(fakeDatadogContext.appBuildId)
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M send event with explicit category and memory attributes W handleEvent(AddError) {Memory Warning}`(
        @StringForgery message: String,
        @LongForgery(min = 1L) fakeBudgetBytes: Long,
        @LongForgery(min = 1L) fakeUsageBytes: Long
    ) {
        // Given
        val attributes = mapOf(
            RumAttributes.INTERNAL_ERROR_MEMORY_BUDGET_BYTES to fakeBudgetBytes,
            RumAttributes.INTERNAL_ERROR_MEMORY_USAGE_BYTES to fakeUsageBytes
        )
        fakeEvent = RumRawEvent.AddError(
            message = message,
            source = RumErrorSource.SOURCE,
            throwable = null,
            stacktrace = null,
            isFatal = false,
            eventTime = fakeEventTime,
            threads = emptyList(),
            attributes = attributes,
            category = ErrorEvent.Category.MEMORY_WARNING
        )

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<ErrorEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))

            assertThat(firstValue)
                .apply {
                    hasErrorId()
                    hasTimestamp(resolveExpectedTimestamp(fakeEvent.eventTime.timestamp))
                    hasMessage(message)
                    hasErrorSource(RumErrorSource.SOURCE)
                    hasErrorCategory(ErrorEvent.Category.MEMORY_WARNING)
                    hasStackTrace(null)
                    isCrash(false)
                    containsExactlyContextAttributes(fakeAttributes + attributes)
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M send event W handleEvent(AddError) {throwable=null, stacktrace=null, fatal=true}`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @Forgery sourceType: RumErrorSourceType,
        @Forgery threads: List<ThreadDump>,
        @LongForgery timeSinceAppStart: Long,
        forge: Forge
    ) {
        // Given
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable = null,
            stacktrace = null,
            isFatal = true,
            eventTime = laterEventTime(),
            threads = threads,
            attributes = attributes,
            sourceType = sourceType,
            timeSinceAppStartNs = timeSinceAppStart
        )

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<Any> {
            verify(mockWriter, times(2)).write(eq(mockEventBatchWriter), capture(), eq(EventType.CRASH))
            assertThat(firstValue as ErrorEvent)
                .apply {
                    hasErrorId()
                    hasTimestamp(resolveExpectedTimestamp(fakeEvent.eventTime.timestamp))
                    hasMessage(message)
                    hasErrorSource(source)
                    hasStackTrace(null)
                    isCrash(true)
                    hasThreads(threads)
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasView(testedScope.viewId, testedScope.key.name, testedScope.url)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasIsMainProcess(fakeDatadogContext.processInfo.isMainProcess)
                    hasSessionTimeseries(fakeParentContext.hasTimeseries)
                    hasActionId(fakeActionId)
                    hasErrorType(null)
                    hasErrorSourceType(sourceType.toSchemaSourceType())
                    hasErrorCategory(null)
                    hasTimeSinceAppStart(TimeUnit.NANOSECONDS.toMillis(timeSinceAppStart))
                    hasSessionType(fakeRumSessionType?.toError() ?: ErrorEvent.ErrorEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasSource(fakeSourceErrorEvent)
                    hasSessionType(fakeRumSessionType?.toError() ?: ErrorEvent.ErrorEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toErrorSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.isLowRam,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasBuildId(fakeDatadogContext.appBuildId)
                }
            assertThat(lastValue as ViewEvent)
                .apply {
                    hasTimestamp(resolveExpectedTimestamp(fakeEventTime.timestamp))
                    hasName(fakeKey.name)
                    hasUrl(fakeUrl)
                    hasDurationGreaterThan(1)
                    hasLoadingTime(null)
                    hasNetworkSettledTime(fakeNetworkSettledMetricValue)
                    hasInteractionToNextViewTime(fakeInteractionToNextViewMetricValue)
                    hasLoadingType(null)
                    hasVersion(2)
                    hasErrorCount(1)
                    hasCrashCount(1)
                    hasResourceCount(0)
                    hasActionCount(0)
                    hasFrustrationCount(0)
                    hasLongTaskCount(0)
                    hasFrozenFrameCount(0)
                    hasCpuMetric(null)
                    hasMemoryMetric(null, null)
                    hasRefreshRateMetric(null, null)
                    isActive(true)
                    isSlowRendered(false)
                    hasNoCustomTimings()
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasViewId(testedScope.viewId)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasSessionType(fakeRumSessionType?.toView() ?: ViewEvent.ViewEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasReplayStats(fakeReplayStats)
                    containsExactlyContextAttributes(fakeAttributes)
                    hasSource(fakeSourceViewEvent)
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toViewSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam,
                        fakeDatadogContext.deviceInfo.isLowRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSessionActive(fakeParentContext.isSessionActive)
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M send event W handleEvent(AddError) on active view { error fingerprint attribute }`(
        @Forgery source: RumErrorSource,
        @Forgery throwable: Throwable,
        @StringForgery stacktrace: String,
        @StringForgery fingerprint: String,
        forge: Forge
    ) {
        // Given
        testedScope.activeActionScope = mockActionScope
        val mockAttributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        val fullAttributes = mockAttributes.toMutableMap().apply {
            put(RumAttributes.ERROR_FINGERPRINT, fingerprint)
        }
        val throwableMessage = throwable.message
        check(!throwableMessage.isNullOrBlank()) {
            "Expected throwable to have a non-null, non blank message"
        }
        fakeEvent = RumRawEvent.AddError(
            throwableMessage,
            source,
            throwable,
            stacktrace,
            isFatal = false,
            eventTime = fakeEventTime,
            threads = emptyList(),
            attributes = fullAttributes
        )

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<ErrorEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))

            assertThat(firstValue)
                .apply {
                    hasErrorId()
                    hasTimestamp(resolveExpectedTimestamp(fakeEvent.eventTime.timestamp))
                    hasMessage(throwableMessage)
                    hasErrorSource(source)
                    hasStackTrace(stacktrace)
                    hasErrorFingerprint(fingerprint)
                    isCrash(false)
                    hasNoThreads()
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasView(testedScope.viewId, testedScope.key.name, testedScope.url)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasActionId(fakeActionId)
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasSource(fakeSourceErrorEvent)
                    hasSessionType(fakeRumSessionType?.toError() ?: ErrorEvent.ErrorEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toErrorSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.isLowRam,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSampleRate(fakeSampleRate)
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M send event W handleEvent(AddError) {isFatal=true}`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @Forgery throwable: Throwable,
        @Forgery sourceType: RumErrorSourceType,
        @Forgery threads: List<ThreadDump>,
        @LongForgery timeSinceAppStart: Long,
        forge: Forge
    ) {
        // Given
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable,
            stacktrace = null,
            isFatal = true,
            eventTime = laterEventTime(),
            threads = threads,
            attributes = attributes,
            sourceType = sourceType,
            timeSinceAppStartNs = timeSinceAppStart
        )

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        val expectedMessage = "$message: ${throwable.message}"
        argumentCaptor<Any> {
            verify(mockWriter, times(2)).write(eq(mockEventBatchWriter), capture(), eq(EventType.CRASH))
            assertThat(firstValue as ErrorEvent)
                .apply {
                    hasErrorId()
                    hasTimestamp(resolveExpectedTimestamp(fakeEvent.eventTime.timestamp))
                    hasMessage(expectedMessage)
                    hasErrorSource(source)
                    hasStackTrace(throwable.loggableStackTrace())
                    isCrash(true)
                    hasThreads(threads)
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasView(testedScope.viewId, testedScope.key.name, testedScope.url)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasActionId(fakeActionId)
                    hasErrorType(throwable.javaClass.canonicalName)
                    hasErrorSourceType(sourceType.toSchemaSourceType())
                    hasErrorCategory(ErrorEvent.Category.EXCEPTION)
                    hasTimeSinceAppStart(TimeUnit.NANOSECONDS.toMillis(timeSinceAppStart))
                    hasSessionType(fakeRumSessionType?.toError() ?: ErrorEvent.ErrorEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasSource(fakeSourceErrorEvent)
                    hasSessionType(fakeRumSessionType?.toError() ?: ErrorEvent.ErrorEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toErrorSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.isLowRam,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasBuildId(fakeDatadogContext.appBuildId)
                }
            assertThat(lastValue as ViewEvent)
                .apply {
                    hasTimestamp(resolveExpectedTimestamp(fakeEventTime.timestamp))
                    hasName(fakeKey.name)
                    hasUrl(fakeUrl)
                    hasDurationGreaterThan(1)
                    hasLoadingTime(null)
                    hasNetworkSettledTime(fakeNetworkSettledMetricValue)
                    hasInteractionToNextViewTime(fakeInteractionToNextViewMetricValue)
                    hasLoadingType(null)
                    hasVersion(2)
                    hasErrorCount(1)
                    hasCrashCount(1)
                    hasResourceCount(0)
                    hasActionCount(0)
                    hasFrustrationCount(0)
                    hasLongTaskCount(0)
                    hasFrozenFrameCount(0)
                    hasCpuMetric(null)
                    hasMemoryMetric(null, null)
                    hasRefreshRateMetric(null, null)
                    isActive(true)
                    isSlowRendered(false)
                    hasNoCustomTimings()
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasViewId(testedScope.viewId)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasSessionType(fakeRumSessionType?.toView() ?: ViewEvent.ViewEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasReplayStats(fakeReplayStats)
                    containsExactlyContextAttributes(fakeAttributes)
                    hasSource(fakeSourceViewEvent)
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toViewSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam,
                        fakeDatadogContext.deviceInfo.isLowRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSessionActive(fakeParentContext.isSessionActive)
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M send event W handleEvent(AddError) {internal is_crash=true}`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @Forgery throwable: Throwable,
        @Forgery sourceType: RumErrorSourceType,
        forge: Forge
    ) {
        // Given
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        val attributesWithCrash = attributes.toMutableMap()
        attributesWithCrash["_dd.error.is_crash"] = true
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable,
            stacktrace = null,
            isFatal = false,
            eventTime = laterEventTime(),
            // empty list, because _dd.error.is_crash is coming from Cross Platform, this not a native crash
            threads = emptyList(),
            attributes = attributesWithCrash,
            sourceType = sourceType
        )

        // Sending a second crash should not trigger a view update
        val fakeNativeCrashEvent = RumRawEvent.AddError(
            message,
            source,
            throwable,
            stacktrace = null,
            isFatal = true,
            eventTime = fakeEventTime,
            threads = emptyList(),
            attributes = attributes,
            sourceType = sourceType,
            timeSinceAppStartNs = forge.aPositiveLong()
        )

        // When
        val result = testedScope
            .handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)
            ?.handleEvent(fakeNativeCrashEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        val expectedMessage = "$message: ${throwable.message}"
        argumentCaptor<Any> {
            verify(mockWriter, times(2)).write(eq(mockEventBatchWriter), capture(), eq(EventType.CRASH))
            assertThat(firstValue as ErrorEvent)
                .apply {
                    hasErrorId()
                    hasTimestamp(resolveExpectedTimestamp(fakeEvent.eventTime.timestamp))
                    hasMessage(expectedMessage)
                    hasErrorSource(source)
                    hasStackTrace(throwable.loggableStackTrace())
                    isCrash(true)
                    hasNoThreads()
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasView(testedScope.viewId, testedScope.key.name, testedScope.url)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasActionId(fakeActionId)
                    hasErrorType(throwable.javaClass.canonicalName)
                    hasErrorSourceType(sourceType.toSchemaSourceType())
                    hasErrorCategory(ErrorEvent.Category.EXCEPTION)
                    // since this crash is coming externally (from cross-platform), expectation is to have it provided
                    // as an attribute from there as well
                    hasTimeSinceAppStart(null)
                    hasSessionType(fakeRumSessionType?.toError() ?: ErrorEvent.ErrorEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toErrorSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.isLowRam,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasBuildId(fakeDatadogContext.appBuildId)
                }
            assertThat(lastValue as ViewEvent)
                .apply {
                    hasTimestamp(resolveExpectedTimestamp(fakeEventTime.timestamp))
                    hasName(fakeKey.name)
                    hasUrl(fakeUrl)
                    hasDurationGreaterThan(1)
                    hasLoadingTime(null)
                    hasNetworkSettledTime(fakeNetworkSettledMetricValue)
                    hasInteractionToNextViewTime(fakeInteractionToNextViewMetricValue)
                    hasLoadingType(null)
                    hasVersion(2)
                    hasErrorCount(1)
                    hasCrashCount(1)
                    hasResourceCount(0)
                    hasActionCount(0)
                    hasFrustrationCount(0)
                    hasLongTaskCount(0)
                    hasFrozenFrameCount(0)
                    hasCpuMetric(null)
                    hasMemoryMetric(null, null)
                    hasRefreshRateMetric(null, null)
                    isActive(true)
                    isSlowRendered(false)
                    hasNoCustomTimings()
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasViewId(testedScope.viewId)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasSessionType(fakeRumSessionType?.toView() ?: ViewEvent.ViewEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasReplayStats(fakeReplayStats)
                    containsExactlyContextAttributes(fakeAttributes)
                    hasSource(fakeSourceViewEvent)
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toViewSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam,
                        fakeDatadogContext.deviceInfo.isLowRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSessionActive(fakeParentContext.isSessionActive)
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M send event W handleEvent(AddError) {internal is_crash=false}`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @Forgery throwable: Throwable,
        @Forgery sourceType: RumErrorSourceType,
        forge: Forge
    ) {
        // Given
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        val attributesWithCrash = attributes.toMutableMap()
        attributesWithCrash["_dd.error.is_crash"] = false
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable,
            stacktrace = null,
            isFatal = false,
            eventTime = fakeEventTime,
            threads = emptyList(),
            attributes = attributesWithCrash,
            sourceType = sourceType
        )

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        val expectedMessage = "$message: ${throwable.message}"
        argumentCaptor<Any> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(firstValue as ErrorEvent)
                .apply {
                    hasErrorId()
                    hasTimestamp(resolveExpectedTimestamp(fakeEvent.eventTime.timestamp))
                    hasMessage(expectedMessage)
                    hasErrorSource(source)
                    hasStackTrace(throwable.loggableStackTrace())
                    isCrash(false)
                    hasNoThreads()
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasView(testedScope.viewId, testedScope.key.name, testedScope.url)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasActionId(fakeActionId)
                    hasErrorType(throwable.javaClass.canonicalName)
                    hasErrorSourceType(sourceType.toSchemaSourceType())
                    hasErrorCategory(ErrorEvent.Category.EXCEPTION)
                    hasTimeSinceAppStart(null)
                    hasSessionType(fakeRumSessionType?.toError() ?: ErrorEvent.ErrorEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasSource(fakeSourceErrorEvent)
                    hasSessionType(fakeRumSessionType?.toError() ?: ErrorEvent.ErrorEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toErrorSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.isLowRam,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasBuildId(fakeDatadogContext.appBuildId)
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M send event W handleEvent(AddError) {custom error type}`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @Forgery throwable: Throwable,
        @StringForgery errorType: String,
        @Forgery sourceType: RumErrorSourceType,
        forge: Forge
    ) {
        // Given
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable,
            stacktrace = null,
            isFatal = false,
            eventTime = fakeEventTime,
            threads = emptyList(),
            attributes = attributes,
            type = errorType,
            sourceType = sourceType
        )

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        val expectedMessage = "$message: ${throwable.message}"
        argumentCaptor<ErrorEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))

            assertThat(firstValue)
                .apply {
                    hasErrorId()
                    hasTimestamp(resolveExpectedTimestamp(fakeEvent.eventTime.timestamp))
                    hasMessage(expectedMessage)
                    hasErrorSource(source)
                    hasErrorCategory(ErrorEvent.Category.EXCEPTION)
                    hasTimeSinceAppStart(null)
                    hasStackTrace(throwable.loggableStackTrace())
                    isCrash(false)
                    hasNoThreads()
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasView(testedScope.viewId, testedScope.key.name, testedScope.url)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasActionId(fakeActionId)
                    hasErrorType(errorType)
                    hasErrorSourceType(sourceType.toSchemaSourceType())
                    hasSessionType(fakeRumSessionType?.toError() ?: ErrorEvent.ErrorEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasSource(fakeSourceErrorEvent)
                    hasSessionType(fakeRumSessionType?.toError() ?: ErrorEvent.ErrorEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toErrorSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.isLowRam,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSampleRate(fakeSampleRate)
                    hasBuildId(fakeDatadogContext.appBuildId)
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M do nothing W handleEvent(AddError) on stopped view {throwable}`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @Forgery throwable: Throwable,
        @BoolForgery fatal: Boolean,
        forge: Forge
    ) {
        // Given
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable,
            stacktrace = null,
            isFatal = fatal,
            eventTime = fakeEventTime,
            threads = emptyList(),
            attributes = attributes
        )
        testedScope.stopped = true

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verifyNoInteractions(mockWriter)
        assertThat(result).isNull()
    }

    @Test
    fun `M do nothing W handleEvent(AddError) on stopped view {stacktrace}`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @StringForgery stacktrace: String,
        @BoolForgery fatal: Boolean,
        forge: Forge
    ) {
        // Given
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable = null,
            stacktrace,
            fatal,
            eventTime = fakeEventTime,
            threads = emptyList(),
            attributes = attributes
        )
        testedScope.stopped = true

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verifyNoInteractions(mockWriter)
        assertThat(result).isNull()
    }

    @Test
    fun `M wait for pending Error W handleEvent(AddError) on active view {fatal=false}`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @StringForgery stacktrace: String
    ) {
        // Given
        testedScope.pendingErrorCount = 0
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable = null,
            stacktrace,
            isFatal = false,
            eventTime = fakeEventTime,
            threads = emptyList(),
            attributes = emptyMap()
        )

        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        assertThat(testedScope.pendingErrorCount).isEqualTo(1)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M not wait for pending Error W handleEvent(AddError) on active view {fatal=true}`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @StringForgery stacktrace: String
    ) {
        // Given
        testedScope.pendingErrorCount = 0
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable = null,
            stacktrace,
            isFatal = true,
            eventTime = fakeEventTime,
            threads = emptyList(),
            attributes = emptyMap()
        )

        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        assertThat(testedScope.pendingErrorCount).isEqualTo(0)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M decrease pending Error W handleEvent(ErrorDropped) on active view`(
        @LongForgery(1) pending: Long
    ) {
        // Given
        testedScope.pendingErrorCount = pending
        fakeEvent = RumRawEvent.ErrorDropped(testedScope.viewId, eventTime = fakeEventTime)

        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        assertThat(testedScope.pendingErrorCount).isEqualTo(pending - 1)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M decrease pending Error W handleEvent(ErrorDropped) on stopped view`() {
        // Given
        testedScope.pendingErrorCount = 1
        fakeEvent = RumRawEvent.ErrorDropped(testedScope.viewId, eventTime = fakeEventTime)
        testedScope.stopped = true

        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        assertThat(testedScope.pendingErrorCount).isEqualTo(0)
        assertThat(result).isNull()
    }

    @Test
    fun `M do nothing W handleEvent(ErrorDropped) on active view {unknown viewId}`(
        @LongForgery(1) pending: Long,
        @Forgery viewUuid: UUID
    ) {
        // Given
        val viewId = viewUuid.toString()
        assumeTrue(viewId != testedScope.viewId)
        testedScope.pendingErrorCount = pending
        fakeEvent = RumRawEvent.ErrorDropped(viewId, eventTime = fakeEventTime)

        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        assertThat(testedScope.pendingErrorCount).isEqualTo(pending)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M do nothing W handleEvent(ErrorDropped) on stopped view {unknown viewId}`(
        @LongForgery(1) pending: Long,
        @Forgery viewUuid: UUID
    ) {
        // Given
        val viewId = viewUuid.toString()
        assumeTrue(viewId != testedScope.viewId)
        testedScope.pendingErrorCount = pending
        fakeEvent = RumRawEvent.ErrorDropped(viewId, eventTime = fakeEventTime)
        testedScope.stopped = true

        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        assertThat(testedScope.pendingErrorCount).isEqualTo(pending)
        assertThat(result).isSameAs(testedScope)
    }

    // endregion

    // region Long Task

    @Test
    fun `M send event W handleEvent(AddLongTask) on active view {not frozen}`(
        @LongForgery(0L, 700_000_000L) durationNs: Long,
        @StringForgery target: String
    ) {
        // Given
        testedScope.activeActionScope = null
        fakeEvent = RumRawEvent.AddLongTask(durationNs, target, eventTime = fakeEventTime)
        val durationMs = TimeUnit.NANOSECONDS.toMillis(durationNs)

        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        argumentCaptor<LongTaskEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))

            assertThat(firstValue)
                .apply {
                    hasLongTaskId()
                    hasTimestamp(
                        resolveExpectedTimestamp(fakeEvent.eventTime.timestamp) - durationMs
                    )
                    hasDuration(durationNs)
                    isFrozenFrame(false)
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasView(testedScope.viewId, testedScope.url)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasSessionType(fakeRumSessionType?.toLongTask() ?: LongTaskEvent.LongTaskEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasReplay(fakeHasReplay)
                    hasSource(fakeSourceLongTaskEvent)
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toLongTaskSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.isLowRam,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSampleRate(fakeSampleRate)
                    hasNoProfiling()
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M send event W handleEvent(AddLongTask) on active view {frozen}`(
        @LongForgery(700_000_000L, 10_000_000_000L) durationNs: Long,
        @StringForgery target: String
    ) {
        // Given
        testedScope.activeActionScope = null
        fakeEvent = RumRawEvent.AddLongTask(durationNs, target, eventTime = fakeEventTime)
        val durationMs = TimeUnit.NANOSECONDS.toMillis(durationNs)

        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        argumentCaptor<LongTaskEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))

            assertThat(firstValue)
                .apply {
                    hasLongTaskId()
                    hasTimestamp(
                        resolveExpectedTimestamp(fakeEvent.eventTime.timestamp) - durationMs
                    )
                    hasDuration(durationNs)
                    isFrozenFrame(true)
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasView(testedScope.viewId, testedScope.url)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasSessionType(fakeRumSessionType?.toLongTask() ?: LongTaskEvent.LongTaskEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasReplay(fakeHasReplay)
                    hasSource(fakeSourceLongTaskEvent)
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toLongTaskSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.isLowRam,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSampleRate(fakeSampleRate)
                    hasNoProfiling()
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M send event synthetics info W handleEvent(AddLongTask) on active view {not frozen}`(
        @StringForgery fakeTestId: String,
        @StringForgery fakeResultId: String,
        @LongForgery(0L, 700_000_000L) durationNs: Long,
        @StringForgery target: String
    ) {
        // Given
        testedScope.activeActionScope = null
        fakeEvent = RumRawEvent.AddLongTask(durationNs, target, eventTime = fakeEventTime)
        val durationMs = TimeUnit.NANOSECONDS.toMillis(durationNs)
        fakeParentContext = fakeParentContext.copy(
            syntheticsTestId = fakeTestId,
            syntheticsResultId = fakeResultId
        )
        whenever(mockParentScope.getRumContext()) doReturn fakeParentContext

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<LongTaskEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))

            assertThat(firstValue)
                .apply {
                    hasLongTaskId()
                    hasTimestamp(
                        resolveExpectedTimestamp(fakeEvent.eventTime.timestamp) - durationMs
                    )
                    hasDuration(durationNs)
                    isFrozenFrame(false)
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasView(testedScope.viewId, testedScope.url)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasSessionType(
                        fakeRumSessionType?.toLongTask() ?: LongTaskEvent.LongTaskEventSessionType.SYNTHETICS
                    )
                    hasSyntheticsTest(fakeTestId, fakeResultId)
                    hasReplay(fakeHasReplay)
                    hasSource(fakeSourceLongTaskEvent)
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toLongTaskSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.isLowRam,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSampleRate(fakeSampleRate)
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M send event with synthetics info W handleEvent(AddLongTask) on active view {frozen}`(
        @StringForgery fakeTestId: String,
        @StringForgery fakeResultId: String,
        @LongForgery(700_000_000L, 10_000_000_000L) durationNs: Long,
        @StringForgery target: String
    ) {
        // Given
        testedScope.activeActionScope = null
        fakeEvent = RumRawEvent.AddLongTask(durationNs, target, eventTime = fakeEventTime)
        val durationMs = TimeUnit.NANOSECONDS.toMillis(durationNs)
        fakeParentContext = fakeParentContext.copy(
            syntheticsTestId = fakeTestId,
            syntheticsResultId = fakeResultId
        )
        whenever(mockParentScope.getRumContext()) doReturn fakeParentContext

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<LongTaskEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))

            assertThat(firstValue)
                .apply {
                    hasLongTaskId()
                    hasTimestamp(
                        resolveExpectedTimestamp(fakeEvent.eventTime.timestamp) - durationMs
                    )
                    hasDuration(durationNs)
                    isFrozenFrame(true)
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasView(testedScope.viewId, testedScope.url)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasSessionType(
                        fakeRumSessionType?.toLongTask() ?: LongTaskEvent.LongTaskEventSessionType.SYNTHETICS
                    )
                    hasSyntheticsTest(fakeTestId, fakeResultId)
                    hasReplay(fakeHasReplay)
                    hasSource(fakeSourceLongTaskEvent)
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toLongTaskSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.isLowRam,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSampleRate(fakeSampleRate)
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M do nothing W handleEvent(AddLongTask) on stopped view`(
        @LongForgery(0) durationNs: Long,
        @StringForgery target: String,
        @LongForgery(1) pending: Long
    ) {
        // Given
        testedScope.activeActionScope = mockActionScope
        testedScope.pendingLongTaskCount = pending
        fakeEvent = RumRawEvent.AddLongTask(durationNs, target, eventTime = fakeEventTime)
        testedScope.stopped = true

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verifyNoInteractions(mockWriter)
        assertThat(testedScope.pendingLongTaskCount).isEqualTo(pending)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M wait for pending Long Task W handleEvent(AddLongTask) on active view {not frozen}`(
        @LongForgery(0L, 700_000_000L) durationNs: Long,
        @StringForgery target: String
    ) {
        // Given
        testedScope.pendingLongTaskCount = 0
        fakeEvent = RumRawEvent.AddLongTask(durationNs, target, eventTime = fakeEventTime)

        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        assertThat(testedScope.pendingLongTaskCount).isEqualTo(1)
        assertThat(testedScope.pendingFrozenFrameCount).isEqualTo(0)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M wait for pending LT and FF W handleEvent(AddLongTask) on active view {frozen}`(
        @LongForgery(700_000_000L, 10_000_000_000L) durationNs: Long,
        @StringForgery target: String
    ) {
        // Given
        testedScope.pendingLongTaskCount = 0
        fakeEvent = RumRawEvent.AddLongTask(durationNs, target, eventTime = fakeEventTime)

        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        assertThat(testedScope.pendingLongTaskCount).isEqualTo(1)
        assertThat(testedScope.pendingFrozenFrameCount).isEqualTo(1)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M not crash W handleEvent(AddLongTask) {profiling feature absent}`(
        @LongForgery(0L, 700_000_000L) durationNs: Long,
        @StringForgery target: String
    ) {
        // Given
        testedScope.activeActionScope = null
        fakeEvent = RumRawEvent.AddLongTask(durationNs, target, eventTime = fakeEventTime)
        whenever(rumMonitorConfiguration.mockSdkCore.getFeature(Feature.PROFILING_FEATURE_NAME)) doReturn null

        // When
        testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<LongTaskEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(firstValue).hasNoProfiling()
        }
    }

    @Test
    fun `M set profiling status RUNNING in LongTaskEvent W handleEvent(AddLongTask) {profiler running}`(
        @LongForgery(0L, 700_000_000L) durationNs: Long,
        @StringForgery target: String
    ) {
        // Given
        testedScope.activeActionScope = null
        fakeEvent = RumRawEvent.AddLongTask(durationNs, target, eventTime = fakeEventTime)
        val datadogContext = fakeDatadogContext.withProfilingContext(
            ProfilingContext(
                isProfilerRunning = true
            )
        )

        // When
        testedScope.handleEvent(fakeEvent, datadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<LongTaskEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(firstValue).hasProfilingStatus(LongTaskEvent.ProfilingStatus.RUNNING)
        }
    }

    @Test
    fun `M not set profiling status in LongTaskEvent W handleEvent(AddLongTask) {profiler not running}`(
        @LongForgery(0L, 700_000_000L) durationNs: Long,
        @StringForgery target: String
    ) {
        // Given
        testedScope.activeActionScope = null
        fakeEvent = RumRawEvent.AddLongTask(durationNs, target, eventTime = fakeEventTime)
        val datadogContext = fakeDatadogContext.withProfilingContext(
            ProfilingContext(
                isProfilerRunning = false
            )
        )

        // When
        testedScope.handleEvent(fakeEvent, datadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<LongTaskEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(firstValue).hasNoProfiling()
        }
    }

    @Test
    fun `M include quotaReason in LongTaskEvent W handleEvent(AddLongTask) {profiler not running and quota denied}`(
        @LongForgery(0L, 700_000_000L) durationNs: Long,
        @StringForgery target: String,
        @Forgery fakeQuotaReason: QuotaReason
    ) {
        // Given
        testedScope.activeActionScope = null
        fakeEvent = RumRawEvent.AddLongTask(durationNs, target, eventTime = fakeEventTime)
        val datadogContext = fakeDatadogContext.withProfilingContext(
            ProfilingContext(
                isProfilerRunning = false,
                quotaDeniedReason = fakeQuotaReason,
                quotaDeniedSessionId = fakeParentContext.sessionId
            )
        )

        // When
        testedScope.handleEvent(fakeEvent, datadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<LongTaskEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(firstValue).hasProfilingQuotaReason(fakeQuotaReason)
            assertThat(firstValue).hasProfilingStatus(LongTaskEvent.ProfilingStatus.STOPPED)
        }
    }

    @Test
    fun `M ignore stale quotaReason in LongTaskEvent W handleEvent(AddLongTask) {quota reason for other session}`(
        @LongForgery(0L, 700_000_000L) durationNs: Long,
        @StringForgery target: String,
        @Forgery fakeQuotaReason: QuotaReason,
        @StringForgery fakeOtherSessionId: String
    ) {
        // Given — the quota reason is stamped with a different session than the current one
        testedScope.activeActionScope = null
        fakeEvent = RumRawEvent.AddLongTask(durationNs, target, eventTime = fakeEventTime)
        val datadogContext = fakeDatadogContext.withProfilingContext(
            ProfilingContext(
                isProfilerRunning = false,
                quotaDeniedReason = fakeQuotaReason,
                quotaDeniedSessionId = fakeOtherSessionId
            )
        )

        // When
        testedScope.handleEvent(fakeEvent, datadogContext, mockEventWriteScope, mockWriter)

        // Then — the stale reason is ignored and no profiling status is attached
        argumentCaptor<LongTaskEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(firstValue).hasNoProfiling()
        }
    }

    @Test
    fun `M set profiling status RUNNING in VitalOperationStepEvent W handleEvent(StartOperation) {profiler running}`(
        @StringForgery fakeName: String
    ) {
        // Given
        val event = RumRawEvent.StartOperation(
            fakeName,
            operationKey = null,
            attributes = emptyMap(),
            eventTime = fakeEventTime
        )
        val datadogContext = fakeDatadogContext.withProfilingContext(
            ProfilingContext(
                isProfilerRunning = true
            )
        )

        // When
        testedScope.handleEvent(event, datadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<VitalOperationStepEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(firstValue)
                .hasProfilingStatus(VitalOperationStepEvent.ProfilingStatus.RUNNING)
        }
    }

    @Test
    fun `M not set profiling status in VitalOperationStepEvent W handleEvent(StartOperation) {profiler not running}`(
        @StringForgery fakeName: String
    ) {
        // Given
        val event = RumRawEvent.StartOperation(
            fakeName,
            operationKey = null,
            attributes = emptyMap(),
            eventTime = fakeEventTime
        )
        val datadogContext = fakeDatadogContext.withProfilingContext(
            ProfilingContext(
                isProfilerRunning = false
            )
        )

        // When
        testedScope.handleEvent(event, datadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<VitalOperationStepEvent> {
            verify(mockWriter).write(
                eq(mockEventBatchWriter),
                capture(),
                eq(EventType.DEFAULT)
            )
            assertThat(firstValue).hasNoProfiling()
        }
    }

    @Test
    fun `M include quotaReason in VitalOperationStep W handleEvent(StartOperation) {profiler stopped, quota denied}`(
        @StringForgery fakeName: String,
        @Forgery fakeQuotaReason: QuotaReason
    ) {
        // Given
        val event = RumRawEvent.StartOperation(
            fakeName,
            operationKey = null,
            attributes = emptyMap(),
            eventTime = fakeEventTime
        )
        val datadogContext = fakeDatadogContext.withProfilingContext(
            ProfilingContext(
                isProfilerRunning = false,
                quotaDeniedReason = fakeQuotaReason,
                quotaDeniedSessionId = fakeParentContext.sessionId
            )
        )

        // When
        testedScope.handleEvent(event, datadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<VitalOperationStepEvent> {
            verify(mockWriter).write(
                eq(mockEventBatchWriter),
                capture(),
                eq(EventType.DEFAULT)
            )
            assertThat(firstValue).hasProfilingQuotaReason(fakeQuotaReason)
            assertThat(firstValue).hasProfilingStatus(VitalOperationStepEvent.ProfilingStatus.STOPPED)
        }
    }

    @Test
    fun `M ignore stale quotaReason in VitalOperationStep W handleEvent(StartOperation) {stale quota, other session}`(
        @StringForgery fakeName: String,
        @Forgery fakeQuotaReason: QuotaReason,
        @StringForgery fakeOtherSessionId: String
    ) {
        // Given — the quota reason is stamped with a different session than the current one
        val event = RumRawEvent.StartOperation(
            fakeName,
            operationKey = null,
            attributes = emptyMap(),
            eventTime = fakeEventTime
        )
        val datadogContext = fakeDatadogContext.withProfilingContext(
            ProfilingContext(
                isProfilerRunning = false,
                quotaDeniedReason = fakeQuotaReason,
                quotaDeniedSessionId = fakeOtherSessionId
            )
        )

        // When
        testedScope.handleEvent(event, datadogContext, mockEventWriteScope, mockWriter)

        // Then — the stale reason is ignored and no profiling status is attached
        argumentCaptor<VitalOperationStepEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(firstValue).hasNoProfiling()
        }
    }

    @Test
    fun `M send RumLongTaskEvent to profiling W handleEvent(AddLongTask) {profiling feature registered}`(
        @LongForgery(0L, 700_000_000L) durationNs: Long,
        @StringForgery target: String
    ) {
        // Given
        testedScope.activeActionScope = null
        fakeEvent = RumRawEvent.AddLongTask(durationNs, target, eventTime = fakeEventTime)
        val expectedStartMs = resolveExpectedTimestamp(fakeEvent.eventTime.timestamp) -
            TimeUnit.NANOSECONDS.toMillis(durationNs)

        // When
        testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<ProfilerEvent.RumLongTaskEvent> {
            verify(mockProfilingFeatureScope).sendEvent(capture())
            assertThat(firstValue.id).isNotEmpty()
            assertThat(firstValue.startMs).isEqualTo(expectedStartMs)
            assertThat(firstValue.durationNs).isEqualTo(durationNs)
            assertThat(firstValue.rumContext).isEqualTo(
                ProfilingRumContext(
                    applicationId = fakeParentContext.applicationId,
                    sessionId = fakeParentContext.sessionId,
                    viewId = testedScope.viewId,
                    viewName = fakeKey.name
                )
            )
        }
    }

    @Test
    fun `M not send RumLongTaskEvent to profiling W handleEvent(AddLongTask) {write fails}`(
        @LongForgery(0L, 700_000_000L) durationNs: Long,
        @StringForgery target: String
    ) {
        // Given
        testedScope.activeActionScope = null
        fakeEvent = RumRawEvent.AddLongTask(durationNs, target, eventTime = fakeEventTime)
        // The RUM long task write does not succeed (e.g. dropped by the longTaskEventMapper or a storage failure).
        whenever(mockWriter.write(eq(mockEventBatchWriter), any(), eq(EventType.DEFAULT))) doReturn false

        // When
        testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then — the profile must not reference a long task id that RUM never ingested.
        verify(mockWriter).write(eq(mockEventBatchWriter), any(), eq(EventType.DEFAULT))
        verify(mockProfilingFeatureScope, never()).sendEvent(isA<ProfilerEvent.RumLongTaskEvent>())
    }

    @Test
    fun `M set profiling status RUNNING in ErrorEvent W handleEvent(AddError) {ANR, profiler running}`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @StringForgery stacktrace: String,
        forge: Forge
    ) {
        // Given
        val throwable = ANRException(Thread.currentThread())
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable,
            stacktrace,
            isFatal = false,
            threads = emptyList(),
            attributes = attributes,
            eventTime = fakeEventTime
        )
        val datadogContext = fakeDatadogContext.withProfilingContext(
            ProfilingContext(
                isProfilerRunning = true
            )
        )

        // When
        testedScope.handleEvent(fakeEvent, datadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<ErrorEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(firstValue).hasProfilingStatus(ErrorEvent.ProfilingStatus.RUNNING)
        }
    }

    @Test
    fun `M force profiling status RUNNING in ErrorEvent W handleEvent(AddError) {triggered by profiling}`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @StringForgery stacktrace: String,
        forge: Forge
    ) {
        // Given — the error was reported by the trigger-based profiling pipeline, so the profiler
        // was not necessarily running, even though the generic profiling feature context says otherwise.
        val throwable = ANRException(Thread.currentThread())
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys) +
            mapOf(RumAttributes.INTERNAL_TRIGGERED_BY_PROFILING to true)
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable,
            stacktrace,
            isFatal = false,
            threads = emptyList(),
            attributes = attributes,
            eventTime = fakeEventTime
        )
        val datadogContext = fakeDatadogContext.withProfilingContext(
            ProfilingContext(
                isProfilerRunning = false
            )
        )

        // When
        testedScope.handleEvent(fakeEvent, datadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<ErrorEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(firstValue).hasProfilingStatus(ErrorEvent.ProfilingStatus.RUNNING)
            assertThat(firstValue).hasProfilingQuotaReason(null)
        }
    }

    @Test
    fun `M force profiling status RUNNING in ErrorEvent W handleEvent(AddError) {triggered by profiling, non-ANR}`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @StringForgery stacktrace: String,
        forge: Forge
    ) {
        // Given — triggered-by-profiling attribute forces RUNNING regardless of the throwable type
        val throwable = RuntimeException("not an ANR")
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys) +
            mapOf(RumAttributes.INTERNAL_TRIGGERED_BY_PROFILING to true)
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable,
            stacktrace,
            isFatal = false,
            threads = emptyList(),
            attributes = attributes,
            eventTime = fakeEventTime
        )
        val datadogContext = fakeDatadogContext.withProfilingContext(
            ProfilingContext(
                isProfilerRunning = false
            )
        )

        // When
        testedScope.handleEvent(fakeEvent, datadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<ErrorEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(firstValue).hasProfilingStatus(ErrorEvent.ProfilingStatus.RUNNING)
        }
    }

    @Test
    fun `M preserve quota-denied status in ErrorEvent W handleEvent(AddError) {triggered by profiling, quota denied}`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @StringForgery stacktrace: String,
        @Forgery fakeQuotaReason: QuotaReason,
        forge: Forge
    ) {
        // Given — the error was reported by the trigger-based profiling pipeline, but the current
        // session's quota is denied. ProfilingFeature discards the matched trace for this denial,
        // so the error must advertise STOPPED with the quota reason rather than RUNNING.
        val throwable = ANRException(Thread.currentThread())
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys) +
            mapOf(RumAttributes.INTERNAL_TRIGGERED_BY_PROFILING to true)
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable,
            stacktrace,
            isFatal = false,
            threads = emptyList(),
            attributes = attributes,
            eventTime = fakeEventTime
        )
        val datadogContext = fakeDatadogContext.withProfilingContext(
            ProfilingContext(
                isProfilerRunning = false,
                quotaDeniedReason = fakeQuotaReason,
                quotaDeniedSessionId = fakeParentContext.sessionId
            )
        )

        // When
        testedScope.handleEvent(fakeEvent, datadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<ErrorEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(firstValue).hasProfilingStatus(ErrorEvent.ProfilingStatus.STOPPED)
            assertThat(firstValue).hasProfilingQuotaReason(fakeQuotaReason)
        }
    }

    @Test
    fun `M not set profiling status in ErrorEvent W handleEvent(AddError) {ANR, profiler not running}`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @StringForgery stacktrace: String,
        forge: Forge
    ) {
        // Given
        val throwable = ANRException(Thread.currentThread())
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable,
            stacktrace,
            isFatal = false,
            threads = emptyList(),
            attributes = attributes,
            eventTime = fakeEventTime
        )
        val datadogContext = fakeDatadogContext.withProfilingContext(
            ProfilingContext(
                isProfilerRunning = false
            )
        )

        // When
        testedScope.handleEvent(fakeEvent, datadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<ErrorEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(firstValue).hasNoProfiling()
        }
    }

    @Test
    fun `M not set profiling status in ErrorEvent W handleEvent(AddError) {non-ANR error}`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @StringForgery stacktrace: String,
        forge: Forge
    ) {
        // Given
        val throwable = RuntimeException("not an ANR")
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable,
            stacktrace,
            isFatal = false,
            threads = emptyList(),
            attributes = attributes,
            eventTime = fakeEventTime
        )
        val datadogContext = fakeDatadogContext.withProfilingContext(
            ProfilingContext(
                isProfilerRunning = true
            )
        )

        // When
        testedScope.handleEvent(fakeEvent, datadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<ErrorEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(firstValue).hasNoProfiling()
        }
    }

    @Test
    fun `M include quotaReason in ErrorEvent W handleEvent(AddError) {ANR, profiler not running and quota denied}`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @StringForgery stacktrace: String,
        @Forgery fakeQuotaReason: QuotaReason,
        forge: Forge
    ) {
        // Given
        val throwable = ANRException(Thread.currentThread())
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable,
            stacktrace,
            isFatal = false,
            threads = emptyList(),
            attributes = attributes,
            eventTime = fakeEventTime
        )
        val datadogContext = fakeDatadogContext.withProfilingContext(
            ProfilingContext(
                isProfilerRunning = false,
                quotaDeniedReason = fakeQuotaReason,
                quotaDeniedSessionId = fakeParentContext.sessionId
            )
        )

        // When
        testedScope.handleEvent(fakeEvent, datadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<ErrorEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(firstValue).hasProfilingQuotaReason(fakeQuotaReason)
            assertThat(firstValue).hasProfilingStatus(ErrorEvent.ProfilingStatus.STOPPED)
        }
    }

    @Test
    fun `M ignore stale quotaReason in ErrorEvent W handleEvent(AddError) {quota reason for other session}`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @StringForgery stacktrace: String,
        @Forgery fakeQuotaReason: QuotaReason,
        @StringForgery fakeOtherSessionId: String,
        forge: Forge
    ) {
        // Given — the quota reason is stamped with a different session than the current one
        val throwable = ANRException(Thread.currentThread())
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable,
            stacktrace,
            isFatal = false,
            threads = emptyList(),
            attributes = attributes,
            eventTime = fakeEventTime
        )
        val datadogContext = fakeDatadogContext.withProfilingContext(
            ProfilingContext(
                isProfilerRunning = false,
                quotaDeniedReason = fakeQuotaReason,
                quotaDeniedSessionId = fakeOtherSessionId
            )
        )

        // When
        testedScope.handleEvent(fakeEvent, datadogContext, mockEventWriteScope, mockWriter)

        // Then — the stale reason is ignored and no profiling status is attached
        argumentCaptor<ErrorEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(firstValue).hasNoProfiling()
        }
    }

    @Test
    fun `M set profiling status RUNNING in ErrorEvent W handleEvent(AddError) {Memory Warning, profiler running}`(
        @StringForgery fakeMessage: String,
        @Forgery fakeSource: RumErrorSource,
        forge: Forge
    ) {
        // Given
        testedScope.activeActionScope = mockActionScope
        val fakeErrorAttributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message = fakeMessage,
            source = fakeSource,
            throwable = null,
            stacktrace = null,
            isFatal = false,
            eventTime = fakeEventTime,
            threads = emptyList(),
            attributes = fakeErrorAttributes,
            category = ErrorEvent.Category.MEMORY_WARNING
        )
        val datadogContext = fakeDatadogContext.withProfilingContext(
            ProfilingContext(
                isProfilerRunning = true
            )
        )

        // When
        testedScope.handleEvent(fakeEvent, datadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<ErrorEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(firstValue)
                .hasProfilingStatus(ErrorEvent.ProfilingStatus.RUNNING)
                .hasProfilingQuotaReason(null)
        }
    }

    @Test
    fun `M not set profiling status in ErrorEvent W handleEvent(AddError) {Memory Warning, profiler not running}`(
        @StringForgery fakeMessage: String,
        @Forgery fakeSource: RumErrorSource,
        forge: Forge
    ) {
        // Given
        testedScope.activeActionScope = mockActionScope
        val fakeErrorAttributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message = fakeMessage,
            source = fakeSource,
            throwable = null,
            stacktrace = null,
            isFatal = false,
            eventTime = fakeEventTime,
            threads = emptyList(),
            attributes = fakeErrorAttributes,
            category = ErrorEvent.Category.MEMORY_WARNING
        )
        val datadogContext = fakeDatadogContext.withProfilingContext(
            ProfilingContext(
                isProfilerRunning = false
            )
        )

        // When
        testedScope.handleEvent(fakeEvent, datadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<ErrorEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(firstValue).hasNoProfiling()
        }
    }

    @Test
    fun `M include quotaReason in ErrorEvent W handleEvent(AddError) {Memory Warning, quota denied}`(
        @StringForgery fakeMessage: String,
        @Forgery fakeSource: RumErrorSource,
        @Forgery fakeQuotaReason: QuotaReason,
        forge: Forge
    ) {
        // Given
        testedScope.activeActionScope = mockActionScope
        val fakeErrorAttributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message = fakeMessage,
            source = fakeSource,
            throwable = null,
            stacktrace = null,
            isFatal = false,
            eventTime = fakeEventTime,
            threads = emptyList(),
            attributes = fakeErrorAttributes,
            category = ErrorEvent.Category.MEMORY_WARNING
        )
        val datadogContext = fakeDatadogContext.withProfilingContext(
            ProfilingContext(
                isProfilerRunning = false,
                quotaDeniedReason = fakeQuotaReason,
                quotaDeniedSessionId = fakeParentContext.sessionId
            )
        )

        // When
        testedScope.handleEvent(fakeEvent, datadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<ErrorEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(firstValue)
                .hasProfilingStatus(ErrorEvent.ProfilingStatus.STOPPED)
                .hasProfilingQuotaReason(fakeQuotaReason)
        }
    }

    @Test
    fun `M ignore stale quotaReason in ErrorEvent W handleEvent(AddError) {Memory Warning, other session}`(
        @StringForgery fakeMessage: String,
        @Forgery fakeSource: RumErrorSource,
        @Forgery fakeQuotaReason: QuotaReason,
        @StringForgery fakeOtherSessionId: String,
        forge: Forge
    ) {
        // Given
        testedScope.activeActionScope = mockActionScope
        val fakeErrorAttributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message = fakeMessage,
            source = fakeSource,
            throwable = null,
            stacktrace = null,
            isFatal = false,
            eventTime = fakeEventTime,
            threads = emptyList(),
            attributes = fakeErrorAttributes,
            category = ErrorEvent.Category.MEMORY_WARNING
        )
        val datadogContext = fakeDatadogContext.withProfilingContext(
            ProfilingContext(
                isProfilerRunning = false,
                quotaDeniedReason = fakeQuotaReason,
                quotaDeniedSessionId = fakeOtherSessionId
            )
        )

        // When
        testedScope.handleEvent(fakeEvent, datadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<ErrorEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(firstValue).hasNoProfiling()
        }
    }

    @Test
    fun `M not set profiling status in ErrorEvent W handleEvent(AddError) {fatal Memory Warning, profiler running}`(
        @StringForgery fakeMessage: String,
        @Forgery fakeSource: RumErrorSource,
        forge: Forge
    ) {
        // Given
        testedScope.activeActionScope = mockActionScope
        val fakeErrorAttributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message = fakeMessage,
            source = fakeSource,
            throwable = null,
            stacktrace = null,
            isFatal = true,
            eventTime = fakeEventTime,
            threads = emptyList(),
            attributes = fakeErrorAttributes,
            category = ErrorEvent.Category.MEMORY_WARNING
        )
        val datadogContext = fakeDatadogContext.withProfilingContext(
            ProfilingContext(
                isProfilerRunning = true
            )
        )

        // When
        testedScope.handleEvent(fakeEvent, datadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<Any> {
            verify(mockWriter, times(2)).write(eq(mockEventBatchWriter), capture(), eq(EventType.CRASH))
            assertThat(firstValue as ErrorEvent).hasNoProfiling()
        }
    }

    @Test
    fun `M set profiling status RUNNING in ErrorEvent W handleEvent(AddError) {fatal OOM, OOM trigger registered}`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @StringForgery stacktrace: String,
        @StringForgery fakeOomMessage: String,
        forge: Forge
    ) {
        // Given
        val throwable = OutOfMemoryError(fakeOomMessage)
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable,
            stacktrace,
            isFatal = true,
            threads = emptyList(),
            attributes = attributes,
            eventTime = fakeEventTime
        )
        val datadogContext = fakeDatadogContext.withProfilingContext(
            ProfilingContext(isOomTriggerRegistered = true)
        )

        // When
        testedScope.handleEvent(fakeEvent, datadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<Any> {
            verify(mockWriter, times(2)).write(eq(mockEventBatchWriter), capture(), eq(EventType.CRASH))
            assertThat(firstValue as ErrorEvent)
                .hasProfilingStatus(ErrorEvent.ProfilingStatus.RUNNING)
                .hasProfilingQuotaReason(null)
        }
    }

    @Test
    fun `M set profiling status RUNNING in ErrorEvent W handleEvent(AddError) {fatal wrapped OOM, trigger registered}`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @StringForgery stacktrace: String,
        @StringForgery fakeOuterMessage: String,
        @StringForgery fakeOomMessage: String,
        forge: Forge
    ) {
        // Given
        val throwable = RuntimeException(fakeOuterMessage, OutOfMemoryError(fakeOomMessage))
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable,
            stacktrace,
            isFatal = true,
            threads = emptyList(),
            attributes = attributes,
            eventTime = fakeEventTime
        )
        val datadogContext = fakeDatadogContext.withProfilingContext(
            ProfilingContext(isOomTriggerRegistered = true)
        )

        // When
        testedScope.handleEvent(fakeEvent, datadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<Any> {
            verify(mockWriter, times(2)).write(eq(mockEventBatchWriter), capture(), eq(EventType.CRASH))
            assertThat(firstValue as ErrorEvent)
                .hasProfilingStatus(ErrorEvent.ProfilingStatus.RUNNING)
                .hasProfilingQuotaReason(null)
        }
    }

    @Test
    fun `M set profiling status RUNNING in ErrorEvent W handleEvent(AddError) {non-fatal OOM, OOM trigger registered}`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @StringForgery stacktrace: String,
        @StringForgery fakeOomMessage: String,
        forge: Forge
    ) {
        // Given
        val throwable = OutOfMemoryError(fakeOomMessage)
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable,
            stacktrace,
            isFatal = false,
            threads = emptyList(),
            attributes = attributes,
            eventTime = fakeEventTime
        )
        val datadogContext = fakeDatadogContext.withProfilingContext(
            ProfilingContext(isOomTriggerRegistered = true)
        )

        // When
        testedScope.handleEvent(fakeEvent, datadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<ErrorEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(firstValue)
                .hasProfilingStatus(ErrorEvent.ProfilingStatus.RUNNING)
                .hasProfilingQuotaReason(null)
        }
    }

    @Test
    fun `M set profiling RUNNING in ErrorEvent W handleEvent(AddError) {non-fatal wrapped OOM, trigger registered}`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @StringForgery stacktrace: String,
        @StringForgery fakeOuterMessage: String,
        @StringForgery fakeOomMessage: String,
        forge: Forge
    ) {
        // Given
        val throwable = IllegalStateException(fakeOuterMessage, OutOfMemoryError(fakeOomMessage))
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable,
            stacktrace,
            isFatal = false,
            threads = emptyList(),
            attributes = attributes,
            eventTime = fakeEventTime
        )
        val datadogContext = fakeDatadogContext.withProfilingContext(
            ProfilingContext(isOomTriggerRegistered = true)
        )

        // When
        testedScope.handleEvent(fakeEvent, datadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<ErrorEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(firstValue)
                .hasProfilingStatus(ErrorEvent.ProfilingStatus.RUNNING)
                .hasProfilingQuotaReason(null)
        }
    }

    @Test
    fun `M not set profiling status in ErrorEvent W handleEvent(AddError) {fatal OOM, OOM trigger not registered}`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @StringForgery stacktrace: String,
        @StringForgery fakeOomMessage: String,
        forge: Forge
    ) {
        // Given
        val throwable = OutOfMemoryError(fakeOomMessage)
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable,
            stacktrace,
            isFatal = true,
            threads = emptyList(),
            attributes = attributes,
            eventTime = fakeEventTime
        )
        val datadogContext = fakeDatadogContext.withProfilingContext(
            ProfilingContext(isOomTriggerRegistered = false)
        )

        // When
        testedScope.handleEvent(fakeEvent, datadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<Any> {
            verify(mockWriter, times(2)).write(eq(mockEventBatchWriter), capture(), eq(EventType.CRASH))
            assertThat(firstValue as ErrorEvent).hasNoProfiling()
        }
    }

    @Test
    fun `M not set profiling status in ErrorEvent W handleEvent(AddError) {non-fatal OOM, OOM trigger not registered}`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @StringForgery stacktrace: String,
        @StringForgery fakeOomMessage: String,
        forge: Forge
    ) {
        // Given
        val throwable = OutOfMemoryError(fakeOomMessage)
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable,
            stacktrace,
            isFatal = false,
            threads = emptyList(),
            attributes = attributes,
            eventTime = fakeEventTime
        )
        val datadogContext = fakeDatadogContext.withProfilingContext(
            ProfilingContext(isOomTriggerRegistered = false)
        )

        // When
        testedScope.handleEvent(fakeEvent, datadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<ErrorEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(firstValue).hasNoProfiling()
        }
    }

    @Test
    fun `M not set profiling status in ErrorEvent W handleEvent(AddError) {OOM, profiling context absent}`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @StringForgery stacktrace: String,
        @StringForgery fakeOomMessage: String,
        @BoolForgery fakeIsFatal: Boolean,
        forge: Forge
    ) {
        // Given
        val throwable = OutOfMemoryError(fakeOomMessage)
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable,
            stacktrace,
            isFatal = fakeIsFatal,
            threads = emptyList(),
            attributes = attributes,
            eventTime = fakeEventTime
        )
        val datadogContext = fakeDatadogContext.copy(
            featuresContext = fakeDatadogContext.featuresContext - Feature.PROFILING_FEATURE_NAME
        )
        val expectedEventType = if (fakeIsFatal) EventType.CRASH else EventType.DEFAULT
        val expectedWrites = if (fakeIsFatal) 2 else 1

        // When
        testedScope.handleEvent(fakeEvent, datadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<Any> {
            verify(mockWriter, times(expectedWrites)).write(eq(mockEventBatchWriter), capture(), eq(expectedEventType))
            assertThat(firstValue as ErrorEvent).hasNoProfiling()
        }
    }

    @Test
    fun `M not set profiling status in ErrorEvent W handleEvent(AddError) {non-OOM error, OOM trigger registered}`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @StringForgery stacktrace: String,
        @StringForgery fakeErrorMessage: String,
        @BoolForgery fakeIsFatal: Boolean,
        forge: Forge
    ) {
        // Given
        val throwable = RuntimeException(fakeErrorMessage)
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable,
            stacktrace,
            isFatal = fakeIsFatal,
            threads = emptyList(),
            attributes = attributes,
            eventTime = fakeEventTime
        )
        val datadogContext = fakeDatadogContext.withProfilingContext(
            ProfilingContext(isOomTriggerRegistered = true)
        )
        val expectedEventType = if (fakeIsFatal) EventType.CRASH else EventType.DEFAULT
        val expectedWrites = if (fakeIsFatal) 2 else 1

        // When
        testedScope.handleEvent(fakeEvent, datadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<Any> {
            verify(mockWriter, times(expectedWrites)).write(eq(mockEventBatchWriter), capture(), eq(expectedEventType))
            assertThat(firstValue as ErrorEvent).hasNoProfiling()
        }
    }

    @Test
    fun `M set profiling STOPPED with quotaReason W handleEvent(AddError) {OOM, quota denied}`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @StringForgery stacktrace: String,
        @StringForgery fakeOomMessage: String,
        @BoolForgery fakeIsFatal: Boolean,
        @Forgery fakeQuotaReason: QuotaReason,
        forge: Forge
    ) {
        // Given
        val throwable = OutOfMemoryError(fakeOomMessage)
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable,
            stacktrace,
            isFatal = fakeIsFatal,
            threads = emptyList(),
            attributes = attributes,
            eventTime = fakeEventTime
        )
        val datadogContext = fakeDatadogContext.withProfilingContext(
            ProfilingContext(
                isOomTriggerRegistered = true,
                quotaDeniedReason = fakeQuotaReason,
                quotaDeniedSessionId = fakeParentContext.sessionId
            )
        )
        val expectedEventType = if (fakeIsFatal) EventType.CRASH else EventType.DEFAULT
        val expectedWrites = if (fakeIsFatal) 2 else 1

        // When
        testedScope.handleEvent(fakeEvent, datadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<Any> {
            verify(mockWriter, times(expectedWrites)).write(eq(mockEventBatchWriter), capture(), eq(expectedEventType))
            assertThat(firstValue as ErrorEvent)
                .hasProfilingStatus(ErrorEvent.ProfilingStatus.STOPPED)
                .hasProfilingQuotaReason(fakeQuotaReason)
        }
    }

    @Test
    fun `M set profiling RUNNING W handleEvent(AddError) {OOM, stale quota denial}`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @StringForgery stacktrace: String,
        @StringForgery fakeOomMessage: String,
        @BoolForgery fakeIsFatal: Boolean,
        @Forgery fakeQuotaReason: QuotaReason,
        @StringForgery fakeOtherSessionId: String,
        forge: Forge
    ) {
        // Given
        val throwable = OutOfMemoryError(fakeOomMessage)
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable,
            stacktrace,
            isFatal = fakeIsFatal,
            threads = emptyList(),
            attributes = attributes,
            eventTime = fakeEventTime
        )
        val datadogContext = fakeDatadogContext.withProfilingContext(
            ProfilingContext(
                isOomTriggerRegistered = true,
                quotaDeniedReason = fakeQuotaReason,
                quotaDeniedSessionId = fakeOtherSessionId
            )
        )
        val expectedEventType = if (fakeIsFatal) EventType.CRASH else EventType.DEFAULT
        val expectedWrites = if (fakeIsFatal) 2 else 1

        // When
        testedScope.handleEvent(fakeEvent, datadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<Any> {
            verify(mockWriter, times(expectedWrites)).write(eq(mockEventBatchWriter), capture(), eq(expectedEventType))
            assertThat(firstValue as ErrorEvent)
                .hasProfilingStatus(ErrorEvent.ProfilingStatus.RUNNING)
                .hasProfilingQuotaReason(null)
        }
    }

    @Test
    fun `M set profiling status RUNNING in ViewEvent W handleEvent(StartView) {profiler running}`(
        @Forgery key: RumScopeKey
    ) {
        // Given
        val datadogContext = fakeDatadogContext.withProfilingContext(
            ProfilingContext(
                isProfilerRunning = true
            )
        )

        // When
        testedScope.handleEvent(
            RumRawEvent.StartView(key, emptyMap(), eventTime = fakeEventTime, instrumentationType = null),
            datadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue).hasProfilingStatus(ViewEvent.ProfilingStatus.RUNNING)
        }
    }

    @Test
    fun `M not set profiling in ViewEvent W handleEvent(StartView) {profiler not running}`(
        @Forgery key: RumScopeKey
    ) {
        // Given
        val datadogContext = fakeDatadogContext.withProfilingContext(
            ProfilingContext(
                isProfilerRunning = false
            )
        )

        // When
        testedScope.handleEvent(
            RumRawEvent.StartView(key, emptyMap(), eventTime = fakeEventTime, instrumentationType = null),
            datadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue).hasNoProfiling()
        }
    }

    @Test
    fun `M include quotaReason in ViewEvent W handleEvent(StartView) {profiler not running and quota denied}`(
        @Forgery key: RumScopeKey,
        @Forgery fakeQuotaReason: QuotaReason
    ) {
        // Given
        val datadogContext = fakeDatadogContext.withProfilingContext(
            ProfilingContext(
                isProfilerRunning = false,
                quotaDeniedReason = fakeQuotaReason,
                quotaDeniedSessionId = fakeParentContext.sessionId
            )
        )

        // When
        testedScope.handleEvent(
            RumRawEvent.StartView(key, emptyMap(), eventTime = fakeEventTime, instrumentationType = null),
            datadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue).hasProfilingQuotaReason(fakeQuotaReason)
            assertThat(lastValue).hasProfilingStatus(ViewEvent.ProfilingStatus.STOPPED)
        }
    }

    @Test
    fun `M ignore stale quotaReason in ViewEvent W handleEvent(StartView) {quota reason for other session}`(
        @Forgery key: RumScopeKey,
        @Forgery fakeQuotaReason: QuotaReason,
        @StringForgery fakeOtherSessionId: String
    ) {
        // Given — the quota reason is stamped with a different session than the current one
        val datadogContext = fakeDatadogContext.withProfilingContext(
            ProfilingContext(
                isProfilerRunning = false,
                quotaDeniedReason = fakeQuotaReason,
                quotaDeniedSessionId = fakeOtherSessionId
            )
        )

        // When
        testedScope.handleEvent(
            RumRawEvent.StartView(key, emptyMap(), eventTime = fakeEventTime, instrumentationType = null),
            datadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then — the stale reason is ignored and no profiling status is attached
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue).hasNoProfiling()
        }
    }

    @Test
    fun `M decrease pending Long Task W handleEvent(LongTaskDropped) on active view {not frozen}`(
        @LongForgery(1) pendingLongTask: Long,
        @LongForgery(1) pendingFrozenFrame: Long
    ) {
        // Given
        testedScope.pendingLongTaskCount = pendingLongTask
        testedScope.pendingFrozenFrameCount = pendingFrozenFrame
        fakeEvent = RumRawEvent.LongTaskDropped(testedScope.viewId, eventTime = fakeEventTime, isFrozenFrame = false)

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        assertThat(testedScope.pendingLongTaskCount).isEqualTo(pendingLongTask - 1)
        assertThat(testedScope.pendingFrozenFrameCount).isEqualTo(pendingFrozenFrame)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M decrease pending LT and FF W handleEvent(LongTaskDropped) on active view {frozen}`(
        @LongForgery(1) pendingLongTask: Long,
        @LongForgery(1) pendingFrozenFrame: Long
    ) {
        // Given
        testedScope.pendingLongTaskCount = pendingLongTask
        testedScope.pendingFrozenFrameCount = pendingFrozenFrame
        fakeEvent = RumRawEvent.LongTaskDropped(testedScope.viewId, eventTime = fakeEventTime, isFrozenFrame = true)

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        assertThat(testedScope.pendingLongTaskCount).isEqualTo(pendingLongTask - 1)
        assertThat(testedScope.pendingFrozenFrameCount).isEqualTo(pendingFrozenFrame - 1)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M decrease pending LT W handleEvent(LongTaskDropped) on stopped view {not frozen}`() {
        // Given
        testedScope.pendingLongTaskCount = 1
        testedScope.pendingFrozenFrameCount = 0
        fakeEvent = RumRawEvent.LongTaskDropped(testedScope.viewId, eventTime = fakeEventTime, isFrozenFrame = false)
        testedScope.stopped = true

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        assertThat(testedScope.pendingLongTaskCount).isEqualTo(0)
        assertThat(testedScope.pendingFrozenFrameCount).isEqualTo(0)
        assertThat(result).isNull()
    }

    @Test
    fun `M decrease pending LT and FF W handleEvent(LongTaskDropped) on stopped view {frozen}`() {
        // Given
        testedScope.pendingLongTaskCount = 1
        testedScope.pendingFrozenFrameCount = 1
        fakeEvent = RumRawEvent.LongTaskDropped(testedScope.viewId, eventTime = fakeEventTime, isFrozenFrame = true)
        testedScope.stopped = true

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        assertThat(testedScope.pendingLongTaskCount).isEqualTo(0)
        assertThat(testedScope.pendingLongTaskCount).isEqualTo(0)
        assertThat(result).isNull()
    }

    @Test
    fun `M do nothing W handleEvent(LongTaskDropped) on active view {unknown viewId}`(
        @LongForgery(1) pending: Long,
        @BoolForgery isFrozenFrame: Boolean,
        @Forgery viewUuid: UUID
    ) {
        // Given
        val viewId = viewUuid.toString()
        assumeTrue(viewId != testedScope.viewId)
        testedScope.pendingLongTaskCount = pending
        fakeEvent = RumRawEvent.LongTaskDropped(viewId, eventTime = fakeEventTime, isFrozenFrame = isFrozenFrame)

        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        assertThat(testedScope.pendingLongTaskCount).isEqualTo(pending)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M do nothing W handleEvent(LongTaskDropped) on stopped view {unknown viewId}`(
        @LongForgery(1) pending: Long,
        @BoolForgery isFrozenFrame: Boolean,
        @Forgery viewUuid: UUID
    ) {
        // Given
        val viewId = viewUuid.toString()
        assumeTrue(viewId != testedScope.viewId)
        testedScope.pendingLongTaskCount = pending
        fakeEvent = RumRawEvent.LongTaskDropped(viewId, eventTime = fakeEventTime, isFrozenFrame = isFrozenFrame)
        testedScope.stopped = true

        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        assertThat(testedScope.pendingLongTaskCount).isEqualTo(pending)
        assertThat(result).isSameAs(testedScope)
    }

    // endregion

    // region Loading Time

    @Test
    fun `M send event with custom timing W handleEvent(AddCustomTiming) on active view`(
        forge: Forge
    ) {
        // Given
        val fakeTimingKey = forge.anAlphabeticalString()

        // When
        testedScope.handleEvent(
            RumRawEvent.AddCustomTiming(fakeTimingKey, eventTime = Time(System.currentTimeMillis(), System.nanoTime())),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )
        val customTimingEstimatedDuration = System.nanoTime() - fakeEventTime.nanoTime

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .apply {
                    hasTimestamp(resolveExpectedTimestamp(fakeEventTime.timestamp))
                    hasName(fakeKey.name)
                    hasUrl(fakeUrl)
                    hasDurationGreaterThan(1)
                    hasLoadingTime(null)
                    hasNetworkSettledTime(fakeNetworkSettledMetricValue)
                    hasInteractionToNextViewTime(fakeInteractionToNextViewMetricValue)
                    hasLoadingType(null)
                    hasVersion(2)
                    hasErrorCount(0)
                    hasResourceCount(0)
                    hasActionCount(0)
                    hasFrustrationCount(0)
                    hasLongTaskCount(0)
                    hasFrozenFrameCount(0)
                    hasCpuMetric(null)
                    hasMemoryMetric(null, null)
                    hasRefreshRateMetric(null, null)
                    isActive(true)
                    isSlowRendered(false)
                    hasCustomTimings(mapOf(fakeTimingKey to customTimingEstimatedDuration))
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasViewId(testedScope.viewId)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasSessionType(fakeRumSessionType?.toView() ?: ViewEvent.ViewEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasReplayStats(fakeReplayStats)
                    hasSource(fakeSourceViewEvent)
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toViewSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam,
                        fakeDatadogContext.deviceInfo.isLowRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasSlownessInfo(fakeSlowRecords)
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSessionActive(fakeParentContext.isSessionActive)
                    hasSampleRate(fakeSampleRate)
                }
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M send event with custom timings W handleEvent(AddCustomTiming) called multiple times`(
        forge: Forge
    ) {
        // Given
        val fakeTimingKey1 = forge.anAlphabeticalString()
        val fakeTimingKey2 = forge.anAlphabeticalString()

        // When
        testedScope.handleEvent(
            RumRawEvent.AddCustomTiming(
                fakeTimingKey1,
                eventTime = Time(System.currentTimeMillis(), System.nanoTime())
            ),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )
        val customTiming1EstimatedDuration = System.nanoTime() - fakeEventTime.nanoTime
        testedScope.handleEvent(
            RumRawEvent.AddCustomTiming(
                fakeTimingKey2,
                eventTime = Time(System.currentTimeMillis(), System.nanoTime())
            ),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )
        val customTiming2EstimatedDuration = System.nanoTime() - fakeEventTime.nanoTime

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter, times(2)).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(firstValue)
                .apply {
                    hasTimestamp(resolveExpectedTimestamp(fakeEventTime.timestamp))
                    hasName(fakeKey.name)
                    hasUrl(fakeUrl)
                    hasDurationGreaterThan(1)
                    hasLoadingTime(null)
                    hasNetworkSettledTime(fakeNetworkSettledMetricValue)
                    hasInteractionToNextViewTime(fakeInteractionToNextViewMetricValue)
                    hasLoadingType(null)
                    hasVersion(2)
                    hasErrorCount(0)
                    hasResourceCount(0)
                    hasActionCount(0)
                    hasFrustrationCount(0)
                    hasLongTaskCount(0)
                    hasFrozenFrameCount(0)
                    hasCpuMetric(null)
                    hasMemoryMetric(null, null)
                    hasRefreshRateMetric(null, null)
                    isActive(true)
                    isSlowRendered(false)
                    hasCustomTimings(mapOf(fakeTimingKey1 to customTiming1EstimatedDuration))
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasViewId(testedScope.viewId)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasSessionType(fakeRumSessionType?.toView() ?: ViewEvent.ViewEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasReplayStats(fakeReplayStats)
                    containsExactlyContextAttributes(fakeAttributes)
                    hasSource(fakeSourceViewEvent)
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toViewSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam,
                        fakeDatadogContext.deviceInfo.isLowRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasSlownessInfo(fakeSlowRecords)
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSampleRate(fakeSampleRate)
                }
            assertThat(lastValue)
                .apply {
                    hasTimestamp(resolveExpectedTimestamp(fakeEventTime.timestamp))
                    hasName(fakeKey.name)
                    hasUrl(fakeUrl)
                    hasDurationGreaterThan(1)
                    hasLoadingTime(null)
                    hasNetworkSettledTime(fakeNetworkSettledMetricValue)
                    hasInteractionToNextViewTime(fakeInteractionToNextViewMetricValue)
                    hasLoadingType(null)
                    hasVersion(3)
                    hasErrorCount(0)
                    hasResourceCount(0)
                    hasActionCount(0)
                    hasFrustrationCount(0)
                    hasLongTaskCount(0)
                    hasFrozenFrameCount(0)
                    hasCpuMetric(null)
                    hasMemoryMetric(null, null)
                    hasRefreshRateMetric(null, null)
                    isActive(true)
                    isSlowRendered(false)
                    hasCustomTimings(
                        mapOf(
                            fakeTimingKey1 to customTiming1EstimatedDuration,
                            fakeTimingKey2 to customTiming2EstimatedDuration
                        )
                    )
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasViewId(testedScope.viewId)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasSessionType(fakeRumSessionType?.toView() ?: ViewEvent.ViewEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasReplayStats(fakeReplayStats)
                    containsExactlyContextAttributes(fakeAttributes)
                    hasSource(fakeSourceViewEvent)
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toViewSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam,
                        fakeDatadogContext.deviceInfo.isLowRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasSlownessInfo(fakeSlowRecords)
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSessionActive(fakeParentContext.isSessionActive)
                    hasSampleRate(fakeSampleRate)
                }
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M not add custom timing W handleEvent(AddCustomTiming) on stopped view`(
        forge: Forge
    ) {
        // Given
        testedScope.stopped = true
        val fakeTimingKey = forge.anAlphabeticalString()

        // When
        testedScope.handleEvent(
            RumRawEvent.AddCustomTiming(fakeTimingKey, eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        assertThat(testedScope.customTimings).isEmpty()
        verifyNoInteractions(mockWriter)
    }

    // endregion

    // region View Loading Time

    @Test
    fun `M send event with view loading time W handleEvent(AddViewLoadingTime) on active view`(
        @BoolForgery fakeOverwrite: Boolean
    ) {
        // Given
        val viewLoadingTimeEvent = RumRawEvent.AddViewLoadingTime(
            overwrite = fakeOverwrite,
            eventTime = laterEventTime()
        )
        val expectedViewLoadingTime = viewLoadingTimeEvent.eventTime.nanoTime - fakeEventTime.nanoTime

        // When
        testedScope.handleEvent(
            viewLoadingTimeEvent,
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .apply {
                    hasTimestamp(resolveExpectedTimestamp(fakeEventTime.timestamp))
                    hasName(fakeKey.name)
                    hasUrl(fakeUrl)
                    hasDurationGreaterThan(1)
                    hasLoadingType(null)
                    hasVersion(2)
                    hasErrorCount(0)
                    hasResourceCount(0)
                    hasActionCount(0)
                    hasFrustrationCount(0)
                    hasLongTaskCount(0)
                    hasFrozenFrameCount(0)
                    hasCpuMetric(null)
                    hasMemoryMetric(null, null)
                    hasRefreshRateMetric(null, null)
                    isActive(true)
                    isSlowRendered(false)
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasViewId(testedScope.viewId)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasSessionType(fakeRumSessionType?.toView() ?: ViewEvent.ViewEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasReplayStats(fakeReplayStats)
                    hasSource(fakeSourceViewEvent)
                    hasLoadingTime(expectedViewLoadingTime)
                    hasNetworkSettledTime(fakeNetworkSettledMetricValue)
                    hasInteractionToNextViewTime(fakeInteractionToNextViewMetricValue)
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toViewSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam,
                        fakeDatadogContext.deviceInfo.isLowRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasSlownessInfo(fakeSlowRecords)
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSessionActive(fakeParentContext.isSessionActive)
                    hasSampleRate(fakeSampleRate)
                }
        }
        mockInternalLogger.verifyLog(
            InternalLogger.Level.DEBUG,
            InternalLogger.Target.USER,
            RumViewScope.ADDING_VIEW_LOADING_TIME_DEBUG_MESSAGE_FORMAT.format(
                Locale.US,
                expectedViewLoadingTime,
                testedScope.key.name
            )
        )
        mockInternalLogger.verifyApiUsage(
            InternalTelemetryEvent.ApiUsage.AddViewLoadingTime(
                overwrite = false,
                noView = false,
                noActiveView = false
            ),
            15f
        )
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M overwrite view loading W handleEvent(AddViewLoadingTime, overwrite=true)`(
        forge: Forge
    ) {
        // Given
        val previousLoadingTime = forge.aPositiveLong()
        testedScope.viewLoadingTime = previousLoadingTime
        val newViewLoadingTime = RumRawEvent.AddViewLoadingTime(overwrite = true, eventTime = laterEventTime())
        val expectedViewLoadingTime = newViewLoadingTime.eventTime.nanoTime - fakeEventTime.nanoTime

        // When
        testedScope.handleEvent(
            newViewLoadingTime,
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter)
                .write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(firstValue)
                .apply {
                    hasTimestamp(resolveExpectedTimestamp(fakeEventTime.timestamp))
                    hasName(fakeKey.name)
                    hasUrl(fakeUrl)
                    hasDurationGreaterThan(1)
                    hasLoadingType(null)
                    hasVersion(2)
                    hasErrorCount(0)
                    hasResourceCount(0)
                    hasActionCount(0)
                    hasFrustrationCount(0)
                    hasLongTaskCount(0)
                    hasFrozenFrameCount(0)
                    hasCpuMetric(null)
                    hasMemoryMetric(null, null)
                    hasRefreshRateMetric(null, null)
                    isActive(true)
                    isSlowRendered(false)
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasViewId(testedScope.viewId)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasSessionType(fakeRumSessionType?.toView() ?: ViewEvent.ViewEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasReplayStats(fakeReplayStats)
                    hasSource(fakeSourceViewEvent)
                    hasLoadingTime(expectedViewLoadingTime)
                    hasNetworkSettledTime(fakeNetworkSettledMetricValue)
                    hasInteractionToNextViewTime(fakeInteractionToNextViewMetricValue)
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toViewSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam,
                        fakeDatadogContext.deviceInfo.isLowRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasSlownessInfo(fakeSlowRecords)
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSessionActive(fakeParentContext.isSessionActive)
                    hasSampleRate(fakeSampleRate)
                }
        }
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.USER,
            RumViewScope.OVERWRITING_VIEW_LOADING_TIME_WARNING_MESSAGE_FORMAT.format(
                Locale.US,
                testedScope.key.name,
                previousLoadingTime,
                expectedViewLoadingTime
            )
        )
        mockInternalLogger.verifyApiUsage(
            InternalTelemetryEvent.ApiUsage.AddViewLoadingTime(
                noActiveView = false,
                noView = false,
                overwrite = true
            ),
            15f
        )
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M update view loading time each time W handleEvent(AddViewLoadingTime, overwrite=true) multi calls`(
        forge: Forge
    ) {
        // Given
        val viewLoadingTimeEvents = forge.aList {
            RumRawEvent.AddViewLoadingTime(overwrite = true, eventTime = laterEventTime())
        }
        val expectedViewLoadingTime = viewLoadingTimeEvents.last().eventTime.nanoTime - fakeEventTime.nanoTime

        // When
        viewLoadingTimeEvents.forEach {
            testedScope.handleEvent(
                it,
                fakeDatadogContext,
                mockEventWriteScope,
                mockWriter
            )
        }

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter, times(viewLoadingTimeEvents.size))
                .write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .apply {
                    hasTimestamp(resolveExpectedTimestamp(fakeEventTime.timestamp))
                    hasName(fakeKey.name)
                    hasUrl(fakeUrl)
                    hasDurationGreaterThan(1)
                    hasLoadingType(null)
                    hasVersion((viewLoadingTimeEvents.size + 1).toLong())
                    hasErrorCount(0)
                    hasResourceCount(0)
                    hasActionCount(0)
                    hasFrustrationCount(0)
                    hasLongTaskCount(0)
                    hasFrozenFrameCount(0)
                    hasCpuMetric(null)
                    hasMemoryMetric(null, null)
                    hasRefreshRateMetric(null, null)
                    isActive(true)
                    isSlowRendered(false)
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasViewId(testedScope.viewId)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasSessionType(fakeRumSessionType?.toView() ?: ViewEvent.ViewEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasReplayStats(fakeReplayStats)
                    hasSource(fakeSourceViewEvent)
                    hasLoadingTime(expectedViewLoadingTime)
                    hasNetworkSettledTime(fakeNetworkSettledMetricValue)
                    hasInteractionToNextViewTime(fakeInteractionToNextViewMetricValue)
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toViewSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam,
                        fakeDatadogContext.deviceInfo.isLowRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasSlownessInfo(fakeSlowRecords)
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSessionActive(fakeParentContext.isSessionActive)
                    hasSampleRate(fakeSampleRate)
                }
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M update view loading time only first time W handleEvent(AddViewLoadingTime, overwrite=false) multi calls`(
        forge: Forge
    ) {
        // Given
        val viewLoadingTimeEvents = forge.aList {
            RumRawEvent.AddViewLoadingTime(overwrite = false, eventTime = laterEventTime())
        }
        val expectedViewLoadingTime = viewLoadingTimeEvents.first().eventTime.nanoTime - fakeEventTime.nanoTime

        // When
        viewLoadingTimeEvents.forEach {
            testedScope.handleEvent(
                it,
                fakeDatadogContext,
                mockEventWriteScope,
                mockWriter
            )
        }

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter)
                .write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .apply {
                    hasTimestamp(resolveExpectedTimestamp(fakeEventTime.timestamp))
                    hasName(fakeKey.name)
                    hasUrl(fakeUrl)
                    hasDurationGreaterThan(1)
                    hasLoadingType(null)
                    hasVersion(2)
                    hasErrorCount(0)
                    hasResourceCount(0)
                    hasActionCount(0)
                    hasFrustrationCount(0)
                    hasLongTaskCount(0)
                    hasFrozenFrameCount(0)
                    hasCpuMetric(null)
                    hasMemoryMetric(null, null)
                    hasRefreshRateMetric(null, null)
                    isActive(true)
                    isSlowRendered(false)
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasViewId(testedScope.viewId)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasSessionType(fakeRumSessionType?.toView() ?: ViewEvent.ViewEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasReplayStats(fakeReplayStats)
                    hasSource(fakeSourceViewEvent)
                    hasLoadingTime(expectedViewLoadingTime)
                    hasNetworkSettledTime(fakeNetworkSettledMetricValue)
                    hasInteractionToNextViewTime(fakeInteractionToNextViewMetricValue)
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toViewSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam,
                        fakeDatadogContext.deviceInfo.isLowRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasSlownessInfo(fakeSlowRecords)
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSessionActive(fakeParentContext.isSessionActive)
                    hasSampleRate(fakeSampleRate)
                }
        }
        verifyNoMoreInteractions(mockWriter)
    }

    @Test
    fun `M not update the view loading time W handleEvent(AddViewLoadingTime) on stopped view`(
        @BoolForgery fakeOverwrite: Boolean
    ) {
        // Given
        testedScope.stopped = true

        // When
        testedScope.handleEvent(
            RumRawEvent.AddViewLoadingTime(overwrite = fakeOverwrite, eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        assertThat(testedScope.viewLoadingTime).isNull()
        verifyNoInteractions(mockWriter)
    }

    // endregion

    // region NetworkSettledTime

    @Test
    fun `M mark the resource as stopped W handleEvent(ErrorSent) { resource information present }`(
        @StringForgery resourceId: String,
        @LongForgery(0) resourceStopTimestampInNanos: Long
    ) {
        // Given
        fakeEvent = RumRawEvent.ErrorSent(
            testedScope.viewId,
            eventTime = fakeEventTime,
            resourceId = resourceId,
            resourceEndTimestampInNanos = resourceStopTimestampInNanos
        )

        // When
        testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verify(mockNetworkSettledMetricResolver).resourceWasStopped(
            InternalResourceContext(
                resourceId,
                resourceStopTimestampInNanos
            )
        )
    }

    @Test
    fun `M mark the resource as dropped W handleEvent(ErrorDropped) { resource information present }`(
        @StringForgery resourceId: String
    ) {
        // Given
        fakeEvent = RumRawEvent.ErrorDropped(testedScope.viewId, eventTime = fakeEventTime, resourceId = resourceId)

        // When
        testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verify(mockNetworkSettledMetricResolver).resourceWasDropped(resourceId)
    }

    @Test
    fun `M not interact with networkSettledMetricResolver W handleEvent(ErrorSent) { resource info not present }`() {
        // Given
        fakeEvent = RumRawEvent.ErrorSent(testedScope.viewId, eventTime = fakeEventTime)

        // When
        testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verify(mockNetworkSettledMetricResolver, never()).resourceWasStopped(any())
    }

    @Test
    fun `M not interact with networkSettledMetricResolver W handleEvent(ErrorDropped) { resource info not present }`() {
        // Given
        fakeEvent = RumRawEvent.ErrorSent(testedScope.viewId, eventTime = fakeEventTime)

        // When
        testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verify(mockNetworkSettledMetricResolver, never()).resourceWasDropped(any())
    }

    @Test
    fun `M notify the networkSettledMetricResolver W view was stopped`() {
        // When
        testedScope.handleEvent(
            RumRawEvent.StopView(fakeKey, emptyMap(), eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        verify(mockNetworkSettledMetricResolver).viewWasStopped()
    }

    @Test
    fun `M not notify networkSettledMetricResolver W view was stopped { different key }`(
        @Forgery fakeOtherKey: RumScopeKey
    ) {
        // Given
        assumeFalse(fakeOtherKey == fakeKey)

        // When
        testedScope.handleEvent(
            RumRawEvent.StopView(fakeOtherKey, emptyMap(), eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        verify(mockNetworkSettledMetricResolver, never()).viewWasStopped()
    }

    @Test
    fun `M not notify networkSettledMetricResolver W view was stopped { already stopped }`() {
        // Given
        testedScope.stopped = true

        // When
        testedScope.handleEvent(
            RumRawEvent.StopView(fakeKey, emptyMap(), eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        verify(mockNetworkSettledMetricResolver, never()).viewWasStopped()
    }

    @Test
    fun `M notify the networkSettledMetricMetricResolver W view was created`() {
        // Then
        verify(mockNetworkSettledMetricResolver).viewWasCreated(fakeEventTime.nanoTime)
    }

// endregion

    // region InteractionToNextViewTime

    @Test
    fun `M notify the interactionToNextViewMetricResolver W view was created`() {
        // Then
        verify(mockInteractionToNextViewMetricResolver).onViewCreated(
            testedScope.viewId,
            fakeEventTime.nanoTime
        )
    }

    @Test
    fun `M notify the interactionToNextViewMetricResolver W action was sent { valid view id }`(
        @Forgery actionSent: RumRawEvent.ActionSent
    ) {
        // Given
        val validActionSent = actionSent.copy(viewId = testedScope.viewId)

        // When
        testedScope.handleEvent(
            validActionSent,
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        verify(mockInteractionToNextViewMetricResolver).onActionSent(
            InternalInteractionContext(
                validActionSent.viewId,
                validActionSent.type,
                validActionSent.eventEndTimestampInNanos
            )
        )
    }

    @Test
    fun `M not notify the interactionToNextViewMetricResolver W action was sent { invalid view id }`(
        @Forgery invalidActionSent: RumRawEvent.ActionSent
    ) {
        // When
        testedScope.handleEvent(
            invalidActionSent,
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        verify(mockInteractionToNextViewMetricResolver, never()).onActionSent(any())
    }

    // endregion

    // region Vitals

    @Test
    fun `M send View update W onVitalUpdate()+handleEvent(StopView) {CPU}`(
        forge: Forge
    ) {
        // Given
        // cpu ticks should be received in ascending order
        val cpuTicks = forge.aList { aLong(1L, 65536L).toDouble() }.sorted()
        val listenerCaptor = argumentCaptor<VitalListener> {
            verify(mockCpuVitalMonitor).register(capture())
        }
        val listener = listenerCaptor.firstValue

        // When
        cpuTicks.forEachIndexed { index, value ->
            listener.onVitalUpdate(VitalInfo(index + 1, 0.0, value, value / 2.0))
        }
        val result = testedScope.handleEvent(
            RumRawEvent.StopView(testedScope.key, emptyMap(), eventTime = laterEventTime()),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        val expectedTotal = if (cpuTicks.size > 1) {
            cpuTicks.last() - cpuTicks.first()
        } else {
            // we need to have at least 2 ticks to submit "ticks on the view" metric
            null
        }
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .apply {
                    hasTimestamp(resolveExpectedTimestamp(fakeEventTime.timestamp))
                    hasName(fakeKey.name)
                    hasUrl(fakeUrl)
                    hasDurationGreaterThan(1)
                    hasVersion(2)
                    hasErrorCount(0)
                    hasCrashCount(0)
                    hasResourceCount(0)
                    hasActionCount(0)
                    hasFrustrationCount(0)
                    hasLongTaskCount(0)
                    hasFrozenFrameCount(0)
                    hasCpuMetric(expectedTotal)
                    hasMemoryMetric(null, null)
                    hasRefreshRateMetric(null, null)
                    isActive(false)
                    isSlowRendered(false)
                    hasNoCustomTimings()
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasViewId(testedScope.viewId)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasSessionType(fakeRumSessionType?.toView() ?: ViewEvent.ViewEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasReplayStats(fakeReplayStats)
                    containsExactlyContextAttributes(fakeAttributes)
                    hasSource(fakeSourceViewEvent)
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toViewSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam,
                        fakeDatadogContext.deviceInfo.isLowRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasSlownessInfo(fakeSlowRecords, fakeSlownessRate, fakeFreezeRate)
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSessionActive(fakeParentContext.isSessionActive)
                    hasSampleRate(fakeSampleRate)
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isSameAs(null)
    }

    @Test
    fun `M send View update W onVitalUpdate()+handleEvent(StopView) {CPU short timespan}`(
        @DoubleForgery(1024.0, 65536.0) cpuTicks: Double
    ) {
        // Given
        // cpu ticks should be received in ascending order
        val listenerCaptor = argumentCaptor<VitalListener> {
            verify(mockCpuVitalMonitor).register(capture())
        }
        val listener = listenerCaptor.firstValue

        // When
        listener.onVitalUpdate(VitalInfo(1, 0.0, 0.0, 0.0))
        listener.onVitalUpdate(VitalInfo(1, 0.0, cpuTicks, cpuTicks / 2.0))
        val result = testedScope.handleEvent(
            RumRawEvent.StopView(testedScope.key, emptyMap(), eventTime = laterEventTime()),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .apply {
                    hasTimestamp(resolveExpectedTimestamp(fakeEventTime.timestamp))
                    hasName(fakeKey.name)
                    hasUrl(fakeUrl)
                    hasDurationGreaterThan(1)
                    hasVersion(2)
                    hasErrorCount(0)
                    hasCrashCount(0)
                    hasResourceCount(0)
                    hasActionCount(0)
                    hasFrustrationCount(0)
                    hasLongTaskCount(0)
                    hasFrozenFrameCount(0)
                    hasCpuMetric(cpuTicks)
                    hasMemoryMetric(null, null)
                    hasRefreshRateMetric(null, null)
                    isActive(false)
                    isSlowRendered(false)
                    hasNoCustomTimings()
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasViewId(testedScope.viewId)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasSessionType(fakeRumSessionType?.toView() ?: ViewEvent.ViewEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasReplayStats(fakeReplayStats)
                    containsExactlyContextAttributes(fakeAttributes)
                    hasSource(fakeSourceViewEvent)
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toViewSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam,
                        fakeDatadogContext.deviceInfo.isLowRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasSlownessInfo(fakeSlowRecords, fakeSlownessRate, fakeFreezeRate)
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSessionActive(fakeParentContext.isSessionActive)
                    hasSampleRate(fakeSampleRate)
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isSameAs(null)
    }

    @Test
    fun `M send View update W onVitalUpdate()+handleEvent(StopView) {Memory}`(
        forge: Forge
    ) {
        // Given
        val vitals = forge.aList { getForgery<VitalInfo>() }
        val listenerCaptor = argumentCaptor<VitalListener> {
            verify(mockMemoryVitalMonitor).register(capture())
        }
        val listener = listenerCaptor.firstValue

        // When
        vitals.forEach { listener.onVitalUpdate(it) }
        val result = testedScope.handleEvent(
            RumRawEvent.StopView(testedScope.key, emptyMap(), eventTime = laterEventTime()),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .apply {
                    hasTimestamp(resolveExpectedTimestamp(fakeEventTime.timestamp))
                    hasName(fakeKey.name)
                    hasUrl(fakeUrl)
                    hasDurationGreaterThan(1)
                    hasVersion(2)
                    hasErrorCount(0)
                    hasCrashCount(0)
                    hasResourceCount(0)
                    hasActionCount(0)
                    hasFrustrationCount(0)
                    hasLongTaskCount(0)
                    hasFrozenFrameCount(0)
                    hasCpuMetric(null)
                    hasMemoryMetric(vitals.last().meanValue, vitals.last().maxValue)
                    hasRefreshRateMetric(null, null)
                    isActive(false)
                    isSlowRendered(false)
                    hasNoCustomTimings()
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasViewId(testedScope.viewId)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasSessionType(fakeRumSessionType?.toView() ?: ViewEvent.ViewEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasReplayStats(fakeReplayStats)
                    containsExactlyContextAttributes(fakeAttributes)
                    hasSource(fakeSourceViewEvent)
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toViewSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam,
                        fakeDatadogContext.deviceInfo.isLowRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasSlownessInfo(fakeSlowRecords, fakeSlownessRate, fakeFreezeRate)
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSessionActive(fakeParentContext.isSessionActive)
                    hasSampleRate(fakeSampleRate)
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isSameAs(null)
    }

    @Test
    fun `M send View update W onVitalUpdate()+handleEvent(StopView) {high frameRate}`(
        forge: Forge
    ) {
        // Given
        val frameRates = forge.aList { aDouble(55.0, 60.0) }.sorted()
        val listenerCaptor = argumentCaptor<VitalListener> {
            verify(mockFrameRateVitalMonitor).register(capture())
        }
        val listener = listenerCaptor.firstValue

        // When
        var sum = 0.0
        var min = 60.0
        var max = 0.0
        var count = 0
        frameRates.forEach { value ->
            count++
            sum += value
            min = min(min, value)
            max = max(max, value)
            listener.onVitalUpdate(VitalInfo(count, min, max, sum / count))
        }
        val result = testedScope.handleEvent(
            RumRawEvent.StopView(testedScope.key, emptyMap(), eventTime = laterEventTime()),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .apply {
                    hasTimestamp(resolveExpectedTimestamp(fakeEventTime.timestamp))
                    hasName(fakeKey.name)
                    hasUrl(fakeUrl)
                    hasDurationGreaterThan(1)
                    hasVersion(2)
                    hasErrorCount(0)
                    hasCrashCount(0)
                    hasResourceCount(0)
                    hasActionCount(0)
                    hasFrustrationCount(0)
                    hasLongTaskCount(0)
                    hasFrozenFrameCount(0)
                    hasCpuMetric(null)
                    hasMemoryMetric(null, null)
                    hasRefreshRateMetric(sum / frameRates.size, min)
                    isActive(false)
                    isSlowRendered(false)
                    hasNoCustomTimings()
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasViewId(testedScope.viewId)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasSessionType(fakeRumSessionType?.toView() ?: ViewEvent.ViewEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasReplayStats(fakeReplayStats)
                    containsExactlyContextAttributes(fakeAttributes)
                    hasSource(fakeSourceViewEvent)
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toViewSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam,
                        fakeDatadogContext.deviceInfo.isLowRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasSlownessInfo(fakeSlowRecords, fakeSlownessRate, fakeFreezeRate)
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSessionActive(fakeParentContext.isSessionActive)
                    hasSampleRate(fakeSampleRate)
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isSameAs(null)
    }

    @Test
    fun `M send View update W onVitalUpdate()+handleEvent(StopView) {low frameRate}`(
        forge: Forge
    ) {
        // Given
        val frameRates = forge.aList { aDouble(10.0, 55.0) }.sorted()
        val listenerCaptor = argumentCaptor<VitalListener> {
            verify(mockFrameRateVitalMonitor).register(capture())
        }
        val listener = listenerCaptor.firstValue

        // When
        var sum = 0.0
        var min = 60.0
        var max = 0.0
        var count = 0
        frameRates.forEach { value ->
            count++
            sum += value
            min = min(min, value)
            max = max(max, value)
            listener.onVitalUpdate(VitalInfo(count, min, max, sum / count))
        }
        val result = testedScope.handleEvent(
            RumRawEvent.StopView(testedScope.key, emptyMap(), eventTime = laterEventTime()),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .apply {
                    hasTimestamp(resolveExpectedTimestamp(fakeEventTime.timestamp))
                    hasName(fakeKey.name)
                    hasUrl(fakeUrl)
                    hasDurationGreaterThan(1)
                    hasVersion(2)
                    hasErrorCount(0)
                    hasCrashCount(0)
                    hasResourceCount(0)
                    hasActionCount(0)
                    hasFrustrationCount(0)
                    hasLongTaskCount(0)
                    hasFrozenFrameCount(0)
                    hasCpuMetric(null)
                    hasMemoryMetric(null, null)
                    hasRefreshRateMetric(sum / frameRates.size, min)
                    isActive(false)
                    isSlowRendered(true)
                    hasNoCustomTimings()
                    hasUserInfo(fakeDatadogContext.userInfo)
                    hasAccountInfo(fakeDatadogContext.accountInfo)
                    hasViewId(testedScope.viewId)
                    hasApplicationId(fakeParentContext.applicationId)
                    hasSessionId(fakeParentContext.sessionId)
                    hasSessionType(fakeRumSessionType?.toView() ?: ViewEvent.ViewEventSessionType.USER)
                    hasNoSyntheticsTest()
                    hasStartReason(fakeParentContext.sessionStartReason)
                    hasReplay(fakeHasReplay)
                    hasReplayStats(fakeReplayStats)
                    containsExactlyContextAttributes(fakeAttributes)
                    hasSource(fakeSourceViewEvent)
                    hasDeviceInfo(
                        fakeDatadogContext.deviceInfo.deviceName,
                        fakeDatadogContext.deviceInfo.deviceModel,
                        fakeDatadogContext.deviceInfo.deviceBrand,
                        fakeDatadogContext.deviceInfo.deviceType.toViewSchemaType(),
                        fakeDatadogContext.deviceInfo.architecture,
                        fakeDatadogContext.deviceInfo.logicalCpuCount,
                        fakeDatadogContext.deviceInfo.totalRam,
                        fakeDatadogContext.deviceInfo.isLowRam
                    )
                    hasOsInfo(
                        fakeDatadogContext.deviceInfo.osName,
                        fakeDatadogContext.deviceInfo.osVersion,
                        fakeDatadogContext.deviceInfo.osMajorVersion
                    )
                    hasSlownessInfo(
                        fakeSlowRecords,
                        fakeSlownessRate,
                        fakeFreezeRate
                    )
                    hasConnectivityInfo(fakeDatadogContext.networkInfo)
                    hasServiceName(fakeDatadogContext.service)
                    hasVersion(fakeDatadogContext.version)
                    hasBuildVersion(fakeDatadogContext.versionCode)
                    hasBuildId(fakeDatadogContext.appBuildId)
                    hasSessionActive(fakeParentContext.isSessionActive)
                    hasSampleRate(fakeSampleRate)
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isSameAs(null)
    }

    @Test
    fun `M unregister vital monitors W handleEvent(StopView)`() {
        // Given

        // When
        testedScope.handleEvent(
            RumRawEvent.StopView(fakeKey, emptyMap(), eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        verify(mockCpuVitalMonitor).unregister(testedScope.cpuVitalListener)
        verify(mockMemoryVitalMonitor).unregister(testedScope.memoryVitalListener)
        verify(mockFrameRateVitalMonitor).unregister(testedScope.frameRateVitalListener)
    }

    @Test
    fun `M not unregister vital monitors W handleEvent(StopView) {different key}`(
        @Forgery fakeOtherKey: RumScopeKey
    ) {
        // Given
        assumeFalse(fakeOtherKey == fakeKey)

        // When
        testedScope.handleEvent(
            RumRawEvent.StopView(fakeOtherKey, emptyMap(), eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        verify(mockCpuVitalMonitor, never()).unregister(testedScope.cpuVitalListener)
        verify(mockMemoryVitalMonitor, never()).unregister(testedScope.memoryVitalListener)
        verify(mockFrameRateVitalMonitor, never()).unregister(testedScope.frameRateVitalListener)
    }

    @Test
    fun `M unregister vital monitors W handleEvent(StartView)`(
        @Forgery fakeOtherKey: RumScopeKey
    ) {
        // Given

        // When
        testedScope.handleEvent(
            RumRawEvent.StartView(fakeOtherKey, emptyMap(), eventTime = fakeEventTime, instrumentationType = null),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        verify(mockCpuVitalMonitor).unregister(testedScope.cpuVitalListener)
        verify(mockMemoryVitalMonitor).unregister(testedScope.memoryVitalListener)
        verify(mockFrameRateVitalMonitor).unregister(testedScope.frameRateVitalListener)
    }

    @Test
    fun `M unregister vital monitors W handleEvent(StopSession)`() {
        // Given

        // When
        testedScope.handleEvent(
            RumRawEvent.StopSession(eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        verify(mockCpuVitalMonitor).unregister(testedScope.cpuVitalListener)
        verify(mockMemoryVitalMonitor).unregister(testedScope.memoryVitalListener)
        verify(mockFrameRateVitalMonitor).unregister(testedScope.frameRateVitalListener)
    }

    @Test
    fun `M unregister vital monitors only once W handleEvent(StopView + StopView) {different key}`() {
        // Given

        // When
        testedScope.handleEvent(
            RumRawEvent.StopView(fakeKey, emptyMap(), eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )
        testedScope.handleEvent(
            RumRawEvent.StopView(fakeKey, emptyMap(), eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        verify(mockCpuVitalMonitor).unregister(testedScope.cpuVitalListener)
        verify(mockMemoryVitalMonitor).unregister(testedScope.memoryVitalListener)
        verify(mockFrameRateVitalMonitor).unregister(testedScope.frameRateVitalListener)
    }

    @Test
    fun `M unregister vital monitors only once W handleEvent(StopView + StartView) {different key}`(
        @Forgery fakeOtherKey: RumScopeKey
    ) {
        // Given
        assumeFalse(fakeOtherKey == fakeKey)

        // When
        testedScope.handleEvent(
            RumRawEvent.StopView(fakeKey, emptyMap(), eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )
        testedScope.handleEvent(
            RumRawEvent.StartView(fakeOtherKey, emptyMap(), eventTime = fakeEventTime, instrumentationType = null),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        verify(mockCpuVitalMonitor).unregister(testedScope.cpuVitalListener)
        verify(mockMemoryVitalMonitor).unregister(testedScope.memoryVitalListener)
        verify(mockFrameRateVitalMonitor).unregister(testedScope.frameRateVitalListener)
    }

    @Test
    fun `M unregister vital monitors only once W handleEvent(StopView + StopSession) {different key}`() {
        // Given

        // When
        testedScope.handleEvent(
            RumRawEvent.StopView(fakeKey, emptyMap(), eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )
        testedScope.handleEvent(
            RumRawEvent.StopSession(eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        verify(mockCpuVitalMonitor).unregister(testedScope.cpuVitalListener)
        verify(mockMemoryVitalMonitor).unregister(testedScope.memoryVitalListener)
        verify(mockFrameRateVitalMonitor).unregister(testedScope.frameRateVitalListener)
    }

    @Test
    fun `M unregister vital monitors only once W handleEvent(StartView + StopView) {different key}`(
        @Forgery fakeOtherKey: RumScopeKey
    ) {
        // Given
        assumeFalse(fakeOtherKey == fakeKey)

        // When
        testedScope.handleEvent(
            RumRawEvent.StartView(fakeOtherKey, emptyMap(), eventTime = fakeEventTime, instrumentationType = null),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )
        testedScope.handleEvent(
            RumRawEvent.StopView(fakeKey, emptyMap(), eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        verify(mockCpuVitalMonitor).unregister(testedScope.cpuVitalListener)
        verify(mockMemoryVitalMonitor).unregister(testedScope.memoryVitalListener)
        verify(mockFrameRateVitalMonitor).unregister(testedScope.frameRateVitalListener)
    }

    @Test
    fun `M unregister vital monitors only once W handleEvent(StartView + StartView) {different key}`(
        @Forgery fakeOtherKey1: RumScopeKey,
        @Forgery fakeOtherKey2: RumScopeKey
    ) {
        // Given
        assumeFalse(fakeOtherKey1 == fakeKey)
        assumeFalse(fakeOtherKey2 == fakeKey)
        assumeFalse(fakeOtherKey1 == fakeOtherKey2)

        // When
        testedScope.handleEvent(
            RumRawEvent.StartView(fakeOtherKey1, emptyMap(), eventTime = fakeEventTime, instrumentationType = null),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )
        testedScope.handleEvent(
            RumRawEvent.StartView(fakeOtherKey2, emptyMap(), eventTime = fakeEventTime, instrumentationType = null),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        verify(mockCpuVitalMonitor).unregister(testedScope.cpuVitalListener)
        verify(mockMemoryVitalMonitor).unregister(testedScope.memoryVitalListener)
        verify(mockFrameRateVitalMonitor).unregister(testedScope.frameRateVitalListener)
    }

    @Test
    fun `M unregister vital monitors only once W handleEvent(StartView + StopSession) {different key}`(
        @Forgery fakeOtherKey: RumScopeKey
    ) {
        // Given
        assumeFalse(fakeOtherKey == fakeKey)

        // When
        testedScope.handleEvent(
            RumRawEvent.StartView(fakeOtherKey, emptyMap(), eventTime = fakeEventTime, instrumentationType = null),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )
        testedScope.handleEvent(
            RumRawEvent.StopSession(eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        verify(mockCpuVitalMonitor).unregister(testedScope.cpuVitalListener)
        verify(mockMemoryVitalMonitor).unregister(testedScope.memoryVitalListener)
        verify(mockFrameRateVitalMonitor).unregister(testedScope.frameRateVitalListener)
    }

    @Test
    fun `M unregister vital monitors only once W handleEvent(StopSession + StopView) {different key}`(
        @Forgery fakeOtherKey: RumScopeKey
    ) {
        // Given
        assumeFalse(fakeOtherKey == fakeKey)

        // When
        testedScope.handleEvent(
            RumRawEvent.StopSession(eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )
        testedScope.handleEvent(
            RumRawEvent.StopView(fakeKey, emptyMap(), eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        verify(mockCpuVitalMonitor).unregister(testedScope.cpuVitalListener)
        verify(mockMemoryVitalMonitor).unregister(testedScope.memoryVitalListener)
        verify(mockFrameRateVitalMonitor).unregister(testedScope.frameRateVitalListener)
    }

    @Test
    fun `M unregister vital monitors only once W handleEvent(StopSession + StartView) {different key}`(
        @Forgery fakeOtherKey: RumScopeKey
    ) {
        // Given
        assumeFalse(fakeOtherKey == fakeKey)

        // When
        testedScope.handleEvent(
            RumRawEvent.StopSession(eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )
        testedScope.handleEvent(
            RumRawEvent.StartView(fakeOtherKey, emptyMap(), eventTime = fakeEventTime, instrumentationType = null),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        verify(mockCpuVitalMonitor).unregister(testedScope.cpuVitalListener)
        verify(mockMemoryVitalMonitor).unregister(testedScope.memoryVitalListener)
        verify(mockFrameRateVitalMonitor).unregister(testedScope.frameRateVitalListener)
    }

    @Test
    fun `M unregister vital monitors only once W handleEvent(StopSession + StopSession) {different key}`(
        @Forgery fakeOtherKey: RumScopeKey
    ) {
        // Given
        assumeFalse(fakeOtherKey == fakeKey)

        // When
        testedScope.handleEvent(
            RumRawEvent.StopSession(eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )
        testedScope.handleEvent(
            RumRawEvent.StopSession(eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        verify(mockCpuVitalMonitor).unregister(testedScope.cpuVitalListener)
        verify(mockMemoryVitalMonitor).unregister(testedScope.memoryVitalListener)
        verify(mockFrameRateVitalMonitor).unregister(testedScope.frameRateVitalListener)
    }

    // endregion

    // region Cross-platform performance metrics

    @Test
    fun `M send update W handleEvent(UpdatePerformanceMetric+StopView) { FlutterBuildTime }`(
        forge: Forge
    ) {
        // GIVEN
        val value = forge.aDouble()

        // WHEN
        val result = testedScope.handleEvent(
            RumRawEvent.UpdatePerformanceMetric(
                metric = RumPerformanceMetric.FLUTTER_BUILD_TIME,
                value = value,
                eventTime = fakeEventTime
            ),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )
        testedScope.handleEvent(
            RumRawEvent.StopView(testedScope.key, emptyMap(), eventTime = laterEventTime()),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // THEN
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .apply {
                    hasFlutterBuildTime(ViewEvent.FlutterBuildTime(value, value, value, null))
                    hasFlutterRasterTime(null)
                    hasJsRefreshRate(null)
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M send update W handleEvent(UpdatePerformanceMetric+StopView) { FlutterRasterTime }`(
        forge: Forge
    ) {
        // GIVEN
        val value = forge.aDouble()

        // WHEN
        val result = testedScope.handleEvent(
            RumRawEvent.UpdatePerformanceMetric(
                metric = RumPerformanceMetric.FLUTTER_RASTER_TIME,
                value = value,
                eventTime = fakeEventTime
            ),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )
        testedScope.handleEvent(
            RumRawEvent.StopView(testedScope.key, emptyMap(), eventTime = laterEventTime()),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // THEN
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .apply {
                    hasFlutterBuildTime(null)
                    hasFlutterRasterTime(ViewEvent.FlutterBuildTime(value, value, value, null))
                    hasJsRefreshRate(null)
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M send View update W handleEvent(UpdatePerformanceMetric+StopView) { JsRefreshRate }`(
        forge: Forge
    ) {
        // GIVEN
        val value = forge.aPositiveDouble(true)
        val frameRate = TimeUnit.SECONDS.toNanos(1) / value

        // WHEN
        val result = testedScope.handleEvent(
            RumRawEvent.UpdatePerformanceMetric(
                metric = RumPerformanceMetric.JS_FRAME_TIME,
                value = value,
                eventTime = fakeEventTime
            ),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )
        testedScope.handleEvent(
            RumRawEvent.StopView(testedScope.key, emptyMap(), eventTime = laterEventTime()),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // THEN
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .apply {
                    hasFlutterBuildTime(null)
                    hasFlutterRasterTime(null)
                    hasJsRefreshRate(
                        ViewEvent.FlutterBuildTime(
                            frameRate,
                            frameRate,
                            frameRate,
                            null
                        )
                    )
                }
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M send View update with all values W handleEvent(UpdatePerformanceMetric+StopView)`(
        forge: Forge
    ) {
        // GIVEN
        val flutterBuildTimes = DoubleArray(5) { forge.aDouble() }
        val flutterRasterTimes = DoubleArray(5) { forge.aDouble() }
        val jsFrameTimes = DoubleArray(5) { forge.aPositiveDouble(true) }

        // WHEN
        for (i in 0..4) {
            testedScope.handleEvent(
                RumRawEvent.UpdatePerformanceMetric(
                    metric = RumPerformanceMetric.FLUTTER_BUILD_TIME,
                    value = flutterBuildTimes[i],
                    eventTime = fakeEventTime
                ),
                fakeDatadogContext,
                mockEventWriteScope,
                mockWriter
            )
            testedScope.handleEvent(
                RumRawEvent.UpdatePerformanceMetric(
                    metric = RumPerformanceMetric.FLUTTER_RASTER_TIME,
                    value = flutterRasterTimes[i],
                    eventTime = fakeEventTime
                ),
                fakeDatadogContext,
                mockEventWriteScope,
                mockWriter
            )
            testedScope.handleEvent(
                RumRawEvent.UpdatePerformanceMetric(
                    metric = RumPerformanceMetric.JS_FRAME_TIME,
                    value = jsFrameTimes[i],
                    eventTime = fakeEventTime
                ),
                fakeDatadogContext,
                mockEventWriteScope,
                mockWriter
            )
        }
        testedScope.handleEvent(
            RumRawEvent.StopView(testedScope.key, emptyMap(), eventTime = laterEventTime()),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // THEN
        val flutterBuildTimeStats = Arrays.stream(flutterBuildTimes).summaryStatistics()
        val flutterRasterTimeStats = Arrays.stream(flutterRasterTimes).summaryStatistics()
        val jsFrameTimeStats = Arrays.stream(jsFrameTimes).summaryStatistics()
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .apply {
                    hasFlutterBuildTime(
                        ViewEvent.FlutterBuildTime(
                            min = flutterBuildTimeStats.min,
                            max = flutterBuildTimeStats.max,
                            average = flutterBuildTimeStats.average
                        )
                    )
                    hasFlutterRasterTime(
                        ViewEvent.FlutterBuildTime(
                            min = flutterRasterTimeStats.min,
                            max = flutterRasterTimeStats.max,
                            average = flutterRasterTimeStats.average
                        )
                    )
                    hasJsRefreshRate(
                        ViewEvent.FlutterBuildTime(
                            min = TimeUnit.SECONDS.toNanos(1) / jsFrameTimeStats.max,
                            max = TimeUnit.SECONDS.toNanos(1) / jsFrameTimeStats.min,
                            average = TimeUnit.SECONDS.toNanos(1) / jsFrameTimeStats.average
                        )
                    )
                }
        }
        verifyNoMoreInteractions(mockWriter)
    }

    // endregion

    // region External Refresh Rate

    @Test
    fun `M send update W handleEvent(UpdateExternalRefreshRate+StopView) { single value }`(
        forge: Forge
    ) {
        // GIVEN
        val frameTimeSeconds = forge.aDouble(min = 0.001, max = 0.05) // 1ms to 50ms
        val expectedRefreshRate = 1.0 / frameTimeSeconds

        // WHEN
        val result = testedScope.handleEvent(
            RumRawEvent.UpdateExternalRefreshRate(frameTimeSeconds, eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )
        testedScope.handleEvent(
            RumRawEvent.StopView(testedScope.key, emptyMap(), eventTime = laterEventTime()),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // THEN
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .hasRefreshRateMetric(expectedRefreshRate, expectedRefreshRate)
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M send update W handleEvent(UpdateExternalRefreshRate+StopView) { multiple values }`(
        forge: Forge
    ) {
        // GIVEN
        val frameTimesSeconds = forge.aList(size = 5) {
            aDouble(min = 0.008, max = 0.02) // ~50-125 FPS range
        }

        var sum = 0.0
        var min = Double.MAX_VALUE
        var max = -Double.MAX_VALUE
        val refreshRates = mutableListOf<Double>()

        // WHEN
        var result: RumScope? = null
        frameTimesSeconds.forEach { frameTime ->
            val refreshRate = 1.0 / frameTime
            refreshRates.add(refreshRate)
            sum += refreshRate
            min = min(min, refreshRate)
            max = max(max, refreshRate)

            result = testedScope.handleEvent(
                RumRawEvent.UpdateExternalRefreshRate(frameTime, eventTime = fakeEventTime),
                fakeDatadogContext,
                mockEventWriteScope,
                mockWriter
            )
        }

        testedScope.handleEvent(
            RumRawEvent.StopView(testedScope.key, emptyMap(), eventTime = laterEventTime()),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // THEN
        val expectedAverage = sum / refreshRates.size
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .hasRefreshRateMetric(expectedAverage, min)
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M ignore invalid frame time W handleEvent(UpdateExternalRefreshRate+StopView) { zero frame time }`() {
        // WHEN
        val result = testedScope.handleEvent(
            RumRawEvent.UpdateExternalRefreshRate(0.0, eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )
        testedScope.handleEvent(
            RumRawEvent.StopView(testedScope.key, emptyMap(), eventTime = laterEventTime()),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // THEN
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .hasRefreshRateMetric(null, null)
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M prioritize external data W handleEvent(UpdateExternalRefreshRate+VitalUpdate+StopView)`(
        forge: Forge
    ) {
        // GIVEN
        val externalFrameTime = forge.aDouble(min = 0.0004, max = 100.0)
        val expectedExternalRefreshRate = 1.0 / externalFrameTime

        val internalRefreshRate = forge.aDouble(min = 0.1, max = 240.0)
        val listenerCaptor = argumentCaptor<VitalListener> {
            verify(mockFrameRateVitalMonitor).register(capture())
        }
        val vitalListener = listenerCaptor.firstValue

        // WHEN
        val result = testedScope.handleEvent(
            RumRawEvent.UpdateExternalRefreshRate(externalFrameTime, eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // AND
        vitalListener.onVitalUpdate(VitalInfo(1, internalRefreshRate, internalRefreshRate, internalRefreshRate))

        testedScope.handleEvent(
            RumRawEvent.StopView(testedScope.key, emptyMap(), eventTime = laterEventTime()),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // THEN
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .hasRefreshRateMetric(expectedExternalRefreshRate, expectedExternalRefreshRate)
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M fallback to internal data W no external data provided`(
        forge: Forge
    ) {
        // GIVEN
        val internalRefreshRate = forge.aDouble(min = 1.0, max = 240.0)
        val listenerCaptor = argumentCaptor<VitalListener> {
            verify(mockFrameRateVitalMonitor).register(capture())
        }
        val vitalListener = listenerCaptor.firstValue

        // WHEN
        vitalListener.onVitalUpdate(VitalInfo(1, internalRefreshRate, internalRefreshRate, internalRefreshRate))

        val result = testedScope.handleEvent(
            RumRawEvent.StopView(testedScope.key, emptyMap(), eventTime = laterEventTime()),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // THEN
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .hasRefreshRateMetric(internalRefreshRate, internalRefreshRate)
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isSameAs(null)
    }

    @Test
    fun `M not update external refresh rate W view is stopped`(
        forge: Forge
    ) {
        // GIVEN
        testedScope.handleEvent(
            RumRawEvent.StopView(fakeKey, emptyMap(), eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )
        val frameTimeSeconds = forge.aDouble(min = 0.08, max = 0.8)

        // WHEN
        val result = testedScope.handleEvent(
            RumRawEvent.UpdateExternalRefreshRate(frameTimeSeconds, eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // THEN
        // Should not process external refresh rate updates after view is stopped
        assertThat(result).isNull() // View scope should be completed
    }

    @Test
    fun `M accumulate external refresh rate samples correctly W multiple updates`() {
        // GIVEN
        val frameTime1 = 1.0 / 60.0 // 60 FPS
        val frameTime2 = 1.0 / 30.0 // 30 FPS
        val frameTime3 = 1.0 / 90.0 // 90 FPS

        val refreshRate1 = 1.0 / frameTime1
        val refreshRate2 = 1.0 / frameTime2
        val refreshRate3 = 1.0 / frameTime3

        val expectedAverage = (refreshRate1 + refreshRate2 + refreshRate3) / 3.0
        val expectedMin = min(refreshRate2, min(refreshRate1, refreshRate3))

        // WHEN
        testedScope.handleEvent(
            RumRawEvent.UpdateExternalRefreshRate(frameTime1, eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )
        testedScope.handleEvent(
            RumRawEvent.UpdateExternalRefreshRate(frameTime2, eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )
        val result = testedScope.handleEvent(
            RumRawEvent.UpdateExternalRefreshRate(frameTime3, eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        testedScope.handleEvent(
            RumRawEvent.StopView(testedScope.key, emptyMap(), eventTime = laterEventTime()),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // THEN
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .hasRefreshRateMetric(expectedAverage, expectedMin)
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
    }

    // endregion

    // region Internal attributes

    @Test
    fun `M send View update with fbc metric W handleEvent(SetInternalViewAttribute+StopView)`(
        forge: Forge
    ) {
        // GIVEN
        val fbc = forge.aPositiveLong()

        // WHEN
        val result = testedScope.handleEvent(
            RumRawEvent.SetInternalViewAttribute(
                key = RumAttributes.FLUTTER_FIRST_BUILD_COMPLETE,
                value = fbc,
                eventTime = fakeEventTime
            ),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )
        testedScope.handleEvent(
            RumRawEvent.StopView(testedScope.key, emptyMap(), eventTime = laterEventTime()),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // THEN
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .hasFBCTime(fbc)
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
    }

    @Test
    fun `M send View update with custom inv metric W handleEvent(inv disabled+SetInternalViewAttribute+StopView)`(
        forge: Forge
    ) {
        // GIVEN
        whenever(mockInteractionToNextViewMetricResolver.resolveMetric(any())) doReturn null
        whenever(mockInteractionToNextViewMetricResolver.getState(any())) doReturn ViewInitializationMetricsState(
            null,
            ViewInitializationMetricsConfig.DISABLED,
            NoValueReason.InteractionToNextView.DISABLED
        )
        val customInv = forge.aPositiveLong()

        // WHEN
        val result = testedScope.handleEvent(
            RumRawEvent.SetInternalViewAttribute(
                key = RumAttributes.CUSTOM_INV_VALUE,
                value = customInv,
                eventTime = fakeEventTime
            ),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )
        testedScope.handleEvent(
            RumRawEvent.StopView(testedScope.key, emptyMap(), eventTime = laterEventTime()),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // THEN
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .hasInteractionToNextViewTime(customInv)
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isSameAs(testedScope)
    }

    // endregion

    // region Feature Flags

    @Test
    fun `M send event W handleEvent(AddFeatureFlagEvaluation) on active view`(
        @StringForgery flagName: String,
        @StringForgery flagValue: String
    ) {
        // WHEN
        testedScope.handleEvent(
            RumRawEvent.AddFeatureFlagEvaluation(
                name = flagName,
                value = flagValue,
                eventTime = fakeEventTime
            ),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // THEN
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue).hasFeatureFlag(flagName, flagValue)
        }
    }

    @Test
    fun `M send event only once W handleEvent(AddFeatureFlagEvaluation) on active view {same value}`(
        @StringForgery flagName: String,
        @StringForgery flagValue: String
    ) {
        // WHEN
        testedScope.handleEvent(
            RumRawEvent.AddFeatureFlagEvaluation(
                name = flagName,
                value = flagValue,
                eventTime = fakeEventTime
            ),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )
        testedScope.handleEvent(
            RumRawEvent.AddFeatureFlagEvaluation(
                name = flagName,
                value = flagValue,
                eventTime = fakeEventTime
            ),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // THEN
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue).hasFeatureFlag(flagName, flagValue)
        }
    }

    @Test
    fun `M not add feature flag W handleEvent(AddFeatureFlagEvaluation) on stopped view`(
        @StringForgery flagName: String,
        @StringForgery flagValue: String
    ) {
        // GIVEN
        testedScope.stopped = true

        // WHEN
        testedScope.handleEvent(
            RumRawEvent.AddFeatureFlagEvaluation(
                name = flagName,
                value = flagValue,
                eventTime = fakeEventTime
            ),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // THEN
        assertThat(testedScope.featureFlags).isEmpty()
        verifyNoInteractions(mockWriter)
    }

    @Test
    fun `M modify flag W handleEvent(AddFeatureFlagEvaluation) on active view { existing feature flag }`(
        @StringForgery flagName: String,
        @BoolForgery oldFlagValue: Boolean,
        @StringForgery flagValue: String
    ) {
        // GIVEN
        testedScope.handleEvent(
            RumRawEvent.AddFeatureFlagEvaluation(
                name = flagName,
                value = oldFlagValue,
                eventTime = fakeEventTime
            ),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // WHEN
        testedScope.handleEvent(
            RumRawEvent.AddFeatureFlagEvaluation(
                name = flagName,
                value = flagValue,
                eventTime = fakeEventTime
            ),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // THEN
        argumentCaptor<ViewEvent> {
            verify(mockWriter, times(2)).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue).hasFeatureFlag(flagName, flagValue)
        }
    }

    @Test
    fun `M send flags on ErrorEvent W handleEvent(AddError) on active view { existing feature flags }`(
        forge: Forge,
        @StringForgery flagName: String,
        @StringForgery flagValue: String
    ) {
        // GIVEN
        testedScope.handleEvent(
            RumRawEvent.AddFeatureFlagEvaluation(
                name = flagName,
                value = flagValue,
                eventTime = fakeEventTime
            ),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // WHEN
        testedScope.handleEvent(
            RumRawEvent.AddError(
                forge.anAlphabeticalString(),
                forge.aValueFrom(RumErrorSource::class.java),
                throwable = null,
                stacktrace = null,
                isFatal = false,
                eventTime = fakeEventTime,
                threads = emptyList(),
                attributes = emptyMap()
            ),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // THEN
        argumentCaptor<Any> {
            verify(mockWriter, times(2)).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue as ErrorEvent)
                .hasErrorId()
                .hasFeatureFlag(flagName, flagValue)
        }
    }

    // endregion

    // region Feature Flags Batch

    @Test
    fun `M send event W handleEvent(AddFeatureFlagEvaluations) on active view`(
        @StringForgery flagName1: String,
        @StringForgery flagName2: String,
        @StringForgery flagName3: String,
        @StringForgery flagValue1: String,
        @StringForgery flagValue2: String,
        @StringForgery flagValue3: String
    ) {
        // WHEN
        testedScope.handleEvent(
            RumRawEvent.AddFeatureFlagEvaluations(
                mapOf(flagName1 to flagValue1, flagName2 to flagValue2, flagName3 to flagValue3),
                eventTime = fakeEventTime
            ),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // THEN
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue).hasFeatureFlag(flagName1, flagValue1)
            assertThat(lastValue).hasFeatureFlag(flagName2, flagValue2)
            assertThat(lastValue).hasFeatureFlag(flagName3, flagValue3)
        }
    }

    @Test
    fun `M send event only once W handleEvent(AddFeatureFlagEvaluations) on active view {same values}`(
        @StringForgery flagName1: String,
        @StringForgery flagName2: String,
        @StringForgery flagName3: String,
        @StringForgery flagValue1: String,
        @StringForgery flagValue2: String,
        @StringForgery flagValue3: String
    ) {
        // WHEN
        testedScope.handleEvent(
            RumRawEvent.AddFeatureFlagEvaluations(
                mapOf(flagName1 to flagValue1, flagName2 to flagValue2, flagName3 to flagValue3),
                eventTime = fakeEventTime
            ),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )
        testedScope.handleEvent(
            RumRawEvent.AddFeatureFlagEvaluations(
                mapOf(flagName1 to flagValue1, flagName2 to flagValue2, flagName3 to flagValue3),
                eventTime = fakeEventTime
            ),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // THEN
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue).hasFeatureFlag(flagName1, flagValue1)
            assertThat(lastValue).hasFeatureFlag(flagName2, flagValue2)
            assertThat(lastValue).hasFeatureFlag(flagName3, flagValue3)
        }
    }

    @Test
    fun `M not add feature flag W handleEvent(AddFeatureFlagEvaluations) on stopped view`(
        @StringForgery flagName: String,
        @StringForgery flagValue: String
    ) {
        // GIVEN
        testedScope.stopped = true

        // WHEN
        testedScope.handleEvent(
            RumRawEvent.AddFeatureFlagEvaluations(mapOf(flagName to flagValue), eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // THEN
        assertThat(testedScope.featureFlags).isEmpty()
        verifyNoInteractions(mockWriter)
    }

    @Test
    fun `M modify flag W handleEvent(AddFeatureFlagEvaluations) on active view { existing feature flag }`(
        @StringForgery flagName1: String,
        @StringForgery flagName2: String,
        @StringForgery flagName3: String,
        @StringForgery oldFlagValue1: String,
        @StringForgery oldFlagValue2: String,
        @StringForgery oldFlagValue3: String,
        @StringForgery flagValue1: String,
        @StringForgery flagValue2: String,
        @StringForgery flagValue3: String
    ) {
        // GIVEN
        testedScope.handleEvent(
            RumRawEvent.AddFeatureFlagEvaluations(
                mapOf(flagName1 to oldFlagValue1, flagName2 to oldFlagValue2, flagName3 to oldFlagValue3),
                eventTime = fakeEventTime
            ),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // WHEN
        testedScope.handleEvent(
            RumRawEvent.AddFeatureFlagEvaluations(
                mapOf(flagName1 to flagValue1, flagName2 to flagValue2, flagName3 to flagValue3),
                eventTime = fakeEventTime
            ),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // THEN
        argumentCaptor<ViewEvent> {
            verify(mockWriter, times(2)).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue).hasFeatureFlag(flagName1, flagValue1)
            assertThat(lastValue).hasFeatureFlag(flagName2, flagValue2)
            assertThat(lastValue).hasFeatureFlag(flagName3, flagValue3)
        }
    }

    @Test
    fun `M send flags on ErrorEvent W handleEvent(AddError) on active view { existing feature flags set }`(
        forge: Forge,
        @StringForgery flagName1: String,
        @StringForgery flagName2: String,
        @StringForgery flagName3: String,
        @StringForgery flagValue1: String,
        @StringForgery flagValue2: String,
        @StringForgery flagValue3: String
    ) {
        // GIVEN
        testedScope.handleEvent(
            RumRawEvent.AddFeatureFlagEvaluations(
                mapOf(flagName1 to flagValue1, flagName2 to flagValue2, flagName3 to flagValue3),
                eventTime = fakeEventTime
            ),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // WHEN
        testedScope.handleEvent(
            RumRawEvent.AddError(
                forge.anAlphabeticalString(),
                forge.aValueFrom(RumErrorSource::class.java),
                throwable = null,
                stacktrace = null,
                isFatal = false,
                eventTime = fakeEventTime,
                threads = emptyList(),
                attributes = emptyMap()
            ),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // THEN
        argumentCaptor<Any> {
            verify(mockWriter, times(2)).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue as ErrorEvent)
                .hasErrorId()
                .hasFeatureFlag(flagName1, flagValue1)
                .hasFeatureFlag(flagName2, flagValue2)
                .hasFeatureFlag(flagName3, flagValue3)
        }
    }

    // endregion

    // region Stopping Sessions

    @Test
    fun `M set view to inactive and send update W handleEvent { StopSession }`() {
        // Given
        whenever(mockParentScope.getRumContext())
            .doReturn(fakeParentContext.copy(isSessionActive = false))

        // When
        testedScope.handleEvent(
            RumRawEvent.StopSession(eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        assertThat(testedScope.isActive()).isFalse()

        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue).hasSessionActive(false)
        }
    }

    // endregion

    // region write notification

    @Test
    fun `M notify about success W handleEvent(AddError+non-fatal) { write succeeded }`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @Forgery throwable: Throwable,
        @StringForgery stacktrace: String,
        forge: Forge
    ) {
        // Given
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable,
            stacktrace,
            isFatal = false,
            eventTime = fakeEventTime,
            threads = emptyList(),
            attributes = attributes
        )

        // When
        testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verify(rumMonitorConfiguration.mockInstance as AdvancedRumMonitor)
            .eventSent(testedScope.viewId, StorageEvent.Error())
    }

    @Test
    fun `M notify about error W handleEvent(AddError+non-fatal) { write failed }`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @Forgery throwable: Throwable,
        @StringForgery stacktrace: String,
        forge: Forge
    ) {
        // Given
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable,
            stacktrace,
            isFatal = false,
            eventTime = fakeEventTime,
            threads = emptyList(),
            attributes = attributes
        )
        whenever(mockWriter.write(eq(mockEventBatchWriter), isA<ErrorEvent>(), eq(EventType.DEFAULT))) doReturn false

        // When
        testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verify(rumMonitorConfiguration.mockInstance as AdvancedRumMonitor)
            .eventDropped(testedScope.viewId, StorageEvent.Error())
    }

    @Test
    fun `M notify about error W handleEvent(AddError+non-fatal) { write throws }`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @Forgery throwable: Throwable,
        @StringForgery stacktrace: String,
        forge: Forge
    ) {
        // Given
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable,
            stacktrace,
            isFatal = false,
            eventTime = fakeEventTime,
            threads = emptyList(),
            attributes = attributes
        )
        whenever(
            mockWriter.write(eq(mockEventBatchWriter), isA<ErrorEvent>(), eq(EventType.DEFAULT))
        ) doThrow forge.anException()

        // When
        testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verify(rumMonitorConfiguration.mockInstance as AdvancedRumMonitor)
            .eventDropped(testedScope.viewId, StorageEvent.Error())
    }

    @Test
    fun `M not notify about success W handleEvent(AddError+fatal) { write succeeded }`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @Forgery throwable: Throwable,
        @StringForgery stacktrace: String,
        forge: Forge
    ) {
        // Given
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable,
            stacktrace,
            isFatal = true,
            eventTime = fakeEventTime,
            threads = emptyList(),
            attributes = attributes
        )

        // When
        testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verify(rumMonitorConfiguration.mockInstance as AdvancedRumMonitor, never())
            .eventSent(testedScope.viewId, StorageEvent.Error())
    }

    @Test
    fun `M not notify about error W handleEvent(AddError+fatal) { write failed }`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @Forgery throwable: Throwable,
        @StringForgery stacktrace: String,
        forge: Forge
    ) {
        // Given
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable,
            stacktrace,
            isFatal = true,
            eventTime = fakeEventTime,
            threads = emptyList(),
            attributes = attributes
        )
        whenever(mockWriter.write(eq(mockEventBatchWriter), isA<ErrorEvent>(), eq(EventType.CRASH))) doReturn false

        // When
        testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verify(rumMonitorConfiguration.mockInstance as AdvancedRumMonitor, never())
            .eventDropped(testedScope.viewId, StorageEvent.Error())
    }

    @Test
    fun `M not notify about error W handleEvent(AddError+fatal) { write throws }`(
        @StringForgery message: String,
        @Forgery source: RumErrorSource,
        @Forgery throwable: Throwable,
        @StringForgery stacktrace: String,
        forge: Forge
    ) {
        // Given
        testedScope.activeActionScope = mockActionScope
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        fakeEvent = RumRawEvent.AddError(
            message,
            source,
            throwable,
            stacktrace,
            isFatal = true,
            eventTime = fakeEventTime,
            threads = emptyList(),
            attributes = attributes
        )
        whenever(
            mockWriter.write(eq(mockEventBatchWriter), isA<ErrorEvent>(), eq(EventType.CRASH))
        ) doThrow forge.anException()

        // When
        testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verify(rumMonitorConfiguration.mockInstance as AdvancedRumMonitor, never())
            .eventDropped(testedScope.viewId, StorageEvent.Error())
    }

    @Test
    fun `M notify about success W handleEvent(AddLongTask) { write succeeded }`(
        @LongForgery(250_000_000L, 700_000_000L) durationNs: Long,
        @StringForgery target: String
    ) {
        // Given
        testedScope.activeActionScope = mockActionScope
        fakeEvent = RumRawEvent.AddLongTask(durationNs, target, eventTime = fakeEventTime)

        // When
        testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verify(rumMonitorConfiguration.mockInstance as AdvancedRumMonitor)
            .eventSent(testedScope.viewId, StorageEvent.LongTask)
    }

    @Test
    fun `M notify about error W handleEvent(AddLongTask) { write failed }`(
        @LongForgery(250_000_000L, 700_000_000L) durationNs: Long,
        @StringForgery target: String
    ) {
        // Given
        testedScope.activeActionScope = mockActionScope
        fakeEvent = RumRawEvent.AddLongTask(durationNs, target, eventTime = fakeEventTime)
        whenever(mockWriter.write(eq(mockEventBatchWriter), isA<LongTaskEvent>(), eq(EventType.DEFAULT))) doReturn false

        // When
        testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verify(rumMonitorConfiguration.mockInstance as AdvancedRumMonitor)
            .eventDropped(testedScope.viewId, StorageEvent.LongTask)
    }

    @Test
    fun `M notify about error W handleEvent(AddLongTask) { write throws }`(
        @LongForgery(250_000_000L, 700_000_000L) durationNs: Long,
        @StringForgery target: String,
        forge: Forge
    ) {
        // Given
        testedScope.activeActionScope = mockActionScope
        fakeEvent = RumRawEvent.AddLongTask(durationNs, target, eventTime = fakeEventTime)
        whenever(
            mockWriter.write(eq(mockEventBatchWriter), isA<LongTaskEvent>(), eq(EventType.DEFAULT))
        ) doThrow forge.anException()

        // When
        testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verify(rumMonitorConfiguration.mockInstance as AdvancedRumMonitor)
            .eventDropped(testedScope.viewId, StorageEvent.LongTask)
    }

    @Test
    fun `M notify about success W handleEvent(AddLongTask, is frozen frame) { write succeeded }`(
        @LongForgery(700_000_000L, 10_000_000_000L) durationNs: Long,
        @StringForgery target: String
    ) {
        // Given
        testedScope.activeActionScope = mockActionScope
        fakeEvent = RumRawEvent.AddLongTask(durationNs, target, eventTime = fakeEventTime)

        // When
        testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verify(rumMonitorConfiguration.mockInstance as AdvancedRumMonitor)
            .eventSent(testedScope.viewId, StorageEvent.FrozenFrame)
    }

    @Test
    fun `M notify about error W handleEvent(AddLongTask, is frozen frame) { write failed }`(
        @LongForgery(700_000_000L, 10_000_000_000L) durationNs: Long,
        @StringForgery target: String
    ) {
        // Given
        testedScope.activeActionScope = mockActionScope
        fakeEvent = RumRawEvent.AddLongTask(durationNs, target, eventTime = fakeEventTime)
        whenever(mockWriter.write(eq(mockEventBatchWriter), isA<LongTaskEvent>(), eq(EventType.DEFAULT))) doReturn false

        // When
        testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verify(rumMonitorConfiguration.mockInstance as AdvancedRumMonitor)
            .eventDropped(testedScope.viewId, StorageEvent.FrozenFrame)
    }

    @Test
    fun `M notify about error W handleEvent(AddLongTask, is frozen frame) { write throws }`(
        @LongForgery(700_000_000L, 10_000_000_000L) durationNs: Long,
        @StringForgery target: String,
        forge: Forge
    ) {
        // Given
        testedScope.activeActionScope = mockActionScope
        fakeEvent = RumRawEvent.AddLongTask(durationNs, target, eventTime = fakeEventTime)
        whenever(
            mockWriter.write(eq(mockEventBatchWriter), isA<LongTaskEvent>(), eq(EventType.DEFAULT))
        ) doThrow forge.anException()

        // When
        testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verify(rumMonitorConfiguration.mockInstance as AdvancedRumMonitor)
            .eventDropped(testedScope.viewId, StorageEvent.FrozenFrame)
    }

    // endregion

    // region Misc

    @Test
    fun `M not send 1ns duration telemetry W handleEvent { background fatal }`(
        forge: Forge
    ) {
        val fakeKey = forge.getForgery<RumScopeKey>()
        val fakeRumEvent = forge.addErrorEvent().copy(
            isFatal = true
        )

        // Given

        testedScope = newRumViewScope(
            key = fakeKey,
            eventTime = fakeRumEvent.eventTime,
            type = RumViewType.BACKGROUND
        )

        // When
        testedScope.handleEvent(
            fakeRumEvent,
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then - verify that we don't send any telemetry because of the view duration.
        verify(mockInternalLogger, never()).log(
            eq(InternalLogger.Level.WARN),
            eq(
                listOf(
                    InternalLogger.Target.USER,
                    InternalLogger.Target.TELEMETRY
                )
            ),
            any(),
            isNull(),
            any(),
            isNull()
        )
    }

    @ParameterizedTest
    @MethodSource("brokenTimeRawEventData")
    fun `M update the duration to 1ns W handleEvent { computed duration equal to 0 }`(
        rawEventData: RumRawEventData
    ) {
        // Given
        testedScope = newRumViewScope(
            key = rawEventData.viewKey,
            eventTime = rawEventData.event.eventTime
        )

        // When
        testedScope.handleEvent(rawEventData.event, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(firstValue).hasDuration(1)
        }
        if (rawEventData.event !is RumRawEvent.StartView) {
            mockInternalLogger.verifyLog(
                InternalLogger.Level.WARN,
                listOf(InternalLogger.Target.USER, InternalLogger.Target.TELEMETRY),
                RumViewScope.ZERO_DURATION_WARNING_MESSAGE.format(Locale.US, testedScope.key.name),
                additionalProperties = mapOf(
                    "view.name" to rawEventData.viewKey.name
                )
            )
        }
    }

    @ParameterizedTest
    @MethodSource("brokenTimeRawEventData")
    fun `M update the duration to 1ns W handleEvent { computed duration less than 0 }`(
        rawEventData: RumRawEventData
    ) {
        // Given
        testedScope = newRumViewScope(key = rawEventData.viewKey)

        // When
        testedScope.handleEvent(rawEventData.event, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(firstValue).hasDuration(1)
        }
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            listOf(InternalLogger.Target.USER, InternalLogger.Target.TELEMETRY),
            RumViewScope.NEGATIVE_DURATION_WARNING_MESSAGE.format(Locale.US, testedScope.key.name),
            additionalProperties = mapOf(
                "view.start_ns" to fakeEventTime.nanoTime,
                "view.end_ns" to rawEventData.event.eventTime.nanoTime,
                "view.name" to rawEventData.viewKey.name
            )
        )
    }

    @Test
    fun `M not update the duration W handleEvent { after view stop }`(
        @LongForgery(10L, 10_000_000_000L) durationNs: Long,
        @LongForgery(10L, 10_000_000_000L) additionalDurationNs: Long,
        forge: Forge
    ) {
        // Given
        testedScope = newRumViewScope()
        testedScope.pendingErrorCount = 1
        testedScope.pendingActionCount = 1
        testedScope.pendingResourceCount = 1
        testedScope.pendingLongTaskCount = 1
        val stopEvent = RumRawEvent.StopView(fakeKey, emptyMap(), fakeEventTime + durationNs)
        val otherEvent = forge.eventSent(testedScope.viewId, fakeEventTime + (durationNs + additionalDurationNs))

        // When
        testedScope.handleEvent(stopEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)
        testedScope.handleEvent(otherEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter, times(2)).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue).hasDuration(durationNs)
        }
    }

    // endregion

    // region Slow frames

    @Test
    fun `M call onViewCreated on slowFramesListener W init`() {
        verify(mockSlowFramesListener).onViewCreated(testedScope.viewId, fakeEventTime.nanoTime)
    }

    @Test
    fun `M call onAddLongTask of slowFramesListener W handleEvent(AddLongTask)`(
        @LongForgery(0L, 700_000_000L) durationNs: Long,
        @StringForgery target: String
    ) {
        // Given
        fakeEvent = RumRawEvent.AddLongTask(durationNs, target, eventTime = fakeEventTime)

        // When
        testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verify(mockSlowFramesListener).onAddLongTask(durationNs)
    }

    @Test
    fun `M call resolveReport(viewId, true) of slowFramesListener W handleEvent(StopView)`(
        forge: Forge
    ) {
        // Given
        fakeEvent = RumRawEvent.StopView(
            key = testedScope.key,
            attributes = forge.exhaustiveAttributes(),
            eventTime = Time(
                timestamp = fakeEventTime.timestamp,
                nanoTime = fakeEventTime.nanoTime + fakeViewDurationNs
            )
        )

        // When
        testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verify(mockSlowFramesListener).resolveReport(testedScope.viewId, true, fakeViewDurationNs)
    }

    @Test
    fun `M call resolveReport(viewId, true) of slowFramesListener W handleEvent(StartView)`(
        forge: Forge
    ) {
        // When
        testedScope.handleEvent(
            forge.startViewEvent(
                eventTime = Time(
                    timestamp = fakeEventTime.timestamp,
                    nanoTime =
                        fakeEventTime.nanoTime + fakeViewDurationNs
                )
            ),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        verify(mockSlowFramesListener).resolveReport(testedScope.viewId, true, fakeViewDurationNs)
    }

    @Test
    fun `M call resolveReport(viewId, true, Long) of slowFramesListener W handleEvent(StopSession)`() {
        // When
        testedScope.handleEvent(
            RumRawEvent.StopSession(
                eventTime = Time(
                    timestamp = fakeEventTime.timestamp,
                    nanoTime =
                        fakeEventTime.nanoTime + fakeViewDurationNs
                )
            ),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        verify(mockSlowFramesListener).resolveReport(testedScope.viewId, true, fakeViewDurationNs)
    }

    @Test
    fun `M call resolveReport(viewId, false) of slowFramesListener W handleEvent()`(forge: Forge) {
        // Given
        val nonTerminalViewUpdateEvents = listOf(
            forge.getForgery<RumRawEvent.AddCustomTiming>(),
            forge.getForgery<RumRawEvent.AddFeatureFlagEvaluation>(),
            forge.getForgery<RumRawEvent.AddFeatureFlagEvaluations>(),
            forge.getForgery<RumRawEvent.AddError>().copy(isFatal = true),
            forge.getForgery<RumRawEvent.ActionSent>().copy(viewId = testedScope.viewId),
            forge.getForgery<RumRawEvent.ErrorSent>().copy(viewId = testedScope.viewId),
            forge.getForgery<RumRawEvent.ResourceSent>().copy(viewId = testedScope.viewId),
            forge.getForgery<RumRawEvent.LongTaskSent>().copy(viewId = testedScope.viewId)
        )
        val event = forge.anElementFrom(nonTerminalViewUpdateEvents)

        // When
        testedScope.handleEvent(event, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verify(mockSlowFramesListener).resolveReport(eq(testedScope.viewId), eq(false), any())
    }

    // endregion

    @Test
    fun `M produce event safe for serialization W handleEvent()`(
        forge: Forge
    ) {
        // Given
        val writeWorker = Executors.newCachedThreadPool()
        val tasks = mutableListOf<Future<*>>()
        whenever(mockEventWriteScope.invoke(any())) doAnswer {
            val callback = it.getArgument<(EventBatchWriter) -> Unit>(0)
            tasks += writeWorker.submit {
                callback.invoke(mockEventBatchWriter)
            }
        }
        whenever(mockWriter.write(eq(mockEventBatchWriter), any(), eq(EventType.DEFAULT))) doAnswer {
            when (val event = it.getArgument<Any>(1)) {
                is ViewEvent -> assertDoesNotThrow { event.toJson() }
                is ErrorEvent -> assertDoesNotThrow { event.toJson() }
                is ActionEvent -> assertDoesNotThrow { event.toJson() }
                is LongTaskEvent -> assertDoesNotThrow { event.toJson() }
                // error is on purpose here, because under the hood all the Exceptions are caught
                else -> throw Error("unsupported event type ${event::class}")
            }
            true
        }
        whenever(rumMonitorConfiguration.mockInstance.getAttributes()) doReturn forge.exhaustiveAttributes()

        testedScope = newRumViewScope()

        // When
        repeat(1000) {
            testedScope.handleEvent(
                forge.applicationStartedEvent(),
                fakeDatadogContext,
                mockEventWriteScope,
                mockWriter
            )
            testedScope.handleEvent(
                forge.anyRumEvent(
                    excluding = listOf(
                        RumRawEvent.StartView::class,
                        RumRawEvent.StopView::class,
                        RumRawEvent.StartAction::class,
                        RumRawEvent.StopAction::class,
                        RumRawEvent.StartResource::class,
                        RumRawEvent.StopResource::class,
                        RumRawEvent.StopResourceWithError::class,
                        RumRawEvent.StopResourceWithStackTrace::class
                    )
                ),
                fakeDatadogContext,
                mockEventWriteScope,
                mockWriter
            )
        }
        testedScope.handleEvent(forge.stopViewEvent(), fakeDatadogContext, mockEventWriteScope, mockWriter)

        writeWorker.shutdown()
        writeWorker.awaitTermination(5, TimeUnit.SECONDS)

        // Then
        tasks.forEach {
            // if there is any assertion error, it will be re-thrown
            it.get()
        }
    }

    // region Global Attributes

    @Test
    fun `M sendViewEnded W handleEvent(StopView)`(forge: Forge) {
        // Given
        testedScope = newRumViewScope()

        // When
        testedScope.handleEvent(forge.stopViewEvent(), fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        mockViewEndedMetricDispatcher.sendViewEnded(fakeInvState, fakeTnsState)
    }

    @Test
    fun `M sendViewEnded W handleEvent(StartView)`(forge: Forge) {
        // Given
        testedScope = newRumViewScope()

        // When
        testedScope.handleEvent(forge.startViewEvent(), fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        mockViewEndedMetricDispatcher.sendViewEnded(fakeInvState, fakeTnsState)
    }

    @Test
    fun `M sendViewEnded W handleEvent(StopSession)`() {
        // Given
        testedScope = newRumViewScope()

        // When
        testedScope.handleEvent(
            RumRawEvent.StopSession(eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        mockViewEndedMetricDispatcher.sendViewEnded(fakeInvState, fakeTnsState)
    }

    @Test
    fun `M onDurationResolved W closing scope(StopSession)`(@LongForgery(min = 1) expectedDuration: Long) {
        // Given
        val stopEvent = RumRawEvent.StopSession(
            eventTime = Time(
                timestamp = fakeEventTime.timestamp,
                nanoTime =
                    fakeEventTime.nanoTime + expectedDuration
            )
        )
        testedScope = newRumViewScope()

        // When
        testedScope.handleEvent(stopEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        mockViewEndedMetricDispatcher.onDurationResolved(expectedDuration)
    }

    @Test
    fun `M onViewLoadingTimeResolved W handleEvent(AddViewLoadingTime)`(@LongForgery(min = 1) expectedDuration: Long) {
        // Given
        val stopEvent = RumRawEvent.AddViewLoadingTime(
            overwrite = false,
            eventTime = Time(timestamp = fakeEventTime.timestamp, nanoTime = fakeEventTime.nanoTime + expectedDuration)
        )
        testedScope = newRumViewScope()

        // When
        testedScope.handleEvent(stopEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        mockViewEndedMetricDispatcher.onViewLoadingTimeResolved(expectedDuration)
    }

    @Test
    fun `M return a new RumViewScope W fromExisting()`() {
        // Given
        val expectedTime = Time(timestamp = fakeEventTime.timestamp, nanoTime = fakeEventTime.nanoTime)

        // When
        val newScope = RumViewScope.fromExisting(testedScope, expectedTime, mock())

        assertThat(newScope.key).isEqualTo(testedScope.key)
        assertThat(newScope.firstPartyHostHeaderTypeResolver).isEqualTo(testedScope.firstPartyHostHeaderTypeResolver)
        assertThat(newScope.cpuVitalMonitor).isEqualTo(testedScope.cpuVitalMonitor)
        assertThat(newScope.memoryVitalMonitor).isEqualTo(testedScope.memoryVitalMonitor)
        assertThat(newScope.frameRateVitalMonitor).isEqualTo(testedScope.frameRateVitalMonitor)
        assertThat(newScope.type).isEqualTo(testedScope.type)
        assertThat(newScope.sampleRate).isEqualTo(testedScope.sampleRate)
        assertThat(newScope.url).isEqualTo(testedScope.url)
        assertThat(newScope.viewAttributes).isEqualTo(testedScope.viewAttributes)
        assertThat(newScope.stoppedNanos).isEqualTo(expectedTime.nanoTime)
        assertThat(newScope.viewLoadingTime).isNull()
        assertThat(newScope.activeActionScope).isNull()
        assertThat(newScope.activeResourceScopes).isEmpty()
        assertThat(newScope.pendingResourceCount).isEqualTo(0)
        assertThat(newScope.pendingActionCount).isEqualTo(0)
        assertThat(newScope.pendingErrorCount).isEqualTo(0)
        assertThat(newScope.pendingLongTaskCount).isEqualTo(0)
        assertThat(newScope.pendingFrozenFrameCount).isEqualTo(0)
        assertThat(newScope.version).isEqualTo(1)
        assertThat(newScope.customTimings).isEmpty()
        assertThat(newScope.featureFlags).isEmpty()
        assertThat(newScope.stopped).isEqualTo(false)
    }

    @Test
    fun `M create fresh RumViewEventWriter W fromExisting()`() {
        // Given
        var createdWritersCount = 0
        testedScope = newRumViewScope(
            rumViewEventWriterFactory = {
                createdWritersCount++
                mock<RumViewEventWriter>()
            }
        )

        // When
        val newScope = RumViewScope.fromExisting(testedScope, fakeEventTime, mock())

        // Then
        assertThat(extractWriter(newScope)).isNotSameAs(extractWriter(testedScope))
        assertThat(createdWritersCount).isEqualTo(2)
    }

    // endregion

    // region Operations

    @Test
    fun `M do nothing if view is stopped W handleEvent { StartOperation }`(
        @StringForgery key: String,
        @StringForgery name: String,
        @LongForgery(min = 0) duration: Long,
        forge: Forge
    ) {
        // Given
        val event = RumRawEvent.StartOperation(
            name,
            attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys),
            operationKey = forge.aNullable { key },
            eventTime = fakeEventTime + duration
        )

        testedScope.stopped = true

        // When
        testedScope.handleEvent(event, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verifyNoInteractions(mockWriter)
    }

    @Test
    fun `M do nothing if view is stopped W handleEvent { StopOperation }`(
        @StringForgery key: String,
        @StringForgery name: String,
        @LongForgery(min = 0) duration: Long,
        forge: Forge
    ) {
        // Given
        val event = RumRawEvent.StopOperation(
            name,
            attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys),
            operationKey = forge.aNullable { key },
            failureReason = forge.aNullable { aValueFrom(FailureReason::class.java) },
            eventTime = fakeEventTime + duration
        )
        testedScope.stopped = true

        // When
        testedScope.handleEvent(event, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verifyNoInteractions(mockWriter)
    }

    @Test
    fun `M send view update W handleEvent { StartOperation }`(
        @StringForgery key: String,
        @StringForgery name: String,
        @LongForgery(min = 0) duration: Long,
        forge: Forge
    ) {
        // Given
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        val event = RumRawEvent.StartOperation(
            name,
            attributes = attributes,
            operationKey = forge.aNullable { key },
            eventTime = fakeEventTime + duration
        )

        // When
        testedScope.handleEvent(event, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue).apply {
                hasTimestamp(resolveExpectedTimestamp(fakeEventTime.timestamp))
                hasDuration(duration)
            }
        }
    }

    @Test
    fun `M send view update W handleEvent { StopOperation }`(
        @StringForgery key: String,
        @StringForgery name: String,
        @LongForgery(min = 0) duration: Long,
        forge: Forge
    ) {
        // Given
        val attributes = forge.exhaustiveAttributes(excludedKeys = fakeAttributes.keys)
        val event = RumRawEvent.StopOperation(
            name,
            attributes = attributes,
            operationKey = forge.aNullable { key },
            failureReason = forge.aNullable { aValueFrom(FailureReason::class.java) },
            eventTime = fakeEventTime + duration
        )

        // When
        testedScope.handleEvent(event, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue).apply {
                hasTimestamp(resolveExpectedTimestamp(fakeEventTime.timestamp))
                hasDuration(duration)
            }
        }
    }

    @Test
    fun `M send VitalEvent W handleEvent { StartOperation }`(
        @StringForgery key: String,
        @StringForgery fakeName: String,
        @LongForgery(min = 0) fakeDuration: Long,
        forge: Forge
    ) {
        // Given
        val fakeOperationKey = forge.aNullable { key }
        val (attributes, expectedAttributes) = withAttributesCheckingMergeWithViewAttributes(forge)
        val event = RumRawEvent.StartOperation(
            fakeName,
            operationKey = fakeOperationKey,
            attributes = attributes,
            eventTime = fakeEventTime + fakeDuration
        )

        // When
        testedScope.handleEvent(event, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<VitalOperationStepEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .hasDate(event.eventTime.timestamp + fakeTimeInfoAtScopeStart.serverTimeOffsetMs)
                .hasApplicationId(fakeParentContext.applicationId)
                .containsExactlyContextAttributes(expectedAttributes)
                .hasStartReason(fakeParentContext.sessionStartReason)
                .hasSampleRate(fakeSampleRate)
                .hasSessionId(fakeParentContext.sessionId)
                .hasIsMainProcess(fakeDatadogContext.processInfo.isMainProcess)
                .hasSessionTimeseries(fakeParentContext.hasTimeseries)
                .hasSessionType(
                    fakeRumSessionType?.toVital()
                        ?: VitalOperationStepEvent.VitalOperationStepEventSessionType.USER
                )
                .hasSessionReplay(fakeHasReplay)
                .hasViewId(testedScope.viewId)
                .hasName(fakeKey.name)
                .hasUrl(fakeUrl)
                .hasNoSyntheticsTest()
                .hasSource(fakeVitalSourceEvent)
                .hasAccountInfo(fakeDatadogContext.accountInfo)
                .hasUserInfo(fakeDatadogContext.userInfo)
                .hasDeviceInfo(
                    fakeDatadogContext.deviceInfo.deviceName,
                    fakeDatadogContext.deviceInfo.deviceModel,
                    fakeDatadogContext.deviceInfo.deviceBrand,
                    fakeDatadogContext.deviceInfo.deviceType.toVitalOperationStepSchemaType(),
                    fakeDatadogContext.deviceInfo.architecture
                )
                .hasOsInfo(
                    fakeDatadogContext.deviceInfo.osName,
                    fakeDatadogContext.deviceInfo.osVersion,
                    fakeDatadogContext.deviceInfo.osMajorVersion
                )
                .hasConnectivityInfo(fakeDatadogContext.networkInfo)
                .hasVersion(fakeDatadogContext.version)
                .hasBuildVersion(fakeDatadogContext.versionCode)
                .hasBuildId(fakeDatadogContext.appBuildId)
                .hasServiceName(fakeDatadogContext.service)
                .hasDDTags(DdTagsUtils.toDdTagsString(fakeDatadogContext))

            val operationsProps = lastValue.vital

            VitalOperationPropertiesAssert.assertThat(operationsProps)
                .hasVitalName(fakeName)
                .hasVitalOperationalKey(fakeOperationKey)
                .hasVitalStepType(VitalOperationStepEvent.StepType.START)
                .hasNoVitalFailureReason()
        }
    }

    @Test
    fun `M send event with synthetics info W handleEvent(VitalEvent) { StartOperation }`(
        @StringForgery fakeTestId: String,
        @StringForgery fakeResultId: String,
        forge: Forge
    ) {
        // Given
        val fakeName = forge.anAlphabeticalString()
        val fakeDuration: Long = forge.aLong(min = 0)
        val fakeOperationKey = forge.aNullable { forge.anAlphabeticalString() }
        val (attributes, expectedAttributes) = withAttributesCheckingMergeWithViewAttributes(forge)
        val event = RumRawEvent.StartOperation(
            fakeName,
            operationKey = fakeOperationKey,
            attributes = attributes,
            eventTime = fakeEventTime + fakeDuration
        )

        fakeParentContext = fakeParentContext.copy(syntheticsTestId = fakeTestId, syntheticsResultId = fakeResultId)
        whenever(mockParentScope.getRumContext()) doReturn fakeParentContext

        // When
        testedScope.handleEvent(event, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<VitalOperationStepEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .hasDate(event.eventTime.timestamp + fakeTimeInfoAtScopeStart.serverTimeOffsetMs)
                .hasApplicationId(fakeParentContext.applicationId)
                .containsExactlyContextAttributes(expectedAttributes)
                .hasStartReason(fakeParentContext.sessionStartReason)
                .hasSampleRate(fakeSampleRate)
                .hasSessionId(fakeParentContext.sessionId)
                .hasSessionType(
                    fakeRumSessionType?.toVital()
                        ?: VitalOperationStepEvent.VitalOperationStepEventSessionType.SYNTHETICS
                )
                .hasSessionReplay(fakeHasReplay)
                .hasViewId(testedScope.viewId)
                .hasName(fakeKey.name)
                .hasUrl(fakeUrl)
                .hasSyntheticsTest(fakeTestId, fakeResultId)
                .hasSource(fakeVitalSourceEvent)
                .hasAccountInfo(fakeDatadogContext.accountInfo)
                .hasUserInfo(fakeDatadogContext.userInfo)
                .hasDeviceInfo(
                    fakeDatadogContext.deviceInfo.deviceName,
                    fakeDatadogContext.deviceInfo.deviceModel,
                    fakeDatadogContext.deviceInfo.deviceBrand,
                    fakeDatadogContext.deviceInfo.deviceType.toVitalOperationStepSchemaType(),
                    fakeDatadogContext.deviceInfo.architecture
                )
                .hasOsInfo(
                    fakeDatadogContext.deviceInfo.osName,
                    fakeDatadogContext.deviceInfo.osVersion,
                    fakeDatadogContext.deviceInfo.osMajorVersion
                )
                .hasConnectivityInfo(fakeDatadogContext.networkInfo)
                .hasVersion(fakeDatadogContext.version)
                .hasBuildVersion(fakeDatadogContext.versionCode)
                .hasBuildId(fakeDatadogContext.appBuildId)
                .hasServiceName(fakeDatadogContext.service)
                .hasDDTags(DdTagsUtils.toDdTagsString(fakeDatadogContext))

            val operationsProps = lastValue.vital

            VitalOperationPropertiesAssert.assertThat(operationsProps)
                .hasVitalName(fakeName)
                .hasVitalOperationalKey(fakeOperationKey)
                .hasVitalStepType(VitalOperationStepEvent.StepType.START)
                .hasNoVitalFailureReason()
        }
    }

    @Test
    fun `M send VitalEvent W handleEvent { StopOperation, succeed }`(
        @StringForgery key: String,
        @StringForgery fakeName: String,
        @LongForgery(min = 0) fakeDuration: Long,
        forge: Forge
    ) {
        // Given
        val fakeOperationKey = forge.aNullable { key }
        val (attributes, expectedAttributes) = withAttributesCheckingMergeWithViewAttributes(forge)
        val event = RumRawEvent.StopOperation(
            fakeName,
            operationKey = fakeOperationKey,
            attributes = attributes,
            failureReason = null,
            eventTime = fakeEventTime + fakeDuration
        )

        // When
        testedScope.handleEvent(event, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<VitalOperationStepEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .hasDate(event.eventTime.timestamp + fakeTimeInfoAtScopeStart.serverTimeOffsetMs)
                .hasApplicationId(fakeParentContext.applicationId)
                .containsExactlyContextAttributes(expectedAttributes)
                .hasStartReason(fakeParentContext.sessionStartReason)
                .hasSampleRate(fakeSampleRate)
                .hasSessionId(fakeParentContext.sessionId)
                .hasSessionType(
                    fakeRumSessionType?.toVital()
                        ?: VitalOperationStepEvent.VitalOperationStepEventSessionType.USER
                )
                .hasSessionReplay(fakeHasReplay)
                .hasNoSyntheticsTest()
                .hasViewId(testedScope.viewId)
                .hasName(fakeKey.name)
                .hasUrl(fakeUrl)
                .hasSource(fakeVitalSourceEvent)
                .hasAccountInfo(fakeDatadogContext.accountInfo)
                .hasUserInfo(fakeDatadogContext.userInfo)
                .hasDeviceInfo(
                    fakeDatadogContext.deviceInfo.deviceName,
                    fakeDatadogContext.deviceInfo.deviceModel,
                    fakeDatadogContext.deviceInfo.deviceBrand,
                    fakeDatadogContext.deviceInfo.deviceType.toVitalOperationStepSchemaType(),
                    fakeDatadogContext.deviceInfo.architecture
                )
                .hasOsInfo(
                    fakeDatadogContext.deviceInfo.osName,
                    fakeDatadogContext.deviceInfo.osVersion,
                    fakeDatadogContext.deviceInfo.osMajorVersion
                )
                .hasConnectivityInfo(fakeDatadogContext.networkInfo)
                .hasVersion(fakeDatadogContext.version)
                .hasBuildVersion(fakeDatadogContext.versionCode)
                .hasBuildId(fakeDatadogContext.appBuildId)
                .hasServiceName(fakeDatadogContext.service)
                .hasDDTags(DdTagsUtils.toDdTagsString(fakeDatadogContext))

            val operationsProps = lastValue.vital

            VitalOperationPropertiesAssert.assertThat(operationsProps)
                .hasVitalName(fakeName)
                .hasVitalOperationalKey(fakeOperationKey)
                .hasVitalStepType(VitalOperationStepEvent.StepType.END)
                .hasNoVitalFailureReason()
        }
    }

    @Test
    fun `M send event with synthetics info W handleEvent(VitalEvent) { StopOperation, succeed }`(
        @StringForgery fakeTestId: String,
        @StringForgery fakeResultId: String,
        forge: Forge
    ) {
        // Given
        val fakeName = forge.anAlphabeticalString()
        val fakeDuration: Long = forge.aLong(min = 0)
        val fakeOperationKey = forge.aNullable { forge.anAlphabeticalString() }
        val (attributes, expectedAttributes) = withAttributesCheckingMergeWithViewAttributes(forge)
        val event = RumRawEvent.StopOperation(
            fakeName,
            operationKey = fakeOperationKey,
            attributes = attributes,
            failureReason = null,
            eventTime = fakeEventTime + fakeDuration
        )
        fakeParentContext = fakeParentContext.copy(syntheticsTestId = fakeTestId, syntheticsResultId = fakeResultId)
        whenever(mockParentScope.getRumContext()) doReturn fakeParentContext

        // When
        testedScope.handleEvent(event, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<VitalOperationStepEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .hasDate(event.eventTime.timestamp + fakeTimeInfoAtScopeStart.serverTimeOffsetMs)
                .hasApplicationId(fakeParentContext.applicationId)
                .containsExactlyContextAttributes(expectedAttributes)
                .hasStartReason(fakeParentContext.sessionStartReason)
                .hasSampleRate(fakeSampleRate)
                .hasSessionId(fakeParentContext.sessionId)
                .hasSessionType(
                    fakeRumSessionType?.toVital()
                        ?: VitalOperationStepEvent.VitalOperationStepEventSessionType.SYNTHETICS
                )
                .hasSessionReplay(fakeHasReplay)
                .hasViewId(testedScope.viewId)
                .hasName(fakeKey.name)
                .hasSyntheticsTest(fakeTestId, fakeResultId)
                .hasUrl(fakeUrl)
                .hasSource(fakeVitalSourceEvent)
                .hasAccountInfo(fakeDatadogContext.accountInfo)
                .hasUserInfo(fakeDatadogContext.userInfo)
                .hasDeviceInfo(
                    fakeDatadogContext.deviceInfo.deviceName,
                    fakeDatadogContext.deviceInfo.deviceModel,
                    fakeDatadogContext.deviceInfo.deviceBrand,
                    fakeDatadogContext.deviceInfo.deviceType.toVitalOperationStepSchemaType(),
                    fakeDatadogContext.deviceInfo.architecture
                )
                .hasOsInfo(
                    fakeDatadogContext.deviceInfo.osName,
                    fakeDatadogContext.deviceInfo.osVersion,
                    fakeDatadogContext.deviceInfo.osMajorVersion
                )
                .hasConnectivityInfo(fakeDatadogContext.networkInfo)
                .hasVersion(fakeDatadogContext.version)
                .hasBuildVersion(fakeDatadogContext.versionCode)
                .hasBuildId(fakeDatadogContext.appBuildId)
                .hasServiceName(fakeDatadogContext.service)
                .hasDDTags(DdTagsUtils.toDdTagsString(fakeDatadogContext))

            val operationsProps = lastValue.vital

            VitalOperationPropertiesAssert.assertThat(operationsProps)
                .hasVitalName(fakeName)
                .hasVitalOperationalKey(fakeOperationKey)
                .hasVitalStepType(VitalOperationStepEvent.StepType.END)
                .hasNoVitalFailureReason()
        }
    }

    @Test
    fun `M send VitalEvent W handleEvent { StopOperation, failed }`(
        @StringForgery key: String,
        @StringForgery fakeName: String,
        @LongForgery(min = 0) fakeDuration: Long,
        forge: Forge
    ) {
        // Given
        val fakeOperationKey = forge.aNullable { key }
        val (attributes, expectedAttributes) = withAttributesCheckingMergeWithViewAttributes(forge)
        val failureReason = forge.aValueFrom(FailureReason::class.java)
        val event = RumRawEvent.StopOperation(
            fakeName,
            operationKey = fakeOperationKey,
            attributes = attributes,
            failureReason = failureReason,
            eventTime = fakeEventTime + fakeDuration
        )

        // When
        testedScope.handleEvent(event, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<VitalOperationStepEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .hasDate(event.eventTime.timestamp + fakeTimeInfoAtScopeStart.serverTimeOffsetMs)
                .hasApplicationId(fakeParentContext.applicationId)
                .containsExactlyContextAttributes(expectedAttributes)
                .hasStartReason(fakeParentContext.sessionStartReason)
                .hasSampleRate(fakeSampleRate)
                .hasSessionId(fakeParentContext.sessionId)
                .hasSessionType(
                    fakeRumSessionType?.toVital()
                        ?: VitalOperationStepEvent.VitalOperationStepEventSessionType.USER
                )
                .hasSessionReplay(fakeHasReplay)
                .hasViewId(testedScope.viewId)
                .hasNoSyntheticsTest()
                .hasName(fakeKey.name)
                .hasUrl(fakeUrl)
                .hasSource(fakeVitalSourceEvent)
                .hasAccountInfo(fakeDatadogContext.accountInfo)
                .hasUserInfo(fakeDatadogContext.userInfo)
                .hasDeviceInfo(
                    fakeDatadogContext.deviceInfo.deviceName,
                    fakeDatadogContext.deviceInfo.deviceModel,
                    fakeDatadogContext.deviceInfo.deviceBrand,
                    fakeDatadogContext.deviceInfo.deviceType.toVitalOperationStepSchemaType(),
                    fakeDatadogContext.deviceInfo.architecture
                )
                .hasOsInfo(
                    fakeDatadogContext.deviceInfo.osName,
                    fakeDatadogContext.deviceInfo.osVersion,
                    fakeDatadogContext.deviceInfo.osMajorVersion
                )
                .hasConnectivityInfo(fakeDatadogContext.networkInfo)
                .hasVersion(fakeDatadogContext.version)
                .hasBuildVersion(fakeDatadogContext.versionCode)
                .hasBuildId(fakeDatadogContext.appBuildId)
                .hasServiceName(fakeDatadogContext.service)
                .hasDDTags(DdTagsUtils.toDdTagsString(fakeDatadogContext))

            val operationsProps = lastValue.vital

            VitalOperationPropertiesAssert.assertThat(operationsProps)
                .hasVitalName(fakeName)
                .hasVitalOperationalKey(fakeOperationKey)
                .hasVitalStepType(VitalOperationStepEvent.StepType.END)
                .hasVitalFailureReason(failureReason)
        }
    }

    @Test
    fun `M send event with synthetics info W handleEvent(VitalEvent) { StopOperation, failed }`(
        @StringForgery fakeTestId: String,
        @StringForgery fakeResultId: String,
        forge: Forge
    ) {
        // Given
        val fakeName = forge.anAlphabeticalString()
        val fakeDuration: Long = forge.aLong(min = 0)
        val fakeOperationKey = forge.aNullable { forge.anAlphabeticalString() }
        val (attributes, expectedAttributes) = withAttributesCheckingMergeWithViewAttributes(forge)
        val failureReason = forge.aValueFrom(FailureReason::class.java)
        val event = RumRawEvent.StopOperation(
            fakeName,
            operationKey = fakeOperationKey,
            attributes = attributes,
            failureReason = failureReason,
            eventTime = fakeEventTime + fakeDuration
        )

        fakeParentContext = fakeParentContext.copy(syntheticsTestId = fakeTestId, syntheticsResultId = fakeResultId)
        whenever(mockParentScope.getRumContext()) doReturn fakeParentContext

        // When
        testedScope.handleEvent(event, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<VitalOperationStepEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .hasDate(event.eventTime.timestamp + fakeTimeInfoAtScopeStart.serverTimeOffsetMs)
                .hasApplicationId(fakeParentContext.applicationId)
                .containsExactlyContextAttributes(expectedAttributes)
                .hasStartReason(fakeParentContext.sessionStartReason)
                .hasSampleRate(fakeSampleRate)
                .hasSyntheticsTest(fakeTestId, fakeResultId)
                .hasSessionId(fakeParentContext.sessionId)
                .hasSessionType(
                    fakeRumSessionType?.toVital()
                        ?: VitalOperationStepEvent.VitalOperationStepEventSessionType.SYNTHETICS
                )
                .hasSessionReplay(fakeHasReplay)
                .hasViewId(testedScope.viewId)
                .hasName(fakeKey.name)
                .hasUrl(fakeUrl)
                .hasSource(fakeVitalSourceEvent)
                .hasAccountInfo(fakeDatadogContext.accountInfo)
                .hasUserInfo(fakeDatadogContext.userInfo)
                .hasDeviceInfo(
                    fakeDatadogContext.deviceInfo.deviceName,
                    fakeDatadogContext.deviceInfo.deviceModel,
                    fakeDatadogContext.deviceInfo.deviceBrand,
                    fakeDatadogContext.deviceInfo.deviceType.toVitalOperationStepSchemaType(),
                    fakeDatadogContext.deviceInfo.architecture
                )
                .hasOsInfo(
                    fakeDatadogContext.deviceInfo.osName,
                    fakeDatadogContext.deviceInfo.osVersion,
                    fakeDatadogContext.deviceInfo.osMajorVersion
                )
                .hasConnectivityInfo(fakeDatadogContext.networkInfo)
                .hasVersion(fakeDatadogContext.version)
                .hasBuildVersion(fakeDatadogContext.versionCode)
                .hasBuildId(fakeDatadogContext.appBuildId)
                .hasServiceName(fakeDatadogContext.service)
                .hasDDTags(DdTagsUtils.toDdTagsString(fakeDatadogContext))

            val operationsProps = lastValue.vital

            VitalOperationPropertiesAssert.assertThat(operationsProps)
                .hasVitalName(fakeName)
                .hasVitalOperationalKey(fakeOperationKey)
                .hasVitalStepType(VitalOperationStepEvent.StepType.END)
                .hasVitalFailureReason(failureReason)
        }
    }

    @Test
    fun `M send RumVitalEvent OPERATION START to profiling W handleEvent { StartOperation }`(
        @StringForgery fakeName: String,
        forge: Forge
    ) {
        // Given
        val fakeOperationKey = forge.aNullable { anAlphabeticalString() }
        val event = RumRawEvent.StartOperation(
            fakeName,
            operationKey = fakeOperationKey,
            attributes = emptyMap(),
            eventTime = fakeEventTime
        )
        val expectedStartMs = resolveExpectedTimestamp(event.eventTime.timestamp)

        // When
        testedScope.handleEvent(event, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        val schemaEventCaptor = argumentCaptor<VitalOperationStepEvent>()
        verify(mockWriter).write(eq(mockEventBatchWriter), schemaEventCaptor.capture(), eq(EventType.DEFAULT))
        val capturedSchemaEvent = schemaEventCaptor.firstValue

        val profilerEventCaptor = argumentCaptor<ProfilerEvent.RumVitalEvent>()
        verify(mockProfilingFeatureScope).sendEvent(profilerEventCaptor.capture())
        val capturedProfilerEvent = profilerEventCaptor.firstValue

        assertThat(capturedProfilerEvent.id).isEqualTo(capturedSchemaEvent.vital.id)
        assertThat(capturedProfilerEvent.id).isNotEmpty()
        assertThat(capturedProfilerEvent.name).isEqualTo(fakeName)
        assertThat(capturedProfilerEvent.type).isEqualTo(ProfilerEvent.RumVitalEvent.Type.OPERATION)
        assertThat(capturedProfilerEvent.startMs).isEqualTo(expectedStartMs)
        assertThat(capturedProfilerEvent.durationNs).isEqualTo(0L)
        assertThat(capturedProfilerEvent.rumContext).isEqualTo(
            ProfilingRumContext(
                applicationId = fakeParentContext.applicationId,
                sessionId = fakeParentContext.sessionId,
                viewId = testedScope.viewId,
                viewName = fakeKey.name
            )
        )
    }

    @Test
    fun `M send RumVitalEvent OPERATION END to profiling W handleEvent { StopOperation }`(
        @StringForgery fakeName: String,
        forge: Forge
    ) {
        // Given
        val fakeOperationKey = forge.aNullable { anAlphabeticalString() }
        val event = RumRawEvent.StopOperation(
            fakeName,
            operationKey = fakeOperationKey,
            failureReason = forge.aNullable { aValueFrom(FailureReason::class.java) },
            attributes = emptyMap(),
            eventTime = fakeEventTime
        )
        val expectedStartMs = resolveExpectedTimestamp(event.eventTime.timestamp)

        // When
        testedScope.handleEvent(event, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        val schemaEventCaptor = argumentCaptor<VitalOperationStepEvent>()
        verify(mockWriter).write(eq(mockEventBatchWriter), schemaEventCaptor.capture(), eq(EventType.DEFAULT))
        val capturedSchemaEvent = schemaEventCaptor.firstValue

        val profilerEventCaptor = argumentCaptor<ProfilerEvent.RumVitalEvent>()
        verify(mockProfilingFeatureScope).sendEvent(profilerEventCaptor.capture())
        val capturedProfilerEvent = profilerEventCaptor.firstValue

        assertThat(capturedProfilerEvent.id).isEqualTo(capturedSchemaEvent.vital.id)
        assertThat(capturedProfilerEvent.id).isNotEmpty()
        assertThat(capturedProfilerEvent.name).isEqualTo(fakeName)
        assertThat(capturedProfilerEvent.type).isEqualTo(ProfilerEvent.RumVitalEvent.Type.OPERATION)
        assertThat(capturedProfilerEvent.startMs).isEqualTo(expectedStartMs)
        assertThat(capturedProfilerEvent.durationNs).isEqualTo(0L)
        assertThat(capturedProfilerEvent.rumContext).isEqualTo(
            ProfilingRumContext(
                applicationId = fakeParentContext.applicationId,
                sessionId = fakeParentContext.sessionId,
                viewId = testedScope.viewId,
                viewName = fakeKey.name
            )
        )
    }

    @Test
    fun `M not send RumVitalEvent OPERATION to profiling W handleEvent { StartOperation, write fails }`(
        @StringForgery fakeName: String,
        forge: Forge
    ) {
        // Given
        val fakeOperationKey = forge.aNullable { anAlphabeticalString() }
        val event = RumRawEvent.StartOperation(
            fakeName,
            operationKey = fakeOperationKey,
            attributes = emptyMap(),
            eventTime = fakeEventTime
        )
        // The RUM operation vital write does not succeed.
        whenever(mockWriter.write(eq(mockEventBatchWriter), any(), eq(EventType.DEFAULT))) doReturn false

        // When
        testedScope.handleEvent(event, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then — the profile must not reference an operation vital id that RUM never ingested.
        verify(mockProfilingFeatureScope, never()).sendEvent(isA<ProfilerEvent.RumVitalEvent>())
    }

    @Test
    fun `M build vital and profiling event from same context W handleEvent { StartOperation }`(
        @StringForgery fakeName: String,
        forge: Forge
    ) {
        // Given
        val fakeOperationKey = forge.aNullable { anAlphabeticalString() }
        val event = RumRawEvent.StartOperation(
            fakeName,
            operationKey = fakeOperationKey,
            attributes = emptyMap(),
            eventTime = fakeEventTime
        )

        // When
        testedScope.handleEvent(event, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then — the written vital and the profiling metadata must describe the same RUM context,
        // so profile/RUM correlation cannot drift if the session/view is renewed mid-write.
        val schemaEventCaptor = argumentCaptor<VitalOperationStepEvent>()
        verify(mockWriter).write(eq(mockEventBatchWriter), schemaEventCaptor.capture(), eq(EventType.DEFAULT))
        val writtenVital = schemaEventCaptor.firstValue

        val profilerEventCaptor = argumentCaptor<ProfilerEvent.RumVitalEvent>()
        verify(mockProfilingFeatureScope).sendEvent(profilerEventCaptor.capture())
        val profilerEvent = profilerEventCaptor.firstValue

        assertThat(profilerEvent.rumContext.applicationId).isEqualTo(writtenVital.application.id)
        assertThat(profilerEvent.rumContext.sessionId).isEqualTo(writtenVital.session.id)
        assertThat(profilerEvent.rumContext.viewId).isEqualTo(writtenVital.view.id)
        assertThat(profilerEvent.rumContext.viewName).isEqualTo(writtenVital.view.name)
    }

    @Test
    fun `M not send RumVitalEvent OPERATION to profiling W handleEvent { StartOperation, profiling feature null }`(
        @StringForgery fakeName: String
    ) {
        // Given
        whenever(rumMonitorConfiguration.mockSdkCore.getFeature(Feature.PROFILING_FEATURE_NAME)) doReturn null
        val event = RumRawEvent.StartOperation(
            fakeName,
            operationKey = null,
            attributes = emptyMap(),
            eventTime = fakeEventTime
        )

        // When
        testedScope.handleEvent(event, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verify(mockProfilingFeatureScope, never()).sendEvent(isA<ProfilerEvent.RumVitalEvent>())
    }

    @Test
    fun `M not send RumVitalEvent OPERATION to profiling W handleEvent { StopOperation, profiling feature null }`(
        @StringForgery fakeName: String,
        forge: Forge
    ) {
        // Given
        whenever(rumMonitorConfiguration.mockSdkCore.getFeature(Feature.PROFILING_FEATURE_NAME)) doReturn null
        val fakeFailureReason = forge.aNullable { aValueFrom(FailureReason::class.java) }
        val event = RumRawEvent.StopOperation(
            fakeName,
            operationKey = null,
            failureReason = fakeFailureReason,
            attributes = emptyMap(),
            eventTime = fakeEventTime
        )

        // When
        testedScope.handleEvent(event, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verify(mockProfilingFeatureScope, never()).sendEvent(isA<ProfilerEvent.RumVitalEvent>())
    }

    @Test
    fun `M not send RumVitalEvent OPERATION to profiling W handleEvent { StartOperation, writer returns false }`(
        @StringForgery fakeName: String
    ) {
        // Given — writer returns false, simulating the event mapper dropping the event
        whenever(mockWriter.write(eq(mockEventBatchWriter), isA<VitalOperationStepEvent>(), eq(EventType.DEFAULT)))
            .doReturn(false)
        val event = RumRawEvent.StartOperation(
            fakeName,
            operationKey = null,
            attributes = emptyMap(),
            eventTime = fakeEventTime
        )

        // When
        testedScope.handleEvent(event, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verify(mockProfilingFeatureScope, never()).sendEvent(isA<ProfilerEvent.RumVitalEvent>())
    }

    @Test
    fun `M not send RumVitalEvent OPERATION to profiling W handleEvent { StopOperation, writer returns false }`(
        @StringForgery fakeName: String,
        forge: Forge
    ) {
        // Given — writer returns false, simulating the event mapper dropping the event
        whenever(mockWriter.write(eq(mockEventBatchWriter), isA<VitalOperationStepEvent>(), eq(EventType.DEFAULT)))
            .doReturn(false)
        val fakeFailureReason = forge.aNullable { aValueFrom(FailureReason::class.java) }
        val event = RumRawEvent.StopOperation(
            fakeName,
            operationKey = null,
            failureReason = fakeFailureReason,
            attributes = emptyMap(),
            eventTime = fakeEventTime
        )

        // When
        testedScope.handleEvent(event, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verify(mockProfilingFeatureScope, never()).sendEvent(isA<ProfilerEvent.RumVitalEvent>())
    }
    // endregion

    // region InsightsCollector

    @Test
    fun `M call onNewView() W init()`() {
        // Then
        verify(mockInsightsCollector).onNewView(fakeKey.url)
        verifyNoMoreInteractions(mockInsightsCollector)
    }

    @Test
    fun `M call onLongTask() W AddLongTask()`(
        @LongForgery(0L, 700_000_000L) durationNs: Long,
        @StringForgery target: String
    ) {
        // Given
        fakeEvent = RumRawEvent.AddLongTask(durationNs, target, eventTime = fakeEventTime)

        // When
        testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        verify(mockInsightsCollector).onLongTask(durationNs)
    }

    @Test
    fun `M call onMemoryVital() W onVitalUpdate()`(@DoubleForgery(1024.0, 65536.0) fakeCpuTicks: Double) {
        // Given
        val listenerCaptor = argumentCaptor<VitalListener> {
            verify(mockMemoryVitalMonitor).register(capture())
        }
        val listener = listenerCaptor.firstValue

        // When
        val meanValue = fakeCpuTicks / 2
        listener.onVitalUpdate(VitalInfo(1, 0.0, fakeCpuTicks, meanValue))

        // Then
        verify(mockInsightsCollector).onMemoryVital(meanValue)
    }

    @Test
    fun `M call onCpuVital() W onVitalUpdate()`(@DoubleForgery(1024.0, 65536.0) fakeCpuTicks: Double) {
        // Given
        val listenerCaptor = argumentCaptor<VitalListener> {
            verify(mockCpuVitalMonitor).register(capture())
        }
        val listener = listenerCaptor.firstValue

        // When
        listener.onVitalUpdate(VitalInfo(1, 0.0, 0.0, 0.0))
        listener.onVitalUpdate(VitalInfo(1, 0.0, fakeCpuTicks, fakeCpuTicks / 2))

        // Then
        verify(mockInsightsCollector).onCpuVital(fakeCpuTicks)
    }
    // endregion

    // region Internal
    private fun withAttributesCheckingMergeWithViewAttributes(
        forge: Forge
    ): Pair<Map<String, Any?>, Map<String, Any?>> {
        val attributes = forgeGlobalAttributes(forge, fakeAttributes)
        val expectedAttributes = buildMap {
            putAll(fakeAttributes)
            putAll(attributes)
        }

        return attributes to expectedAttributes
    }

    private fun extractWriter(scope: RumViewScope): RumViewEventWriter {
        val field = RumViewScope::class.java.getDeclaredField("rumViewEventWriter")
        field.isAccessible = true
        @Suppress("UnsafeThirdPartyFunctionCall")
        return field.get(scope) as RumViewEventWriter
    }

    // Builds an event time that is strictly after the scope start (fakeEventTime), so that the
    // resolved view duration is positive. Used by tests that assert a non-zero view duration.
    private fun laterEventTime(offsetMs: Long = 10L) = Time(
        timestamp = fakeEventTime.timestamp + offsetMs,
        nanoTime = fakeEventTime.nanoTime + TimeUnit.MILLISECONDS.toNanos(offsetMs)
    )

    private fun forgeGlobalAttributes(
        forge: Forge,
        existingAttributes: Map<String, Any?>
    ): Map<String, Any?> {
        val existingKeys = existingAttributes.keys
        return forge.aFilteredMap(excludedKeys = existingKeys) {
            anHexadecimalString() to anAsciiString()
        }
    }

    private fun resolveExpectedTimestamp(timestamp: Long): Long {
        return timestamp + fakeTimeInfoAtScopeStart.serverTimeOffsetMs
    }

    private fun sameThreadExecutorService(): ExecutorService =
        mock<ExecutorService>().apply {
            whenever(execute(any())) doAnswer { it.getArgument<Runnable>(0).run() }
        }

    private fun mockSessionReplayContext(testedScope: RumViewScope) {
        whenever(
            mockFeaturesContextResolver.resolveViewHasReplay(
                fakeDatadogContext,
                testedScope.viewId
            )
        ).thenReturn(fakeHasReplay)
        whenever(
            mockFeaturesContextResolver.resolveViewRecordsCount(
                fakeDatadogContext,
                testedScope.viewId
            )
        ).thenReturn(fakeReplayRecordsCount)
    }

    // endregion

    private fun newRumViewScope(
        parentScope: RumScope = mockParentScope,
        sdkCore: InternalSdkCore = rumMonitorConfiguration.mockSdkCore,
        sessionEndedMetricDispatcher: SessionMetricDispatcher = mockSessionEndedMetricDispatcher,
        key: RumScopeKey = fakeKey,
        eventTime: Time = fakeEventTime,
        initialAttributes: Map<String, Any?> = fakeAttributes,
        viewChangedListener: RumViewChangedListener? = mockViewChangedListener,
        firstPartyHostHeaderTypeResolver: FirstPartyHostHeaderTypeResolver = mockResolver,
        cpuVitalMonitor: VitalMonitor = mockCpuVitalMonitor,
        memoryVitalMonitor: VitalMonitor = mockMemoryVitalMonitor,
        frameRateVitalMonitor: VitalMonitor = mockFrameRateVitalMonitor,
        featuresContextResolver: FeaturesContextResolver = mockFeaturesContextResolver,
        type: RumViewType = fakeViewType,
        trackFrustrations: Boolean = fakeTrackFrustrations,
        sampleRate: Float = fakeSampleRate,
        interactionNextViewMetricResolver: InteractionToNextViewMetricResolver =
            mockInteractionToNextViewMetricResolver,
        networkSettledMetricResolver: NetworkSettledMetricResolver = mockNetworkSettledMetricResolver,
        viewEndedMetricDispatcher: ViewMetricDispatcher = mockViewEndedMetricDispatcher,
        slowFramesMetricListener: SlowFramesListener = mockSlowFramesListener,
        rumViewEventWriterFactory: () -> RumViewEventWriter = { mockRumViewEventWriter },
        heatmapIdentifierRegistry: HeatmapIdentifierRegistry? = null
    ) = RumViewScope(
        parentScope = parentScope,
        sdkCore = sdkCore,
        sessionEndedMetricDispatcher = sessionEndedMetricDispatcher,
        key = key,
        eventTime = eventTime,
        initialAttributes = initialAttributes,
        instrumentationType = null,
        viewChangedListener = viewChangedListener,
        firstPartyHostHeaderTypeResolver = firstPartyHostHeaderTypeResolver,
        cpuVitalMonitor = cpuVitalMonitor,
        memoryVitalMonitor = memoryVitalMonitor,
        frameRateVitalMonitor = frameRateVitalMonitor,
        featuresContextResolver = featuresContextResolver,
        type = type,
        trackFrustrations = trackFrustrations,
        sampleRate = sampleRate,
        interactionToNextViewMetricResolver = interactionNextViewMetricResolver,
        networkSettledMetricResolver = networkSettledMetricResolver,
        slowFramesListener = slowFramesMetricListener,
        viewEndedMetricDispatcher = viewEndedMetricDispatcher,
        rumSessionTypeOverride = fakeRumSessionType,
        accessibilityInfoProvider = mockAccessibilityInfoProvider,
        batteryInfoProvider = mockBatteryInfoProvider,
        displayInfoProvider = mockDisplayInfoProvider,
        insightsCollector = mockInsightsCollector,
        rumViewEventWriterFactory = rumViewEventWriterFactory,
        heatmapIdentifierRegistry = heatmapIdentifierRegistry
    )

    data class RumRawEventData(val event: RumRawEvent, val viewKey: RumScopeKey)

    companion object {
        private const val MAX_DURATION_VALUE_NS = 10_000_000_000L
        val rumMonitorConfiguration = GlobalRumMonitorTestConfiguration()

        @TestConfigurationsProvider
        @JvmStatic
        fun getTestConfigurations(): List<TestConfiguration> {
            return listOf(rumMonitorConfiguration)
        }

        @JvmStatic
        fun brokenTimeRawEventData(): List<RumRawEventData> {
            val forge = Forge()
            Configurator().configure(forge)
            val fakeKey = forge.getForgery<RumScopeKey>()
            val fakeName = forge.anAlphabeticalString()
            val eventTime = Time(0, 0)
            return listOf(
                RumRawEventData(
                    RumRawEvent.AddCustomTiming(
                        name = fakeName,
                        eventTime = eventTime
                    ),
                    fakeKey
                ),
                RumRawEventData(
                    RumRawEvent.StopView(
                        key = fakeKey,
                        attributes = emptyMap(),
                        eventTime = eventTime
                    ),
                    fakeKey
                ),
                RumRawEventData(
                    RumRawEvent.StartView(
                        key = fakeKey,
                        attributes = emptyMap(),
                        eventTime = eventTime,
                        instrumentationType = null
                    ),
                    fakeKey
                )
            )
        }
    }
}

private operator fun Time.plus(durationNs: Long): Time {
    return Time(
        timestamp = timestamp + TimeUnit.NANOSECONDS.toMillis(durationNs),
        nanoTime = nanoTime + durationNs
    )
}
