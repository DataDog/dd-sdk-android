/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.rum.integration

import com.datadog.android.api.feature.Feature
import com.datadog.android.core.stub.StubSDKCore
import com.datadog.android.rum.GlobalRumMonitor
import com.datadog.android.rum.Rum
import com.datadog.android.rum.RumConfiguration
import com.datadog.android.rum.RumResourceKind
import com.datadog.android.rum.RumResourceMethod
import com.datadog.android.rum.integration.tests.elmyr.RumIntegrationForgeConfigurator
import com.datadog.android.rum.integration.tests.utils.MainLooperTestConfiguration
import com.datadog.tools.unit.annotations.TestConfigurationsProvider
import com.datadog.tools.unit.extensions.TestConfigurationExtension
import com.datadog.tools.unit.extensions.config.TestConfiguration
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AutoClose
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class),
    ExtendWith(TestConfigurationExtension::class)
)
@ForgeConfiguration(RumIntegrationForgeConfigurator::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ViewAttributesAfterViewSwitchTest {

    @AutoClose
    private lateinit var stubSdkCore: StubSDKCore

    @BeforeEach
    fun `set up`(forge: Forge) {
        stubSdkCore = StubSDKCore(forge)
        Rum.enable(RumConfiguration.Builder("app-id").trackNonFatalAnrs(false).build(), stubSdkCore)
    }

    @Test
    fun `M not leak view attribute into view A W startView(A) + startResource + startView(B) + addViewAttributes`() {
        // Given
        val rumMonitor = GlobalRumMonitor.get(stubSdkCore)

        // When
        rumMonitor.startView("A", "A")
        rumMonitor.startResource("r1", RumResourceMethod.GET, "https://example.com/r1")
        stubSdkCore.advanceTimeBy(50)
        rumMonitor.startView("B", "B")
        stubSdkCore.advanceTimeBy(50)
        rumMonitor.addViewAttributes(mapOf("leak" to "fromB"))
        stubSdkCore.advanceTimeBy(50)
        rumMonitor.stopResource("r1", 200, 10L, RumResourceKind.NATIVE)
        stubSdkCore.advanceTimeBy(50)

        // Then
        val events = stubSdkCore.eventsWritten(Feature.RUM_FEATURE_NAME)
            .map { JsonParser.parseString(it.eventData).asJsonObject }
        val viewAEvents = events.filter { it.getAsJsonObject("view").get("name")?.asString == "A" }
        assertThat(viewAEvents).isNotEmpty
        viewAEvents.forEach { evt ->
            assertThat(evt.contextOrEmpty().has("leak"))
                .describedAs(
                    "event type=${evt.get("type").asString} for view A carries view attribute set while B active"
                )
                .isFalse()
        }
    }

    private fun JsonObject.contextOrEmpty(): JsonObject = getAsJsonObject("context") ?: JsonObject()

    companion object {
        private val mainLooper = MainLooperTestConfiguration()

        @TestConfigurationsProvider
        @JvmStatic
        fun getTestConfigurations(): List<TestConfiguration> {
            return listOf(mainLooper)
        }
    }
}
