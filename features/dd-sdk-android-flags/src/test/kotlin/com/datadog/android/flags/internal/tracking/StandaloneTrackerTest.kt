/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.tracking

import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureScope
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.flags.FlagsConfiguration
import com.datadog.android.flags.assertj.ExposureEventAssert.Companion.assertThatExposureEvent
import com.datadog.android.flags.internal.EvaluationsFeature
import com.datadog.android.flags.internal.evaluation.AssignmentAuthorization
import com.datadog.android.flags.internal.model.ExposureEvent
import com.datadog.android.flags.internal.model.PrecomputedFlag
import com.datadog.android.flags.internal.model.SplitFeature
import com.datadog.android.flags.internal.storage.RecordWriter
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.utils.forge.ForgeConfigurator
import com.datadog.android.internal.flags.RumFlagEvaluationMessage
import com.datadog.android.privacy.TrackingConsent
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.BoolForgery
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(ForgeConfigurator::class)
internal class StandaloneTrackerTest {

    @Mock
    lateinit var mockSdkCore: FeatureSdkCore

    @Mock
    lateinit var mockWriter: RecordWriter

    @Mock
    lateinit var mockExposureCache: ExposureCache

    @Mock
    lateinit var mockEvaluationsFeatureScope: FeatureScope

    @Mock
    lateinit var mockEvaluationsFeature: EvaluationsFeature

    @Mock
    lateinit var mockRumFeatureScope: FeatureScope

    @StringForgery
    lateinit var fakeFlagKey: String

    @StringForgery
    lateinit var fakeConfigurationId: String

    @StringForgery
    lateinit var fakeAssignmentToken: String

    @LongForgery(min = 0L)
    var fakeEvaluationTimestampMs: Long = 0L

    @Forgery
    lateinit var fakeSubject: EvaluationContext

    private lateinit var fakeFlag: PrecomputedFlag
    private lateinit var fakeContext: EvaluationContext

    @BeforeEach
    fun `set up`(forge: Forge) {
        fakeFlag = forge.getForgery<PrecomputedFlag>().copy(doLog = true)
        // The evaluated context carries the assignment token; the subject is the context without it.
        fakeContext = fakeSubject.copy(
            attributes = fakeSubject.attributes + (AssignmentAuthorization.ATTRIBUTE to fakeAssignmentToken)
        )
        whenever(mockSdkCore.getFeature(Feature.FLAGS_EVALUATIONS_FEATURE_NAME)) doReturn mockEvaluationsFeatureScope
        whenever(mockEvaluationsFeatureScope.unwrap<EvaluationsFeature>()) doReturn mockEvaluationsFeature
        whenever(mockSdkCore.getFeature(Feature.RUM_FEATURE_NAME)) doReturn mockRumFeatureScope
    }

    // region recordExposure

    @Test
    fun `M send the exposure at the evaluation time W recordExposure() {new exposure}`(
        @StringForgery fakeExposureValue: String,
        @StringForgery fakeHookValue: String
    ) {
        // Given
        val flag = fakeFlag.copy(
            features = listOf(
                SplitFeature("exposure", fakeExposureValue, listOf(SplitFeature.DESTINATION_EXPOSURE)),
                SplitFeature("hook", fakeHookValue, listOf(SplitFeature.DESTINATION_HOOK))
            )
        )
        val entry = ExposureCacheEntry.create(fakeFlagKey, flag, fakeSubject, fakeConfigurationId)
        whenever(mockExposureCache.record(entry)) doReturn false

        // When
        val isRepeat = createTracker().recordExposure(
            fakeFlagKey,
            flag,
            fakeContext,
            fakeConfigurationId,
            fakeEvaluationTimestampMs
        )

        // Then
        assertThat(isRepeat).isFalse()
        val eventCaptor = argumentCaptor<ExposureEvent>()
        verify(mockWriter).write(eventCaptor.capture())
        assertThatExposureEvent(eventCaptor.firstValue)
            .hasTimestamp(fakeEvaluationTimestampMs)
            .hasFlagKey(fakeFlagKey)
            .hasAllocationKey(flag.allocationKey)
            .hasVariantKey(flag.variationKey)
            .hasSubjectId(fakeSubject.targetingKey)
            .hasSubjectAttributes(fakeSubject.attributes)
            .hasFeatures(mapOf("exposure" to fakeExposureValue))
    }

