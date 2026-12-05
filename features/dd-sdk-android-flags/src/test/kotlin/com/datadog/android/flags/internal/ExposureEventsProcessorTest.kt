/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal

import com.datadog.android.api.context.DatadogContext
import com.datadog.android.api.feature.EventWriteScope
import com.datadog.android.api.feature.Feature.Companion.FLAGS_FEATURE_NAME
import com.datadog.android.api.feature.FeatureScope
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.api.storage.EventBatchWriter
import com.datadog.android.flags.assertj.ExposureEventAssert.Companion.assertThatExposureEvent
import com.datadog.android.flags.internal.model.ExposureEvent
import com.datadog.android.flags.internal.model.PrecomputedFlag
import com.datadog.android.flags.internal.model.SplitFeature
import com.datadog.android.flags.internal.storage.RecordWriter
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.model.ResolutionReason
import com.datadog.android.flags.utils.forge.ForgeConfigurator
import com.datadog.android.internal.time.TimeProvider
import com.datadog.android.privacy.TrackingConsent
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.BoolForgery
import fr.xgouchet.elmyr.annotation.DoubleForgery
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.json.JSONObject
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeast
import org.mockito.kotlin.atMost
import org.mockito.kotlin.eq
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@ExtendWith(MockitoExtension::class, ForgeExtension::class)
@ForgeConfiguration(ForgeConfigurator::class)
@MockitoSettings(strictness = Strictness.LENIENT)
internal class ExposureEventsProcessorTest {

    @Mock
    lateinit var mockSdkCore: FeatureSdkCore

    @Mock
    lateinit var mockFlagsScope: FeatureScope

    @Mock
    lateinit var mockDatadogContext: DatadogContext

    @Mock
    lateinit var mockBatchWriter: EventBatchWriter

    @Mock
    lateinit var mockRecordWriter: RecordWriter

    @Mock
    lateinit var mockTimeProvider: TimeProvider

    @StringForgery
    lateinit var fakeFlagKey: String

    @StringForgery
    lateinit var fakeTargetingKey: String

    @StringForgery
    lateinit var fakeAllocationKey: String

    @StringForgery
    lateinit var fakeVariationKey: String

    private lateinit var testedProcessor: ExposureEventsProcessor
    private lateinit var fakeFlag: PrecomputedFlag

    @BeforeEach
    fun `set up`(forge: Forge) {
        whenever(mockSdkCore.getFeature(FLAGS_FEATURE_NAME)).thenReturn(mockFlagsScope)
        whenever(mockFlagsScope.withWriteContext(any(), any())).thenAnswer {
            val callback = it.getArgument<(DatadogContext, EventWriteScope) -> Unit>(1)
            callback(mockDatadogContext) { block -> block(mockBatchWriter) }
        }
        testedProcessor = grantedProcessor()
        fakeFlag = forge.getForgery<PrecomputedFlag>().copy(
            allocationKey = fakeAllocationKey,
            variationKey = fakeVariationKey
        )
    }

    private fun grantedProcessor(writer: RecordWriter = mockRecordWriter, writeEvents: Boolean = true) =
        ExposureEventsProcessor(writer, mockTimeProvider, mockSdkCore, writeEvents).apply {
            updateTrackingConsent(null, TrackingConsent.GRANTED)
        }

    @Test
    fun `M record without writing W processEvent() twice {feature unavailable}`() {
        // Given
        whenever(mockSdkCore.getFeature(FLAGS_FEATURE_NAME)).thenReturn(null)
        val context = EvaluationContext(targetingKey = fakeTargetingKey)

        // When
        val first = testedProcessor.processEvent(fakeFlagKey, context, fakeFlag)
        val second = testedProcessor.processEvent(fakeFlagKey, context, fakeFlag)

        // Then
        assertThat(first).isFalse()
        assertThat(second).isTrue()
        verifyNoInteractions(mockRecordWriter)
    }

    @Test
    fun `M report a new exposure then a repeat W processEvent() twice`() {
        // Given
        val fakeContext = EvaluationContext(targetingKey = fakeTargetingKey)

        // When
        val first = testedProcessor.processEvent(fakeFlagKey, fakeContext, fakeFlag)
        val second = testedProcessor.processEvent(fakeFlagKey, fakeContext, fakeFlag)

        // Then
        assertThat(first).isFalse()
        assertThat(second).isTrue()
        verify(mockRecordWriter).write(any(), eq(mockBatchWriter))
    }

    @Test
    fun `M write both exposures W admitExposure() {two evaluations captured a miss}`() {
        // Given
        val context = EvaluationContext(targetingKey = fakeTargetingKey)
        val firstVerdict = testedProcessor.isExposureRecorded(
            fakeFlagKey,
            context,
            fakeAllocationKey,
            fakeVariationKey,
            fakeFlag.serialId
        )
        val secondVerdict = testedProcessor.isExposureRecorded(
            fakeFlagKey,
            context,
            fakeAllocationKey,
            fakeVariationKey,
            fakeFlag.serialId
        )

        // When
        val firstAdmission = testedProcessor.admitExposure(
            fakeFlagKey,
            context,
            fakeAllocationKey,
            fakeVariationKey,
            fakeFlag.serialId,
            emptyMap()
        )
        val secondAdmission = testedProcessor.admitExposure(
            fakeFlagKey,
            context,
            fakeAllocationKey,
            fakeVariationKey,
            fakeFlag.serialId,
            emptyMap()
        )

        // Then
        assertThat(firstVerdict).isFalse()
        assertThat(secondVerdict).isFalse()
        assertThat(firstAdmission).isFalse()
        assertThat(secondAdmission).isFalse()
        verify(mockRecordWriter, times(2)).write(any(), eq(mockBatchWriter))
    }

