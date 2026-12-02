/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.integration

import com.datadog.android.api.feature.Feature
import com.datadog.android.flags.FlagsClient
import com.datadog.android.flags._FlagsInternalProxy
import com.datadog.android.flags.integration.tests.elmyr.FlagsIntegrationForgeConfigurator
import com.datadog.android.flags.integration.tests.utils.FakeAssignment
import com.datadog.android.flags.integration.tests.utils.FlagsTelemetryTestFixture
import com.datadog.android.flags.integration.tests.utils.MainLooperTestConfiguration
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.model.FlagSnapshotFeature
import com.datadog.android.flags.model.UnparsedFlagWithFeatures
import com.datadog.tools.unit.annotations.TestConfigurationsProvider
import com.datadog.tools.unit.extensions.TestConfigurationExtension
import com.datadog.tools.unit.extensions.config.TestConfiguration
import com.google.gson.JsonObject
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.json.JSONArray
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

@ExtendWith(ForgeExtension::class, TestConfigurationExtension::class)
@ForgeConfiguration(FlagsIntegrationForgeConfigurator::class)
internal class FlagSnapshotFeaturesTest {
    private val context = EvaluationContext("subject")
    private lateinit var fixture: FlagsTelemetryTestFixture
    private lateinit var proxy: _FlagsInternalProxy

    @BeforeEach
    fun `set up`(forge: Forge) {
        fixture = FlagsTelemetryTestFixture(forge)
        val features = JSONArray(checkNotNull(javaClass.getResource("/snapshot-features.json")).readText())
        fixture.assignments(mapOf("flag" to FakeAssignment("boolean", true, "on", "allocation", features = features)))
        val client = FlagsClient.Builder(sdkCore = fixture.core).build()
        client.setEvaluationContext(context)
        proxy = _FlagsInternalProxy(client)
    }

    @AfterEach
    fun `tear down`() = fixture.close()

    @Test
    fun `M export typed values and original destinations W getFlagAssignmentsSnapshot()`() {
        // When
        val flag = proxy.getFlagAssignmentsSnapshot(context)?.get("flag") as? UnparsedFlagWithFeatures

        // Then
        assertThat(flag?.features).containsExactly(
            FlagSnapshotFeature("label", "2026", listOf("EXPOSURE")),
            FlagSnapshotFeature("score", 0.5, listOf("EVALUATION")),
            FlagSnapshotFeature("enabled", false, listOf("EXPOSURE", "EVALUATION")),
            FlagSnapshotFeature("hook", "metadata", listOf("HOOK", "FUTURE"))
        )
    }

    @Test
    fun `M route bridged features W trackFlagExposure() and trackFlagEvaluationEvent()`() {
        // Given
        val captured = proxy.getFlagAssignmentsSnapshot().getValue("flag") as UnparsedFlagWithFeatures
        val bridged = object : UnparsedFlagWithFeatures by captured {}

        // When
        proxy.trackFlagExposure("flag", bridged, context)
        proxy.trackFlagEvaluationEvent("flag", bridged, context, null)
        fixture.flush()

        // Then
        val exposure = fixture.events(Feature.FLAGS_FEATURE_NAME).single()
        val evaluation = fixture.events(Feature.FLAGS_EVALUATIONS_FEATURE_NAME).single()
        assertThat(exposure["features"]).isEqualTo(
            JsonObject().apply {
                addProperty("label", "2026")
                addProperty("enabled", false)
            }
        )
        assertThat(evaluation["features"]).isEqualTo(
            JsonObject().apply {
                addProperty("score", 0.5)
                addProperty("enabled", false)
            }
        )
    }

    companion object {
        @TestConfigurationsProvider
        @JvmStatic
        fun getTestConfigurations(): List<TestConfiguration> = listOf(MainLooperTestConfiguration())
    }
}
