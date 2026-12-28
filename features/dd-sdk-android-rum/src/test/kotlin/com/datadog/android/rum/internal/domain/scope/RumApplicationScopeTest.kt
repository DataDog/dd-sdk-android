/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.rum.internal.domain.scope

import android.app.ActivityManager
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.context.DatadogContext
import com.datadog.android.api.context.TimeInfo
import com.datadog.android.api.feature.EventWriteScope
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureScope
import com.datadog.android.api.storage.DataWriter
import com.datadog.android.core.InternalSdkCore
import com.datadog.android.core.internal.net.FirstPartyHostHeaderTypeResolver
import com.datadog.android.core.sampling.Sampler
import com.datadog.android.internal.attributes.ViewScopeInstrumentationType
import com.datadog.android.internal.rum.RumViewType
import com.datadog.android.rum.DdRumContentProvider
import com.datadog.android.rum.RumActionType
import com.datadog.android.rum.RumSessionListener
import com.datadog.android.rum.RumSessionType
import com.datadog.android.rum.configuration.ViewEventWriteConfig
import com.datadog.android.rum.event.ViewEventMapper
import com.datadog.android.rum.internal.domain.InfoProvider
import com.datadog.android.rum.internal.domain.Time
import com.datadog.android.rum.internal.domain.accessibility.AccessibilityInfo
import com.datadog.android.rum.internal.domain.battery.BatteryInfo
import com.datadog.android.rum.internal.domain.display.DisplayInfo
import com.datadog.android.rum.internal.domain.state.ViewUIPerformanceReport
import com.datadog.android.rum.internal.instrumentation.insights.InsightsCollector
import com.datadog.android.rum.internal.metric.SessionMetricDispatcher
import com.datadog.android.rum.internal.metric.slowframes.SlowFramesListener
import com.datadog.android.rum.internal.timeseries.TimeseriesCollector
import com.datadog.android.rum.internal.vitals.VitalMonitor
import com.datadog.android.rum.metric.interactiontonextview.LastInteractionIdentifier
import com.datadog.android.rum.metric.networksettled.InitialResourceIdentifier
import com.datadog.android.rum.utils.forge.Configurator
import com.datadog.android.utils.verifyLog
import com.datadog.tools.unit.forge.exhaustiveAttributes
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.BoolForgery
import fr.xgouchet.elmyr.annotation.FloatForgery
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.concurrent.TimeUnit

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(Configurator::class)
internal class RumApplicationScopeTest {

    lateinit var testedScope: RumApplicationScope

    @Mock
    lateinit var mockChildScope: RumSessionScope

    @Mock
    lateinit var mockEvent: RumRawEvent

    @Mock
    lateinit var mockAccessibilityInfoProvider: InfoProvider<AccessibilityInfo>

    @Mock
    lateinit var mockWriter: DataWriter<Any>

    @Mock
    lateinit var mockResolver: FirstPartyHostHeaderTypeResolver

    @Mock
    lateinit var mockCpuVitalMonitor: VitalMonitor

    @Mock
    lateinit var mockMemoryVitalMonitor: VitalMonitor

    @Mock
    lateinit var mockBatteryInfoProvider: InfoProvider<BatteryInfo>

    @Mock
    lateinit var mockDisplayInfoProvider: InfoProvider<DisplayInfo>

    @Mock
    private lateinit var mockInsightsCollector: InsightsCollector

    @Mock
    lateinit var mockFrameRateVitalMonitor: VitalMonitor

    @Mock
    lateinit var mockSessionListener: RumSessionListener

    @Mock
    lateinit var mockSdkCore: InternalSdkCore

    @Mock
    lateinit var mockRumFeatureScope: FeatureScope

    @Mock
    lateinit var mockDispatcher: SessionMetricDispatcher

    @Mock
    lateinit var mockNetworkSettledResourceIdentifier: InitialResourceIdentifier

    @Mock
    lateinit var mockLastInteractionIdentifier: LastInteractionIdentifier

    @Mock
    lateinit var mockSlowFramesListener: SlowFramesListener

    @Mock
    lateinit var mockEventWriteScope: EventWriteScope

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @Mock
    lateinit var mockSessionSampler: Sampler<String>

    @Mock
    lateinit var mockTimeseriesCollector: TimeseriesCollector