    @ParameterizedTest
    @EnumSource(value = TrackingConsent::class, names = ["GRANTED", "PENDING"])
    fun `M report a new exposure only after denial ends W updateTrackingConsent() and processEvent()`(
        nextConsent: TrackingConsent
    ) {
        // Given
        val context = EvaluationContext(targetingKey = fakeTargetingKey)
        testedProcessor.processEvent(fakeFlagKey, context, fakeFlag)

        // When
        testedProcessor.updateTrackingConsent(TrackingConsent.GRANTED, TrackingConsent.NOT_GRANTED)
        val duringDenial = testedProcessor.processEvent(fakeFlagKey, context, fakeFlag)
        testedProcessor.updateTrackingConsent(TrackingConsent.NOT_GRANTED, nextConsent)
        val afterDenial = testedProcessor.processEvent(fakeFlagKey, context, fakeFlag)

        // Then
        assertThat(duringDenial).isTrue()
        assertThat(afterDenial).isFalse()
        verify(mockRecordWriter, times(2)).write(any(), eq(mockBatchWriter))
    }

    @Test
    fun `M report repeats W updateTrackingConsent() and processEvent() {consent changes without denial}`() {
        // Given
        val context = EvaluationContext(targetingKey = fakeTargetingKey)
        testedProcessor.processEvent(fakeFlagKey, context, fakeFlag)

        // When
        testedProcessor.updateTrackingConsent(TrackingConsent.GRANTED, TrackingConsent.PENDING)
        val afterPending = testedProcessor.processEvent(fakeFlagKey, context, fakeFlag)
        testedProcessor.updateTrackingConsent(TrackingConsent.PENDING, TrackingConsent.GRANTED)
        val afterGrant = testedProcessor.processEvent(fakeFlagKey, context, fakeFlag)

        // Then
        assertThat(afterPending).isTrue()
        assertThat(afterGrant).isTrue()
        verify(mockRecordWriter).write(any(), eq(mockBatchWriter))
    }

    @Test
    fun `M keep a startup cache entry until denial ends W updateTrackingConsent() and processEvent()`() {
        // Given
        val context = EvaluationContext(targetingKey = fakeTargetingKey)
        val processor = ExposureEventsProcessor(mockRecordWriter, mockTimeProvider, mockSdkCore, writeEvents = false)
        processor.processEvent(fakeFlagKey, context, fakeFlag)

        // When
        processor.updateTrackingConsent(null, TrackingConsent.NOT_GRANTED)
        val afterFirstObservation = processor.processEvent(fakeFlagKey, context, fakeFlag)
        processor.updateTrackingConsent(TrackingConsent.NOT_GRANTED, TrackingConsent.GRANTED)
        val afterGrant = processor.processEvent(fakeFlagKey, context, fakeFlag)

        // Then
        assertThat(afterFirstObservation).isTrue()
        assertThat(afterGrant).isFalse()
        verifyNoInteractions(mockRecordWriter)
    }

    @Test
    fun `M report a new exposure W processEvent() {variant or serial id changes}`(
        @StringForgery fakeOtherVariationKey: String,
        @LongForgery(min = 0L, max = Long.MAX_VALUE - 1) fakeSerialId: Long
    ) {
        // Given
        val fakeContext = EvaluationContext(targetingKey = fakeTargetingKey)
        val fakeFlagWithSerial = fakeFlag.copy(serialId = fakeSerialId)
        testedProcessor.processEvent(fakeFlagKey, fakeContext, fakeFlagWithSerial)

        // When
        val variantChanged = testedProcessor.processEvent(
            fakeFlagKey,
            fakeContext,
            fakeFlagWithSerial.copy(variationKey = fakeVariationKey + fakeOtherVariationKey)
        )
        val serialChanged = testedProcessor.processEvent(
            fakeFlagKey,
            fakeContext,
            fakeFlagWithSerial.copy(
                variationKey = fakeVariationKey + fakeOtherVariationKey,
                serialId = fakeSerialId + 1
            )
        )

        // Then
        assertThat(variantChanged).isFalse()
        assertThat(serialChanged).isFalse()
        verify(mockRecordWriter, times(3)).write(any(), eq(mockBatchWriter))
    }

    @Test
    fun `M record without building events W processEvent() twice {writeEvents false}`() {
        // Given
        val fakeContext = EvaluationContext(targetingKey = fakeTargetingKey)
        testedProcessor =
            grantedProcessor(writeEvents = false)

        // When
        val first = testedProcessor.processEvent(fakeFlagKey, fakeContext, fakeFlag)
        val second = testedProcessor.processEvent(fakeFlagKey, fakeContext, fakeFlag)

        // Then
        assertThat(first).isFalse()
        assertThat(second).isTrue()
        verifyNoInteractions(mockRecordWriter, mockTimeProvider)
    }