    @Test
    fun `M send nothing W recordExposure() {repeat}`() {
        // Given
        whenever(mockExposureCache.record(any())) doReturn true

        // When
        val isRepeat = createTracker().recordExposure(
            fakeFlagKey,
            fakeFlag,
            fakeContext,
            fakeConfigurationId,
            fakeEvaluationTimestampMs
        )

        // Then
        assertThat(isRepeat).isTrue()
        verifyNoInteractions(mockWriter)
    }

    @Test
    fun `M record the exposure without sending it W recordExposure() {exposure tracking off}`(
        @BoolForgery fakeIsRepeat: Boolean
    ) {
        // Given
        val entry = ExposureCacheEntry.create(fakeFlagKey, fakeFlag, fakeSubject, fakeConfigurationId)
        whenever(mockExposureCache.record(entry)) doReturn fakeIsRepeat

        // When
        val isRepeat = createTracker(trackExposures = false).recordExposure(
            fakeFlagKey,
            fakeFlag,
            fakeContext,
            fakeConfigurationId,
            fakeEvaluationTimestampMs
        )

        // Then
        assertThat(isRepeat).isEqualTo(fakeIsRepeat)
        verify(mockExposureCache).record(entry)
        verifyNoInteractions(mockWriter)
    }

    @Test
    fun `M return null and record nothing W recordExposure() {not an exposure}`(forge: Forge) {
        // Given
        val flag = forge.anElementFrom(
            fakeFlag.copy(doLog = false),
            fakeFlag.copy(allocationKey = forge.aWhitespaceString()),
            fakeFlag.copy(variationKey = forge.aWhitespaceString())
        )

        // When
        val isRepeat = createTracker().recordExposure(
            fakeFlagKey,
            flag,
            fakeContext,
            fakeConfigurationId,
            fakeEvaluationTimestampMs
        )

        // Then
        assertThat(isRepeat).isNull()
        verifyNoInteractions(mockExposureCache, mockWriter)
    }

    @Test
    fun `M send every new exposure W recordExposure() {each call has another context}`(forge: Forge) {
        // Given
        val contexts = forge.aList(size = forge.anInt(2, 8)) { getForgery<EvaluationContext>() }
        whenever(mockExposureCache.record(any())) doReturn false
        val testedTracker = createTracker()

        // When
        val results = (contexts + contexts.reversed()).map {
            testedTracker.recordExposure(fakeFlagKey, fakeFlag, it, fakeConfigurationId, fakeEvaluationTimestampMs)
        }

        // Then
        assertThat(results).containsOnly(false)
        val eventCaptor = argumentCaptor<ExposureEvent>()
        verify(mockWriter, times(contexts.size * 2)).write(eventCaptor.capture())
        assertThat(eventCaptor.allValues.map { it.subject.id })
            .isEqualTo((contexts + contexts.reversed()).map { it.targetingKey })
    }

    // endregion

    // region isExposureRecorded

    @Test
    fun `M check the subject without recording W isExposureRecorded()`(@BoolForgery fakeIsRecorded: Boolean) {
        // Given
        val entry = ExposureCacheEntry.create(fakeFlagKey, fakeFlag, fakeSubject, fakeConfigurationId)
        whenever(mockExposureCache.contains(entry)) doReturn fakeIsRecorded

        // When
        val isRecorded = createTracker().isExposureRecorded(fakeFlagKey, fakeFlag, fakeContext, fakeConfigurationId)

        // Then
        assertThat(isRecorded).isEqualTo(fakeIsRecorded)
        verify(mockExposureCache, never()).record(any())
        verifyNoInteractions(mockWriter)
    }

