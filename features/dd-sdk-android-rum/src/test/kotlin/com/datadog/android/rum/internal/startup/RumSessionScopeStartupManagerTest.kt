/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.rum.internal.startup

import android.app.Activity
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.context.DatadogContext
import com.datadog.android.api.context.TimeInfo
import com.datadog.android.api.feature.EventWriteScope
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureScope
import com.datadog.android.api.storage.DataWriter
import com.datadog.android.api.storage.EventBatchWriter
import com.datadog.android.api.storage.EventType
import com.datadog.android.core.InternalSdkCore
import com.datadog.android.core.internal.utils.DdTagsUtils
import com.datadog.android.internal.FeatureContextKeys
import com.datadog.android.internal.profiling.ProfilerEvent
import com.datadog.android.internal.profiling.ProfilingContext
import com.datadog.android.internal.profiling.ProfilingRumContext
import com.datadog.android.internal.profiling.quota.QuotaReason
import com.datadog.android.internal.rum.RumContext
import com.datadog.android.rum.RumSessionType
import com.datadog.android.rum.assertj.VitalAppLaunchEventAssert.Companion.assertThat
import com.datadog.android.rum.assertj.VitalAppLaunchPropertiesAssert.Companion.assertThat
import com.datadog.android.rum.internal.domain.InfoProvider
import com.datadog.android.rum.internal.domain.Time
import com.datadog.android.rum.internal.domain.battery.BatteryInfo
import com.datadog.android.rum.internal.domain.display.DisplayInfo
import com.datadog.android.rum.internal.domain.scope.RumRawEvent
import com.datadog.android.rum.internal.domain.scope.RumScopeKey
import com.datadog.android.rum.internal.domain.scope.RumVitalAppLaunchEventHelper
import com.datadog.android.rum.internal.domain.scope.toVitalAppLaunchSchemaType
import com.datadog.android.rum.internal.domain.scope.toVitalAppLaunchStartupType
import com.datadog.android.rum.internal.toVitalAppLaunch
import com.datadog.android.rum.model.ViewEvent
import com.datadog.android.rum.model.VitalAppLaunchEvent
import com.datadog.android.rum.utils.forge.Configurator
import com.datadog.android.utils.verifyLog
import com.datadog.tools.unit.extensions.TestConfigurationExtension
import com.datadog.tools.unit.forge.exhaustiveAttributes
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.FloatForgery
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.mockito.Mock
import org.mockito.Mockito.mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.lang.ref.WeakReference
import java.util.concurrent.TimeUnit
import java.util.stream.Stream

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class),
    ExtendWith(TestConfigurationExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(Configurator::class)
internal class RumSessionScopeStartupManagerTest {
    private lateinit var manager: RumSessionScopeStartupManagerImpl

    @Mock
    private lateinit var mockSdkCore: InternalSdkCore

    @Mock
    private lateinit var mockRumAppStartupTelemetryReporter: RumAppStartupTelemetryReporter

    @Mock
    lateinit var mockEventWriteScope: EventWriteScope

    @Mock
    lateinit var mockWriter: DataWriter<Any>

    @Mock
    lateinit var mockEventBatchWriter: EventBatchWriter

    @Forgery
    lateinit var fakeDatadogContext: DatadogContext

    @Forgery
    lateinit var rumContext: RumContext

    @Forgery
    lateinit var fakeTimeInfo: TimeInfo

    @Mock
    lateinit var mockBatteryInfoProvider: InfoProvider<BatteryInfo>

    @Mock
    lateinit var mockDisplayInfoProvider: InfoProvider<DisplayInfo>

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @Forgery
    lateinit var fakeBatteryInfo: BatteryInfo

    @Forgery
    lateinit var fakeDisplayInfo: DisplayInfo

    lateinit var fakeParentAttributes: Map<String, Any?>

    private var fakeRumSessionType: RumSessionType? = null

    private var fakeVitalSource: VitalAppLaunchEvent.VitalAppLaunchEventSource? = null

    @FloatForgery(min = 0f, max = 100f)
    private var fakeSampleRate: Float = 0f

    private lateinit var rumVitalAppLaunchEventHelper: RumVitalAppLaunchEventHelper

    @BeforeEach
    fun `set up`(forge: Forge) {
        fakeParentAttributes = forge.exhaustiveAttributes()

        fakeRumSessionType = forge.aNullable { aValueFrom(RumSessionType::class.java) }

        whenever(mockBatteryInfoProvider.getState()) doReturn fakeBatteryInfo
        whenever(mockDisplayInfoProvider.getState()) doReturn fakeDisplayInfo

        rumVitalAppLaunchEventHelper = RumVitalAppLaunchEventHelper(
            rumSessionTypeOverride = fakeRumSessionType,
            batteryInfoProvider = mockBatteryInfoProvider,
            displayInfoProvider = mockDisplayInfoProvider,
            sampleRate = fakeSampleRate,
            internalLogger = mockInternalLogger
        )

        whenever(mockSdkCore.time) doReturn (fakeTimeInfo)
        whenever(mockSdkCore.internalLogger) doReturn mockInternalLogger

        val isValidSource = forge.aBool()

        val fakeSource = if (isValidSource) {
            forge.anElementFrom(
                ViewEvent.ViewEventSource.entries.map { it.toJson().asString }
            )
        } else {
            forge.anAlphabeticalString()
        }

        fakeVitalSource = if (isValidSource) {
            VitalAppLaunchEvent.VitalAppLaunchEventSource.fromJson(fakeSource)
        } else {
            null
        }

        fakeDatadogContext = fakeDatadogContext.copy(
            source = fakeSource,
            featuresContext = fakeDatadogContext.featuresContext.let {
                if (forge.aBool()) {
                    it.toMutableMap().apply {
                        put(
                            Feature.PROFILING_FEATURE_NAME,
                            mapOf(FeatureContextKeys.PROFILING_CONTEXT to ProfilingContext(isProfilerRunning = true))
                        )
                    }
                } else {
                    it
                }
            }
        )

        whenever(mockEventWriteScope.invoke(any())) doAnswer {
            val callback = it.getArgument<(EventBatchWriter) -> Unit>(0)
            callback.invoke(mockEventBatchWriter)
        }
        whenever(mockWriter.write(eq(mockEventBatchWriter), any(), eq(EventType.DEFAULT))) doReturn true

        val rumScopeKey: RumScopeKey? = forge.aNullable { getForgery() }

        rumContext = rumContext.copy(
            syntheticsTestId = null,
            syntheticsResultId = null,
            viewId = rumScopeKey?.id,
            viewName = rumScopeKey?.name,
            viewUrl = rumScopeKey?.url
        )

        manager = RumSessionScopeStartupManagerImpl(
            rumVitalAppLaunchEventHelper = rumVitalAppLaunchEventHelper,
            sdkCore = mockSdkCore,
            rumAppStartupTelemetryReporter = mockRumAppStartupTelemetryReporter
        )
    }

    @Test
    fun `M not cause any interactions W onAppStartEvent`() {
        manager.onAppStartEvent(mock())
        verifyNoInteractions(mockRumAppStartupTelemetryReporter)
    }

    @ParameterizedTest
    @MethodSource("testScenarios")
    fun `M write telemetry and TTID Vital event W onTTIDEvent`(
        scenario: RumStartupScenario,
        forge: Forge
    ) {
        // Given
        val info = RumTTIDInfo(
            scenario = scenario,
            durationNs = forge.aLong(min = 0, max = 10000)
        )

        val event = RumRawEvent.AppStartTTIDEvent(
            info = info,
            eventTime = scenario.initialTime
        )

        // When
        manager.onAppStartEvent(mock())

        manager.onTTIDEvent(
            event = event,
            isSessionTracked = true,
            datadogContext = fakeDatadogContext,
            writeScope = mockEventWriteScope,
            writer = mockWriter,
            rumContext = rumContext,
            customAttributes = fakeParentAttributes
        )

        // Then
        verify(mockRumAppStartupTelemetryReporter).reportTTID(info, 0)

        argumentCaptor<VitalAppLaunchEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            verifyTTID(value = lastValue, info = info)
        }

        verifyNoMoreInteractions(mockWriter, mockRumAppStartupTelemetryReporter)
    }

    @ParameterizedTest
    @MethodSource("testScenarios")
    fun `M not attach quota reason W onTTIDEvent {profiler running and quota reason present}`(
        scenario: RumStartupScenario,
        @Forgery fakeQuotaReason: QuotaReason,
        forge: Forge
    ) {
        // Given
        fakeDatadogContext = fakeDatadogContext.copy(
            featuresContext = fakeDatadogContext.featuresContext.toMutableMap().apply {
                put(
                    Feature.PROFILING_FEATURE_NAME,
                    mapOf(
                        FeatureContextKeys.PROFILING_CONTEXT to ProfilingContext(
                            isProfilerRunning = true,
                            quotaDeniedReason = fakeQuotaReason,
                            quotaDeniedSessionId = rumContext.sessionId
                        )
                    )
                )
            }
        )
        val info = RumTTIDInfo(
            scenario = scenario,
            durationNs = forge.aLong(min = 0, max = 10000)
        )
        val event = RumRawEvent.AppStartTTIDEvent(info = info, eventTime = scenario.initialTime)

        // When
        manager.onAppStartEvent(mock())
        manager.onTTIDEvent(
            event = event,
            isSessionTracked = true,
            datadogContext = fakeDatadogContext,
            writeScope = mockEventWriteScope,
            writer = mockWriter,
            rumContext = rumContext,
            customAttributes = fakeParentAttributes
        )

        // Then
        argumentCaptor<VitalAppLaunchEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .hasProfilingStatus(VitalAppLaunchEvent.ProfilingStatus.RUNNING)
                .hasNoProfilingQuotaReason()
        }
    }

    @ParameterizedTest
    @MethodSource("testScenarios")
    fun `M attach quota reason W onTTIDEvent {profiler stopped by quota}`(
        scenario: RumStartupScenario,
        @Forgery fakeQuotaReason: QuotaReason,
        forge: Forge
    ) {
        // Given — profiling is not running and the quota API denied the session
        fakeDatadogContext = fakeDatadogContext.copy(
            featuresContext = fakeDatadogContext.featuresContext.toMutableMap().apply {
                put(
                    Feature.PROFILING_FEATURE_NAME,
                    mapOf(
                        FeatureContextKeys.PROFILING_CONTEXT to ProfilingContext(
                            isProfilerRunning = false,
                            quotaDeniedReason = fakeQuotaReason,
                            quotaDeniedSessionId = rumContext.sessionId
                        )
                    )
                )
            }
        )
        val info = RumTTIDInfo(
            scenario = scenario,
            durationNs = forge.aLong(min = 0, max = 10000)
        )
        val event = RumRawEvent.AppStartTTIDEvent(info = info, eventTime = scenario.initialTime)

        // When
        manager.onAppStartEvent(mock())
        manager.onTTIDEvent(
            event = event,
            isSessionTracked = true,
            datadogContext = fakeDatadogContext,
            writeScope = mockEventWriteScope,
            writer = mockWriter,
            rumContext = rumContext,
            customAttributes = fakeParentAttributes
        )

        // Then — status is STOPPED and the quota reason is attached
        argumentCaptor<VitalAppLaunchEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .hasProfilingStatus(VitalAppLaunchEvent.ProfilingStatus.STOPPED)
                .hasProfilingQuotaReason(fakeQuotaReason)
        }
    }

    @ParameterizedTest
    @MethodSource("testScenarios")
    fun `M ignore stale quota reason W onTTIDEvent {quota reason for other session}`(
        scenario: RumStartupScenario,
        @Forgery fakeQuotaReason: QuotaReason,
        forge: Forge
    ) {
        // Given — a quota reason stamped with a session other than the current one
        val fakeOtherSessionId = forge.anHexadecimalString()
        fakeDatadogContext = fakeDatadogContext.copy(
            featuresContext = fakeDatadogContext.featuresContext.toMutableMap().apply {
                put(
                    Feature.PROFILING_FEATURE_NAME,
                    mapOf(
                        FeatureContextKeys.PROFILING_CONTEXT to ProfilingContext(
                            isProfilerRunning = false,
                            quotaDeniedReason = fakeQuotaReason,
                            quotaDeniedSessionId = fakeOtherSessionId
                        )
                    )
                )
            }
        )
        val info = RumTTIDInfo(
            scenario = scenario,
            durationNs = forge.aLong(min = 0, max = 10000)
        )
        val event = RumRawEvent.AppStartTTIDEvent(info = info, eventTime = scenario.initialTime)

        // When
        manager.onAppStartEvent(mock())
        manager.onTTIDEvent(
            event = event,
            isSessionTracked = true,
            datadogContext = fakeDatadogContext,
            writeScope = mockEventWriteScope,
            writer = mockWriter,
            rumContext = rumContext,
            customAttributes = fakeParentAttributes
        )

        // Then — the stale reason is ignored: no status and no quota reason
        argumentCaptor<VitalAppLaunchEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .hasNoProfilingStatus()
                .hasNoProfilingQuotaReason()
        }
    }

    @ParameterizedTest
    @MethodSource("testScenarios")
    fun `M attach quota reason W onTTFDEvent {profiler stopped by quota}`(
        scenario: RumStartupScenario,
        @Forgery fakeQuotaReason: QuotaReason,
        forge: Forge
    ) {
        // Given — profiling is not running and the quota API denied the session
        fakeDatadogContext = fakeDatadogContext.copy(
            featuresContext = fakeDatadogContext.featuresContext.toMutableMap().apply {
                put(
                    Feature.PROFILING_FEATURE_NAME,
                    mapOf(
                        FeatureContextKeys.PROFILING_CONTEXT to ProfilingContext(
                            isProfilerRunning = false,
                            quotaDeniedReason = fakeQuotaReason,
                            quotaDeniedSessionId = rumContext.sessionId
                        )
                    )
                )
            }
        )
        val ttidEvent = RumRawEvent.AppStartTTIDEvent(
            info = RumTTIDInfo(scenario = scenario, durationNs = forge.aLong(min = 0, max = 10000)),
            eventTime = scenario.initialTime
        )
        val ttfdEvent = forge.createTTFDEvent(scenario.initialTime)

        // When
        manager.onAppStartEvent(RumRawEvent.AppStartEvent(scenario = scenario, eventTime = scenario.initialTime))
        manager.onTTIDEvent(
            event = ttidEvent,
            isSessionTracked = true,
            datadogContext = fakeDatadogContext,
            writeScope = mockEventWriteScope,
            writer = mockWriter,
            rumContext = rumContext,
            customAttributes = fakeParentAttributes
        )
        manager.onTTFDEvent(
            event = ttfdEvent,
            datadogContext = fakeDatadogContext,
            writeScope = mockEventWriteScope,
            writer = mockWriter,
            rumContext = rumContext,
            customAttributes = fakeParentAttributes
        )

        // Then — the TTFD vital carries STOPPED and the denial reason, like TTID
        argumentCaptor<VitalAppLaunchEvent> {
            verify(mockWriter, times(2)).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .hasProfilingStatus(VitalAppLaunchEvent.ProfilingStatus.STOPPED)
                .hasProfilingQuotaReason(fakeQuotaReason)
        }
    }

    @ParameterizedTest
    @MethodSource("testScenarios")
    fun `M not attach quota reason W onTTFDEvent {profiler running and quota reason present}`(
        scenario: RumStartupScenario,
        @Forgery fakeQuotaReason: QuotaReason,
        forge: Forge
    ) {
        // Given — the profiler is still running but a quota-denied reason is also present
        fakeDatadogContext = fakeDatadogContext.copy(
            featuresContext = fakeDatadogContext.featuresContext.toMutableMap().apply {
                put(
                    Feature.PROFILING_FEATURE_NAME,
                    mapOf(
                        FeatureContextKeys.PROFILING_CONTEXT to ProfilingContext(
                            isProfilerRunning = true,
                            quotaDeniedReason = fakeQuotaReason,
                            quotaDeniedSessionId = rumContext.sessionId
                        )
                    )
                )
            }
        )
        val ttidEvent = RumRawEvent.AppStartTTIDEvent(
            info = RumTTIDInfo(
                scenario = scenario,
                durationNs = forge.aLong(min = 0, max = 10000)
            ),
            eventTime = scenario.initialTime
        )
        val ttfdEvent = forge.createTTFDEvent(scenario.initialTime)

        // When
        manager.onAppStartEvent(RumRawEvent.AppStartEvent(scenario = scenario, eventTime = scenario.initialTime))
        manager.onTTIDEvent(
            event = ttidEvent,
            isSessionTracked = true,
            datadogContext = fakeDatadogContext,
            writeScope = mockEventWriteScope,
            writer = mockWriter,
            rumContext = rumContext,
            customAttributes = fakeParentAttributes
        )
        manager.onTTFDEvent(
            event = ttfdEvent,
            datadogContext = fakeDatadogContext,
            writeScope = mockEventWriteScope,
            writer = mockWriter,
            rumContext = rumContext,
            customAttributes = fakeParentAttributes
        )

        // Then — status is RUNNING and no quota reason leaks onto a running profiler
        argumentCaptor<VitalAppLaunchEvent> {
            verify(mockWriter, times(2)).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .hasProfilingStatus(VitalAppLaunchEvent.ProfilingStatus.RUNNING)
                .hasNoProfilingQuotaReason()
        }
    }

    @ParameterizedTest
    @MethodSource("testScenarios")
    fun `M ignore stale quota reason W onTTFDEvent {quota reason for other session}`(
        scenario: RumStartupScenario,
        @Forgery fakeQuotaReason: QuotaReason,
        forge: Forge
    ) {
        // Given — a quota reason stamped with a session other than the current one
        val fakeOtherSessionId = forge.anHexadecimalString()
        fakeDatadogContext = fakeDatadogContext.copy(
            featuresContext = fakeDatadogContext.featuresContext.toMutableMap().apply {
                put(
                    Feature.PROFILING_FEATURE_NAME,
                    mapOf(
                        FeatureContextKeys.PROFILING_CONTEXT to ProfilingContext(
                            isProfilerRunning = false,
                            quotaDeniedReason = fakeQuotaReason,
                            quotaDeniedSessionId = fakeOtherSessionId
                        )
                    )
                )
            }
        )
        val ttidEvent = RumRawEvent.AppStartTTIDEvent(
            info = RumTTIDInfo(scenario = scenario, durationNs = forge.aLong(min = 0, max = 10000)),
            eventTime = scenario.initialTime
        )
        val ttfdEvent = forge.createTTFDEvent(scenario.initialTime)

        // When
        manager.onAppStartEvent(RumRawEvent.AppStartEvent(scenario = scenario, eventTime = scenario.initialTime))
        manager.onTTIDEvent(
            event = ttidEvent,
            isSessionTracked = true,
            datadogContext = fakeDatadogContext,
            writeScope = mockEventWriteScope,
            writer = mockWriter,
            rumContext = rumContext,
            customAttributes = fakeParentAttributes
        )
        manager.onTTFDEvent(
            event = ttfdEvent,
            datadogContext = fakeDatadogContext,
            writeScope = mockEventWriteScope,
            writer = mockWriter,
            rumContext = rumContext,
            customAttributes = fakeParentAttributes
        )

        // Then — the stale reason is ignored: no status and no quota reason on the TTFD vital
        argumentCaptor<VitalAppLaunchEvent> {
            verify(mockWriter, times(2)).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .hasNoProfilingStatus()
                .hasNoProfilingQuotaReason()
        }
    }

    @ParameterizedTest
    @MethodSource("testScenarios")
    fun `M stop profiler W onTTIDEvent`(
        scenario: RumStartupScenario,
        forge: Forge
    ) {
        // Given
        val info = RumTTIDInfo(
            scenario = scenario,
            durationNs = forge.aLong(min = 0, max = 10000)
        )

        val event = RumRawEvent.AppStartTTIDEvent(
            info = info,
            eventTime = scenario.initialTime
        )
        val mockProfilingFeatureScope = mock<FeatureScope>()
        whenever(
            mockSdkCore.getFeature(Feature.PROFILING_FEATURE_NAME)
        ) doReturn mockProfilingFeatureScope

        // When
        manager.onAppStartEvent(mock())

        manager.onTTIDEvent(
            event = event,
            isSessionTracked = true,
            datadogContext = fakeDatadogContext,
            writeScope = mockEventWriteScope,
            writer = mockWriter,
            rumContext = rumContext,
            customAttributes = fakeParentAttributes
        )

        // Then
        argumentCaptor<VitalAppLaunchEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            verify(mockProfilingFeatureScope).sendEvent(
                ProfilerEvent.RumVitalEvent(
                    rumContext = ProfilingRumContext(
                        applicationId = rumContext.applicationId,
                        sessionId = rumContext.sessionId,
                        viewId = rumContext.viewId,
                        viewName = rumContext.viewName
                    ),
                    id = lastValue.vital.id,
                    name = lastValue.vital.name,
                    type = ProfilerEvent.RumVitalEvent.Type.TTID,
                    startMs = lastValue.date,
                    durationNs = info.durationNs
                )
            )
        }
    }

    @ParameterizedTest
    @MethodSource("testScenarios")
    fun `M notify profiling W onTTFDEvent`(
        scenario: RumStartupScenario,
        forge: Forge
    ) {
        // Given
        val info = RumTTIDInfo(
            scenario = scenario,
            durationNs = forge.aLong(min = 0, max = 10000)
        )

        val ttidEvent = RumRawEvent.AppStartTTIDEvent(info = info, eventTime = scenario.initialTime)
        val ttfdEvent = forge.createTTFDEvent(scenario.initialTime)

        val mockProfilingFeatureScope = mock<FeatureScope>()
        whenever(
            mockSdkCore.getFeature(Feature.PROFILING_FEATURE_NAME)
        ) doReturn mockProfilingFeatureScope

        // When
        manager.onAppStartEvent(RumRawEvent.AppStartEvent(scenario = scenario, eventTime = scenario.initialTime))

        manager.onTTIDEvent(
            event = ttidEvent,
            isSessionTracked = true,
            datadogContext = fakeDatadogContext,
            writeScope = mockEventWriteScope,
            writer = mockWriter,
            rumContext = rumContext,
            customAttributes = fakeParentAttributes
        )

        manager.onTTFDEvent(
            event = ttfdEvent,
            datadogContext = fakeDatadogContext,
            writeScope = mockEventWriteScope,
            writer = mockWriter,
            rumContext = rumContext,
            customAttributes = fakeParentAttributes
        )

        // Then
        argumentCaptor<VitalAppLaunchEvent> {
            verify(mockWriter, times(2))
                .write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))

            verify(mockProfilingFeatureScope).sendEvent(
                ProfilerEvent.RumVitalEvent(
                    rumContext = ProfilingRumContext(
                        applicationId = rumContext.applicationId,
                        sessionId = rumContext.sessionId,
                        viewId = rumContext.viewId,
                        viewName = rumContext.viewName
                    ),
                    id = lastValue.vital.id,
                    name = lastValue.vital.name,
                    type = ProfilerEvent.RumVitalEvent.Type.TTFD,
                    startMs = lastValue.date,
                    durationNs = ttfdEvent.eventTime.nanoTime - scenario.initialTime.nanoTime
                )
            )
        }
    }

    @ParameterizedTest
    @MethodSource("testScenariosPairs")
    fun `M write telemetry twice and TTID Vital event once W onTTIDEvent { called 2 times per session }`(
        scenario1: RumStartupScenario,
        scenario2: RumStartupScenario,
        forge: Forge
    ) {
        // Given
        val info1 = RumTTIDInfo(
            scenario = scenario1,
            durationNs = forge.aLong(min = 0, max = 10000)
        )

        val event1 = RumRawEvent.AppStartTTIDEvent(
            info = info1,
            eventTime = scenario1.initialTime
        )

        val info2 = RumTTIDInfo(
            scenario = scenario2,
            durationNs = forge.aLong(min = 0, max = 10000)
        )

        val event2 = RumRawEvent.AppStartTTIDEvent(
            info = info2,
            eventTime = scenario2.initialTime
        )

        // When
        manager.onAppStartEvent(mock())

        manager.onTTIDEvent(
            event = event1,
            isSessionTracked = true,
            datadogContext = fakeDatadogContext,
            writeScope = mockEventWriteScope,
            writer = mockWriter,
            rumContext = rumContext,
            customAttributes = fakeParentAttributes
        )

        manager.onAppStartEvent(mock())

        manager.onTTIDEvent(
            event = event2,
            isSessionTracked = true,
            datadogContext = fakeDatadogContext,
            writeScope = mockEventWriteScope,
            writer = mockWriter,
            rumContext = rumContext,
            customAttributes = fakeParentAttributes
        )

        // Then
        inOrder(mockWriter, mockRumAppStartupTelemetryReporter) {
            verify(mockRumAppStartupTelemetryReporter).reportTTID(eq(info1), eq(0))
            argumentCaptor<VitalAppLaunchEvent> {
                verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
                verifyTTID(value = lastValue, info = info1)
            }
            verify(mockRumAppStartupTelemetryReporter).reportTTID(eq(info2), eq(1))
            verifyNoMoreInteractions()
        }
    }

    @ParameterizedTest
    @MethodSource("testScenarios")
    fun `M write TTFD Vital event W onTTFDEvent`(
        scenario: RumStartupScenario,
        forge: Forge
    ) {
        // Given
        val info = RumTTIDInfo(
            scenario = scenario,
            durationNs = forge.aLong(min = 0, max = 10000)
        )

        val ttidEvent = RumRawEvent.AppStartTTIDEvent(info = info, eventTime = scenario.initialTime)

        val ttfdEvent = forge.createTTFDEvent(scenario.initialTime)

        // When
        manager.onAppStartEvent(RumRawEvent.AppStartEvent(scenario = scenario, eventTime = scenario.initialTime))

        manager.onTTIDEvent(
            event = ttidEvent,
            isSessionTracked = true,
            datadogContext = fakeDatadogContext,
            writeScope = mockEventWriteScope,
            writer = mockWriter,
            rumContext = rumContext,
            customAttributes = fakeParentAttributes
        )

        manager.onTTFDEvent(
            event = ttfdEvent,
            datadogContext = fakeDatadogContext,
            writeScope = mockEventWriteScope,
            writer = mockWriter,
            rumContext = rumContext,
            customAttributes = fakeParentAttributes
        )

        // Then
        argumentCaptor<VitalAppLaunchEvent> {
            verify(mockWriter, times(2)).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))

            verifyTTID(value = firstValue, info = info)
            verifyTTFD(
                value = lastValue,
                scenario = scenario,
                durationNs = ttfdEvent.eventTime.nanoTime - scenario.initialTime.nanoTime
            )
        }

        verifyNoMoreInteractions(mockWriter)
    }

    @ParameterizedTest
    @MethodSource("testScenariosPairs")
    fun `M write TTFD Vital event only once W onTTFDEvent { called 2 times per session }`(
        scenario1: RumStartupScenario,
        scenario2: RumStartupScenario,
        forge: Forge
    ) {
        // Given
        val appStartEvent1 = RumRawEvent.AppStartEvent(scenario = scenario1, eventTime = scenario1.initialTime)
        val appStartEvent2 = RumRawEvent.AppStartEvent(scenario = scenario2, eventTime = scenario2.initialTime)

        val info1 = RumTTIDInfo(
            scenario = scenario1,
            durationNs = forge.aLong(min = 0, max = 10000)
        )

        val info2 = RumTTIDInfo(
            scenario = scenario2,
            durationNs = forge.aLong(min = 0, max = 10000)
        )

        val ttidEvent1 = RumRawEvent.AppStartTTIDEvent(info = info1, eventTime = scenario1.initialTime)
        val ttidEvent2 = RumRawEvent.AppStartTTIDEvent(info = info2, eventTime = scenario2.initialTime)

        val ttfdEvent1 = forge.createTTFDEvent(scenario1.initialTime)
        val ttfdEvent2 = forge.createTTFDEvent(scenario2.initialTime)

        // When
        manager.onAppStartEvent(appStartEvent1)

        manager.onTTIDEvent(
            event = ttidEvent1,
            isSessionTracked = true,
            datadogContext = fakeDatadogContext,
            writeScope = mockEventWriteScope,
            writer = mockWriter,
            rumContext = rumContext,
            customAttributes = fakeParentAttributes
        )

        manager.onTTFDEvent(
            event = ttfdEvent1,
            datadogContext = fakeDatadogContext,
            writeScope = mockEventWriteScope,
            writer = mockWriter,
            rumContext = rumContext,
            customAttributes = fakeParentAttributes
        )

        manager.onAppStartEvent(appStartEvent2)

        manager.onTTIDEvent(
            event = ttidEvent2,
            isSessionTracked = true,
            datadogContext = fakeDatadogContext,
            writeScope = mockEventWriteScope,
            writer = mockWriter,
            rumContext = rumContext,
            customAttributes = fakeParentAttributes
        )

        manager.onTTFDEvent(
            event = ttfdEvent2,
            datadogContext = fakeDatadogContext,
            writeScope = mockEventWriteScope,
            writer = mockWriter,
            rumContext = rumContext,
            customAttributes = fakeParentAttributes
        )

        // Then
        inOrder(mockWriter) {
            argumentCaptor<VitalAppLaunchEvent> {
                verify(mockWriter, times(2)).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
                verifyTTID(value = firstValue, info = info1)
                verifyTTFD(
                    value = secondValue,
                    scenario = scenario1,
                    durationNs = ttfdEvent1.eventTime.nanoTime - scenario1.initialTime.nanoTime
                )
            }
            verifyNoMoreInteractions()
        }
    }

    @ParameterizedTest
    @MethodSource("testScenarios")
    fun `M log W onTTFDEvent { if called before onAppStartEvent }`() {
        // When
        manager.onTTFDEvent(
            event = RumRawEvent.AppStartTTFDEvent(eventTime = Time(timestamp = 0L, nanoTime = 0L)),
            datadogContext = fakeDatadogContext,
            writeScope = mockEventWriteScope,
            writer = mockWriter,
            rumContext = rumContext,
            customAttributes = fakeParentAttributes
        )

        // Then
        verifyNoInteractions(mockWriter)

        mockInternalLogger.verifyLog(
            level = InternalLogger.Level.ERROR,
            target = InternalLogger.Target.USER,
            message = RumSessionScopeStartupManagerImpl.REPORT_APP_FULLY_DISPLAYED_CALLED_TOO_EARLY_MESSAGE,
            throwable = null,
            onlyOnce = false,
            additionalProperties = null
        )
        verifyNoMoreInteractions(mockInternalLogger)
    }

    @ParameterizedTest
    @MethodSource("testScenarios")
    fun `M log W onTTFDEvent { if called before onTTIDEvent }`(
        scenario: RumStartupScenario
    ) {
        // When
        manager.onAppStartEvent(RumRawEvent.AppStartEvent(scenario = scenario, eventTime = scenario.initialTime))

        manager.onTTFDEvent(
            event = RumRawEvent.AppStartTTFDEvent(eventTime = scenario.initialTime),
            datadogContext = fakeDatadogContext,
            writeScope = mockEventWriteScope,
            writer = mockWriter,
            rumContext = rumContext,
            customAttributes = fakeParentAttributes
        )

        // Then
        verifyNoInteractions(mockWriter)

        mockInternalLogger.verifyLog(
            level = InternalLogger.Level.WARN,
            target = InternalLogger.Target.USER,
            message = RumSessionScopeStartupManagerImpl.REPORT_APP_FULLY_DISPLAYED_CALLED_BEFORE_TTID_MESSAGE,
            throwable = null,
            onlyOnce = false,
            additionalProperties = null
        )

        verifyNoMoreInteractions(mockInternalLogger)
    }

    @ParameterizedTest
    @MethodSource("testScenarios")
    fun `M report TTID as TTFD W onTTIDEvent { onTTFDEvent called before onTTIDEvent }`(
        scenario: RumStartupScenario,
        forge: Forge
    ) {
        // Given
        val info = RumTTIDInfo(
            scenario = scenario,
            durationNs = forge.aLong(min = 0, max = 10000)
        )

        val ttidEvent = RumRawEvent.AppStartTTIDEvent(
            info = info,
            eventTime = scenario.initialTime
        )

        val ttfdEvent = RumRawEvent.AppStartTTFDEvent(eventTime = scenario.initialTime)

        // When
        manager.onAppStartEvent(RumRawEvent.AppStartEvent(scenario = scenario, eventTime = scenario.initialTime))

        manager.onTTFDEvent(
            event = ttfdEvent,
            datadogContext = fakeDatadogContext,
            writeScope = mockEventWriteScope,
            writer = mockWriter,
            rumContext = rumContext,
            customAttributes = fakeParentAttributes
        )

        manager.onTTIDEvent(
            event = ttidEvent,
            isSessionTracked = true,
            datadogContext = fakeDatadogContext,
            writeScope = mockEventWriteScope,
            writer = mockWriter,
            rumContext = rumContext,
            customAttributes = fakeParentAttributes
        )

        // Then
        inOrder(mockWriter) {
            argumentCaptor<VitalAppLaunchEvent> {
                verify(mockWriter, times(2)).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
                verifyTTID(value = firstValue, info = info)

                verifyTTFD(
                    value = secondValue,
                    scenario = scenario,
                    durationNs = ttidEvent.info.durationNs
                )
            }

            verifyNoMoreInteractions()
        }
    }

    @ParameterizedTest
    @MethodSource("testScenarios")
    fun `M report full display time as TTFD W onTTIDEvent { onTTFDEvent called before onTTIDEvent, after first frame }`(
        scenario: RumStartupScenario,
        forge: Forge
    ) {
        // Given
        val info = RumTTIDInfo(
            scenario = scenario,
            durationNs = forge.aLong(min = 0, max = 10000)
        )
        val ttidEvent = RumRawEvent.AppStartTTIDEvent(
            info = info,
            eventTime = scenario.initialTime
        )
        val ttfdEvent = forge.createTTFDEvent(
            initialTime = scenario.initialTime,
            offsetNs = info.durationNs + forge.aLong(min = 1, max = 10000)
        )
        manager.onAppStartEvent(RumRawEvent.AppStartEvent(scenario = scenario, eventTime = scenario.initialTime))

        // When
        manager.onTTFDEvent(
            event = ttfdEvent,
            datadogContext = fakeDatadogContext,
            writeScope = mockEventWriteScope,
            writer = mockWriter,
            rumContext = rumContext,
            customAttributes = fakeParentAttributes
        )
        manager.onTTIDEvent(
            event = ttidEvent,
            isSessionTracked = true,
            datadogContext = fakeDatadogContext,
            writeScope = mockEventWriteScope,
            writer = mockWriter,
            rumContext = rumContext,
            customAttributes = fakeParentAttributes
        )

        // Then
        argumentCaptor<VitalAppLaunchEvent> {
            verify(mockWriter, times(2)).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            verifyTTID(value = firstValue, info = info)
            verifyTTFD(
                value = secondValue,
                scenario = scenario,
                durationNs = ttfdEvent.eventTime.nanoTime - scenario.initialTime.nanoTime
            )
        }
    }

    @ParameterizedTest
    @MethodSource("testScenarios")
    fun `M not send TTID vital event W onTTIDEvent { duration is too large }`(
        scenario: RumStartupScenario,
        forge: Forge
    ) {
        // Given
        val info = RumTTIDInfo(
            scenario = scenario,
            durationNs = forge.aLong(
                min = RumAppStartupDetectorImpl.MAX_TTID_DURATION_NS + 1
            )
        )

        val ttidEvent = RumRawEvent.AppStartTTIDEvent(
            info = info,
            eventTime = scenario.initialTime
        )

        // When
        manager.onAppStartEvent(RumRawEvent.AppStartEvent(scenario = scenario, eventTime = scenario.initialTime))

        manager.onTTIDEvent(
            event = ttidEvent,
            isSessionTracked = true,
            datadogContext = fakeDatadogContext,
            writeScope = mockEventWriteScope,
            writer = mockWriter,
            rumContext = rumContext,
            customAttributes = fakeParentAttributes
        )

        // Then
        verifyNoInteractions(mockWriter)

        mockInternalLogger.verifyLog(
            level = InternalLogger.Level.WARN,
            targets = listOf(InternalLogger.Target.USER, InternalLogger.Target.TELEMETRY),
            message = RumSessionScopeStartupManagerImpl.TTID_TOO_LARGE_MESSAGE,
            throwable = null,
            onlyOnce = false,
            additionalProperties = mapOf(
                RumAppStartupTelemetryReporterImpl.KEY_DURATION_NS to info.durationNs,
                RumAppStartupTelemetryReporterImpl.KEY_SCENARIO to scenario.name
            )
        )
    }

    @ParameterizedTest
    @MethodSource("testScenarios")
    fun `M not send TTFD vital event W onTTFDEvent { duration is too large }`(
        scenario: RumStartupScenario,
        forge: Forge
    ) {
        // Given
        val info = RumTTIDInfo(
            scenario = scenario,
            durationNs = forge.aLong(min = 0, max = 10000)
        )

        val ttidEvent = RumRawEvent.AppStartTTIDEvent(info = info, eventTime = scenario.initialTime)

        val ttfdEvent = forge.createTTFDEvent(
            initialTime = scenario.initialTime,
            offsetNs = RumSessionScopeStartupManagerImpl.MAX_TTFD_DURATION_NS + 1
        )

        // When
        manager.onAppStartEvent(RumRawEvent.AppStartEvent(scenario = scenario, eventTime = scenario.initialTime))

        manager.onTTIDEvent(
            event = ttidEvent,
            isSessionTracked = true,
            datadogContext = fakeDatadogContext,
            writeScope = mockEventWriteScope,
            writer = mockWriter,
            rumContext = rumContext,
            customAttributes = fakeParentAttributes
        )

        manager.onTTFDEvent(
            event = ttfdEvent,
            datadogContext = fakeDatadogContext,
            writeScope = mockEventWriteScope,
            writer = mockWriter,
            rumContext = rumContext,
            customAttributes = fakeParentAttributes
        )

        // Then
        inOrder(mockWriter) {
            argumentCaptor<VitalAppLaunchEvent> {
                verify(mockWriter, times(1)).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
                verifyTTID(value = firstValue, info = info)
            }
            verifyNoMoreInteractions()
        }

        mockInternalLogger.verifyLog(
            level = InternalLogger.Level.WARN,
            targets = listOf(InternalLogger.Target.USER, InternalLogger.Target.TELEMETRY),
            message = RumSessionScopeStartupManagerImpl.TTFD_TOO_LARGE_MESSAGE,
            throwable = null,
            onlyOnce = false,
            additionalProperties = mapOf(
                RumAppStartupTelemetryReporterImpl.KEY_DURATION_NS to
                    RumSessionScopeStartupManagerImpl.MAX_TTFD_DURATION_NS + 1,
                RumAppStartupTelemetryReporterImpl.KEY_SCENARIO to scenario.name
            ),
            mode = atLeastOnce()
        )
    }

    private fun verifyTTID(value: VitalAppLaunchEvent, info: RumTTIDInfo) {
        assertThat(value).apply {
            hasDate(info.scenario.initialTime.timestamp + fakeTimeInfo.serverTimeOffsetMs)
            hasApplicationId(rumContext.applicationId)
            containsExactlyContextAttributes(fakeParentAttributes)
            hasStartReason(rumContext.sessionStartReason)
            hasSampleRate(fakeSampleRate)
            hasNoSyntheticsTest()
            hasSessionId(rumContext.sessionId)
            hasIsMainProcess(fakeDatadogContext.processInfo.isMainProcess)
            hasSessionTimeseries(rumContext.hasTimeseries)
            hasSessionType(
                fakeRumSessionType?.toVitalAppLaunch()
                    ?: VitalAppLaunchEvent.VitalAppLaunchEventSessionType.USER
            )
            hasNoSessionReplay()

            hasViewId(rumContext.viewId ?: RumContext.NULL_UUID)
            hasUrl(rumContext.viewUrl ?: "")
            hasName(rumContext.viewName)

            hasSource(fakeVitalSource)
            hasAccountInfo(fakeDatadogContext.accountInfo)
            hasUserInfo(fakeDatadogContext.userInfo)
            hasDeviceInfo(
                fakeDatadogContext.deviceInfo.deviceName,
                fakeDatadogContext.deviceInfo.deviceModel,
                fakeDatadogContext.deviceInfo.deviceBrand,
                fakeDatadogContext.deviceInfo.deviceType.toVitalAppLaunchSchemaType(),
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
            hasVersion(fakeDatadogContext.version)
            hasServiceName(fakeDatadogContext.service)
            hasDDTags(DdTagsUtils.toDdTagsString(fakeDatadogContext))
                .apply {
                    if (fakeDatadogContext.featuresContext.containsKey(Feature.PROFILING_FEATURE_NAME)) {
                        hasProfilingStatus(VitalAppLaunchEvent.ProfilingStatus.RUNNING)
                    } else {
                        hasNoProfilingStatus()
                    }
                }
            hasNoProfilingErrorReason()
        }

        val vital = value.vital

        assertThat(vital).apply {
            hasName("time_to_initial_display")
            hasDescription(null)
            hasAppLaunchMetric(VitalAppLaunchEvent.AppLaunchMetric.TTID)
            hasDuration(info.durationNs)
            hasStartupType(info.scenario.toVitalAppLaunchStartupType())
            hasPrewarmed(null)
            hasSavedInstanceStateBundle(info.scenario.hasSavedInstanceStateBundle)
        }
    }

    private fun verifyTTFD(
        value: VitalAppLaunchEvent,
        scenario: RumStartupScenario,
        durationNs: Long
    ) {
        assertThat(value).apply {
            hasDate(scenario.initialTime.timestamp + fakeTimeInfo.serverTimeOffsetMs)
            hasApplicationId(rumContext.applicationId)
            containsExactlyContextAttributes(fakeParentAttributes)
            hasStartReason(rumContext.sessionStartReason)
            hasSampleRate(fakeSampleRate)
            hasNoSyntheticsTest()
            hasSessionId(rumContext.sessionId)
            hasIsMainProcess(fakeDatadogContext.processInfo.isMainProcess)
            hasSessionTimeseries(rumContext.hasTimeseries)
            hasSessionType(
                fakeRumSessionType?.toVitalAppLaunch()
                    ?: VitalAppLaunchEvent.VitalAppLaunchEventSessionType.USER
            )
            hasNoSessionReplay()

            hasViewId(rumContext.viewId ?: RumContext.NULL_UUID)
            hasUrl(rumContext.viewUrl ?: "")
            hasName(rumContext.viewName)

            hasSource(fakeVitalSource)
            hasAccountInfo(fakeDatadogContext.accountInfo)
            hasUserInfo(fakeDatadogContext.userInfo)
            hasDeviceInfo(
                fakeDatadogContext.deviceInfo.deviceName,
                fakeDatadogContext.deviceInfo.deviceModel,
                fakeDatadogContext.deviceInfo.deviceBrand,
                fakeDatadogContext.deviceInfo.deviceType.toVitalAppLaunchSchemaType(),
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
            hasVersion(fakeDatadogContext.version)
            hasServiceName(fakeDatadogContext.service)
            hasDDTags(DdTagsUtils.toDdTagsString(fakeDatadogContext))
                .apply {
                    if (fakeDatadogContext.featuresContext.containsKey(Feature.PROFILING_FEATURE_NAME)) {
                        hasProfilingStatus(VitalAppLaunchEvent.ProfilingStatus.RUNNING)
                    } else {
                        hasNoProfilingStatus()
                    }
                }
            hasNoProfilingErrorReason()
        }

        val vital = value.vital

        assertThat(vital).apply {
            hasName("time_to_full_display")
            hasDescription(null)
            hasAppLaunchMetric(VitalAppLaunchEvent.AppLaunchMetric.TTFD)
            hasDuration(durationNs)
            hasStartupType(scenario.toVitalAppLaunchStartupType())
            hasPrewarmed(null)
            hasSavedInstanceStateBundle(scenario.hasSavedInstanceStateBundle)
        }
    }

    companion object {
        @JvmStatic
        fun testScenarios(): List<RumStartupScenario> {
            val forge = Forge().apply {
                Configurator().configure(this)
            }

            val weakActivity = WeakReference(mock<Activity>())

            return forge.testRumStartupScenarios(weakActivity)
        }

        @JvmStatic
        fun testScenariosPairs(): Stream<Arguments> {
            val forge = Forge().apply {
                Configurator().configure(this)
            }

            val weakActivity = WeakReference(mock<Activity>())

            val scenarios = forge.testRumStartupScenarios(weakActivity)

            return scenarios
                .flatMap { scenario1 ->
                    scenarios.map { scenario2 ->
                        Arguments.of(scenario1, scenario2)
                    }
                }
                .stream()
        }
    }

    private fun Forge.createTTFDEvent(
        initialTime: Time,
        offsetNs: Long = aLong(min = 0, max = 10000)
    ): RumRawEvent.AppStartTTFDEvent {
        val offsetMs = TimeUnit.NANOSECONDS.toMillis(offsetNs)

        return RumRawEvent.AppStartTTFDEvent(
            eventTime = Time(
                timestamp = initialTime.timestamp + offsetMs,
                nanoTime = initialTime.nanoTime + offsetNs
            )
        )
    }
}