    @Test
    fun `M write only EXPOSURE features W processEvent() {split features}`(
        @StringForgery fakeHookValue: String,
        @DoubleForgery fakeExposureValue: Double,
        @BoolForgery fakeSharedValue: Boolean,
        @StringForgery fakeEvaluationValue: String
    ) {
        // Given
        val fakeContext = EvaluationContext(targetingKey = fakeTargetingKey)
        val flag = fakeFlag.copy(
            features = listOf(
                SplitFeature("hook", fakeHookValue, listOf("HOOK")),
                SplitFeature("exposure", fakeExposureValue, listOf("EXPOSURE", "FUTURE")),
                SplitFeature("both", fakeSharedValue, listOf("HOOK", "EXPOSURE")),
                SplitFeature("evaluation", fakeEvaluationValue, listOf("EVALUATION"))
            )
        )

        // When
        testedProcessor.processEvent(fakeFlagKey, fakeContext, flag)

        // Then
        val eventCaptor = argumentCaptor<ExposureEvent>()
        verify(mockRecordWriter).write(eventCaptor.capture(), eq(mockBatchWriter))
        assertThatExposureEvent(eventCaptor.firstValue)
            .hasFeatures(mapOf("exposure" to fakeExposureValue, "both" to fakeSharedValue))
    }

    @Test
    fun `M write no features W processEvent() {no EXPOSURE features}`(@StringForgery fakeHookValue: String) {
        // Given
        val fakeContext = EvaluationContext(targetingKey = fakeTargetingKey)
        val flag = fakeFlag.copy(features = listOf(SplitFeature("hook", fakeHookValue, listOf("HOOK"))))

        // When
        testedProcessor.processEvent(fakeFlagKey, fakeContext, flag)

        // Then
        val eventCaptor = argumentCaptor<ExposureEvent>()
        verify(mockRecordWriter).write(eventCaptor.capture(), eq(mockBatchWriter))
        assertThatExposureEvent(eventCaptor.firstValue).hasNoFeatures()
    }

    @Test
    fun `M report a repeat W processEvent() {only features change}`(
        @StringForgery fakeFirstValue: String,
        @StringForgery fakeSecondValue: String
    ) {
        // Given
        val fakeContext = EvaluationContext(targetingKey = fakeTargetingKey)
        testedProcessor.processEvent(
            fakeFlagKey,
            fakeContext,
            fakeFlag.copy(features = listOf(SplitFeature("exposure", fakeFirstValue, listOf("EXPOSURE"))))
        )

        // When
        val isRecorded = testedProcessor.processEvent(
            fakeFlagKey,
            fakeContext,
            fakeFlag.copy(features = listOf(SplitFeature("exposure", fakeSecondValue, listOf("EXPOSURE"))))
        )

        // Then
        assertThat(isRecorded).isTrue()
        verify(mockRecordWriter).write(any(), eq(mockBatchWriter))
    }

    // region processEvent

    @Test
    fun `M not process duplicate exposure W processEvent() { only reason changes from CACHED }`() {
        // Given
        val fakeContext = EvaluationContext(targetingKey = fakeTargetingKey)
        val fakeCachedFlag = fakeFlag.copy(reason = ResolutionReason.CACHED.name)
        val fakeNetworkFlag = fakeFlag.copy(reason = ResolutionReason.TARGETING_MATCH.name)

        // When
        testedProcessor.processEvent(fakeFlagKey, fakeContext, fakeCachedFlag)
        testedProcessor.processEvent(fakeFlagKey, fakeContext, fakeNetworkFlag)

        // Then
        verify(mockRecordWriter).write(any(), eq(mockBatchWriter))
    }

    @Test
    fun `M process exposure again W processEvent() { assignment cycles back }`() {
        // Given
        val fakeContext = EvaluationContext(targetingKey = fakeTargetingKey)
        val flagA = fakeFlag.copy(
            allocationKey = "allocation-a",
            variationKey = "variation-a"
        )
        val flagB = fakeFlag.copy(
            allocationKey = "allocation-b",
            variationKey = "variation-b"
        )

        // When
        testedProcessor.processEvent(fakeFlagKey, fakeContext, flagA)
        testedProcessor.processEvent(fakeFlagKey, fakeContext, flagB)
        testedProcessor.processEvent(fakeFlagKey, fakeContext, flagA)

        // Then
        val eventCaptor = argumentCaptor<ExposureEvent>()
        verify(mockRecordWriter, times(3)).write(eventCaptor.capture(), eq(mockBatchWriter))
        assertThat(eventCaptor.allValues.map { it.allocation.key }).containsExactly(
            "allocation-a",
            "allocation-b",
            "allocation-a"
        )
        assertThat(eventCaptor.allValues.map { it.variant.key }).containsExactly(
            "variation-a",
            "variation-b",
            "variation-a"
        )
    }

