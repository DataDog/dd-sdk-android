/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.integration

import com.datadog.android.api.feature.Feature
import com.datadog.android.flags._FlagsTrackingInternalProxy
import com.datadog.android.flags.integration.tests.elmyr.FlagsIntegrationForgeConfigurator
import com.datadog.android.flags.integration.tests.utils.FlagsTelemetryTestFixture
import com.datadog.android.flags.integration.tests.utils.MainLooperTestConfiguration
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.model.UnparsedFlag
import com.datadog.android.internal.flags.RumFlagEvaluationMessage
import com.datadog.android.privacy.TrackingConsent
import com.datadog.tools.unit.annotations.TestConfigurationsProvider
import com.datadog.tools.unit.extensions.TestConfigurationExtension
import com.datadog.tools.unit.extensions.config.TestConfiguration
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.json.JSONObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

/**
 * Covers the events of evaluations that no client made, sent through the real Flags and RUM features.
 */
@ExtendWith(ForgeExtension::class, TestConfigurationExtension::class)
@ForgeConfiguration(FlagsIntegrationForgeConfigurator::class)
internal class StandaloneTrackingTest {

    @StringForgery
    lateinit var fakeFlagKey: String

    @StringForgery
    lateinit var fakeAllocationKey: String

    @StringForgery
    lateinit var fakeVariationKey: String

    @StringForgery
    lateinit var fakeConfigurationId: String

    @StringForgery
    lateinit var fakeAttributeKey: String

    @StringForgery
    lateinit var fakeAttributeValue: String

    @StringForgery
    lateinit var fakeTargetingKey: String

    @LongForgery(min = 0L, max = MAX_TIMESTAMP_MS)
    var fakeEvaluationTimestampMs: Long = 0L

    private lateinit var fixture: FlagsTelemetryTestFixture
    private lateinit var otherFixture: FlagsTelemetryTestFixture
    private lateinit var fakeContext: EvaluationContext

    @BeforeEach
    fun `set up`() {
        fakeContext = EvaluationContext(fakeTargetingKey, mapOf(fakeAttributeKey to fakeAttributeValue))
    }

    @AfterEach
    fun `tear down`() {
        fixture.close()
        if (::otherFixture.isInitialized) otherFixture.close()
    }

    @Test
    fun `M send a new exposure once, at the evaluation time W recordExposure() twice`(forge: Forge) {
        // Given
        val proxy = start(forge)

        // When
        val first = proxy.recordExposure()
        val second = proxy.recordExposure()

        // Then
        assertThat(first).isFalse()
        assertThat(second).isTrue()
        val exposure = fixture.events(Feature.FLAGS_FEATURE_NAME).single()
        assertThat(exposure["timestamp"].asLong).isEqualTo(fakeEvaluationTimestampMs)
        assertThat(exposure.getAsJsonObject("flag")["key"].asString).isEqualTo(fakeFlagKey)
        assertThat(exposure.getAsJsonObject("allocation")["key"].asString).isEqualTo(fakeAllocationKey)
        assertThat(exposure.getAsJsonObject("variant")["key"].asString).isEqualTo(fakeVariationKey)
        val subject = exposure.getAsJsonObject("subject")
        assertThat(subject["id"].asString).isEqualTo(fakeTargetingKey)
        assertThat(subject.getAsJsonObject("attributes")[fakeAttributeKey].asString).isEqualTo(fakeAttributeValue)
    }

    @Test
    fun `M send the exposure again W recordExposure() {new attributes, then new configuration}`(forge: Forge) {
        // Given
        val proxy = start(forge)
        val otherAttributes = fakeContext.copy(attributes = mapOf(fakeAttributeKey to fakeAttributeValue + "0"))
        proxy.recordExposure()

        // When
        val newAttributes = proxy.recordExposure(context = otherAttributes)
        val newConfiguration = proxy.recordExposure(
            context = otherAttributes,
            configurationId = fakeConfigurationId + "0"
        )

        // Then
        assertThat(newAttributes).isFalse()
        assertThat(newConfiguration).isFalse()
        assertThat(fixture.events(Feature.FLAGS_FEATURE_NAME)).hasSize(3)
    }

    @Test
    fun `M report a repeat and send nothing W recordExposure() {Flags restarted}`(forge: Forge) {
        // Given
        val proxy = start(forge)
        proxy.recordExposure()
        fixture.flush()
        fixture.restartFlags()

        // When
        val isLoaded = proxy.waitForExposureCache(LOAD_TIMEOUT_MS)
        val isRepeat = proxy.recordExposure()

        // Then
        assertThat(isLoaded).isTrue()
        assertThat(isRepeat).isTrue()
        assertThat(fixture.events(Feature.FLAGS_FEATURE_NAME)).isEmpty()
    }

    @Test
    fun `M record the exposure without sending it W recordExposure() twice {trackExposures false}`(forge: Forge) {
        // Given
        val proxy = start(forge, trackExposures = false)

        // When
        val first = proxy.recordExposure()
        val second = proxy.recordExposure()

        // Then
        assertThat(first).isFalse()
        assertThat(second).isTrue()
        assertThat(fixture.events(Feature.FLAGS_FEATURE_NAME)).isEmpty()
    }

