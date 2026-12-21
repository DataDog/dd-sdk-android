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
import com.datadog.android.core.InternalSdkCore
import com.datadog.android.core.internal.net.FirstPartyHostHeaderTypeResolver
import com.datadog.android.internal.attributes.ViewScopeInstrumentationType
import com.datadog.android.internal.rum.RumContext
import com.datadog.android.internal.rum.RumViewType
import com.datadog.android.rum.RumActionType
import com.datadog.android.rum.RumAttributes
import com.datadog.android.rum.RumErrorSource
import com.datadog.android.rum.RumResourceMethod
import com.datadog.android.rum.RumSessionType
import com.datadog.android.rum.assertj.ActionEventAssert.Companion.assertThat
import com.datadog.android.rum.assertj.ErrorEventAssert.Companion.assertThat
import com.datadog.android.rum.assertj.LongTaskEventAssert.Companion.assertThat
import com.datadog.android.rum.assertj.ViewEventAssert.Companion.assertThat
import com.datadog.android.rum.event.ViewEventMapper
import com.datadog.android.rum.internal.FeaturesContextResolver
import com.datadog.android.rum.internal.domain.InfoProvider
import com.datadog.android.rum.internal.domain.Time
import com.datadog.android.rum.internal.domain.accessibility.AccessibilityInfo
import com.datadog.android.rum.internal.domain.battery.BatteryInfo
import com.datadog.android.rum.internal.domain.display.DisplayInfo
import com.datadog.android.rum.internal.instrumentation.insights.InsightsCollector
import com.datadog.android.rum.internal.metric.SessionMetricDispatcher
import com.datadog.android.rum.internal.metric.ViewEndedMetricDispatcher
import com.datadog.android.rum.internal.metric.ViewInitializationMetricsState
import com.datadog.android.rum.internal.metric.ViewMetricDispatcher
import com.datadog.android.rum.internal.metric.interactiontonextview.InteractionToNextViewMetricResolver
import com.datadog.android.rum.internal.metric.networksettled.NetworkSettledMetricResolver
import com.datadog.android.rum.internal.metric.slowframes.SlowFramesListener
import com.datadog.android.rum.internal.vitals.VitalMonitor
import com.datadog.android.rum.model.ActionEvent
import com.datadog.android.rum.model.ErrorEvent
import com.datadog.android.rum.model.LongTaskEvent
import com.datadog.android.rum.model.ViewEvent
import com.datadog.android.rum.utils.config.GlobalRumMonitorTestConfiguration
import com.datadog.android.rum.utils.forge.Configurator
import com.datadog.tools.unit.annotations.TestConfigurationsProvider
import com.datadog.tools.unit.extensions.TestConfigurationExtension
import com.datadog.tools.unit.extensions.config.TestConfiguration
import com.datadog.tools.unit.forge.exhaustiveAttributes
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.AdvancedForgery
import fr.xgouchet.elmyr.annotation.BoolForgery
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.annotation.MapForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.annotation.StringForgeryType
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.UUID
import kotlin.math.max
import kotlin.math.min

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class),
    ExtendWith(TestConfigurationExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(Configurator::class)
internal class RumViewScopeAttributePropagationTest {

    lateinit var testedScope: RumViewScope

    @Mock
    lateinit var mockParentScope: RumScope

    @Mock
    lateinit var mockWriter: DataWriter<Any>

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
    lateinit var mockResolver: FirstPartyHostHeaderTypeResolver

    @Mock
    lateinit var mockCpuVitalMonitor: VitalMonitor

    @Mock
    lateinit var mockMemoryVitalMonitor: VitalMonitor

    @Mock
    lateinit var mockFrameRateVitalMonitor: VitalMonitor

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @Mock
    lateinit var mockRumFeatureScope: FeatureScope

    @Mock
    lateinit var mockEventWriteScope: EventWriteScope

    @Mock
    lateinit var mockEventBatchWriter: EventBatchWriter

    @Mock
    lateinit var mockSlowFramesListener: SlowFramesListener

    @Forgery
    lateinit var fakeKey: RumScopeKey

    lateinit var fakeParentAttributes: Map<String, Any?>

    lateinit var fakeViewAttributes: Map<String, Any?>

    lateinit var fakeChildAttributes: Map<String, Any?>

    @Forgery
    lateinit var fakeParentContext: RumContext

    @Forgery
    lateinit var fakeEventTime: Time

    lateinit var fakeEvent: RumRawEvent

    @Forgery
    lateinit var fakeTimeInfoAtScopeStart: TimeInfo

    @Forgery
    lateinit var fakeNetworkInfoAtScopeStart: NetworkInfo

    @Forgery
    lateinit var fakeDatadogContext: DatadogContext

    @StringForgery(regex = "http(s?)://[a-z]+\\.com/[a-z]+")
    lateinit var fakeResourceUrl: String

    @StringForgery
    lateinit var fakeResourceKey: String

    @Forgery
    lateinit var fakeResourceUuid: UUID

    @BoolForgery
    var fakeHasReplay: Boolean = false

    @Mock
    lateinit var mockFeaturesContextResolver: FeaturesContextResolver

    @Mock
    lateinit var mockViewChangedListener: RumViewChangedListener

    @Mock
    lateinit var mockSessionEndedMetricDispatcher: SessionMetricDispatcher

    @Mock
    lateinit var mockNetworkSettledMetricResolver: NetworkSettledMetricResolver

    @Mock
    lateinit var mockInteractionToNextViewMetricResolver: InteractionToNextViewMetricResolver

    @Mock
    lateinit var mockViewEndedMetricDispatcher: ViewEndedMetricDispatcher

    @Forgery
    lateinit var fakeTnsState: ViewInitializationMetricsState

    @Forgery
    lateinit var fakeInvState: ViewInitializationMetricsState

    private var fakeNetworkSettledMetricValue: Long? = null
    private var fakeInteractionToNextViewMetricValue: Long? = null

    @BoolForgery
    var fakeTrackFrustrations: Boolean = true

    private var fakeRumSessionType: RumSessionType? = null

    private var fakeSampleRate: Float = 0.0f

    @BeforeEach
    fun `set up`(forge: Forge) {
        val fakeBrightness = forge.aFloat(0f, 255f)
        val fakeBatteryLevel = forge.aFloat(0f, 100f)
        val fakeLowPowerMode = forge.aBool()
        fakeNetworkSettledMetricValue = forge.aNullable { aPositiveLong() }
        fakeRumSessionType = forge.aNullable { aValueFrom(RumSessionType::class.java) }
        fakeInteractionToNextViewMetricValue = forge.aNullable { aPositiveLong() }
        whenever(mockNetworkSettledMetricResolver.resolveMetric()) doReturn fakeNetworkSettledMetricValue
        whenever(mockNetworkSettledMetricResolver.getState()) doReturn fakeTnsState
        whenever(mockInteractionToNextViewMetricResolver.getState(any())) doReturn fakeInvState
        whenever(mockInteractionToNextViewMetricResolver.resolveMetric(any())) doReturn
            fakeInteractionToNextViewMetricValue

        fakeDatadogContext = fakeDatadogContext.copy(
            source = forge.aValueFrom(ViewEvent.ViewEventSource::class.java).toJson().asString
        )

        fakeParentContext =
            fakeParentContext.copy(syntheticsTestId = null, syntheticsResultId = null)

        val maxLimit = max(Long.MAX_VALUE - fakeEventTime.timestamp, Long.MAX_VALUE)
        val minLimit = min(-fakeEventTime.timestamp, maxLimit)
        fakeSampleRate = forge.aFloat(min = 0.0f, max = 100.0f)

        fakeDatadogContext = fakeDatadogContext.copy(
            time = fakeTimeInfoAtScopeStart.copy(
                serverTimeOffsetMs = forge.aLong(min = minLimit, max = maxLimit)
            )
        )
        fakeParentAttributes = forge.exhaustiveAttributes()
        fakeViewAttributes = forge.exhaustiveAttributes()
        fakeChildAttributes = forge.exhaustiveAttributes()
        fakeKey = forge.getForgery()

        whenever(mockParentScope.getRumContext()) doReturn fakeParentContext
        whenever(mockParentScope.getCustomAttributes()) doReturn fakeParentAttributes.toMutableMap()

        whenever(rumMonitor.mockSdkCore.getFeature(Feature.RUM_FEATURE_NAME)) doReturn mockRumFeatureScope
        whenever(rumMonitor.mockSdkCore.time) doReturn fakeTimeInfoAtScopeStart
        whenever(rumMonitor.mockSdkCore.networkInfo) doReturn fakeNetworkInfoAtScopeStart
        whenever(rumMonitor.mockSdkCore.internalLogger) doReturn mockInternalLogger

        whenever(mockRumFeatureScope.withWriteContext(any(), any())) doAnswer {
            val callback = it.getArgument<(DatadogContext, EventWriteScope) -> Unit>(1)
            callback.invoke(fakeDatadogContext, mockEventWriteScope)
        }
        whenever(mockEventWriteScope.invoke(any())) doAnswer {
            val callback = it.getArgument<(EventBatchWriter) -> Unit>(0)
            callback.invoke(mockEventBatchWriter)
        }
        whenever(mockWriter.write(eq(mockEventBatchWriter), any(), any())) doReturn true
        whenever(mockRumViewEventWriter.writeViewEvent(any(), any(), any(), any(), any())) doAnswer {
            val viewEvent = it.getArgument<ViewEvent>(0)
            val writer = it.getArgument<DataWriter<Any>>(3)
            val eventType = it.getArgument<EventType>(4)
            writer.write(mockEventBatchWriter, viewEvent, eventType)
            Unit
        }
        whenever(mockAccessibilityInfoProvider.getState()) doReturn mock()
        whenever(mockBatteryInfoProvider.getState()) doReturn BatteryInfo(
            batteryLevel = fakeBatteryLevel,
            lowPowerMode = fakeLowPowerMode
        )
        whenever(mockDisplayInfoProvider.getState()) doReturn DisplayInfo(
            screenBrightness = fakeBrightness
        )
    }

    // region Propagate parent attributes in View Event

    @Test
    fun `M send event with original parent attributes W handleEvent(StopView+ErrorSent) on active view`(
        @StringForgery fakeAttrKey: String,
        @StringForgery fakeAttrValue: String
    ) {
        // Given
        val expectedAttributes = mutableMapOf<String, Any?>()
        expectedAttributes.putAll(fakeParentAttributes)
        expectedAttributes.putAll(fakeViewAttributes)
        testedScope = newRumViewScope(initialAttributes = fakeViewAttributes)
        val fakeEvent = RumRawEvent.ErrorSent(testedScope.viewId, eventTime = fakeEventTime)

        // When
        testedScope.handleEvent(
            RumRawEvent.StopView(fakeKey, emptyMap(), eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )
        whenever(mockParentScope.getCustomAttributes()) doReturn fakeParentAttributes + (fakeAttrKey to fakeAttrValue)
        testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter, times(2)).write(
                eq(mockEventBatchWriter),
                capture(),
                eq(EventType.DEFAULT)
            )
            assertThat(lastValue)
                .containsExactlyContextAttributes(expectedAttributes)
        }
    }

    @Test
    fun `M send event with added view attributes W handleEvent(AddViewAttributes+StopView) on active view`() {
        // Given
        val expectedAttributes = mutableMapOf<String, Any?>()
        expectedAttributes.putAll(fakeParentAttributes)
        expectedAttributes.putAll(fakeViewAttributes)
        testedScope = newRumViewScope(initialAttributes = emptyMap())

        // When
        val result = testedScope.handleEvent(
            RumRawEvent.AddViewAttributes(fakeViewAttributes, eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        testedScope.handleEvent(
            RumRawEvent.StopView(testedScope.key, emptyMap(), eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .containsExactlyContextAttributes(expectedAttributes)
        }
        assertThat(result).isNotNull()
    }

    @Test
    fun `M send event without removed view attributes W handleEvent(AddViewAttributes+StopView) on active view`(
        @MapForgery(
            key = AdvancedForgery(string = [StringForgery(StringForgeryType.ALPHABETICAL)]),
            value = AdvancedForgery(string = [StringForgery()])
        ) fakeViewAttributes: Map<String, String>
    ) {
        // Given
        val expectedAttributes = mutableMapOf<String, Any?>()
        expectedAttributes.putAll(fakeParentAttributes)
        testedScope = newRumViewScope(initialAttributes = fakeViewAttributes)

        // When
        val result = testedScope.handleEvent(
            RumRawEvent.RemoveViewAttributes(fakeViewAttributes.keys, eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        testedScope.handleEvent(
            RumRawEvent.StopView(testedScope.key, emptyMap(), eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .containsExactlyContextAttributes(expectedAttributes)
        }
        assertThat(result).isNotNull()
    }

    // endregion

    // region Propagate parent attributes in Error Event

    @Test
    fun `M send event with parent attributes W handleEvent(AddError) on active view`(
        @StringForgery fakeMessage: String,
        @Forgery fakeSource: RumErrorSource,
        @Forgery fakeThrowable: Throwable?,
        @StringForgery fakeStacktrace: String?,
        @BoolForgery fakeIsFatal: Boolean,
        @StringForgery fakeType: String?
    ) {
        // Given
        val expectedAttributes = mutableMapOf<String, Any?>()
        expectedAttributes.putAll(fakeParentAttributes)
        expectedAttributes.putAll(fakeChildAttributes)
        testedScope = newRumViewScope(initialAttributes = emptyMap())
        val fakeEvent = RumRawEvent.AddError(
            message = fakeMessage,
            source = fakeSource,
            throwable = fakeThrowable,
            stacktrace = fakeStacktrace,
            isFatal = fakeIsFatal,
            attributes = fakeChildAttributes,
            type = fakeType,
            threads = emptyList(),
            eventTime = fakeEventTime
        )

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        val expectedType = if (fakeIsFatal) EventType.CRASH else EventType.DEFAULT
        argumentCaptor<ErrorEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(expectedType))
            assertThat(lastValue)
                .containsExactlyContextAttributes(expectedAttributes)
        }
        assertThat(result).isNotNull()
    }

    @Test
    fun `M send event with both parent and view attributes W handleEvent(AddError) on active view`(
        @StringForgery fakeMessage: String,
        @Forgery fakeSource: RumErrorSource,
        @Forgery fakeThrowable: Throwable?,
        @StringForgery fakeStacktrace: String?,
        @BoolForgery fakeIsFatal: Boolean,
        @StringForgery fakeType: String?
    ) {
        // Given
        val expectedAttributes = mutableMapOf<String, Any?>()
        expectedAttributes.putAll(fakeParentAttributes)
        expectedAttributes.putAll(fakeViewAttributes)
        expectedAttributes.putAll(fakeChildAttributes)
        testedScope = newRumViewScope(initialAttributes = fakeViewAttributes)
        val fakeEvent = RumRawEvent.AddError(
            message = fakeMessage,
            source = fakeSource,
            throwable = fakeThrowable,
            stacktrace = fakeStacktrace,
            isFatal = fakeIsFatal,
            attributes = fakeChildAttributes,
            type = fakeType,
            threads = emptyList(),
            eventTime = fakeEventTime
        )

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        val expectedType = if (fakeIsFatal) EventType.CRASH else EventType.DEFAULT
        argumentCaptor<ErrorEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(expectedType))
            assertThat(lastValue)
                .containsExactlyContextAttributes(expectedAttributes)
        }
        assertThat(result).isNotNull()
    }

    @Test
    fun `M send event with overridden parent attributes W handleEvent(AddError) on active view`(
        @StringForgery fakeMessage: String,
        @Forgery fakeSource: RumErrorSource,
        @Forgery fakeThrowable: Throwable?,
        @StringForgery fakeStacktrace: String?,
        @BoolForgery fakeIsFatal: Boolean,
        @StringForgery fakeType: String?,
        forge: Forge
    ) {
        // Given
        val overriddenAttributes =
            fakeParentAttributes.map { it.key to (forge.aString() as? Any) }.toMap()
        val expectedAttributes = overriddenAttributes.toMutableMap()
        expectedAttributes.putAll(fakeChildAttributes)
        testedScope = newRumViewScope(initialAttributes = overriddenAttributes)
        val fakeEvent = RumRawEvent.AddError(
            message = fakeMessage,
            source = fakeSource,
            throwable = fakeThrowable,
            stacktrace = fakeStacktrace,
            isFatal = fakeIsFatal,
            attributes = fakeChildAttributes,
            type = fakeType,
            threads = emptyList(),
            eventTime = fakeEventTime
        )

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        val expectedType = if (fakeIsFatal) EventType.CRASH else EventType.DEFAULT
        argumentCaptor<ErrorEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(expectedType))
            assertThat(lastValue)
                .containsExactlyContextAttributes(expectedAttributes)
        }
        assertThat(result).isNotNull()
    }

    // endregion

    // region Propagate parent attributes in Long Task Events

    @Test
    fun `M send event with parent attributes W handleEvent(AddLongTask) on active view`(
        @LongForgery(0) fakeDuration: Long,
        @StringForgery fakeTarget: String
    ) {
        // Given
        val expectedAttributes = mutableMapOf<String, Any?>()
        expectedAttributes.putAll(fakeParentAttributes)
        expectedAttributes.put(RumAttributes.LONG_TASK_TARGET, fakeTarget)
        testedScope = newRumViewScope(initialAttributes = emptyMap())
        val fakeEvent = RumRawEvent.AddLongTask(fakeDuration, fakeTarget, eventTime = fakeEventTime)

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<LongTaskEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .containsExactlyContextAttributes(expectedAttributes)
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isNotNull()
    }

    @Test
    fun `M send event with both parent and view attributes W handleEvent(AddLongTask) on active view`(
        @LongForgery(0) fakeDuration: Long,
        @StringForgery fakeTarget: String
    ) {
        // Given
        val expectedAttributes = mutableMapOf<String, Any?>()
        expectedAttributes.putAll(fakeParentAttributes)
        expectedAttributes.putAll(fakeViewAttributes)
        expectedAttributes.put(RumAttributes.LONG_TASK_TARGET, fakeTarget)
        testedScope = newRumViewScope(initialAttributes = fakeViewAttributes)
        val fakeEvent = RumRawEvent.AddLongTask(fakeDuration, fakeTarget, eventTime = fakeEventTime)

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<LongTaskEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .containsExactlyContextAttributes(expectedAttributes)
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isNotNull()
    }

    @Test
    fun `M send event with overridden parent attributes W handleEvent(AddLongTask) on active view`(
        @LongForgery(0) fakeDuration: Long,
        @StringForgery fakeTarget: String,
        forge: Forge
    ) {
        // Given
        val overriddenAttributes = fakeParentAttributes.map { it.key to forge.aString() }.toMap()
        val expectedAttributes = overriddenAttributes.toMutableMap()
        expectedAttributes.put(RumAttributes.LONG_TASK_TARGET, fakeTarget)
        testedScope = newRumViewScope(initialAttributes = overriddenAttributes)
        val fakeEvent = RumRawEvent.AddLongTask(fakeDuration, fakeTarget, eventTime = fakeEventTime)

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<LongTaskEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .containsExactlyContextAttributes(expectedAttributes)
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isNotNull()
    }

    @Test
    fun `M send event with event attributes W handleEvent(AddLongTask) on active view`(
        @LongForgery(0) fakeDuration: Long,
        @StringForgery fakeTarget: String,
        forge: Forge
    ) {
        // Given
        val fakeEventAttributes = forge.exhaustiveAttributes(excludedKeys = fakeViewAttributes.keys)
        val expectedAttributes = mutableMapOf<String, Any?>()
        expectedAttributes.putAll(fakeParentAttributes)
        expectedAttributes.putAll(fakeViewAttributes)
        expectedAttributes.putAll(fakeEventAttributes)
        expectedAttributes.put(RumAttributes.LONG_TASK_TARGET, fakeTarget)
        testedScope = newRumViewScope(initialAttributes = fakeViewAttributes)
        val fakeEvent = RumRawEvent.AddLongTask(
            fakeDuration,
            fakeTarget,
            eventTime = fakeEventTime,
            attributes = fakeEventAttributes
        )

        // When
        val result = testedScope.handleEvent(fakeEvent, fakeDatadogContext, mockEventWriteScope, mockWriter)

        // Then
        argumentCaptor<LongTaskEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .containsExactlyContextAttributes(expectedAttributes)
        }
        verifyNoMoreInteractions(mockWriter)
        assertThat(result).isNotNull()
    }

    // endregion

    @Test
    fun `M copy parent custom attributes to memoizedParentAttributes W handleEvent(StopView)`(
        forge: Forge
    ) {
        // Given
        val parentAttributes = forge.exhaustiveAttributes(excludedKeys = fakeViewAttributes.keys)
        val newParentAttributes = forge.exhaustiveAttributes(excludedKeys = parentAttributes.keys)
        whenever(mockParentScope.getCustomAttributes()) doReturn parentAttributes.toMutableMap()
        testedScope = newRumViewScope()

        // When
        testedScope.handleEvent(
            RumRawEvent.StopView(fakeKey, emptyMap(), eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then - change parent attributes after stopping
        whenever(mockParentScope.getCustomAttributes()) doReturn newParentAttributes.toMutableMap()
        val customAttributes = testedScope.getCustomAttributes()
        val expectedAttributes = mutableMapOf<String, Any?>()
        expectedAttributes.putAll(parentAttributes)
        expectedAttributes.putAll(fakeViewAttributes)

        // Verify that memoized parent attributes are used (original parent attributes, not new ones)
        assertThat(customAttributes)
            .containsExactlyInAnyOrderEntriesOf(expectedAttributes)
    }

    @Test
    fun `M copy parent custom attributes to memoizedParentAttributes W handleEvent(StartView)`(
        forge: Forge
    ) {
        // Given
        val parentAttributes = forge.exhaustiveAttributes(excludedKeys = fakeViewAttributes.keys)
        val newParentAttributes = forge.exhaustiveAttributes(excludedKeys = parentAttributes.keys)
        val newViewKey: RumScopeKey = forge.getForgery()
        whenever(mockParentScope.getCustomAttributes()) doReturn parentAttributes.toMutableMap()
        testedScope = newRumViewScope()

        // When
        testedScope.handleEvent(
            RumRawEvent.StartView(newViewKey, emptyMap(), eventTime = fakeEventTime, instrumentationType = null),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then - change parent attributes after stopping
        whenever(mockParentScope.getCustomAttributes()) doReturn newParentAttributes.toMutableMap()
        val customAttributes = testedScope.getCustomAttributes()
        val expectedAttributes = mutableMapOf<String, Any?>()
        expectedAttributes.putAll(parentAttributes)
        expectedAttributes.putAll(fakeViewAttributes)

        // Verify that memoized parent attributes are used (original parent attributes, not new ones)
        assertThat(customAttributes)
            .containsExactlyInAnyOrderEntriesOf(expectedAttributes)
    }

    @Test
    fun `M copy parent custom attributes to memoizedParentAttributes W handleEvent(StopSession)`(
        forge: Forge
    ) {
        // Given
        val parentAttributes = forge.exhaustiveAttributes(excludedKeys = fakeViewAttributes.keys)
        val newParentAttributes = forge.exhaustiveAttributes(excludedKeys = parentAttributes.keys)
        whenever(mockParentScope.getCustomAttributes()) doReturn parentAttributes.toMutableMap()
        testedScope = newRumViewScope()

        // When
        testedScope.handleEvent(
            RumRawEvent.StopSession(eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        whenever(mockParentScope.getCustomAttributes()) doReturn newParentAttributes.toMutableMap()
        assertThat(testedScope.getCustomAttributes())
            .containsExactlyInAnyOrderEntriesOf(parentAttributes + fakeViewAttributes)
    }

    @Test
    fun `M send view event with parent attributes W handleEvent(StopSession)`() {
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
        argumentCaptor<ViewEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .containsExactlyContextAttributes(fakeParentAttributes + fakeViewAttributes)
        }
    }

    @Test
    fun `M send pending action event with parent attributes W handleEvent(StartAction+StopSession)`(
        @Forgery fakeActionType: RumActionType,
        @StringForgery fakeActionName: String
    ) {
        // Given
        testedScope = newRumViewScope()
        testedScope.handleEvent(
            RumRawEvent.StartAction(
                type = fakeActionType,
                name = fakeActionName,
                waitForStop = true,
                eventTime = fakeEventTime
            ),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // When
        testedScope.handleEvent(
            RumRawEvent.StopSession(eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        argumentCaptor<Any> {
            verify(mockWriter, times(2)).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(allValues.filterIsInstance<ActionEvent>().single())
                .containsExactlyContextAttributes(fakeParentAttributes + fakeViewAttributes)
        }
    }

    // region Stopped view

    @Test
    fun `M not leak view attributes W handleEvent(AddViewAttributes) after StopView + pending resource`() {
        // Given
        givenStoppedViewWithPendingResource(initialAttributes = emptyMap())

        // When
        testedScope.handleEvent(
            RumRawEvent.AddViewAttributes(fakeViewAttributes, eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )
        testedScope.handleEvent(
            RumRawEvent.ResourceSent(testedScope.viewId, fakeResourceUuid.toString(), 1L, eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter, atLeastOnce()).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue).containsExactlyContextAttributes(fakeParentAttributes)
        }
    }

    @Test
    fun `M not remove view attributes W handleEvent(RemoveViewAttributes) after StopView + pending resource`() {
        // Given
        givenStoppedViewWithPendingResource(initialAttributes = fakeViewAttributes)

        // When
        testedScope.handleEvent(
            RumRawEvent.RemoveViewAttributes(fakeViewAttributes.keys, eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )
        testedScope.handleEvent(
            RumRawEvent.ResourceSent(testedScope.viewId, fakeResourceUuid.toString(), 1L, eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        argumentCaptor<ViewEvent> {
            verify(mockWriter, atLeastOnce()).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(lastValue)
                .containsExactlyContextAttributes(fakeParentAttributes + fakeViewAttributes)
        }
    }

    // endregion

    // region View changed

    @Test
    fun `M notify attribute snapshots W handleEvent(AddViewAttributes) + handleEvent(RemoveViewAttributes)`(
        forge: Forge
    ) {
        // Given
        testedScope = newRumViewScope(initialAttributes = fakeViewAttributes)
        val fakeAddedAttributes = forge.exhaustiveAttributes(excludedKeys = fakeViewAttributes.keys)
        val fakeRemovedKeys = setOf(forge.anElementFrom(fakeViewAttributes.keys.toList()))

        // When
        testedScope.handleEvent(
            RumRawEvent.AddViewAttributes(fakeAddedAttributes, eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )
        testedScope.handleEvent(
            RumRawEvent.RemoveViewAttributes(fakeRemovedKeys, eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        argumentCaptor<RumViewInfo> {
            verify(mockViewChangedListener, times(2)).onViewChanged(capture())
            assertThat(firstValue.key).isEqualTo(fakeKey)
            assertThat(firstValue.isActive).isTrue()
            assertThat(firstValue.attributes).isEqualTo(fakeViewAttributes + fakeAddedAttributes)
            assertThat(secondValue.attributes)
                .isEqualTo((fakeViewAttributes + fakeAddedAttributes) - fakeRemovedKeys)
        }
    }

    @Test
    fun `M notify instrumentation type W handleEvent(AddViewAttributes)`(
        @Forgery fakeInstrumentationType: ViewScopeInstrumentationType.Native,
        forge: Forge
    ) {
        // Given
        testedScope = newRumViewScope(instrumentationType = fakeInstrumentationType)
        val fakeAddedAttributes = forge.exhaustiveAttributes(excludedKeys = fakeViewAttributes.keys)

        // When
        testedScope.handleEvent(
            RumRawEvent.AddViewAttributes(fakeAddedAttributes, eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )

        // Then
        argumentCaptor<RumViewInfo> {
            verify(mockViewChangedListener).onViewChanged(capture())
            assertThat(firstValue.instrumentationType).isEqualTo(fakeInstrumentationType)
        }
    }

    // endregion

    // region Helper

    private fun givenStoppedViewWithPendingResource(initialAttributes: Map<String, Any?>) {
        testedScope = newRumViewScope(initialAttributes = initialAttributes)
        testedScope.handleEvent(
            RumRawEvent.StartResource(
                fakeResourceKey,
                fakeResourceUrl,
                RumResourceMethod.GET,
                emptyMap(),
                eventTime = fakeEventTime
            ),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )
        testedScope.handleEvent(
            RumRawEvent.StopView(testedScope.key, emptyMap(), eventTime = fakeEventTime),
            fakeDatadogContext,
            mockEventWriteScope,
            mockWriter
        )
    }

    private fun newRumViewScope(
        parentScope: RumScope = mockParentScope,
        sdkCore: InternalSdkCore = rumMonitor.mockSdkCore,
        sessionEndedMetricDispatcher: SessionMetricDispatcher = mockSessionEndedMetricDispatcher,
        key: RumScopeKey = fakeKey,
        eventTime: Time = fakeEventTime,
        initialAttributes: Map<String, Any?> = fakeViewAttributes,
        instrumentationType: ViewScopeInstrumentationType? = null,
        viewChangedListener: RumViewChangedListener? = mockViewChangedListener,
        firstPartyHostHeaderTypeResolver: FirstPartyHostHeaderTypeResolver = mockResolver,
        cpuVitalMonitor: VitalMonitor = mockCpuVitalMonitor,
        memoryVitalMonitor: VitalMonitor = mockMemoryVitalMonitor,
        frameRateVitalMonitor: VitalMonitor = mockFrameRateVitalMonitor,
        featuresContextResolver: FeaturesContextResolver = mockFeaturesContextResolver,
        type: RumViewType = RumViewType.FOREGROUND,
        trackFrustrations: Boolean = fakeTrackFrustrations,
        sampleRate: Float = fakeSampleRate,
        interactionNextViewMetricResolver: InteractionToNextViewMetricResolver =
            mockInteractionToNextViewMetricResolver,
        networkSettledMetricResolver: NetworkSettledMetricResolver = mockNetworkSettledMetricResolver,
        viewEndedMetricDispatcher: ViewMetricDispatcher = mockViewEndedMetricDispatcher,
        slowFramesListener: SlowFramesListener = mockSlowFramesListener,
        rumSessionType: RumSessionType? = fakeRumSessionType,
        accessibilityInfoProvider: InfoProvider<AccessibilityInfo> = mockAccessibilityInfoProvider,
        batteryInfoProvider: InfoProvider<BatteryInfo> = mockBatteryInfoProvider,
        displayInfoProvider: InfoProvider<DisplayInfo> = mockDisplayInfoProvider,
        insightsCollector: InsightsCollector = mockInsightsCollector
    ) = RumViewScope(
        parentScope = parentScope,
        sdkCore = sdkCore,
        sessionEndedMetricDispatcher = sessionEndedMetricDispatcher,
        key = key,
        eventTime = eventTime,
        initialAttributes = initialAttributes,
        instrumentationType = instrumentationType,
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
        viewEndedMetricDispatcher = viewEndedMetricDispatcher,
        slowFramesListener = slowFramesListener,
        accessibilityInfoProvider = accessibilityInfoProvider,
        batteryInfoProvider = batteryInfoProvider,
        displayInfoProvider = displayInfoProvider,
        rumSessionTypeOverride = rumSessionType,
        insightsCollector = insightsCollector,
        rumViewEventWriterFactory = { mockRumViewEventWriter },
        heatmapIdentifierRegistry = null
    )

    // endregion

    companion object {
        val rumMonitor = GlobalRumMonitorTestConfiguration()

        @TestConfigurationsProvider
        @JvmStatic
        fun getTestConfigurations(): List<TestConfiguration> {
            return listOf(rumMonitor)
        }
    }
}