    @Test
    fun `M process different exposures W processEvent() { different flag keys }`(forge: Forge) {
        // Given
        val fakeContext = EvaluationContext(
            targetingKey = fakeTargetingKey,
            attributes = mapOf("user_id" to forge.anAlphabeticalString())
        )
        val anotherFlagKey = forge.anAlphabeticalString()

        // When
        testedProcessor.processEvent(fakeFlagKey, fakeContext, fakeFlag)
        testedProcessor.processEvent(anotherFlagKey, fakeContext, fakeFlag)

        // Then
        verify(mockRecordWriter, times(2)).write(any(), eq(mockBatchWriter))
    }

    @Test
    fun `M handle empty attributes W processEvent() { context with no attributes }`() {
        // Given
        val fakeContext = EvaluationContext(targetingKey = fakeTargetingKey)

        // When
        testedProcessor.processEvent(fakeFlagKey, fakeContext, fakeFlag)

        // Then
        val eventCaptor = argumentCaptor<ExposureEvent>()
        verify(mockRecordWriter).write(eventCaptor.capture(), eq(mockBatchWriter))

        val capturedEvent = eventCaptor.firstValue
        assertThat(capturedEvent.subject.id).isEqualTo(fakeTargetingKey)
        assertThat(capturedEvent.subject.attributes.additionalProperties).isEmpty()
    }

    @Test
    fun `M convert attribute values to strings W processEvent() { various attribute types }`(forge: Forge) {
        // Given
        val fakeContext = EvaluationContext(
            targetingKey = fakeTargetingKey,
            attributes = mapOf(
                "string_attr" to forge.anAlphabeticalString(),
                "int_attr" to forge.anInt().toString(),
                "bool_attr" to forge.aBool().toString(),
                "double_attr" to forge.aDouble().toString()
            )
        )

        // When
        testedProcessor.processEvent(fakeFlagKey, fakeContext, fakeFlag)

        // Then
        val eventCaptor = argumentCaptor<ExposureEvent>()
        verify(mockRecordWriter).write(eventCaptor.capture(), eq(mockBatchWriter))

        val capturedEvent = eventCaptor.firstValue
        capturedEvent.subject.attributes.additionalProperties.values.forEach { value ->
            assertThat(value).isInstanceOf(String::class.java)
        }
        assertThat(capturedEvent.subject.attributes.additionalProperties).hasSize(4)
    }

    @Test
    fun `M handle empty strings in parameters W processEvent() { empty flag key and keys }`() {
        // Given
        val emptyFlagKey = ""
        val contextWithEmptyTargeting = EvaluationContext(
            targetingKey = "",
            attributes = mapOf("attr" to "value")
        )
        val flagWithEmptyKeys = fakeFlag.copy(
            allocationKey = "",
            variationKey = ""
        )

        // When
        testedProcessor.processEvent(emptyFlagKey, contextWithEmptyTargeting, flagWithEmptyKeys)

        // Then
        val eventCaptor = argumentCaptor<ExposureEvent>()
        verify(mockRecordWriter).write(eventCaptor.capture(), eq(mockBatchWriter))

        val capturedEvent = eventCaptor.firstValue
        assertThat(capturedEvent.flag.key).isEmpty()
        assertThat(capturedEvent.allocation.key).isEmpty()
        assertThat(capturedEvent.variant.key).isEmpty()
        assertThat(capturedEvent.subject.id).isEmpty()
    }

    @Test
    fun `M maintain separate cache entries W processEvent() { same parameters but different order }`() {
        // Given
        val context1 = EvaluationContext(
            targetingKey = fakeTargetingKey,
            attributes = mapOf("attr1" to "value1", "attr2" to "value2")
        )
        val context2 = EvaluationContext(
            targetingKey = fakeTargetingKey,
            attributes = mapOf("attr2" to "value2", "attr1" to "value1") // Same attributes, different order
        )

        // When
        testedProcessor.processEvent(fakeFlagKey, context1, fakeFlag)
        testedProcessor.processEvent(fakeFlagKey, context2, fakeFlag)

        // Then
        verify(mockRecordWriter).write(any(), eq(mockBatchWriter))
    }

    @Test
    fun `M generate consistent timestamps W processEvent() { multiple calls }`(forge: Forge) {
        // Given
        val fakeContext1 = EvaluationContext(
            targetingKey = forge.anAlphabeticalString(),
            attributes = mapOf("user_id" to forge.anAlphabeticalString())
        )
        val fakeContext2 = EvaluationContext(
            targetingKey = forge.anAlphabeticalString(),
            attributes = mapOf("user_id" to forge.anAlphabeticalString())
        )

        val fakeTimestamp1 = forge.aPositiveLong()
        val fakeTimestamp2 = forge.aPositiveLong()
        whenever(mockTimeProvider.getDeviceTimestampMillis())
            .thenReturn(fakeTimestamp1)
            .thenReturn(fakeTimestamp2)

        // When
        testedProcessor.processEvent(fakeFlagKey, fakeContext1, fakeFlag)
        testedProcessor.processEvent(fakeFlagKey, fakeContext2, fakeFlag)

        // Then
        val eventCaptor = argumentCaptor<ExposureEvent>()
        verify(mockRecordWriter, times(2)).write(eventCaptor.capture(), eq(mockBatchWriter))

        val capturedEvents = eventCaptor.allValues
        assertThat(capturedEvents[0].timestamp).isEqualTo(fakeTimestamp1)
        assertThat(capturedEvents[1].timestamp).isEqualTo(fakeTimestamp2)
    }