    @Test
    fun `M send each subject's exposure W recordExposure() {subjects alternate}`(forge: Forge) {
        // Given
        val proxy = start(forge)
        val contexts = listOf(fakeContext, EvaluationContext(fakeTargetingKey + "0"), fakeContext)

        // When
        val results = contexts.map { proxy.recordExposure(context = it) }

        // Then
        assertThat(results).containsExactly(false, false, true)
        assertThat(fixture.events(Feature.FLAGS_FEATURE_NAME).map { it.getAsJsonObject("subject")["id"].asString })
            .containsExactly(fakeTargetingKey, fakeTargetingKey + "0")
    }

    @Test
    fun `M keep each SDK instance's exposures W recordExposure() {two SDK instances}`(forge: Forge) {
        // Given
        val proxy = start(forge)
        otherFixture = FlagsTelemetryTestFixture(forge)
        val otherProxy = _FlagsTrackingInternalProxy(otherFixture.core)
        proxy.recordExposure()

        // When
        val isRepeat = otherProxy.recordExposure()

        // Then
        assertThat(isRepeat).isFalse()
        assertThat(otherFixture.events(Feature.FLAGS_FEATURE_NAME)).hasSize(1)
    }

    @Test
    fun `M send the evaluation at its time W trackEvaluationEvent()`(forge: Forge) {
        // Given
        val proxy = start(forge)
        val laterTimestampMs = fakeEvaluationTimestampMs + forge.aLong(min = 1L, max = MAX_TIMESTAMP_MS)

        // When
        listOf(laterTimestampMs, fakeEvaluationTimestampMs).forEach {
            proxy.trackEvaluationEvent(fakeFlagKey, flag(), fakeContext, null, true, it)
        }
        fixture.flush()

        // Then
        val evaluation = fixture.events(Feature.FLAGS_EVALUATIONS_FEATURE_NAME).single()
        assertThat(evaluation["evaluation_count"].asInt).isEqualTo(2)
        assertThat(evaluation["first_evaluation"].asLong).isEqualTo(fakeEvaluationTimestampMs)
        assertThat(evaluation["last_evaluation"].asLong).isEqualTo(laterTimestampMs)
        assertThat(evaluation["targeting_key"].asString).isEqualTo(fakeTargetingKey)
        assertThat(evaluation.getAsJsonObject("variant")["key"].asString).isEqualTo(fakeVariationKey)
    }

    @Test
    fun `M send only the evaluation made with consent W trackEvaluationEvent() {NOT_GRANTED, then GRANTED}`(
        forge: Forge
    ) {
        // Given
        val proxy = start(forge, trackingConsent = TrackingConsent.NOT_GRANTED)
        val grantedFlagKey = fakeFlagKey + "0"

        // When
        proxy.trackEvaluationEvent(fakeFlagKey, flag(), fakeContext, null, true, fakeEvaluationTimestampMs)
        fixture.core.setTrackingConsent(TrackingConsent.GRANTED)
        proxy.trackEvaluationEvent(grantedFlagKey, flag(), fakeContext, null, true, fakeEvaluationTimestampMs)
        fixture.flush()

        // Then
        val evaluations = fixture.events(Feature.FLAGS_EVALUATIONS_FEATURE_NAME)
        assertThat(evaluations.map { it.getAsJsonObject("flag")["key"].asString })
            .containsExactly(grantedFlagKey)
    }

    @Test
    fun `M add the flag to the RUM view W trackRumEvaluation()`(forge: Forge) {
        // Given
        val proxy = start(forge)

        // When
        proxy.trackRumEvaluation(fakeFlagKey, fakeVariationKey)

        // Then
        assertThat(fixture.stubCore.eventsReceived(Feature.RUM_FEATURE_NAME))
            .containsExactly(RumFlagEvaluationMessage(fakeFlagKey, fakeVariationKey))
    }

    private fun start(
        forge: Forge,
        trackExposures: Boolean = true,
        trackingConsent: TrackingConsent = TrackingConsent.GRANTED
    ): _FlagsTrackingInternalProxy {
        fixture = FlagsTelemetryTestFixture(forge, trackExposures, trackingConsent)
        return _FlagsTrackingInternalProxy(fixture.core)
    }

    private fun _FlagsTrackingInternalProxy.recordExposure(
        context: EvaluationContext = fakeContext,
        configurationId: String = fakeConfigurationId
    ): Boolean? = recordExposure(fakeFlagKey, flag(), context, configurationId, fakeEvaluationTimestampMs)

    private fun flag(): UnparsedFlag = object : UnparsedFlag {
        override val variationType: String = "boolean"
        override val variationValue: String = "true"
        override val doLog: Boolean = true
        override val allocationKey: String = fakeAllocationKey
        override val variationKey: String = fakeVariationKey
        override val extraLogging: JSONObject = JSONObject()
        override val reason: String = "TARGETING_MATCH"
        override val serialId: Long? = null
    }

    companion object {
        private const val LOAD_TIMEOUT_MS = 1_000L
        private const val MAX_TIMESTAMP_MS = 4_000_000_000_000L

        @TestConfigurationsProvider
        @JvmStatic
        fun getTestConfigurations(): List<TestConfiguration> = listOf(MainLooperTestConfiguration())
    }
}
