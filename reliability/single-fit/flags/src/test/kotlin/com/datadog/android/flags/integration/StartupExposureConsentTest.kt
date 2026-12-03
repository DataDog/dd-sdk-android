/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.integration

import com.datadog.android.api.context.DatadogContext
import com.datadog.android.api.feature.EventWriteScope
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.Feature.Companion.FLAGS_FEATURE_NAME
import com.datadog.android.api.feature.FeatureScope
import com.datadog.android.flags.FlagsClient
import com.datadog.android.flags._FlagsInternalProxy
import com.datadog.android.flags.integration.tests.elmyr.FlagsIntegrationForgeConfigurator
import com.datadog.android.flags.integration.tests.utils.FakeAssignment
import com.datadog.android.flags.integration.tests.utils.FlagsTelemetryTestFixture
import com.datadog.android.flags.integration.tests.utils.MainLooperTestConfiguration
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.model.UnparsedFlag
import com.datadog.android.privacy.TrackingConsent
import com.datadog.android.privacy.TrackingConsentProviderCallback
import com.datadog.tools.unit.annotations.TestConfigurationsProvider
import com.datadog.tools.unit.extensions.TestConfigurationExtension
import com.datadog.tools.unit.extensions.config.TestConfiguration
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

@ExtendWith(ForgeExtension::class, TestConfigurationExtension::class)
@ForgeConfiguration(FlagsIntegrationForgeConfigurator::class)
internal class StartupExposureConsentTest {
    private lateinit var fixture: FlagsTelemetryTestFixture
    private lateinit var context: EvaluationContext
    private lateinit var assignment: UnparsedFlag
    private lateinit var flagKey: String
    private lateinit var proxy: _FlagsInternalProxy
    private val contextTasks = ArrayDeque<() -> Unit>()
    private var consent = TrackingConsent.NOT_GRANTED
    private val writes = mutableListOf<TrackingConsent>()
    private var writeContextRequests = 0

    @BeforeEach
    fun `set up`(forge: Forge) {
        fixture = FlagsTelemetryTestFixture(forge)
        context = EvaluationContext(forge.anAlphabeticalString())
        flagKey = forge.anAlphabeticalString()
        val flag = FakeAssignment("boolean", true, forge.anAlphabeticalString(), forge.anAlphabeticalString())
        fixture.assignments(mapOf(flagKey to flag))
        val client = FlagsClient.Builder(sdkCore = fixture.core).build()
        client.setEvaluationContext(context)
        assignment = _FlagsInternalProxy(client).getFlagAssignmentsSnapshot().getValue(flagKey)
        fixture.wrapFlagsScope = ::pausedScope
    }

    @AfterEach
    fun `tear down`() = fixture.close()

    @ParameterizedTest
    @EnumSource(value = TrackingConsent::class, names = ["GRANTED", "PENDING"])
    fun `M hand off a startup replay once W trackFlagExposure() before initial consent`(initial: TrackingConsent) {
        // Given
        consent = initial
        enableFlags()

        // When
        repeat(2) { proxy.trackFlagExposure(flagKey, assignment, context) }
        drainContext()

        // Then
        assertThat(writeContextRequests).isEqualTo(1)
        assertThat(writes).containsExactly(initial)
        assertThat(fixture.events(FLAGS_FEATURE_NAME)).hasSize(1)
    }

    @Test
    fun `M discard provisional exposure W trackFlagExposure() across initial denial and grant`() {
        // Given
        enableFlags()
        contextTasks.addLast(::grantConsent)

        // When
        proxy.trackFlagExposure(flagKey, assignment, context)
        drainContext()
        val beforeReevaluation = writes.toList()
        repeat(2) { proxy.trackFlagExposure(flagKey, assignment, context) }
        drainContext()

        // Then
        assertThat(beforeReevaluation).isEmpty()
        assertThat(writes).containsExactly(TrackingConsent.GRANTED)
    }

    @Test
    fun `M invalidate startup replay W trackFlagExposure() when grant notification precedes the initial read`() {
        // Given
        contextTasks.addLast(::grantConsent)
        enableFlags()

        // When
        proxy.trackFlagExposure(flagKey, assignment, context)
        drainContext()
        val beforeReevaluation = writes.toList()
        proxy.trackFlagExposure(flagKey, assignment, context)
        drainContext()

        // Then
        assertThat(beforeReevaluation).isEmpty()
        assertThat(writes).containsExactly(TrackingConsent.GRANTED)
    }

    private fun enableFlags() {
        fixture.restartFlags()
        proxy = _FlagsInternalProxy(FlagsClient.Builder(sdkCore = fixture.core).build())
    }

    private fun grantConsent() {
        val previous = consent
        consent = TrackingConsent.GRANTED
        val feature = checkNotNull(fixture.core.getFeature(FLAGS_FEATURE_NAME)).unwrap<Feature>()
        (feature as TrackingConsentProviderCallback).onConsentUpdated(previous, consent)
    }

    private fun drainContext() {
        while (contextTasks.isNotEmpty()) contextTasks.removeFirst().invoke()
    }

    private fun pausedScope(scope: FeatureScope): FeatureScope = object : FeatureScope by scope {
        override fun withContext(withFeatureContexts: Set<String>, callback: (DatadogContext) -> Unit) {
            contextTasks.addLast {
                scope.withContext(withFeatureContexts) { callback(it.copy(trackingConsent = consent)) }
            }
        }

        override fun withWriteContext(
            withFeatureContexts: Set<String>,
            callback: (DatadogContext, EventWriteScope) -> Unit
        ) {
            writeContextRequests++
            contextTasks.addLast {
                scope.withWriteContext(withFeatureContexts) { ctx, write ->
                    callback(ctx.copy(trackingConsent = consent)) { block ->
                        writes.add(consent)
                        write(block)
                    }
                }
            }
        }
    }

    companion object {
        @TestConfigurationsProvider
        @JvmStatic
        fun getTestConfigurations(): List<TestConfiguration> = listOf(MainLooperTestConfiguration())
    }
}