    // endregion

    // region Cache Key Collision Prevention

    @Test
    fun `M prevent cache collision W processEvent() { components with separator characters }`(forge: Forge) {
        // Given
        val targetingKey1 = "user|123"
        val flagKey1 = "feature"
        val allocationKey1 = "allocation"
        val variationKey1 = "variation"

        val targetingKey2 = "user"
        val flagKey2 = "123|feature"
        val allocationKey2 = "allocation"
        val variationKey2 = "variation"

        val context1 = EvaluationContext(targetingKey = targetingKey1)
        val context2 = EvaluationContext(targetingKey = targetingKey2)

        val flag1 = PrecomputedFlag(
            variationType = forge.anAlphabeticalString(),
            variationValue = forge.anAlphabeticalString(),
            doLog = forge.aBool(),
            allocationKey = allocationKey1,
            variationKey = variationKey1,
            extraLogging = JSONObject(),
            reason = forge.anAlphabeticalString()
        )

        val flag2 = PrecomputedFlag(
            variationType = forge.anAlphabeticalString(),
            variationValue = forge.anAlphabeticalString(),
            doLog = forge.aBool(),
            allocationKey = allocationKey2,
            variationKey = variationKey2,
            extraLogging = JSONObject(),
            reason = forge.anAlphabeticalString()
        )

        // When
        testedProcessor.processEvent(flagKey1, context1, flag1)
        testedProcessor.processEvent(flagKey2, context2, flag2)

        // Then
        verify(mockRecordWriter, times(2)).write(any(), eq(mockBatchWriter))
    }

    @Test
    fun `M prevent cache collision W processEvent() { boundary ambiguity scenarios }`(forge: Forge) {
        // Given
        val scenario1Context = EvaluationContext(targetingKey = "a")
        val scenario1Flag = PrecomputedFlag(
            variationType = forge.anAlphabeticalString(),
            variationValue = forge.anAlphabeticalString(),
            doLog = forge.aBool(),
            allocationKey = "b",
            variationKey = "c",
            extraLogging = JSONObject(),
            reason = forge.anAlphabeticalString()
        )

        val scenario2Context = EvaluationContext(targetingKey = "ab")
        val scenario2Flag = PrecomputedFlag(
            variationType = forge.anAlphabeticalString(),
            variationValue = forge.anAlphabeticalString(),
            doLog = forge.aBool(),
            allocationKey = "",
            variationKey = "c",
            extraLogging = JSONObject(),
            reason = forge.anAlphabeticalString()
        )

        // When
        testedProcessor.processEvent("flag", scenario1Context, scenario1Flag)
        testedProcessor.processEvent("flag", scenario2Context, scenario2Flag)

        // Then
        verify(mockRecordWriter, times(2)).write(any(), eq(mockBatchWriter))
    }

    @Test
    fun `M distinguish similar cache keys W processEvent() { minimal differences }`(forge: Forge) {
        // Given
        val baseContext = EvaluationContext(targetingKey = "user123")
        val baseFlag = PrecomputedFlag(
            variationType = forge.anAlphabeticalString(),
            variationValue = forge.anAlphabeticalString(),
            doLog = forge.aBool(),
            allocationKey = "alloc",
            variationKey = "var",
            extraLogging = JSONObject(),
            reason = forge.anAlphabeticalString()
        )

        val flag1 = baseFlag.copy(allocationKey = "alloc1")
        val flag2 = baseFlag.copy(variationKey = "var1")
        val context2 = EvaluationContext(targetingKey = "user124")

        // When
        testedProcessor.processEvent("flag", baseContext, flag1)
        testedProcessor.processEvent("flag", baseContext, flag2)
        testedProcessor.processEvent("flag", context2, baseFlag)

        // Then
        verify(mockRecordWriter, times(3)).write(any(), eq(mockBatchWriter))
    }

    @Test
    fun `M maintain cache consistency W processEvent() { mixed scenarios }`(forge: Forge) {
        // Given
        val context1 = EvaluationContext(targetingKey = "user1")
        val context2 = EvaluationContext(targetingKey = "user2")

        val flag1 = PrecomputedFlag(
            variationType = forge.anAlphabeticalString(),
            variationValue = forge.anAlphabeticalString(),
            doLog = forge.aBool(),
            allocationKey = "alloc1",
            variationKey = "var1",
            extraLogging = JSONObject(),
            reason = forge.anAlphabeticalString()
        )

        val flag2 = PrecomputedFlag(
            variationType = forge.anAlphabeticalString(),
            variationValue = forge.anAlphabeticalString(),
            doLog = forge.aBool(),
            allocationKey = "alloc2",
            variationKey = "var2",
            extraLogging = JSONObject(),
            reason = forge.anAlphabeticalString()
        )

        // When
        testedProcessor.processEvent("flag1", context1, flag1) // New
        testedProcessor.processEvent("flag1", context1, flag1) // Duplicate
        testedProcessor.processEvent("flag1", context2, flag1) // Different context
        testedProcessor.processEvent("flag2", context1, flag1) // Different flag key
        testedProcessor.processEvent("flag1", context1, flag2) // Different flag data
        testedProcessor.processEvent("flag1", context1, flag1) // Assignment changed back

        // Then
        verify(mockRecordWriter, times(5)).write(any(), eq(mockBatchWriter))
    }

