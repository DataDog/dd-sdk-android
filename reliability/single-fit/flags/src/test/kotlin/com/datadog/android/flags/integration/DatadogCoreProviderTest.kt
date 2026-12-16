/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.integration

import com.datadog.android.api.feature.Feature
import com.datadog.android.flags.ExperimentalFlagsApi
import com.datadog.android.flags.integration.tests.elmyr.FlagsIntegrationForgeConfigurator
import com.datadog.android.flags.integration.tests.utils.FlagsTelemetryTestFixture
import com.datadog.android.flags.integration.tests.utils.MainLooperTestConfiguration
import com.datadog.android.flags.openfeature.DatadogCoreProvider
import com.datadog.android.flags.openfeature.PortableFlagsConfiguration
import com.datadog.tools.unit.annotations.TestConfigurationsProvider
import com.datadog.tools.unit.extensions.TestConfigurationExtension
import com.datadog.tools.unit.extensions.config.TestConfiguration
import dev.openfeature.kotlin.sdk.ImmutableContext
import dev.openfeature.kotlin.sdk.OpenFeatureAPI
import dev.openfeature.kotlin.sdk.Value
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import java.util.Base64

/**
 * The whole path of a saved configuration, through the real Flags and RUM features: fetch the rules, save them, read
 * them again, install them in [DatadogCoreProvider], then evaluate through OpenFeature.
 */
@OptIn(ExperimentalFlagsApi::class)
@ExtendWith(ForgeExtension::class, TestConfigurationExtension::class)
@ForgeConfiguration(FlagsIntegrationForgeConfigurator::class)
internal class DatadogCoreProviderTest {

    @StringForgery
    lateinit var fakeTargetingKey: String

    private lateinit var fixture: FlagsTelemetryTestFixture

    @AfterEach
    fun `tear down`() {
        runBlocking { OpenFeatureAPI.shutdown() }
        fixture.close()
    }

    @Test
    fun `M serve the saved rules W fetchRules() + toConfigurationString() + fromString() + setProviderAndWait()`(
        forge: Forge
    ) {
        // Given
        fixture = FlagsTelemetryTestFixture(forge)
        fixture.stubCore.stubNetworkResponses { request ->
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .header("ETag", "\"v1\"")
                .body(Base64.getDecoder().decode(RULES_RESPONSE).toResponseBody())
                .build()
        }

        // When
        val fetched = runBlocking { PortableFlagsConfiguration.fetchRules(sdkCore = fixture.core) }
        val saved = fetched.toConfigurationString()
        val provider = DatadogCoreProvider.Builder(fixture.core).build()
        provider.setConfiguration(PortableFlagsConfiguration.fromString(saved))
        runBlocking {
            OpenFeatureAPI.setProviderAndWait(
                provider,
                ImmutableContext(fakeTargetingKey, mapOf("country" to Value.String("US"))),
                Dispatchers.Unconfined
            )
        }
        val first = OpenFeatureAPI.getClient().getBooleanDetails(TEST_FLAG, false)
        val repeated = OpenFeatureAPI.getClient().getBooleanDetails(TEST_FLAG, false)
        fixture.flush()

        // Then
        val request = fixture.stubCore.requestsSent().single()
        assertThat(request.method).isEqualTo("GET")
        assertThat(request.url.toString()).startsWith("https://flags.example.test/assignments?dd_env=")
        assertThat(saved).contains("\"etag\":\"\\\"v1\\\"\"")
        assertThat(first.value).isTrue()
        assertThat(first.variant).isEqualTo("on")
        assertThat(first.reason).isEqualTo("TARGETING_MATCH")
        assertThat(first.errorCode).isNull()
        assertThat(first.metadata.getBoolean("__dd_exposure_cache_hit")).isFalse()
        assertThat(repeated.metadata.getBoolean("__dd_exposure_cache_hit")).isTrue()
        val exposure = fixture.events(Feature.FLAGS_FEATURE_NAME).single()
        assertThat(exposure.getAsJsonObject("flag")["key"].asString).isEqualTo(TEST_FLAG)
        assertThat(exposure.getAsJsonObject("allocation")["key"].asString).isEqualTo("allocation")
        assertThat(exposure.getAsJsonObject("variant")["key"].asString).isEqualTo("on")
        assertThat(exposure.getAsJsonObject("subject")["id"].asString).isEqualTo(fakeTargetingKey)
    }

    companion object {
        private const val TEST_FLAG = "test-flag"

        /**
         * The rules response of the browser SDK's `rules-v1-wire.json`: `test-flag` serves "on" from `allocation`,
         * which logs exposures, to a subject whose `country` is "US".
         */
        private const val RULES_RESPONSE =
            "CgQIABAAEgRwcm9kGm0KCXRlc3QtZmxhZxJgCAAQBBoECAAoASIsCgphbGxvY2F0aW9uEAAaDBIKCgRzYWx0EAEYZCIMCgQI" +
                "ABBkEAAYByABKAEiJgoIZmFsbGJhY2saDBIKCgRzYWx0EAEYZCIMCgQIABBkEAAYByACIgYSBAoCCAMiAgoAKgJvbioDb2Zm" +
                "KgJVUyoHY291bnRyeTIEXlVTJDoJCgExCgEyCgEzSgYqBAgAEAJQAA=="

        @TestConfigurationsProvider
        @JvmStatic
        fun getTestConfigurations(): List<TestConfiguration> = listOf(MainLooperTestConfiguration())
    }
}