    @Test
    fun `M return null W isExposureRecorded() {not an exposure}`() {
        // When
        val isRecorded = createTracker().isExposureRecorded(
            fakeFlagKey,
            fakeFlag.copy(doLog = false),
            fakeContext,
            fakeConfigurationId
        )

        // Then
        assertThat(isRecorded).isNull()
        verifyNoInteractions(mockExposureCache)
    }

    // endregion

    // region trackEvaluationEvent

    @Test
    fun `M process the evaluation at its time W trackEvaluationEvent() {success}`(
        @BoolForgery fakeObserveFullEvaluationData: Boolean,
        @StringForgery fakeEvaluationValue: String,
        @StringForgery fakeExposureValue: String
    ) {
        // Given
        val flag = fakeFlag.copy(
            features = listOf(
                SplitFeature("evaluation", fakeEvaluationValue, listOf(SplitFeature.DESTINATION_EVALUATION)),
                SplitFeature("exposure", fakeExposureValue, listOf(SplitFeature.DESTINATION_EXPOSURE))
            )
        )

        // When
        createTracker().trackEvaluationEvent(
            fakeFlagKey,
            flag,
            fakeContext,
            null,
            fakeObserveFullEvaluationData,
            fakeEvaluationTimestampMs
        )

        // Then
        verify(mockEvaluationsFeature).processEvaluationAt(
            evaluationTimestampMs = fakeEvaluationTimestampMs,
            flagKey = fakeFlagKey,
            context = fakeSubject,
            variantKey = flag.variationKey,
            allocationKey = flag.allocationKey,
            errorCode = null,
            observeFullEvaluationData = fakeObserveFullEvaluationData,
            features = mapOf("evaluation" to fakeEvaluationValue)
        )
    }

    @Test
    fun `M process the error without the assignment W trackEvaluationEvent() {error}`(
        forge: Forge,
        @BoolForgery fakeObserveFullEvaluationData: Boolean
    ) {
        // Given
        val errorCode = forge.anElementFrom("TYPE_MISMATCH", "FLAG_NOT_FOUND", "PARSE_ERROR", "GENERAL")
        val flag = forge.aNullable { fakeFlag }

        // When
        createTracker().trackEvaluationEvent(
            fakeFlagKey,
            flag,
            fakeContext,
            errorCode,
            fakeObserveFullEvaluationData,
            fakeEvaluationTimestampMs
        )

        // Then
        verify(mockEvaluationsFeature).processEvaluationAt(
            evaluationTimestampMs = fakeEvaluationTimestampMs,
            flagKey = fakeFlagKey,
            context = fakeSubject,
            variantKey = null,
            allocationKey = null,
            errorCode = errorCode,
            observeFullEvaluationData = fakeObserveFullEvaluationData,
            features = emptyMap()
        )
    }

    @Test
    fun `M send GENERAL W trackEvaluationEvent() {not a standard error code}`(
        @StringForgery fakeErrorCode: String
    ) {
        // When
        createTracker().trackEvaluationEvent(
            fakeFlagKey,
            null,
            fakeContext,
            fakeErrorCode,
            false,
            fakeEvaluationTimestampMs
        )

        // Then
        verify(mockEvaluationsFeature).processEvaluationAt(
            evaluationTimestampMs = fakeEvaluationTimestampMs,
            flagKey = fakeFlagKey,
            context = fakeSubject,
            variantKey = null,
            allocationKey = null,
            errorCode = "GENERAL",
            observeFullEvaluationData = false,
            features = emptyMap()
        )
    }

    @Test
    fun `M process nothing W trackEvaluationEvent() {evaluation tracking off}`() {
        // When
        createTracker(trackEvaluations = false).trackEvaluationEvent(
            fakeFlagKey,
            fakeFlag,
            fakeContext,
            null,
            false,
            fakeEvaluationTimestampMs
        )

        // Then
        verifyNoInteractions(mockEvaluationsFeature)
    }