    // endregion

    // region Serial Id

    @Test
    fun `M send the serial id W processEvent() { flag carries a serial id }`(forge: Forge) {
        // Given
        val fakeSerialId = forge.aLong(min = 1L)
        val fakeContext = EvaluationContext(targetingKey = fakeTargetingKey)
        val flag = fakeFlag.copy(serialId = fakeSerialId)

        // When
        testedProcessor.processEvent(fakeFlagKey, fakeContext, flag)

        // Then
        val eventCaptor = argumentCaptor<ExposureEvent>()
        verify(mockRecordWriter).write(eventCaptor.capture(), eq(mockBatchWriter))
        assertThat(eventCaptor.firstValue.serialId).isEqualTo(fakeSerialId)
        assertThat(eventCaptor.firstValue.toJson().asJsonObject.get("serial_id").asLong)
            .isEqualTo(fakeSerialId)
    }

    @Test
    fun `M send the serial id W processEvent() { serial id is zero }`() {
        // Given
        val fakeContext = EvaluationContext(targetingKey = fakeTargetingKey)
        val flag = fakeFlag.copy(serialId = 0L)

        // When
        testedProcessor.processEvent(fakeFlagKey, fakeContext, flag)

        // Then
        val eventCaptor = argumentCaptor<ExposureEvent>()
        verify(mockRecordWriter).write(eventCaptor.capture(), eq(mockBatchWriter))
        assertThat(eventCaptor.firstValue.serialId).isEqualTo(0L)
    }

    @Test
    fun `M send no serial id W processEvent() { flag has no serial id }`() {
        // Given
        val fakeContext = EvaluationContext(targetingKey = fakeTargetingKey)
        val flag = fakeFlag.copy(serialId = null)

        // When
        testedProcessor.processEvent(fakeFlagKey, fakeContext, flag)

        // Then
        val eventCaptor = argumentCaptor<ExposureEvent>()
        verify(mockRecordWriter).write(eventCaptor.capture(), eq(mockBatchWriter))
        assertThat(eventCaptor.firstValue.serialId).isNull()
        assertThat(eventCaptor.firstValue.toJson().asJsonObject.has("serial_id")).isFalse()
    }

    @Test
    fun `M process exposure again W processEvent() { serial id appears }`(forge: Forge) {
        // Given
        val fakeSerialId = forge.aLong(min = 1L)
        val fakeContext = EvaluationContext(targetingKey = fakeTargetingKey)
        val flagWithoutSerialId = fakeFlag.copy(serialId = null)
        val flagWithSerialId = flagWithoutSerialId.copy(serialId = fakeSerialId)

        // When
        testedProcessor.processEvent(fakeFlagKey, fakeContext, flagWithoutSerialId)
        testedProcessor.processEvent(fakeFlagKey, fakeContext, flagWithSerialId)

        // Then
        val eventCaptor = argumentCaptor<ExposureEvent>()
        verify(mockRecordWriter, times(2)).write(eventCaptor.capture(), eq(mockBatchWriter))
        assertThat(eventCaptor.firstValue.serialId).isNull()
        assertThat(eventCaptor.secondValue.serialId).isEqualTo(fakeSerialId)
    }

    @Test
    fun `M process exposure again W processEvent() { serial id changes }`(forge: Forge) {
        // Given
        val fakeSerialId = forge.aLong(min = 1L)
        val fakeContext = EvaluationContext(targetingKey = fakeTargetingKey)
        val flag = fakeFlag.copy(serialId = fakeSerialId)
        val flagWithNewSerialId = flag.copy(serialId = fakeSerialId + 1)

        // When
        testedProcessor.processEvent(fakeFlagKey, fakeContext, flag)
        testedProcessor.processEvent(fakeFlagKey, fakeContext, flagWithNewSerialId)

        // Then
        val eventCaptor = argumentCaptor<ExposureEvent>()
        verify(mockRecordWriter, times(2)).write(eventCaptor.capture(), eq(mockBatchWriter))
        assertThat(eventCaptor.firstValue.serialId).isEqualTo(fakeSerialId)
        assertThat(eventCaptor.secondValue.serialId).isEqualTo(fakeSerialId + 1)
    }

    @Test
    fun `M not process duplicate exposure W processEvent() { same serial id }`(forge: Forge) {
        // Given
        val fakeContext = EvaluationContext(targetingKey = fakeTargetingKey)
        val flag = fakeFlag.copy(serialId = forge.aLong(min = 1L))

        // When
        testedProcessor.processEvent(fakeFlagKey, fakeContext, flag)
        testedProcessor.processEvent(fakeFlagKey, fakeContext, flag)

        // Then
        verify(mockRecordWriter).write(any(), eq(mockBatchWriter))
    }