    @StringForgery(regex = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    lateinit var fakeApplicationId: String

    @FloatForgery(min = 0f, max = 100f)
    var fakeSampleRate: Float = 0f

    @BoolForgery
    var fakeBackgroundTrackingEnabled: Boolean = false

    @BoolForgery
    var fakeTrackFrustrations: Boolean = true

    @Forgery
    lateinit var fakeTimeInfoAtScopeStart: TimeInfo

    @Forgery
    lateinit var fakeDatadogContext: DatadogContext

    @Forgery
    lateinit var viewUIPerformanceReport: ViewUIPerformanceReport

    private var fakeRumSessionType: RumSessionType? = null

    @Forgery
    private lateinit var fakeEventTime: Time

    @BeforeEach
    fun `set up`(forge: Forge) {
        whenever(mockSdkCore.getFeature(Feature.RUM_FEATURE_NAME)) doReturn mockRumFeatureScope
        whenever(mockSdkCore.time) doReturn fakeTimeInfoAtScopeStart
        whenever(mockSdkCore.internalLogger) doReturn mockInternalLogger
        whenever(mockSdkCore.timeProvider) doReturn mock()
        whenever(
            mockSlowFramesListener.resolveReport(any(), any(), any())
        ) doReturn viewUIPerformanceReport.snapshot()
        whenever(mockAccessibilityInfoProvider.getState()) doReturn mock()
        whenever(mockBatteryInfoProvider.getState()) doReturn BatteryInfo()
        whenever(mockDisplayInfoProvider.getState()) doReturn DisplayInfo()

        fakeRumSessionType = forge.aNullable { aValueFrom(RumSessionType::class.java) }

        whenever(mockSessionSampler.getSampleRate()).thenReturn(fakeSampleRate)
        whenever(mockSessionSampler.sample(any())).thenReturn(true)

        testedScope = RumApplicationScope(
            applicationId = fakeApplicationId,
            sdkCore = mockSdkCore,
            sessionSampler = mockSessionSampler,
            backgroundTrackingEnabled = fakeBackgroundTrackingEnabled,
            trackFrustrations = fakeTrackFrustrations,
            firstPartyHostHeaderTypeResolver = mockResolver,
            cpuVitalMonitor = mockCpuVitalMonitor,
            memoryVitalMonitor = mockMemoryVitalMonitor,
            frameRateVitalMonitor = mockFrameRateVitalMonitor,
            sessionEndedMetricDispatcher = mockDispatcher,
            sessionListener = mockSessionListener,
            initialResourceIdentifier = mockNetworkSettledResourceIdentifier,
            lastInteractionIdentifier = mockLastInteractionIdentifier,
            slowFramesListener = mockSlowFramesListener,
            rumSessionTypeOverride = fakeRumSessionType,
            accessibilityInfoProvider = mockAccessibilityInfoProvider,
            batteryInfoProvider = mockBatteryInfoProvider,
            displayInfoProvider = mockDisplayInfoProvider,
            rumSessionScopeStartupManagerFactory = mock(),
            insightsCollector = mockInsightsCollector,
            viewEventMapper = mock<ViewEventMapper>(),
            viewEventWriteConfig = ViewEventWriteConfig.AlwaysFullView,
            heatmapIdentifierRegistry = null,
            timeseriesCollector = mockTimeseriesCollector
        )
    }

    @Test
    fun `create child session scope with sample rate`() {
        val childScopes = testedScope.childScopes

        assertThat(childScopes).hasSize(1)
        val childScope = childScopes.firstOrNull()
        checkNotNull(childScope)
        assertThat(childScope.sessionSampler).isSameAs(mockSessionSampler)
        assertThat(childScope.backgroundTrackingEnabled).isEqualTo(fakeBackgroundTrackingEnabled)
        assertThat(childScope.firstPartyHostHeaderTypeResolver).isSameAs(mockResolver)
    }

    @Test
    fun `M propagate timeseriesCollector to every child session W handleEvent { startView, stop, startView }`(
        @StringForgery viewKey: String,
        @StringForgery viewName: String
    ) {
        // Given - the initial child session, renewed by an interactive event
        val fakeStartViewEvent = RumRawEvent.StartView(
            key = RumScopeKey.from(viewKey, viewName),
            attributes = emptyMap(),
            eventTime = fakeEventTime,
            instrumentationType = null
        )
        testedScope.handleEvent(fakeStartViewEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)
        testedScope.handleEvent(
            RumRawEvent.StopSession(fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // When - a brand new child session scope is created by the application scope
        testedScope.handleEvent(fakeStartViewEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then - both the initial and the new child session use the collector we gave the application scope
        verify(mockTimeseriesCollector, times(2)).onSessionStart(any(), any())
    }

    @Test
    fun `M always return the same applicationId W getRumContext()`() {
        val context = testedScope.getRumContext()

        assertThat(context.applicationId).isEqualTo(fakeApplicationId)
    }

    @Test
    fun `M return null synthetics info W getRumContext()`() {
        val context = testedScope.getRumContext()

        assertThat(context.syntheticsTestId).isNull()
        assertThat(context.syntheticsResultId).isNull()
    }

    @Test
    fun `M return synthetics test attributes W handleEvent() + getRumContext()`(
        @StringForgery fakeTestId: String,
        @StringForgery fakeResultId: String
    ) {
        // Given
        val event = RumRawEvent.SetSyntheticsTestAttribute(fakeTestId, fakeResultId, fakeEventTime)

        // When
        val result = testedScope.handleEvent(event, fakeDatadogContext, mockEventWriteScope, mockWriter)
        val context = testedScope.getRumContext()

        // Then
        assertThat(result).isSameAs(testedScope)
        assertThat(context.syntheticsTestId).isEqualTo(fakeTestId)
        assertThat(context.syntheticsResultId).isEqualTo(fakeResultId)
        verifyNoInteractions(mockWriter)
    }

    @Test
    fun `M return true W isActive()`() {
        val isActive = testedScope.isActive()

        assertThat(isActive).isTrue
    }

    @Test
    fun `delegates all events to child scope`() {
        testedScope.childScopes.clear()
        testedScope.childScopes.add(mockChildScope)

        testedScope.handleEvent(mockEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        verify(mockChildScope).handleEvent(mockEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)
        verifyNoInteractions(mockWriter)
    }

    @Test
    fun `M return active session W activeSession`() {
        // When
        val activeSession = testedScope.activeSession

        // Then
        assertThat(activeSession).isNotNull
        assertThat(activeSession).isSameAs(testedScope.childScopes.first())
    }

    @Test
    fun `M return last known active session W activeSession { multiple active sessions }`(
        forge: Forge
    ) {
        // Given
        val mockSessions = forge.aList {
            mock<RumSessionScope>().apply {
                whenever(isActive()) doReturn aBool()
            }
        }
        testedScope.childScopes += mockSessions
        assumeTrue(mockSessions.count { it.isActive() } > 1)

        // When
        val activeSession = testedScope.activeSession

        // Then
        assertThat(activeSession).isNotNull
        assertThat(activeSession).isSameAs(mockSessions.last { it.isActive() })
    }

    @Test
    fun `M log error W activeSession { multiple active sessions }`(
        forge: Forge
    ) {
        // Given
        val mockSessions = forge.aList {
            mock<RumSessionScope>().apply {
                whenever(isActive()) doReturn aBool()
            }
        }
        testedScope.childScopes += mockSessions
        assumeTrue(mockSessions.count { it.isActive() } > 1)

        // When
        testedScope.activeSession

        // Then
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            InternalLogger.Target.MAINTAINER,
            RumApplicationScope.MULTIPLE_ACTIVE_SESSIONS_ERROR
        )
    }

    @Test
    fun `M have no active session W stopping current session`() {
        // When
        testedScope.handleEvent(
            RumRawEvent.StopSession(fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        val activeSession = testedScope.activeSession
        assertThat(activeSession).isNull()
    }

    @Test
    fun `M keep inactiveSession until completed W handleEvent`() {
        // Given
        val mockSession: RumSessionScope = mock()
        testedScope.childScopes.clear()
        testedScope.childScopes.add(mockSession)
        val stopEvent = RumRawEvent.StopSession(fakeEventTime)
        whenever(
            mockSession.handleEvent(
                any(),
                eq(fakeDatadogContext),
                eq(mockEventWriteScope),
                eq(mockWriter)
            )
        ) doReturn mockSession

        // When
        testedScope.handleEvent(stopEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        assertThat(testedScope.childScopes).isNotEmpty
        assertThat(testedScope.childScopes.first()).isEqualTo(mockSession)
    }

    @Test
    fun `M create a new session W handleEvent { no active sessions, start view } `(
        @StringForgery viewKey: String,
        @StringForgery viewName: String
    ) {
        // Given
        val initialSession = testedScope.childScopes.first()
        testedScope.handleEvent(
            RumRawEvent.StopSession(fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )
        testedScope.handleEvent(
            RumRawEvent.StartView(
                key = RumScopeKey.from(viewKey, viewName),
                attributes = mapOf(),
                eventTime = fakeEventTime,
                instrumentationType = null
            ),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        assertThat(testedScope.childScopes).hasSize(1)
        val newSession = testedScope.childScopes.first()
        assertThat(newSession).isNotSameAs(initialSession)
        assertThat(newSession.sessionSampler).isSameAs(mockSessionSampler)
        assertThat(newSession.backgroundTrackingEnabled).isEqualTo(fakeBackgroundTrackingEnabled)
        assertThat(newSession.firstPartyHostHeaderTypeResolver).isSameAs(mockResolver)
    }

    @Test
    fun `M create a new session with last known view W handleEvent { no active sessions, start action } `(
        forge: Forge,
        @StringForgery viewKey: String,
        @StringForgery viewName: String
    ) {
        // Given
        val mockAttributes = forge.exhaustiveAttributes()
        val fakeKey = RumScopeKey.from(viewKey, viewName)
        val fakeInstrumentationType = forge.getForgery<ViewScopeInstrumentationType.Native>()
        testedScope.handleEvent(
            RumRawEvent.StartView(
                key = fakeKey,
                attributes = mockAttributes,
                eventTime = fakeEventTime,
                instrumentationType = fakeInstrumentationType
            ),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )
        testedScope.handleEvent(
            RumRawEvent.StopSession(fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // When
        testedScope.handleEvent(
            RumRawEvent.StartAction(
                type = RumActionType.TAP,
                name = "MockAction",
                waitForStop = false,
                attributes = mapOf(),
                eventTime = fakeEventTime
            ),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        val newSession = testedScope.activeSession
        checkNotNull(newSession)
        val viewManager = newSession.childScope
        checkNotNull(viewManager)
        assertThat(viewManager.childrenScopes).isNotEmpty
        val viewScope = viewManager.childrenScopes.first()
        assertThat(viewScope.key).isEqualTo(fakeKey)
        assertThat(viewScope.viewAttributes).isEqualTo(mockAttributes)
        assertThat(viewScope.instrumentationType).isEqualTo(fakeInstrumentationType)
    }

    @Test
    fun `M not restart stopped view W handleEvent(StartAction) {view stopped after session stopped}`(
        @StringForgery viewKey: String,
        @StringForgery viewName: String
    ) {
        // Given
        val fakeKey = RumScopeKey.from(viewKey, viewName)
        handleEvent(
            RumRawEvent.StartView(
                key = fakeKey,
                attributes = emptyMap(),
                eventTime = fakeEventTime,
                instrumentationType = null
            )
        )
        handleEvent(RumRawEvent.StopSession(fakeEventTime))
        handleEvent(RumRawEvent.StopView(key = fakeKey, attributes = emptyMap(), eventTime = fakeEventTime))

        // When
        handleEvent(fakeStartActionEvent())

        // Then
        assertThat(testedScope.activeSession).isNotNull
        assertThat(foregroundViewsOfActiveSession()).isEmpty()
    }

    @Test
    fun `M restart last started view W handleEvent(StartAction) {view replaced, previous view stopped}`(
        @StringForgery viewKeyA: String,
        @StringForgery viewKeyB: String,
        @StringForgery viewName: String
    ) {
        // Given
        val fakeKeyA = RumScopeKey.from(viewKeyA, viewName)
        val fakeKeyB = RumScopeKey.from(viewKeyB, viewName)
        handleEvent(
            RumRawEvent.StartView(
                key = fakeKeyA,
                attributes = emptyMap(),
                eventTime = fakeEventTime,
                instrumentationType = null
            )
        )
        handleEvent(
            RumRawEvent.StartView(
                key = fakeKeyB,
                attributes = emptyMap(),
                eventTime = fakeEventTime,
                instrumentationType = null
            )
        )
        handleEvent(RumRawEvent.StopView(key = fakeKeyA, attributes = emptyMap(), eventTime = fakeEventTime))
        handleEvent(RumRawEvent.StopSession(fakeEventTime))

        // When
        handleEvent(fakeStartActionEvent())

        // Then
        assertThat(foregroundViewsOfActiveSession().map { it.key }).containsExactly(fakeKeyB)
    }

    @Test
    fun `M send ApplicationStarted event once W handleEvent { app is in foreground }`(
        forge: Forge
    ) {
        // Given
        val fakeEvents = forge.aList {
            forge.anyRumEvent(
                excluding = listOf(
                    RumRawEvent.ApplicationStarted::class,
                    RumRawEvent.SdkInit::class
                )
            )
        }
        val firstEvent = fakeEvents.first()
        val appStartTimeNs = forge.aLong(min = 0, max = fakeEvents.first().eventTime.nanoTime)
        whenever(mockSdkCore.appStartTimeNs) doReturn appStartTimeNs
        DdRumContentProvider.processImportance =
            ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
        val mockSessionScope = mock<RumSessionScope>()
        testedScope.childScopes.clear()
        testedScope.childScopes += mockSessionScope

        val expectedEventTimestamp =
            TimeUnit.NANOSECONDS.toMillis(
                TimeUnit.MILLISECONDS.toNanos(firstEvent.eventTime.timestamp) -
                    firstEvent.eventTime.nanoTime + appStartTimeNs
            )

        // When
        fakeEvents.forEach {
            testedScope.handleEvent(it, fakeDatadogContext, mockEventWriteScope, mockWriter)
        }

        // Then
        argumentCaptor<RumRawEvent> {
            verify(mockSessionScope).handleEvent(
                capture(),
                eq(fakeDatadogContext),
                eq(mockEventWriteScope),
                eq(mockWriter)
            )
            assertThat(firstValue).isInstanceOf(RumRawEvent.ApplicationStarted::class.java)
            val appStartedEvent = firstValue as RumRawEvent.ApplicationStarted
            assertThat(appStartedEvent.eventTime).isEqualTo(firstEvent.eventTime)
            val appStartEventTime = appStartedEvent.applicationStartTime
            assertThat(appStartEventTime.timestamp).isEqualTo(expectedEventTimestamp)
            assertThat(appStartEventTime.nanoTime).isEqualTo(appStartTimeNs)

            assertThat(allValues.filterIsInstance<RumRawEvent.ApplicationStarted>()).hasSize(1)
        }
    }

    @Test
    fun `M not send ApplicationStarted event W handleEvent { app is not in foreground }`(
        forge: Forge
    ) {
        // Given
        val fakeEvents = forge.aList {
            forge.anyRumEvent(
                excluding = listOf(
                    RumRawEvent.ApplicationStarted::class,
                    RumRawEvent.SdkInit::class
                )
            )
        }
        val appStartTimeNs = forge.aLong(min = 0, max = fakeEvents.first().eventTime.nanoTime)
        whenever(mockSdkCore.appStartTimeNs) doReturn appStartTimeNs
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
        val mockSessionScope = mock<RumSessionScope>()
        testedScope.childScopes.clear()
        testedScope.childScopes += mockSessionScope

        // When
        fakeEvents.forEach {
            testedScope.handleEvent(it, fakeDatadogContext, mockEventWriteScope, mockWriter)
        }

        // Then
        argumentCaptor<RumRawEvent> {
            verify(mockSessionScope).handleEvent(
                capture(),
                eq(fakeDatadogContext),
                eq(mockEventWriteScope),
                eq(mockWriter)
            )
            assertThat(allValues).doesNotHaveSameClassAs(RumRawEvent.ApplicationStarted::class.java)
        }
    }

    @Test
    fun `M send ApplicationStarted on the next event W handleEvent() { SessionExpiryCheck first }`(
        @Forgery fakeExpiryCheckTime: Time,
        forge: Forge
    ) {
        // Given
        val fakeExpiryCheck = RumRawEvent.SessionExpiryCheck(fakeExpiryCheckTime)
        val fakeEvent = forge.anyRumEvent(
            excluding = listOf(RumRawEvent.ApplicationStarted::class, RumRawEvent.SdkInit::class)
        )
        val appStartTimeNs = forge.aLong(min = 0, max = fakeEvent.eventTime.nanoTime)
        whenever(mockSdkCore.appStartTimeNs) doReturn appStartTimeNs
        DdRumContentProvider.processImportance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
        val mockSessionScope = mock<RumSessionScope>()
        whenever(mockSessionScope.handleEvent(any(), any(), any(), any())) doReturn mockSessionScope
        testedScope.childScopes.clear()
        testedScope.childScopes += mockSessionScope

        // When
        testedScope.handleEvent(fakeExpiryCheck, fakeDatadogContext, mockEventWriteScope, mockWriter)
        testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<RumRawEvent> {
            verify(mockSessionScope, times(3)).handleEvent(
                capture(),
                eq(fakeDatadogContext),
                eq(mockEventWriteScope),
                eq(mockWriter)
            )
            assertThat(allValues[0]).isSameAs(fakeExpiryCheck)
            val appStartedEvent = allValues[1] as RumRawEvent.ApplicationStarted
            assertThat(appStartedEvent.applicationStartTime.nanoTime).isEqualTo(appStartTimeNs)
            assertThat(appStartedEvent.eventTime).isEqualTo(fakeEvent.eventTime)
            assertThat(allValues[2]).isSameAs(fakeEvent)
        }
    }

    @Test
    fun `M send ApplicationStarted after SdkInit W handleEvent { foreground }`(
        forge: Forge
    ) {
        // Given
        val fakeSdkInitEvent = RumRawEvent.SdkInit(true, fakeEventTime)
        val appStartTimeNs = forge.aLong(min = 0, max = fakeEventTime.nanoTime)
        whenever(mockSdkCore.appStartTimeNs) doReturn appStartTimeNs
        DdRumContentProvider.processImportance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
        whenever(mockChildScope.handleEvent(any(), any(), any(), any())) doReturn mockChildScope
        testedScope.childScopes.clear()
        testedScope.childScopes += mockChildScope

        // When
        testedScope.handleEvent(fakeSdkInitEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)
        testedScope.handleEvent(mockEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<RumRawEvent> {
            verify(mockChildScope, times(3)).handleEvent(
                capture(),
                eq(fakeDatadogContext),
                eq(mockEventWriteScope),
                eq(mockWriter)
            )
            assertThat(allValues[0]).isSameAs(fakeSdkInitEvent)
            val appStartedEvent = allValues[1] as RumRawEvent.ApplicationStarted
            assertThat(appStartedEvent.applicationStartTime.nanoTime).isEqualTo(appStartTimeNs)
            assertThat(appStartedEvent.eventTime).isEqualTo(fakeEventTime)
            assertThat(allValues[2]).isSameAs(mockEvent)
        }
    }

    @Test
    fun `M not send ApplicationStarted event W handleEvent { SdkInit in background }`(
        forge: Forge
    ) {
        // Given
        val fakeSdkInitEvent = forge.sdkInitEvent()
        val appStartTimeNs = forge.aLong(min = 0, max = fakeSdkInitEvent.eventTime.nanoTime)
        whenever(mockSdkCore.appStartTimeNs) doReturn appStartTimeNs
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
        val mockSessionScope = mock<RumSessionScope>()
        testedScope.childScopes.clear()
        testedScope.childScopes += mockSessionScope

        // When
        testedScope.handleEvent(fakeSdkInitEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<RumRawEvent> {
            verify(mockSessionScope).handleEvent(
                capture(),
                eq(fakeDatadogContext),
                eq(mockEventWriteScope),
                eq(mockWriter)
            )
            assertThat(allValues).containsExactly(fakeSdkInitEvent)
        }
    }

    private fun handleEvent(event: RumRawEvent) {
        testedScope.handleEvent(event, fakeDatadogContext, mockEventWriteScope, mockWriter)
    }

    private fun fakeStartActionEvent(): RumRawEvent.StartAction {
        return RumRawEvent.StartAction(
            type = RumActionType.TAP,
            name = "MockAction",
            waitForStop = false,
            attributes = emptyMap(),
            eventTime = fakeEventTime
        )
    }

    private fun foregroundViewsOfActiveSession(): List<RumViewScope> {
        val viewManager = checkNotNull(testedScope.activeSession?.childScope) { "Expected an active session" }
        return viewManager.childrenScopes.filter { it.type == RumViewType.FOREGROUND }
    }
}