    @Test
    fun `M not throw W trackEvaluationEvent() {no evaluations feature}`() {
        // Given
        whenever(mockSdkCore.getFeature(Feature.FLAGS_EVALUATIONS_FEATURE_NAME)) doReturn null

        // When / Then
        assertDoesNotThrow {
            createTracker().trackEvaluationEvent(
                fakeFlagKey,
                fakeFlag,
                fakeContext,
                null,
                false,
                fakeEvaluationTimestampMs
            )
        }
    }

    // endregion

    // region trackRumEvaluation

    @Test
    fun `M add the flag to the RUM view W trackRumEvaluation()`(@StringForgery fakeVariantKey: String) {
        // When
        createTracker().trackRumEvaluation(fakeFlagKey, fakeVariantKey)

        // Then
        verify(mockRumFeatureScope).sendEvent(RumFlagEvaluationMessage(fakeFlagKey, fakeVariantKey))
    }

    @Test
    fun `M add nothing W trackRumEvaluation() {RUM integration off}`(@StringForgery fakeVariantKey: String) {
        // When
        createTracker(rumIntegrationEnabled = false).trackRumEvaluation(fakeFlagKey, fakeVariantKey)

        // Then
        verifyNoInteractions(mockRumFeatureScope)
    }

    @Test
    fun `M add nothing W trackRumEvaluation() {blank variant}`(forge: Forge) {
        // When
        createTracker().trackRumEvaluation(fakeFlagKey, forge.aWhitespaceString())

        // Then
        verifyNoInteractions(mockRumFeatureScope)
    }

    @Test
    fun `M not throw W trackRumEvaluation() {RUM not enabled}`(@StringForgery fakeVariantKey: String) {
        // Given
        whenever(mockSdkCore.getFeature(Feature.RUM_FEATURE_NAME)) doReturn null

        // When / Then
        assertDoesNotThrow { createTracker().trackRumEvaluation(fakeFlagKey, fakeVariantKey) }
    }

    // endregion

    @Test
    fun `M wait for the exposure cache W waitForExposureCache()`(
        @LongForgery(min = 0L) fakeTimeoutMs: Long,
        @BoolForgery fakeIsLoaded: Boolean
    ) {
        // Given
        whenever(mockExposureCache.waitForLoad(fakeTimeoutMs)) doReturn fakeIsLoaded

        // When
        val isLoaded = createTracker().waitForExposureCache(fakeTimeoutMs)

        // Then
        assertThat(isLoaded).isEqualTo(fakeIsLoaded)
    }

    @Test
    fun `M stop the exposure cache W stop()`() {
        // When
        createTracker().stop()

        // Then
        verify(mockExposureCache).stop()
        verifyNoInteractions(mockWriter)
    }

    @Test
    fun `M pass the consent change to the exposure cache W onConsentUpdated()`(forge: Forge) {
        // Given
        val fakePreviousConsent = forge.aValueFrom(TrackingConsent::class.java)
        val fakeNewConsent = forge.aValueFrom(TrackingConsent::class.java)

        // When
        createTracker().onConsentUpdated(fakePreviousConsent, fakeNewConsent)

        // Then
        verify(mockExposureCache).onConsentUpdated(fakePreviousConsent, fakeNewConsent)
        verifyNoInteractions(mockWriter)
    }

    @Test
    fun `M clear the exposure cache W clearAllData()`() {
        // When
        createTracker().clearAllData()

        // Then
        verify(mockExposureCache).clearAllData()
        verifyNoInteractions(mockWriter)
    }

    private fun createTracker(
        trackExposures: Boolean = true,
        trackEvaluations: Boolean = true,
        rumIntegrationEnabled: Boolean = true
    ) = StandaloneTracker(
        sdkCore = mockSdkCore,
        flagsConfiguration = FlagsConfiguration.Builder()
            .trackExposures(trackExposures)
            .trackEvaluations(trackEvaluations)
            .rumIntegrationEnabled(rumIntegrationEnabled)
            .build(),
        writer = mockWriter,
        exposureCache = mockExposureCache
    )
}