    // endregion

    // region Concurrency Tests

    @Test
    fun `M handle concurrent access W processEvent() { multiple threads same cache key }`() {
        // Given
        val context = EvaluationContext(targetingKey = fakeTargetingKey)
        val flag = fakeFlag.copy(
            allocationKey = fakeAllocationKey,
            variationKey = fakeVariationKey
        )
        val threadCount = 10
        val executionsPerThread = 100

        // When
        val threads = (1..threadCount).map {
            Thread {
                repeat(executionsPerThread) {
                    testedProcessor.processEvent(fakeFlagKey, context, flag)
                }
            }
        }

        threads.forEach { it.start() }
        threads.forEach { it.join() }

        // Then
        verify(mockRecordWriter).write(any(), eq(mockBatchWriter))
    }

    @Test
    fun `M handle concurrent access W processEvent() { multiple threads different cache keys }`() {
        // Given
        val threadCount = 10
        val executionsPerThread = 50
        val totalExpectedWrites = threadCount * executionsPerThread

        // When
        val threads = (1..threadCount).map { threadIndex ->
            Thread {
                repeat(executionsPerThread) { executionIndex ->
                    val uniqueContext = EvaluationContext(
                        targetingKey = "thread-$threadIndex-execution-$executionIndex"
                    )
                    val uniqueFlag = fakeFlag.copy(
                        allocationKey = "alloc-$threadIndex-$executionIndex",
                        variationKey = "var-$threadIndex-$executionIndex"
                    )
                    testedProcessor.processEvent(
                        "flag-$threadIndex-$executionIndex",
                        uniqueContext,
                        uniqueFlag
                    )
                }
            }
        }

        threads.forEach { it.start() }
        threads.forEach { it.join() }

        // Then
        verify(mockRecordWriter, times(totalExpectedWrites)).write(any(), eq(mockBatchWriter))
    }

    @Test
    fun `M keep cache updates ordered with writes W processEvent() { concurrent assignment changes }`() {
        // Given
        val blockingRecordWriter = BlockingRecordWriter()
        testedProcessor = grantedProcessor(blockingRecordWriter)
        val context = EvaluationContext(targetingKey = fakeTargetingKey)
        val flagA = fakeFlag.copy(
            allocationKey = "allocation-a",
            variationKey = "variation-a"
        )
        val flagB = fakeFlag.copy(
            allocationKey = "allocation-b",
            variationKey = "variation-b"
        )

        // When
        val threadA = Thread {
            testedProcessor.processEvent(fakeFlagKey, context, flagA)
        }
        threadA.start()
        assertThat(blockingRecordWriter.awaitFirstWriteStarted()).isTrue()

        val threadB = Thread {
            testedProcessor.processEvent(fakeFlagKey, context, flagB)
        }
        threadB.start()
        val secondWriteStartedBeforeFirstCompleted = blockingRecordWriter.awaitSecondWriteStarted()
        blockingRecordWriter.releaseFirstWrite()

        threadA.join(THREAD_JOIN_TIMEOUT_MS)
        threadB.join(THREAD_JOIN_TIMEOUT_MS)

        // Then
        assertThat(threadA.isAlive).isFalse()
        assertThat(threadB.isAlive).isFalse()
        assertThat(secondWriteStartedBeforeFirstCompleted).isFalse()
        assertThat(blockingRecordWriter.completedAllocationKeys).containsExactly(
            "allocation-a",
            "allocation-b"
        )
    }

    @Test
    fun `M handle concurrent cache operations W processEvent and clearExposureCache() { mixed operations }`() {
        // Given
        val context = EvaluationContext(targetingKey = fakeTargetingKey)
        val flag = fakeFlag.copy(
            allocationKey = fakeAllocationKey,
            variationKey = fakeVariationKey
        )
        val processingThreadCount = 5
        val clearThreadCount = 2
        val executionsPerThread = 100

        // When
        val processingThreads = (1..processingThreadCount).map {
            Thread {
                repeat(executionsPerThread) {
                    testedProcessor.processEvent(fakeFlagKey, context, flag)
                }
            }
        }

        val clearThreads = (1..clearThreadCount).map {
            Thread {
                repeat(10) {
                    Thread.sleep(5)
                    testedProcessor =
                        grantedProcessor()
                }
            }
        }

        val allThreads = processingThreads + clearThreads
        allThreads.forEach { it.start() }
        allThreads.forEach { it.join() }

        // Then
        verify(mockRecordWriter, atLeast(1)).write(any(), eq(mockBatchWriter))
        verify(mockRecordWriter, atMost(processingThreadCount * executionsPerThread)).write(any(), eq(mockBatchWriter))
    }

