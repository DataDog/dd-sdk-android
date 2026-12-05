/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.openfeature.internal.exposure

import com.datadog.android.flags.internal.model.RoutedFeatureMaps
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.tools.unit.forge.BaseConfigurator
import dev.openfeature.kotlin.sdk.EvaluationMetadata
import dev.openfeature.kotlin.sdk.FlagEvaluationDetails
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

@ExtendWith(ForgeExtension::class)
@ForgeConfiguration(BaseConfigurator::class)
internal class ExposureDecisionsTest {

    @StringForgery
    lateinit var fakeFlagKey: String

    @StringForgery
    lateinit var fakeFeatureValue: String

    private val testedDecisions = ExposureDecisions()
    private var decisionId = 0

    @Test
    fun `M retain immutable root facts W register() + find()`() {
        // Given
        val metadata = newMetadata()
        val hook = mutableMapOf<String, Any>("holdout.key" to fakeFeatureValue)
        val context = EvaluationContext("subject")

        // When
        testedDecisions.register(
            metadata,
            RoutedFeatureMaps(publicHook = hook),
            context,
            isExposure = true,
            cacheHit = false
        )
        hook.clear()

        // Then
        val decision = checkNotNull(testedDecisions.find(details(metadata)))
        assertThat(decision.hookFeatures).containsEntry("holdout.key", fakeFeatureValue)
        assertThat(decision.context).isEqualTo(context)
        assertThat(decision.isExposure).isTrue()
        assertThat(decision.complete()).isFalse()
    }

    @Test
    fun `M retain invocation context W register() {no routed features or exposure}`() {
        // Given
        val metadata = newMetadata()
        val context = EvaluationContext(fakeFlagKey)

        // When
        testedDecisions.register(metadata, null, context, isExposure = false, cacheHit = null)

        // Then
        val decision = checkNotNull(testedDecisions.find(details(metadata)))
        assertThat(decision.context).isEqualTo(context)
        assertThat(decision.isExposure).isFalse()
        assertThat(decision.complete()).isNull()
    }

    @Test
    fun `M retain routed features W register() {not an exposure}`() {
        // Given
        val metadata = newMetadata()

        // When
        testedDecisions.register(
            metadata,
            RoutedFeatureMaps(evaluationEvent = mapOf("count.key" to fakeFeatureValue)),
            null,
            isExposure = false,
            cacheHit = null
        )

        // Then
        val decision = checkNotNull(testedDecisions.find(details(metadata)))
        assertThat(decision.isExposure).isFalse()
        assertThat(decision.complete()).isNull()
        assertThat(decision.routedFeatures?.evaluationEvent).containsEntry("count.key", fakeFeatureValue)
    }

    @Test
    fun `M keep apart W find() {metadata from another evaluation}`() {
        // Given
        testedDecisions.register(newMetadata(), null, null, isExposure = true, cacheHit = false)

        // When / Then
        assertThat(testedDecisions.find(details(newMetadata()))).isNull()
    }

    private fun newMetadata(): EvaluationMetadata = EvaluationMetadata.builder()
        .putInt("__dd_exposure_decision", ++decisionId)
        .build()

    private fun details(metadata: EvaluationMetadata) = FlagEvaluationDetails(fakeFlagKey, true, metadata = metadata)
}
