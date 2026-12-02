/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags

import com.datadog.android.api.SdkCore
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureScope
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.flags.internal.FlagsFeature
import com.datadog.android.flags.internal.model.PrecomputedFlag
import com.datadog.android.flags.internal.tracking.StandaloneTracker
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.utils.forge.ForgeConfigurator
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
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(ForgeConfigurator::class)
internal class FlagsTrackingInternalProxyTest {

    @Mock
    lateinit var mockSdkCore: FeatureSdkCore

    @Mock
    lateinit var mockFlagsFeatureScope: FeatureScope

    @Mock
    lateinit var mockFlagsFeature: FlagsFeature

    @Mock
    lateinit var mockTracker: StandaloneTracker

    @StringForgery
    lateinit var fakeFlagKey: String

    @StringForgery
    lateinit var fakeConfigurationId: String

    @LongForgery(min = 0L)
    var fakeEvaluationTimestampMs: Long = 0L

    @Forgery
    lateinit var fakeContext: EvaluationContext

    @Forgery
    lateinit var fakeFlag: PrecomputedFlag

    private lateinit var testedProxy: _FlagsTrackingInternalProxy

    @BeforeEach
    fun `set up`() {
        whenever(mockSdkCore.getFeature(Feature.FLAGS_FEATURE_NAME)) doReturn mockFlagsFeatureScope
        whenever(mockFlagsFeatureScope.unwrap<FlagsFeature>()) doReturn mockFlagsFeature
        whenever(mockFlagsFeature.standaloneTracker) doReturn mockTracker
        testedProxy = _FlagsTrackingInternalProxy(mockSdkCore)
    }

    @Test
    fun `M return the tracker's verdict W recordExposure()`(forge: Forge) {
        // Given
        val fakeVerdict = forge.aNullable { aBool() }
        whenever(
            mockTracker.recordExposure(
                fakeFlagKey,
                fakeFlag,
                fakeContext,
                fakeConfigurationId,
                fakeEvaluationTimestampMs
            )
        ) doReturn fakeVerdict

        // When
        val verdict = testedProxy.recordExposure(
            fakeFlagKey,
            fakeFlag,
            fakeContext,
            fakeConfigurationId,
            fakeEvaluationTimestampMs
        )

        // Then
        assertThat(verdict).isEqualTo(fakeVerdict)
    }

    @Test
    fun `M return the tracker's verdict W isExposureRecorded()`(forge: Forge) {
        // Given
        val fakeVerdict = forge.aNullable { aBool() }
        whenever(
            mockTracker.isExposureRecorded(fakeFlagKey, fakeFlag, fakeContext, fakeConfigurationId)
        ) doReturn fakeVerdict

        // When
        val verdict = testedProxy.isExposureRecorded(fakeFlagKey, fakeFlag, fakeContext, fakeConfigurationId)

        // Then
        assertThat(verdict).isEqualTo(fakeVerdict)
    }

    @Test
    fun `M forward the evaluation W trackEvaluationEvent()`(
        forge: Forge,
        @BoolForgery fakeObserveFullEvaluationData: Boolean
    ) {
        // Given
        val fakeErrorCode = forge.aNullable { anAlphabeticalString() }
        val flag = forge.aNullable { fakeFlag }

        // When
        testedProxy.trackEvaluationEvent(
            fakeFlagKey,
            flag,
            fakeContext,
            fakeErrorCode,
            fakeObserveFullEvaluationData,
            fakeEvaluationTimestampMs
        )

        // Then
        verify(mockTracker).trackEvaluationEvent(
            fakeFlagKey,
            flag,
            fakeContext,
            fakeErrorCode,
            fakeObserveFullEvaluationData,
            fakeEvaluationTimestampMs
        )
    }

    @Test
    fun `M forward the evaluation W trackRumEvaluation()`(@StringForgery fakeVariantKey: String) {
        // When
        testedProxy.trackRumEvaluation(fakeFlagKey, fakeVariantKey)

        // Then
        verify(mockTracker).trackRumEvaluation(fakeFlagKey, fakeVariantKey)
    }

    @Test
    fun `M return the tracker's result W waitForExposureCache()`(
        @LongForgery(min = 0L) fakeTimeoutMs: Long,
        @BoolForgery fakeIsLoaded: Boolean
    ) {
        // Given
        whenever(mockTracker.waitForExposureCache(fakeTimeoutMs)) doReturn fakeIsLoaded

        // When
        val isLoaded = testedProxy.waitForExposureCache(fakeTimeoutMs)

        // Then
        assertThat(isLoaded).isEqualTo(fakeIsLoaded)
    }

    @Test
    fun `M return no verdict and do nothing W every method {Flags not enabled}`(
        @StringForgery fakeVariantKey: String
    ) {
        // Given
        whenever(mockSdkCore.getFeature(Feature.FLAGS_FEATURE_NAME)) doReturn null

        // When
        val recorded = testedProxy.recordExposure(
            fakeFlagKey,
            fakeFlag,
            fakeContext,
            fakeConfigurationId,
            fakeEvaluationTimestampMs
        )
        val checked = testedProxy.isExposureRecorded(fakeFlagKey, fakeFlag, fakeContext, fakeConfigurationId)
        val isLoaded = testedProxy.waitForExposureCache(0L)

        // Then
        assertThat(recorded).isNull()
        assertThat(checked).isNull()
        assertThat(isLoaded).isFalse()
        assertDoesNotThrow {
            testedProxy.trackEvaluationEvent(fakeFlagKey, fakeFlag, fakeContext, null, false, fakeEvaluationTimestampMs)
            testedProxy.trackRumEvaluation(fakeFlagKey, fakeVariantKey)
        }
    }

    @Test
    fun `M return no verdict W recordExposure() {Flags feature stopped}`() {
        // Given
        whenever(mockFlagsFeature.standaloneTracker) doReturn null

        // When
        val verdict = testedProxy.recordExposure(
            fakeFlagKey,
            fakeFlag,
            fakeContext,
            fakeConfigurationId,
            fakeEvaluationTimestampMs
        )

        // Then
        assertThat(verdict).isNull()
    }

    @Test
    fun `M return no verdict W recordExposure() {SDK core without features}`(@Mock mockPlainSdkCore: SdkCore) {
        // When
        val verdict = _FlagsTrackingInternalProxy(mockPlainSdkCore).recordExposure(
            fakeFlagKey,
            fakeFlag,
            fakeContext,
            fakeConfigurationId,
            fakeEvaluationTimestampMs
        )

        // Then
        assertThat(verdict).isNull()
    }
}