    @Test
    fun `M maintain cache consistency W processEvent() { high contention scenario }`() {
        // Given
        val sharedContext = EvaluationContext(targetingKey = "shared-user")
        val sharedFlag = fakeFlag.copy(
            allocationKey = "shared-allocation",
            variationKey = "shared-variation"
        )
        val threadCount = 20
        val executionsPerThread = 200

        // When
        val threads = (1..threadCount).map {
            Thread {
                repeat(executionsPerThread) {
                    testedProcessor.processEvent("shared-flag", sharedContext, sharedFlag)
                }
            }
        }

        threads.forEach { it.start() }
        threads.forEach { it.join() }

        // Then
        verify(mockRecordWriter).write(any(), eq(mockBatchWriter))
    }

    @Test
    fun `M handle concurrent different flags W processEvent() { many threads with repeated accesses }`(forge: Forge) {
        // Given - testing thread-safe duplicate detection with moderate concurrency
        // flagsPerThread: min 10 provides sufficient distinct entries to test concurrency,
        // max 50 keeps test runtime reasonable (10 threads * 50 flags = 500 unique entries)
        // executionsPerFlag: min 5 ensures duplicate detection is exercised under concurrent load,
        // max 20 balances thorough testing with reasonable test runtime
        val threadCount = 10
        val flagsPerThread = forge.anInt(min = 10, max = 50)
        val executionsPerFlag = forge.anInt(min = 5, max = 20)
        val totalExpectedWrites = threadCount * flagsPerThread

        // When
        val threads = (1..threadCount).map { threadIndex ->
            Thread {
                repeat(flagsPerThread) { flagIndex ->
                    val context = EvaluationContext(targetingKey = "user-$threadIndex")
                    val flag = fakeFlag.copy(
                        allocationKey = "alloc-$threadIndex-$flagIndex",
                        variationKey = "var-$threadIndex-$flagIndex"
                    )

                    repeat(executionsPerFlag) {
                        testedProcessor.processEvent(
                            "flag-$threadIndex-$flagIndex",
                            context,
                            flag
                        )
                    }
                }
            }
        }

        threads.forEach { it.start() }
        threads.forEach { it.join() }

        // Then - each unique entry should be written exactly once
        verify(mockRecordWriter, times(totalExpectedWrites)).write(any(), eq(mockBatchWriter))
    }

    @Test
    fun `M preserve cache state W processEvent() { verify no data corruption }`() {
        // Given
        val knownContext = EvaluationContext(targetingKey = "known-user")
        val knownFlag = fakeFlag.copy(
            allocationKey = "known-allocation",
            variationKey = "known-variation"
        )

        testedProcessor.processEvent("known-flag", knownContext, knownFlag)
        verify(mockRecordWriter).write(any(), eq(mockBatchWriter))

        val threadCount = 10
        val executionsPerThread = 100

        // When
        val threads = (1..threadCount).map { threadIndex ->
            Thread {
                repeat(executionsPerThread) { executionIndex ->
                    if (executionIndex % 2 == 0) {
                        testedProcessor.processEvent("known-flag", knownContext, knownFlag)
                    } else {
                        val uniqueContext = EvaluationContext(
                            targetingKey = "user-$threadIndex-$executionIndex"
                        )
                        val uniqueFlag = fakeFlag.copy(
                            allocationKey = "alloc-$threadIndex-$executionIndex",
                            variationKey = "var-$threadIndex-$executionIndex"
                        )
                        testedProcessor.processEvent(
                            "flag-$threadIndex-$executionIndex",
                            uniqueContext,
                            uniqueFlag
                        )
                    }
                }
            }
        }

        threads.forEach { it.start() }
        threads.forEach { it.join() }

        // Then
        val uniqueWrites = threadCount * (executionsPerThread / 2)
        val totalExpectedWrites = 1 + uniqueWrites
        verify(mockRecordWriter, times(totalExpectedWrites)).write(any(), eq(mockBatchWriter))
    }

    // endregion

    private class BlockingRecordWriter : RecordWriter {
        val completedAllocationKeys = CopyOnWriteArrayList<String>()

        private val writeCount = AtomicInteger()
        private val firstWriteStarted = CountDownLatch(1)
        private val releaseFirstWrite = CountDownLatch(1)
        private val secondWriteStarted = CountDownLatch(1)

        override fun write(record: ExposureEvent, batchWriter: EventBatchWriter) {
            when (writeCount.incrementAndGet()) {
                1 -> {
                    firstWriteStarted.countDown()
                    releaseFirstWrite.await(THREAD_JOIN_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    completedAllocationKeys.add(record.allocation.key)
                }

                2 -> {
                    secondWriteStarted.countDown()
                    completedAllocationKeys.add(record.allocation.key)
                }

                else -> completedAllocationKeys.add(record.allocation.key)
            }
        }

        fun awaitFirstWriteStarted(): Boolean {
            return firstWriteStarted.await(THREAD_JOIN_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        }

        fun awaitSecondWriteStarted(): Boolean {
            return secondWriteStarted.await(CONCURRENT_WRITE_DETECTION_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        }

        fun releaseFirstWrite() {
            releaseFirstWrite.countDown()
        }
    }

    companion object {
        private const val CONCURRENT_WRITE_DETECTION_TIMEOUT_MS = 100L
        private const val THREAD_JOIN_TIMEOUT_MS = 1_000L
    }
}
