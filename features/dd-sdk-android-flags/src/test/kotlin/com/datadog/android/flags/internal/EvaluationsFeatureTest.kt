/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal

import com.datadog.android.api.context.DatadogContext
import com.datadog.android.api.feature.EventWriteScope
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureScope
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.api.storage.EventBatchWriter
import com.datadog.android.api.storage.EventType
import com.datadog.android.api.storage.RawBatchEvent
import com.datadog.android.flags.FlagsConfiguration
import com.datadog.android.flags.assertj.FlagEvaluationAssert.Companion.assertThatFlagEvaluation
import com.datadog.android.flags.internal.model.FlagEvaluation
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.utils.forge.ForgeConfigurator
import com.datadog.android.internal.FeatureContextKeys
import com.datadog.android.internal.rum.RumContext
import com.datadog.android.privacy.TrackingConsent
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.BoolForgery
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.isNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

@ExtendWith(MockitoExtension::class, ForgeExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(ForgeConfigurator::class)
internal class EvaluationsFeatureTest {

    @Mock
    lateinit var mockSdkCore: FeatureSdkCore

    @Mock
    lateinit var mockEvaluationsFeatureScope: FeatureScope

    @Mock
    lateinit var mockBatchWriter: EventBatchWriter

    @Forgery
    lateinit var fakeDatadogContext: DatadogContext

    @Forgery
    lateinit var fakeConfiguration: FlagsConfiguration

    @StringForgery
    lateinit var fakeFlagKey: String

    @StringForgery
    lateinit var fakeOtherFlagKey: String

    @StringForgery
    lateinit var fakeTargetingKey: String

    @Test
    fun `M correlate evaluations W processEvaluation {typed RUM context}`(
        @BoolForgery fakeHasRum: Boolean,
        @Forgery fakeRumContext: RumContext,
        @StringForgery fakeViewName: String
    ) {
        // Given
        val fakeSnapshot = fakeRumContext.copy(viewName = fakeViewName)
        val testedFeature = initializedFeature(consent = null)
        testedFeature.onContextUpdate(
            Feature.RUM_FEATURE_NAME,
            if (fakeHasRum) mapOf(FeatureContextKeys.RUM_CONTEXT to fakeSnapshot) else emptyMap()
        )

        // When
        testedFeature.processEvaluation(
            fakeFlagKey,
            EvaluationContext(fakeTargetingKey),
            null,
            null,
            null,
            null
        )
        testedFeature.onStop()

        // Then
        val eventCaptor = argumentCaptor<RawBatchEvent>()
        verify(mockBatchWriter).write(eventCaptor.capture(), isNull(), eq(EventType.DEFAULT))
        val event = FlagEvaluation.fromJson(String(eventCaptor.firstValue.data))
        assertThatFlagEvaluation(event)
            .hasRumApplicationId(if (fakeHasRum) fakeRumContext.applicationId else null)
            .hasRumViewName(if (fakeHasRum) fakeViewName else null)
    }

    @Test
    fun `M write the evaluation at its time W processEvaluationAt()`(
        @StringForgery fakeVariantKey: String,
        @StringForgery fakeAllocationKey: String,
        @LongForgery(min = 0L) fakeEvaluationTimestampMs: Long
    ) {
        // Given
        val testedFeature = initializedFeature(consent = null)

        // When
        testedFeature.processEvaluationAt(
            evaluationTimestampMs = fakeEvaluationTimestampMs,
            flagKey = fakeFlagKey,
            context = EvaluationContext(fakeTargetingKey),
            variantKey = fakeVariantKey,
            allocationKey = fakeAllocationKey,
            errorCode = null,
            observeFullEvaluationData = true,
            features = emptyMap()
        )
        testedFeature.onStop()

        // Then
        val eventCaptor = argumentCaptor<RawBatchEvent>()
        verify(mockBatchWriter).write(eventCaptor.capture(), isNull(), eq(EventType.DEFAULT))
        val event = FlagEvaluation.fromJson(String(eventCaptor.firstValue.data))
        assertThat(event.firstEvaluation).isEqualTo(fakeEvaluationTimestampMs)
        assertThat(event.lastEvaluation).isEqualTo(fakeEvaluationTimestampMs)
        assertThat(event.targetingKey).isEqualTo(fakeTargetingKey)
        assertThat(event.variant?.key).isEqualTo(fakeVariantKey)
        assertThat(event.allocation?.key).isEqualTo(fakeAllocationKey)
    }

    // region Tracking consent

    @Test
    fun `M write nothing W processEvaluation() and processEvaluationAt() {consent NOT_GRANTED}`() {
        // Given
        val testedFeature = initializedFeature(TrackingConsent.NOT_GRANTED)

        // When
        testedFeature.processEvaluation(fakeFlagKey, EvaluationContext(fakeTargetingKey), null, null, null, null)
        testedFeature.processEvaluationAt(fakeOtherFlagKey)
        testedFeature.onStop()

        // Then
        verifyNoInteractions(mockBatchWriter)
    }

    @Test
    fun `M write the evaluations W processEvaluation() and processEvaluationAt() {consent PENDING or GRANTED}`(
        forge: Forge
    ) {
        // Given
        val testedFeature = initializedFeature(forge.anElementFrom(TrackingConsent.PENDING, TrackingConsent.GRANTED))

        // When
        testedFeature.processEvaluation(fakeFlagKey, EvaluationContext(fakeTargetingKey), null, null, null, null)
        testedFeature.processEvaluationAt(fakeOtherFlagKey)
        testedFeature.onStop()

        // Then
        assertThat(writtenFlagKeys()).containsExactlyInAnyOrder(fakeFlagKey, fakeOtherFlagKey)
    }

    @Test
    fun `M write nothing W processEvaluationAt() {consent changed to NOT_GRANTED}`(forge: Forge) {
        // Given
        val previousConsent = forge.anElementFrom(TrackingConsent.PENDING, TrackingConsent.GRANTED)
        val testedFeature = initializedFeature(previousConsent)
        testedFeature.onConsentUpdated(previousConsent, TrackingConsent.NOT_GRANTED)

        // When
        testedFeature.processEvaluationAt(fakeFlagKey)
        testedFeature.onStop()

        // Then
        verifyNoInteractions(mockBatchWriter)
    }

    @Test
    fun `M write the evaluation W processEvaluationAt() {consent changed from NOT_GRANTED}`(forge: Forge) {
        // Given
        val testedFeature = initializedFeature(TrackingConsent.NOT_GRANTED)
        testedFeature.onConsentUpdated(
            TrackingConsent.NOT_GRANTED,
            forge.anElementFrom(TrackingConsent.PENDING, TrackingConsent.GRANTED)
        )

        // When
        testedFeature.processEvaluationAt(fakeFlagKey)
        testedFeature.onStop()

        // Then
        assertThat(writtenFlagKeys()).containsExactly(fakeFlagKey)
    }

    @Test
    fun `M drop the evaluations of an unknown consent W onConsentUpdated() {from NOT_GRANTED}`(forge: Forge) {
        // Given
        val testedFeature = initializedFeature(null)
        testedFeature.processEvaluationAt(fakeFlagKey)

        // When
        testedFeature.onConsentUpdated(
            TrackingConsent.NOT_GRANTED,
            forge.anElementFrom(TrackingConsent.PENDING, TrackingConsent.GRANTED)
        )
        testedFeature.onStop()

        // Then
        verifyNoInteractions(mockBatchWriter)
    }

    @Test
    fun `M keep the newer consent W onConsentUpdated() {before the first context read completes}`() {
        // Given
        val testedFeature = initializedFeature(null)
        val firstRead = argumentCaptor<(DatadogContext) -> Unit>()
        verify(mockEvaluationsFeatureScope).withContext(any(), firstRead.capture())
        testedFeature.onConsentUpdated(TrackingConsent.NOT_GRANTED, TrackingConsent.GRANTED)

        // When
        // The first read reports the consent of the moment it started, which the change has replaced.
        firstRead.firstValue.invoke(fakeDatadogContext.copy(trackingConsent = TrackingConsent.NOT_GRANTED))
        testedFeature.processEvaluationAt(fakeFlagKey)
        testedFeature.onStop()

        // Then
        assertThat(writtenFlagKeys()).containsExactly(fakeFlagKey)
    }

    @Test
    fun `M write nothing W clearAllData() {pending evaluations}`() {
        // Given
        val testedFeature = initializedFeature(TrackingConsent.GRANTED)
        testedFeature.processEvaluationAt(fakeFlagKey)

        // When
        testedFeature.clearAllData()
        testedFeature.onStop()

        // Then
        // The stop flushes the aggregate: without the clear, it writes the evaluation of the cleared data.
        verifyNoInteractions(mockBatchWriter)
    }

    @Test
    fun `M keep the evaluations W onConsentUpdated() {PENDING to GRANTED}`() {
        // Given
        val testedFeature = initializedFeature(TrackingConsent.PENDING)
        testedFeature.processEvaluationAt(fakeFlagKey)

        // When
        testedFeature.onConsentUpdated(TrackingConsent.PENDING, TrackingConsent.GRANTED)
        testedFeature.onStop()

        // Then
        assertThat(writtenFlagKeys()).containsExactly(fakeFlagKey)
    }

    // endregion

    /**
     * Creates and initializes the tested feature. Its first context read reports [consent], or never completes
     * when [consent] is null.
     */
    private fun initializedFeature(consent: TrackingConsent?): EvaluationsFeature {
        whenever(mockSdkCore.internalLogger) doReturn mock()
        whenever(mockSdkCore.timeProvider) doReturn mock()
        whenever(mockSdkCore.createScheduledExecutorService(any())) doReturn mock()
        whenever(mockSdkCore.getFeature(Feature.FLAGS_EVALUATIONS_FEATURE_NAME)) doReturn mockEvaluationsFeatureScope
        whenever(mockEvaluationsFeatureScope.withWriteContext(any(), any())) doAnswer {
            val callback = it.getArgument<(DatadogContext, EventWriteScope) -> Unit>(1)
            callback(fakeDatadogContext) { writerScope -> writerScope(mockBatchWriter) }
        }
        if (consent != null) {
            whenever(mockEvaluationsFeatureScope.withContext(any(), any())) doAnswer {
                it.getArgument<(DatadogContext) -> Unit>(1).invoke(fakeDatadogContext.copy(trackingConsent = consent))
            }
        }
        return EvaluationsFeature(mockSdkCore, fakeConfiguration).apply { onInitialize(mock()) }
    }

    private fun EvaluationsFeature.processEvaluationAt(flagKey: String) = processEvaluationAt(
        evaluationTimestampMs = 0L,
        flagKey = flagKey,
        context = EvaluationContext(fakeTargetingKey),
        variantKey = null,
        allocationKey = null,
        errorCode = null,
        observeFullEvaluationData = false,
        features = emptyMap()
    )

    private fun writtenFlagKeys(): List<String> = argumentCaptor<RawBatchEvent> {
        verify(mockBatchWriter, atLeastOnce()).write(capture(), isNull(), eq(EventType.DEFAULT))
    }.allValues.map { FlagEvaluation.fromJson(String(it.data)).flag.key }
}
