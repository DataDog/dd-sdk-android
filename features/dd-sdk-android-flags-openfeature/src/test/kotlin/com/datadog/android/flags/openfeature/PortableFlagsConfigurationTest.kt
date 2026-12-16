/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.openfeature

import com.datadog.android.api.InternalLogger
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.flags.ExperimentalFlagsApi
import com.datadog.android.flags.openfeature.CoreProviderFixtures.PRECOMPUTED_WIRE
import com.datadog.android.flags.openfeature.CoreProviderFixtures.RULES_WIRE
import com.datadog.android.flags.openfeature.CoreProviderFixtures.jsonValue
import com.datadog.android.flags.openfeature.CoreProviderFixtures.openFeatureErrorOf
import com.datadog.android.flags.openfeature.CoreProviderFixtures.staticUser
import com.datadog.tools.unit.forge.BaseConfigurator
import dev.openfeature.kotlin.sdk.exceptions.OpenFeatureError
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import kotlinx.coroutines.test.runTest
import org.assertj.core.api.Assertions.assertThat
import org.json.JSONObject
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

@OptIn(ExperimentalFlagsApi::class)
@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(BaseConfigurator::class)
internal class PortableFlagsConfigurationTest {

    @Mock
    lateinit var mockSdkCore: FeatureSdkCore

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @BeforeEach
    fun `set up`() {
        whenever(mockSdkCore.internalLogger) doReturn mockInternalLogger
        whenever(mockSdkCore.getFeature(Feature.FLAGS_FEATURE_NAME)) doReturn null
    }

    @Test
    fun `M write the string again W fromString() + toConfigurationString()`() {
        // When
        val rules = PortableFlagsConfiguration.fromString(RULES_WIRE).toConfigurationString()
        val precomputed = PortableFlagsConfiguration.fromString(PRECOMPUTED_WIRE).toConfigurationString()

        // Then
        assertThat(jsonValue(JSONObject(rules))).isEqualTo(jsonValue(JSONObject(RULES_WIRE)))
        assertThat(jsonValue(JSONObject(precomputed))).isEqualTo(jsonValue(JSONObject(PRECOMPUTED_WIRE)))
    }

    @Test
    fun `M write no context W toString()`() {
        // When
        val configuration = PortableFlagsConfiguration.fromString(PRECOMPUTED_WIRE)

        // Then
        // Logging a configuration, or a string template, must not write the saved context.
        assertThat(configuration.toString()).isEqualTo("PortableFlagsConfiguration")
        assertThat("installed $configuration").isEqualTo("installed PortableFlagsConfiguration")
    }

    @Test
    fun `M throw ProviderNotReadyError W fetchRules() and fetchPrecomputed() {Flags not enabled}`() = runTest {
        // When
        val rulesError = openFeatureErrorOf { PortableFlagsConfiguration.fetchRules(sdkCore = mockSdkCore) }
        val precomputedError = openFeatureErrorOf {
            PortableFlagsConfiguration.fetchPrecomputed(staticUser(), sdkCore = mockSdkCore)
        }

        // Then
        assertThat(rulesError).isInstanceOf(OpenFeatureError.ProviderNotReadyError::class.java)
            .hasMessage("Failed to fetch flag configuration: enable Flags for this SDK instance first")
        assertThat(precomputedError).isInstanceOf(OpenFeatureError.ProviderNotReadyError::class.java)
            .hasMessage("Failed to fetch flag configuration: enable Flags for this SDK instance first")
    }
}
