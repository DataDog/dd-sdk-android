/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.rum.internal.domain.scope

import android.app.Activity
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
import com.datadog.android.internal.rum.RumContext
import com.datadog.android.internal.rum.RumSessionStartReason
import com.datadog.android.internal.rum.RumSessionState
import com.datadog.android.internal.rum.RumViewType
import com.datadog.android.internal.tests.stub.StubTimeProvider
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
import com.datadog.android.rum.internal.startup.RumSessionScopeStartupManager
import com.datadog.android.rum.internal.startup.RumStartupScenario
import com.datadog.android.rum.internal.startup.RumTTIDInfo
import com.datadog.android.rum.internal.startup.testRumStartupScenarios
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
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.lang.ref.WeakReference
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

    @Mock
    lateinit var mockSessionReplayFeatureScope: FeatureScope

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

    private lateinit var stubTimeProvider: StubTimeProvider

    private var originalProcessImportance: Int = 0

    private val createdStartupManagers = mutableListOf<RumSessionScopeStartupManager>()

    @BeforeEach
    fun `set up`(forge: Forge) {
        stubTimeProvider = StubTimeProvider(
            elapsedTimeNs = RumSessionScope.DEFAULT_SESSION_INACTIVITY_NS + 1,
            elapsedRealtimeNs = RumSessionScope.DEFAULT_SESSION_INACTIVITY_NS + 1
        )
        originalProcessImportance = DdRumContentProvider.processImportance
        DdRumContentProvider.processImportance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED
        whenever(mockSdkCore.getFeature(Feature.RUM_FEATURE_NAME)) doReturn mockRumFeatureScope
        whenever(mockSdkCore.getFeature(Feature.SESSION_REPLAY_FEATURE_NAME)) doReturn mockSessionReplayFeatureScope
        whenever(mockSdkCore.time) doReturn fakeTimeInfoAtScopeStart
        whenever(mockSdkCore.internalLogger) doReturn mockInternalLogger
        whenever(mockSdkCore.timeProvider) doReturn stubTimeProvider
        whenever(
            mockSlowFramesListener.resolveReport(any(), any(), any())
        ) doReturn viewUIPerformanceReport.snapshot()
        whenever(mockAccessibilityInfoProvider.getState()) doReturn mock()
        whenever(mockBatteryInfoProvider.getState()) doReturn BatteryInfo()
        whenever(mockDisplayInfoProvider.getState()) doReturn DisplayInfo()

        fakeRumSessionType = forge.aNullable { aValueFrom(RumSessionType::class.java) }

        whenever(mockSessionSampler.getSampleRate()).thenReturn(fakeSampleRate)
        whenever(mockSessionSampler.sample(any())).thenReturn(true)

        initializeTestedScope()
    }

    @AfterEach
    fun `tear down`() {
        DdRumContentProvider.processImportance = originalProcessImportance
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
            eventTime = fakeEventTime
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
                eventTime = fakeEventTime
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
        testedScope.handleEvent(
            RumRawEvent.StartView(
                key = fakeKey,
                attributes = mockAttributes,
                eventTime = fakeEventTime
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
    }

    @Test
    fun `M not restart stopped view W handleEvent(StartAction) {view stopped after session stopped}`(
        @StringForgery viewKey: String,
        @StringForgery viewName: String
    ) {
        // Given
        val fakeKey = RumScopeKey.from(viewKey, viewName)
        handleEvent(RumRawEvent.StartView(key = fakeKey, attributes = emptyMap(), eventTime = fakeEventTime))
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
        handleEvent(RumRawEvent.StartView(key = fakeKeyA, attributes = emptyMap(), eventTime = fakeEventTime))
        handleEvent(RumRawEvent.StartView(key = fakeKeyB, attributes = emptyMap(), eventTime = fakeEventTime))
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
            val appStartEventTime = (firstValue as RumRawEvent.ApplicationStarted).eventTime
            assertThat(appStartEventTime.timestamp).isEqualTo(expectedEventTimestamp)
            assertThat(appStartEventTime.nanoTime).isEqualTo(appStartTimeNs)

            val processStartTimeNs =
                (firstValue as RumRawEvent.ApplicationStarted).applicationStartupNanos
            assertThat(processStartTimeNs).isEqualTo(firstEvent.eventTime.nanoTime - appStartTimeNs)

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
            assertThat(appStartedEvent.applicationStartupNanos)
                .isEqualTo(fakeEvent.eventTime.nanoTime - appStartTimeNs)
            assertThat(allValues[2]).isSameAs(fakeEvent)
        }
    }

    @Test
    fun `M not send ApplicationStarted event W handleEvent { SdkInit event }`(
        forge: Forge
    ) {
        // Given
        val fakeSdkInitEvent = forge.sdkInitEvent()
        val appStartTimeNs = forge.aLong(min = 0, max = fakeSdkInitEvent.eventTime.nanoTime)
        whenever(mockSdkCore.appStartTimeNs) doReturn appStartTimeNs
        DdRumContentProvider.processImportance = forge.anElementFrom(
            ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND,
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
            assertThat(allValues).doesNotHaveSameClassAs(RumRawEvent.ApplicationStarted::class.java)
        }
    }

    @Test
    fun `M update context W handleEvent(action) {after expiration}`(
        forge: Forge
    ) {
        // Given
        handleEvent(forge.startViewEvent(eventTime = currentFakeTime()))
        val initialContext = activeSessionContext()

        // When
        advanceTimeByMs(SESSION_INACTIVITY_MS)
        handleEvent(forge.startActionEvent(eventTime = currentFakeTime()))

        // Then
        val context = activeSessionContext()
        assertThat(context.sessionId)
            .isNotEqualTo(initialContext.sessionId)
            .isNotEqualTo(RumContext.NULL_UUID)
        assertThat(context.sessionState).isEqualTo(RumSessionState.TRACKED)
        assertThat(context.sessionStartReason).isEqualTo(RumSessionStartReason.INACTIVITY_TIMEOUT)
    }

    @Test
    fun `M update context W handleEvent(view) {after expiration}`(
        forge: Forge
    ) {
        // Given
        handleEvent(forge.startViewEvent(eventTime = currentFakeTime()))
        val initialContext = activeSessionContext()

        // When
        advanceTimeByMs(SESSION_INACTIVITY_MS)
        handleEvent(forge.startViewEvent(eventTime = currentFakeTime()))

        // Then
        val context = activeSessionContext()
        assertThat(context.sessionId)
            .isNotEqualTo(initialContext.sessionId)
            .isNotEqualTo(RumContext.NULL_UUID)
        assertThat(context.sessionState).isEqualTo(RumSessionState.TRACKED)
        assertThat(context.sessionStartReason).isEqualTo(RumSessionStartReason.INACTIVITY_TIMEOUT)
    }

    @Test
    fun `M update context W handleEvent(resource) {after expiration, background enabled}`(
        forge: Forge
    ) {
        // Given
        initializeTestedScope(backgroundTrackingEnabled = true)
        handleEvent(forge.startViewEvent(eventTime = currentFakeTime()))
        val initialContext = activeSessionContext()

        // When
        advanceTimeByMs(SESSION_INACTIVITY_MS)
        handleEvent(forge.startResourceEvent().copy(eventTime = currentFakeTime()))

        // Then
        val context = activeSessionContext()
        assertThat(context.sessionId)
            .isNotEqualTo(initialContext.sessionId)
            .isNotEqualTo(RumContext.NULL_UUID)
        assertThat(context.sessionState).isEqualTo(RumSessionState.TRACKED)
        assertThat(context.sessionStartReason).isEqualTo(RumSessionStartReason.BACKGROUND_LAUNCH)
    }

    @Test
    fun `M update context W handleEvent(error) {after expiration, background enabled}`(
        forge: Forge
    ) {
        // Given
        initializeTestedScope(backgroundTrackingEnabled = true)
        handleEvent(forge.startViewEvent(eventTime = currentFakeTime()))
        val initialContext = activeSessionContext()

        // When
        advanceTimeByMs(SESSION_INACTIVITY_MS)
        handleEvent(forge.addErrorEvent().copy(eventTime = currentFakeTime()))

        // Then
        val context = activeSessionContext()
        assertThat(context.sessionId)
            .isNotEqualTo(initialContext.sessionId)
            .isNotEqualTo(RumContext.NULL_UUID)
        assertThat(context.sessionState).isEqualTo(RumSessionState.TRACKED)
        assertThat(context.sessionStartReason).isEqualTo(RumSessionStartReason.BACKGROUND_LAUNCH)
    }

    @Test
    fun `M update context W handleEvent(non interactive) {after timeout threshold}`(
        forge: Forge
    ) {
        // Given
        startSessionAndKeepItActiveUntilCloseToMaxDuration(forge)
        val initialContext = activeSessionContext()
        advanceTimeByMs(KEEP_ALIVE_STEP_MS)

        // When
        handleEvent(RumRawEvent.WebViewEvent(currentFakeTime()))

        // Then
        val context = activeSessionContext()
        assertThat(context.sessionId)
            .isNotEqualTo(initialContext.sessionId)
            .isNotEqualTo(RumContext.NULL_UUID)
        assertThat(context.sessionState).isEqualTo(RumSessionState.TRACKED)
        assertThat(context.sessionStartReason).isEqualTo(RumSessionStartReason.MAX_DURATION)
    }

    @Test
    fun `M update context W handleEvent(action) {after timeout threshold}`(
        forge: Forge
    ) {
        // Given
        startSessionAndKeepItActiveUntilCloseToMaxDuration(forge)
        val initialContext = activeSessionContext()
        advanceTimeByMs(KEEP_ALIVE_STEP_MS)

        // When
        handleEvent(forge.startActionEvent(eventTime = currentFakeTime()))

        // Then
        val context = activeSessionContext()
        assertThat(context.sessionId)
            .isNotEqualTo(initialContext.sessionId)
            .isNotEqualTo(RumContext.NULL_UUID)
        assertThat(context.sessionState).isEqualTo(RumSessionState.TRACKED)
        assertThat(context.sessionStartReason).isEqualTo(RumSessionStartReason.MAX_DURATION)
    }

    @Test
    fun `M update context W handleEvent(view) {after timeout threshold}`(
        forge: Forge
    ) {
        // Given
        startSessionAndKeepItActiveUntilCloseToMaxDuration(forge)
        val initialContext = activeSessionContext()
        advanceTimeByMs(KEEP_ALIVE_STEP_MS)

        // When
        handleEvent(forge.startViewEvent(eventTime = currentFakeTime()))

        // Then
        val context = activeSessionContext()
        assertThat(context.sessionId)
            .isNotEqualTo(initialContext.sessionId)
            .isNotEqualTo(RumContext.NULL_UUID)
        assertThat(context.sessionState).isEqualTo(RumSessionState.TRACKED)
        assertThat(context.sessionStartReason).isEqualTo(RumSessionStartReason.MAX_DURATION)
    }

    @Test
    fun `M start new session W max duration exceeded in wall-clock but monotonic frozen by deep sleep`(
        forge: Forge
    ) {
        // Given — a tracked session is started, then runs awake for almost the full max duration,
        //         with frequent interactions so that the inactivity threshold is NOT crossed
        //         during the awake period.
        startSessionAndKeepItActiveUntilCloseToMaxDuration(forge)
        val initialContext = activeSessionContext()

        // When — the device then deep-sleeps past the max duration in wall-clock time,
        //        but the monotonic clock the SDK previously read (getDeviceElapsedTimeNanos /
        //        System.nanoTime / CLOCK_MONOTONIC) is frozen during deep sleep. The sleep is
        //        short enough that the inactivity threshold is still NOT crossed (so the only
        //        condition that should fire is the max-duration timeout).
        //        See RUMS-6221: before the fix the SDK reused the old session id because the
        //        frozen monotonic clock never crossed the 4h threshold.
        simulateDeepSleepByMs(JUST_BELOW_INACTIVITY_MS)
        handleEvent(forge.startViewEvent(eventTime = currentFakeTime()))

        // Then — a new session must be started with the MAX_DURATION reason, because the
        //         wall-clock (sleep-including) time exceeded the max duration while the
        //         inactivity threshold was not crossed.
        val context = activeSessionContext()
        assertThat(context.sessionId)
            .isNotEqualTo(initialContext.sessionId)
            .isNotEqualTo(RumContext.NULL_UUID)
        assertThat(context.sessionState).isEqualTo(RumSessionState.TRACKED)
        assertThat(context.sessionStartReason).isEqualTo(RumSessionStartReason.MAX_DURATION)
    }

    @Test
    fun `M start new session W inactivity exceeded in wall-clock but monotonic frozen by deep sleep`(
        forge: Forge
    ) {
        // Given — a tracked session is started
        handleEvent(forge.startViewEvent(eventTime = currentFakeTime()))
        val initialContext = activeSessionContext()

        // When — the device sleeps for longer than the inactivity threshold in wall-clock
        //        time, but the monotonic clock the SDK reads is frozen during deep sleep.
        simulateDeepSleepByMs(SESSION_INACTIVITY_MS + KEEP_ALIVE_STEP_MS)
        handleEvent(forge.startViewEvent(eventTime = currentFakeTime()))

        // Then — a new session must be started after the wall-clock inactivity exceeded
        //         the inactivity threshold, regardless of the frozen monotonic clock.
        //         See RUMS-6221.
        val context = activeSessionContext()
        assertThat(context.sessionId)
            .isNotEqualTo(initialContext.sessionId)
            .isNotEqualTo(RumContext.NULL_UUID)
        assertThat(context.sessionState).isEqualTo(RumSessionState.TRACKED)
        assertThat(context.sessionStartReason).isEqualTo(RumSessionStartReason.INACTIVITY_TIMEOUT)
    }

    @ParameterizedTest
    @MethodSource("testScenarios")
    fun `M record TTID and TTFD W handleEvent { session previously expired }`(
        scenario: RumStartupScenario,
        forge: Forge
    ) {
        // Given
        handleEvent(forge.startViewEvent(eventTime = currentFakeTime()))
        advanceTimeByMs(SESSION_INACTIVITY_MS)
        val appStartEvent = RumRawEvent.AppStartEvent(scenario = scenario, eventTime = currentFakeTime())
        handleEvent(appStartEvent)

        // When
        val info = RumTTIDInfo(scenario = scenario, durationNs = forge.aLong(min = 0, max = 10000))
        val ttidEvent = RumRawEvent.AppStartTTIDEvent(info = info, eventTime = currentFakeTime())
        handleEvent(ttidEvent)
        val ttfdEvent = RumRawEvent.AppStartTTFDEvent(eventTime = currentFakeTime())
        handleEvent(ttfdEvent)

        // Then
        val sessionId = activeSessionContext().sessionId
        val renewedSessionStartupManager = createdStartupManagers.last()
        val customAttributes = testedScope.getCustomAttributes()
        verify(renewedSessionStartupManager).onAppStartEvent(event = eq(appStartEvent))
        argumentCaptor<RumContext> {
            verify(renewedSessionStartupManager).onTTIDEvent(
                event = eq(ttidEvent),
                isSessionTracked = eq(true),
                datadogContext = eq(fakeDatadogContext),
                writeScope = eq(mockEventWriteScope),
                writer = eq(mockWriter),
                rumContext = capture(),
                customAttributes = eq(customAttributes)
            )
            verify(renewedSessionStartupManager).onTTFDEvent(
                event = eq(ttfdEvent),
                datadogContext = eq(fakeDatadogContext),
                writeScope = eq(mockEventWriteScope),
                writer = eq(mockWriter),
                rumContext = capture(),
                customAttributes = eq(customAttributes)
            )
            assertThat(allValues).allSatisfy { assertThat(it.sessionId).isEqualTo(sessionId) }
        }
        verifyNoMoreInteractions(*createdStartupManagers.toTypedArray())
    }

    @Test
    fun `M not inherit hasTimeseries W getRumContext() { session expired, renewed by interaction }`(forge: Forge) {
        // Given
        handleEvent(forge.startViewEvent(eventTime = currentFakeTime()))
        val expiredSessionId = activeSessionContext().sessionId
        whenever(mockTimeseriesCollector.isTimeseriesCollected(expiredSessionId)) doReturn true
        advanceTimeByMs(SESSION_INACTIVITY_MS)
        handleEvent(forge.startViewEvent(eventTime = currentFakeTime()))

        // When
        val context = testedScope.activeSession?.getRumContext()

        // Then
        checkNotNull(context) { "Expected an active session" }
        assertThat(context.sessionId).isNotEqualTo(expiredSessionId)
        assertThat(context.hasTimeseries).isFalse()
    }

    @Test
    fun `M stop and restart timeseries W handleEvent() { another tracked session }`(forge: Forge) {
        // Given
        handleEvent(forge.startViewEvent(eventTime = currentFakeTime()))
        val initialSessionId = activeSessionContext().sessionId

        // When
        advanceTimeByMs(SESSION_INACTIVITY_MS)
        handleEvent(forge.startViewEvent(eventTime = currentFakeTime()))

        // Then
        val newSessionId = activeSessionContext().sessionId
        verify(mockTimeseriesCollector).onSessionStart(eq(initialSessionId), any())
        verify(mockTimeseriesCollector).onSessionStop(initialSessionId)
        verify(mockTimeseriesCollector).onSessionStart(eq(newSessionId), any())
        argumentCaptor<RumContext> {
            verify(mockTimeseriesCollector, atLeastOnce()).onRumContextUpdate(capture())
            assertThat(lastValue.sessionId).isEqualTo(newSessionId)
            assertThat(lastValue.viewType).isEqualTo(RumViewType.FOREGROUND)
        }
    }

    @Test
    fun `M renew session W handleEvent { SessionExpiryCheck, max duration reached, session active }`(
        forge: Forge
    ) {
        // Given
        startSessionAndKeepItActiveUntilCloseToMaxDuration(forge)
        val initialSessionId = activeSessionContext().sessionId
        advanceTimeByMs(KEEP_ALIVE_STEP_MS)

        // When
        handleEvent(RumRawEvent.SessionExpiryCheck(currentFakeTime()))

        // Then
        val context = activeSessionContext()
        assertThat(context.sessionId).isNotEqualTo(initialSessionId)
        assertThat(context.sessionState).isEqualTo(RumSessionState.TRACKED)
        assertThat(context.sessionStartReason).isEqualTo(RumSessionStartReason.MAX_DURATION)
        verify(mockTimeseriesCollector).onSessionStop(initialSessionId)
        verify(mockTimeseriesCollector).onSessionStart(eq(context.sessionId), any())
    }

    @Test
    fun `M not renew session W handleEvent(StopSession) {after max duration}`(
        forge: Forge
    ) {
        // Given
        startSessionAndKeepItActiveUntilCloseToMaxDuration(forge)
        val stoppedSessionId = activeSessionContext().sessionId
        advanceTimeByMs(JUST_BELOW_INACTIVITY_MS)
        clearInvocations(mockSessionListener, mockDispatcher)

        // When
        handleEvent(RumRawEvent.StopSession(currentFakeTime()))

        // Then
        assertThat(testedScope.activeSession).isNull()
        assertThat(testedScope.childScopes)
            .isNotEmpty()
            .allSatisfy { assertThat(it.sessionId).isEqualTo(stoppedSessionId) }
        verify(mockSessionListener, never()).onSessionStarted(any(), any())
        verify(mockDispatcher, never()).startMetric(any(), any(), any(), any())
    }

    @Test
    fun `M notify listener W session is updated {tracked, timed out}`(
        forge: Forge
    ) {
        // Given
        startSessionAndKeepItActiveUntilCloseToMaxDuration(forge)
        val initialSessionId = activeSessionContext().sessionId
        advanceTimeByMs(KEEP_ALIVE_STEP_MS)

        // When
        handleEvent(forge.startViewEvent(eventTime = currentFakeTime()))

        // Then
        val context = activeSessionContext()
        val sessionId = context.sessionId
        assertThat(sessionId)
            .isNotEqualTo(RumContext.NULL_UUID)
            .isNotEqualTo(initialSessionId)
        assertThat(context.sessionStartReason).isEqualTo(RumSessionStartReason.MAX_DURATION)
        verify(mockSessionListener).onSessionStarted(initialSessionId, false)
        verify(mockSessionListener).onSessionStarted(sessionId, false)
    }

    @Test
    fun `M notify listener W session is updated {tracked, expired}`(
        forge: Forge
    ) {
        // Given
        handleEvent(forge.startViewEvent(eventTime = currentFakeTime()))
        val initialSessionId = activeSessionContext().sessionId

        // When
        advanceTimeByMs(SESSION_INACTIVITY_MS)
        handleEvent(forge.startViewEvent(eventTime = currentFakeTime()))

        // Then
        val context = activeSessionContext()
        val sessionId = context.sessionId
        assertThat(sessionId)
            .isNotEqualTo(RumContext.NULL_UUID)
            .isNotEqualTo(initialSessionId)
        assertThat(context.sessionStartReason).isEqualTo(RumSessionStartReason.INACTIVITY_TIMEOUT)
        verify(mockSessionListener).onSessionStarted(initialSessionId, false)
        verify(mockSessionListener).onSessionStarted(sessionId, false)
    }

    @Test
    fun `M notify listener W session is updated {not tracked, timed out}`(
        forge: Forge
    ) {
        // Given
        whenever(mockSessionSampler.sample(any())).thenReturn(false)
        startSessionAndKeepItActiveUntilCloseToMaxDuration(forge)
        val initialSessionId = activeSessionContext().sessionId
        advanceTimeByMs(KEEP_ALIVE_STEP_MS)

        // When
        handleEvent(forge.startViewEvent(eventTime = currentFakeTime()))

        // Then
        val context = activeSessionContext()
        val sessionId = context.sessionId
        assertThat(sessionId)
            .isNotEqualTo(RumContext.NULL_UUID)
            .isNotEqualTo(initialSessionId)
        assertThat(context.sessionStartReason).isEqualTo(RumSessionStartReason.MAX_DURATION)
        verify(mockSessionListener).onSessionStarted(initialSessionId, true)
        verify(mockSessionListener).onSessionStarted(sessionId, true)
    }

    @Test
    fun `M notify listener W session is updated {not tracked, expired}`(
        forge: Forge
    ) {
        // Given
        whenever(mockSessionSampler.sample(any())).thenReturn(false)
        handleEvent(forge.startViewEvent(eventTime = currentFakeTime()))
        val initialSessionId = activeSessionContext().sessionId

        // When
        advanceTimeByMs(SESSION_INACTIVITY_MS)
        handleEvent(forge.startViewEvent(eventTime = currentFakeTime()))

        // Then
        val context = activeSessionContext()
        val sessionId = context.sessionId
        assertThat(sessionId)
            .isNotEqualTo(RumContext.NULL_UUID)
            .isNotEqualTo(initialSessionId)
        assertThat(context.sessionStartReason).isEqualTo(RumSessionStartReason.INACTIVITY_TIMEOUT)
        verify(mockSessionListener).onSessionStarted(initialSessionId, true)
        verify(mockSessionListener).onSessionStarted(sessionId, true)
    }

    @Test
    fun `M notify Session Replay feature W session is updated {tracked, timed out}`(
        forge: Forge
    ) {
        // Given
        startSessionAndKeepItActiveUntilCloseToMaxDuration(forge)
        val firstSessionId = activeSessionContext().sessionId
        advanceTimeByMs(KEEP_ALIVE_STEP_MS)

        // When
        handleEvent(forge.startViewEvent(eventTime = currentFakeTime()))
        val secondContext = activeSessionContext()
        val secondSessionId = secondContext.sessionId

        // Then
        assertThat(secondSessionId).isNotEqualTo(firstSessionId)
        assertThat(secondContext.sessionStartReason).isEqualTo(RumSessionStartReason.MAX_DURATION)
        assertSessionReplayNotified(
            sessionReplayRenewedMessage(firstSessionId, keepSession = true),
            sessionReplayRenewedMessage(secondSessionId, keepSession = true)
        )
    }

    @Test
    fun `M notify Session Replay feature W session is updated {tracked, expired}`(
        forge: Forge
    ) {
        // Given
        handleEvent(forge.startViewEvent(eventTime = currentFakeTime()))
        val firstSessionId = activeSessionContext().sessionId

        // When
        advanceTimeByMs(SESSION_INACTIVITY_MS)
        handleEvent(forge.startViewEvent(eventTime = currentFakeTime()))
        val secondContext = activeSessionContext()
        val secondSessionId = secondContext.sessionId

        // Then
        assertThat(secondSessionId).isNotEqualTo(firstSessionId)
        assertThat(secondContext.sessionStartReason).isEqualTo(RumSessionStartReason.INACTIVITY_TIMEOUT)
        assertSessionReplayNotified(
            sessionReplayRenewedMessage(firstSessionId, keepSession = true),
            sessionReplayRenewedMessage(secondSessionId, keepSession = true)
        )
    }

    @Test
    fun `M notify Session Replay feature W session is updated {not tracked, timed out}`(
        forge: Forge
    ) {
        // Given
        whenever(mockSessionSampler.sample(any())).thenReturn(false)
        startSessionAndKeepItActiveUntilCloseToMaxDuration(forge)
        val firstSessionId = activeSessionContext().sessionId
        advanceTimeByMs(KEEP_ALIVE_STEP_MS)

        // When
        handleEvent(forge.startViewEvent(eventTime = currentFakeTime()))
        val secondContext = activeSessionContext()
        val secondSessionId = secondContext.sessionId

        // Then
        assertThat(secondSessionId).isNotEqualTo(firstSessionId)
        assertThat(secondContext.sessionStartReason).isEqualTo(RumSessionStartReason.MAX_DURATION)
        assertSessionReplayNotified(
            sessionReplayRenewedMessage(firstSessionId, keepSession = false),
            sessionReplayRenewedMessage(secondSessionId, keepSession = false)
        )
    }

    @Test
    fun `M notify Session Replay feature W session is updated {not tracked, expired}`(
        forge: Forge
    ) {
        // Given
        whenever(mockSessionSampler.sample(any())).thenReturn(false)
        handleEvent(forge.startViewEvent(eventTime = currentFakeTime()))
        val firstSessionId = activeSessionContext().sessionId

        // When
        advanceTimeByMs(SESSION_INACTIVITY_MS)
        handleEvent(forge.startViewEvent(eventTime = currentFakeTime()))
        val secondContext = activeSessionContext()
        val secondSessionId = secondContext.sessionId

        // Then
        assertThat(secondSessionId).isNotEqualTo(firstSessionId)
        assertThat(secondContext.sessionStartReason).isEqualTo(RumSessionStartReason.INACTIVITY_TIMEOUT)
        assertSessionReplayNotified(
            sessionReplayRenewedMessage(firstSessionId, keepSession = false),
            sessionReplayRenewedMessage(secondSessionId, keepSession = false)
        )
    }

    @Test
    fun `M renew session with INACTIVITY_TIMEOUT W handleEvent(AppStartEvent) {expired}`(
        forge: Forge
    ) {
        // Given
        handleEvent(forge.startViewEvent(eventTime = currentFakeTime()))
        val expiredSessionId = activeSessionContext().sessionId
        advanceTimeByMs(SESSION_INACTIVITY_MS)

        // When
        handleEvent(appStartEvent(forge))

        // Then
        assertSessionStarted(previousSessionId = expiredSessionId, reason = RumSessionStartReason.INACTIVITY_TIMEOUT)
        assertSessionKeptAfterNonInteractionEvent()
    }

    @Test
    fun `M renew session with INACTIVITY_TIMEOUT W handleEvent(SdkInit) {foreground, expired}`(
        forge: Forge
    ) {
        // Given
        handleEvent(forge.startViewEvent(eventTime = currentFakeTime()))
        val expiredSessionId = activeSessionContext().sessionId
        advanceTimeByMs(SESSION_INACTIVITY_MS)

        // When
        handleEvent(RumRawEvent.SdkInit(isAppInForeground = true, eventTime = currentFakeTime()))

        // Then
        assertSessionStarted(previousSessionId = expiredSessionId, reason = RumSessionStartReason.INACTIVITY_TIMEOUT)
        assertSessionKeptAfterNonInteractionEvent()
    }

    @Test
    fun `M renew session with BACKGROUND_LAUNCH W handleEvent(SdkInit) {background, expired, background tracking}`(
        forge: Forge
    ) {
        // Given
        initializeTestedScope(backgroundTrackingEnabled = true)
        handleEvent(forge.startViewEvent(eventTime = currentFakeTime()))
        val expiredSessionId = activeSessionContext().sessionId
        advanceTimeByMs(SESSION_INACTIVITY_MS)

        // When
        handleEvent(RumRawEvent.SdkInit(isAppInForeground = false, eventTime = currentFakeTime()))

        // Then
        assertSessionStarted(previousSessionId = expiredSessionId, reason = RumSessionStartReason.BACKGROUND_LAUNCH)
    }

    @Test
    fun `M renew session with INACTIVITY_TIMEOUT W handleEvent(StartView) {expired and timed out}`(
        forge: Forge
    ) {
        // Given
        handleEvent(forge.startViewEvent(eventTime = currentFakeTime()))
        val expiredSessionId = activeSessionContext().sessionId
        advanceTimeByMs(SESSION_MAX_DURATION_MS)

        // When
        handleEvent(forge.startViewEvent(eventTime = currentFakeTime()))

        // Then
        assertSessionStarted(previousSessionId = expiredSessionId, reason = RumSessionStartReason.INACTIVITY_TIMEOUT)
    }

    @Test
    fun `M keep the renewed session W handleEvent() {background launch, then non-interaction event}`(
        forge: Forge
    ) {
        // Given
        initializeTestedScope(backgroundTrackingEnabled = true)
        handleEvent(forge.startViewEvent(eventTime = currentFakeTime()))
        advanceTimeByMs(SESSION_INACTIVITY_MS)
        val fakeBackgroundEvent = forge.anElementFrom(
            forge.addErrorEvent().copy(eventTime = currentFakeTime()),
            forge.startResourceEvent().copy(eventTime = currentFakeTime())
        )
        handleEvent(fakeBackgroundEvent)
        val renewedSessionId = activeSessionContext().sessionId
        advanceTimeByMs(KEEP_ALIVE_STEP_MS)

        // When
        handleEvent(RumRawEvent.WebViewEvent(currentFakeTime()))

        // Then
        val context = activeSessionContext()
        assertThat(context.sessionId).isEqualTo(renewedSessionId)
        assertThat(context.sessionState).isEqualTo(RumSessionState.TRACKED)
    }

    @Test
    fun `M expire session W handleEvent() {max duration renewal from a non-interaction event, then inactivity}`(
        forge: Forge
    ) {
        // Given
        initializeTestedScope(backgroundTrackingEnabled = false)
        startSessionAndKeepItActiveUntilCloseToMaxDuration(forge)
        val timedOutSessionId = activeSessionContext().sessionId
        advanceTimeByMs(KEEP_ALIVE_STEP_MS)
        handleEvent(RumRawEvent.SessionExpiryCheck(currentFakeTime()))
        assertSessionStarted(previousSessionId = timedOutSessionId, reason = RumSessionStartReason.MAX_DURATION)
        val renewedSessionId = activeSessionContext().sessionId
        // The last interaction happened one step before the renewal: the session must expire one step after it,
        // which it wouldn't if the renewal from a non-interaction event had refreshed the last interaction time
        advanceTimeByMs(KEEP_ALIVE_STEP_MS)

        // When
        handleEvent(RumRawEvent.WebViewEvent(currentFakeTime()))

        // Then
        val context = activeSessionContext()
        assertThat(context.sessionId).isEqualTo(renewedSessionId)
        assertThat(context.sessionState).isEqualTo(RumSessionState.EXPIRED)
    }

    private fun initializeTestedScope(backgroundTrackingEnabled: Boolean = fakeBackgroundTrackingEnabled) {
        testedScope = RumApplicationScope(
            applicationId = fakeApplicationId,
            sdkCore = mockSdkCore,
            sessionSampler = mockSessionSampler,
            backgroundTrackingEnabled = backgroundTrackingEnabled,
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
            rumSessionScopeStartupManagerFactory = {
                mock<RumSessionScopeStartupManager>().also { createdStartupManagers += it }
            },
            insightsCollector = mockInsightsCollector,
            viewEventMapper = mock<ViewEventMapper>(),
            viewEventWriteConfig = ViewEventWriteConfig.AlwaysFullView,
            heatmapIdentifierRegistry = null,
            timeseriesCollector = mockTimeseriesCollector
        )
    }

    private fun handleEvent(event: RumRawEvent) {
        testedScope.handleEvent(event, fakeDatadogContext, mockEventWriteScope, mockWriter)
    }

    private fun activeSessionContext(): RumContext {
        return checkNotNull(testedScope.activeSession) { "Expected an active session" }.getRumContext()
    }

    private fun currentFakeTime(): Time {
        return Time(
            timestamp = stubTimeProvider.deviceTimestampMs,
            nanoTime = stubTimeProvider.elapsedTimeNs
        )
    }

    private fun advanceTimeByMs(ms: Long) {
        stubTimeProvider.deviceTimestampMs += ms
        stubTimeProvider.elapsedTimeNs += TimeUnit.MILLISECONDS.toNanos(ms)
        stubTimeProvider.elapsedRealtimeMs += ms
        stubTimeProvider.elapsedRealtimeNs += TimeUnit.MILLISECONDS.toNanos(ms)
    }

    /**
     * Simulates device deep sleep: the wall-clock (elapsedRealtime / device timestamp)
     * advances by [ms], but the monotonic clock (System.nanoTime / CLOCK_MONOTONIC,
     * exposed via TimeProvider.getDeviceElapsedTimeNanos) is frozen — exactly as it is
     * on a real Android device in deep sleep.
     *
     * This is the scenario reported in RUMS-6221: the app stays inactive for several
     * hours, mostly in deep sleep, so the monotonic clock the SDK currently uses for
     * session timeout/inactivity never crosses the 4h / 15min thresholds even though
     * wall-clock time has long passed them.
     */
    private fun simulateDeepSleepByMs(ms: Long) {
        stubTimeProvider.elapsedRealtimeMs += ms
        stubTimeProvider.elapsedRealtimeNs += TimeUnit.MILLISECONDS.toNanos(ms)
        stubTimeProvider.deviceTimestampMs += ms
        // elapsedTimeNs intentionally NOT advanced — mirrors CLOCK_MONOTONIC during sleep
    }

    // Interactions stay below the inactivity timeout, and the last one happens just before the max duration
    private fun startSessionAndKeepItActiveUntilCloseToMaxDuration(forge: Forge) {
        handleEvent(forge.startViewEvent(eventTime = currentFakeTime()))
        repeat((SESSION_MAX_DURATION_MS / KEEP_ALIVE_STEP_MS).toInt() - 1) {
            advanceTimeByMs(KEEP_ALIVE_STEP_MS)
            handleEvent(forge.startActionEvent(continuous = false, eventTime = currentFakeTime()))
        }
    }

    private fun appStartEvent(forge: Forge): RumRawEvent.AppStartEvent {
        return RumRawEvent.AppStartEvent(scenario = forge.anElementFrom(testScenarios()), eventTime = currentFakeTime())
    }

    private fun assertSessionStarted(previousSessionId: String, reason: RumSessionStartReason) {
        val context = activeSessionContext()
        assertThat(context.sessionId).isNotEqualTo(previousSessionId).isNotEqualTo(RumContext.NULL_UUID)
        assertThat(context.sessionState).isEqualTo(RumSessionState.TRACKED)
        assertThat(context.sessionStartReason).isEqualTo(reason)
        verify(mockDispatcher).startMetric(eq(context.sessionId), eq(reason), any(), any())
    }

    // The previous interaction is older than the inactivity timeout: a non-interaction event one step after the
    // renewal keeps the session only if the renewal refreshed the last interaction time
    private fun assertSessionKeptAfterNonInteractionEvent() {
        val sessionId = activeSessionContext().sessionId
        advanceTimeByMs(KEEP_ALIVE_STEP_MS)
        handleEvent(RumRawEvent.WebViewEvent(currentFakeTime()))
        val context = activeSessionContext()
        assertThat(context.sessionId).isEqualTo(sessionId)
        assertThat(context.sessionState).isEqualTo(RumSessionState.TRACKED)
    }

    private fun sessionReplayRenewedMessage(sessionId: String, keepSession: Boolean): Map<String, Any> {
        return mapOf(
            RumSessionScope.SESSION_REPLAY_BUS_MESSAGE_TYPE_KEY to RumSessionScope.RUM_SESSION_RENEWED_BUS_MESSAGE,
            RumSessionScope.RUM_SESSION_ID_BUS_MESSAGE_KEY to sessionId,
            RumSessionScope.RUM_SESSION_SAMPLE_RATE_BUS_MESSAGE_KEY to fakeSampleRate,
            RumSessionScope.RUM_KEEP_SESSION_BUS_MESSAGE_KEY to keepSession
        )
    }

    private fun assertSessionReplayNotified(vararg expectedMessages: Map<String, Any>) {
        argumentCaptor<Any> {
            verify(mockSessionReplayFeatureScope, atLeastOnce()).sendEvent(capture())
            assertThat(allValues).containsSubsequence(*expectedMessages)
        }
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

    companion object {
        private val SESSION_INACTIVITY_MS = TimeUnit.NANOSECONDS.toMillis(RumSessionScope.DEFAULT_SESSION_INACTIVITY_NS)
        private val SESSION_MAX_DURATION_MS =
            TimeUnit.NANOSECONDS.toMillis(RumSessionScope.DEFAULT_SESSION_MAX_DURATION_NS)
        private val KEEP_ALIVE_STEP_MS = TimeUnit.MINUTES.toMillis(10)
        private val JUST_BELOW_INACTIVITY_MS = SESSION_INACTIVITY_MS - TimeUnit.MINUTES.toMillis(1)

        @JvmStatic
        fun testScenarios(): List<RumStartupScenario> {
            val forge = Forge().apply {
                Configurator().configure(this)
            }

            val weakActivity = WeakReference(Mockito.mock<Activity>())

            return forge.testRumStartupScenarios(weakActivity)
        }
    }
}
