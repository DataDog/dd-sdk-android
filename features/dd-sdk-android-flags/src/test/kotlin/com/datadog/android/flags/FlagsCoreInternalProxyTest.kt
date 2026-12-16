/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags

import com.datadog.android.DatadogSite
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.context.DatadogContext
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureScope
import com.datadog.android.core.InternalSdkCore
import com.datadog.android.flags.internal.FlagsFeature
import com.datadog.android.flags.internal.evaluation.ExperimentationOptOut
import com.datadog.android.flags.model.ErrorCode
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.model.ResolutionReason
import com.datadog.android.flags.utils.forge.ForgeConfigurator
import com.datadog.android.internal.time.TimeProvider
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import okhttp3.Call
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.Base64

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(ForgeConfigurator::class)
internal class FlagsCoreInternalProxyTest {

    @Mock
    lateinit var mockSdkCore: InternalSdkCore

    @Mock
    lateinit var mockFlagsFeatureScope: FeatureScope

    @Mock
    lateinit var mockFlagsFeature: FlagsFeature

    @Mock
    lateinit var mockTimeProvider: TimeProvider

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @Forgery
    lateinit var fakeDatadogContext: DatadogContext

    @StringForgery
    lateinit var fakeTargetingKey: String

    private val events = mutableListOf<_FlagsCoreInternalProxy.Event>()
    private val requests = mutableListOf<Request>()
    private lateinit var testedProxy: _FlagsCoreInternalProxy

    @BeforeEach
    fun `set up`() {
        fakeDatadogContext = fakeDatadogContext.copy(
            site = DatadogSite.US1,
            env = "test",
            source = "android",
            featuresContext = emptyMap()
        )
        whenever(mockSdkCore.timeProvider) doReturn mockTimeProvider
        whenever(mockSdkCore.internalLogger) doReturn mockInternalLogger
        whenever(mockSdkCore.getFeature(Feature.FLAGS_FEATURE_NAME)) doReturn mockFlagsFeatureScope
        whenever(mockSdkCore.getDatadogContext(setOf(Feature.RUM_FEATURE_NAME))) doAnswer { fakeDatadogContext }
        whenever(mockFlagsFeatureScope.unwrap<FlagsFeature>()) doReturn mockFlagsFeature
        whenever(mockFlagsFeature.flagsConfiguration) doReturn FlagsConfiguration.Builder().build()
        testedProxy = _FlagsCoreInternalProxy(ExperimentationOptOutMode.DISABLED) { events.add(it) }
    }

    // region Codec

    @Test
    fun `M write the string again W configurationFromString() + configurationToString()`() {
        // Given
        val wire = rulesWire()

        // When
        val configuration = _FlagsCoreInternalProxy.configurationFromString(wire)
        val written = _FlagsCoreInternalProxy.configurationToString(configuration)

        // Then
        assertThat(JsonParser.parseString(written)).isEqualTo(JsonParser.parseString(wire))
    }

    @Test
    fun `M report the decoding error W configurationFromString() {not a configuration}`() {
        // Given
        testedProxy.setConfiguration(_FlagsCoreInternalProxy.configurationFromString("not JSON"))

        // When
        val failure = testedProxy.setContext(mapOf("targetingKey" to fakeTargetingKey))

        // Then
        assertThat(failure?.errorCode).isEqualTo(ErrorCode.PARSE_ERROR)
        assertThat(failure?.errorMessage).isEqualTo("Invalid flags configuration wire format")
    }

    // endregion

    // region Core

    @Test
    fun `M emit the core's events W setConfiguration() {context set}`() {
        // Given
        testedProxy.setContext(mapOf("targetingKey" to fakeTargetingKey))

        // When
        testedProxy.setConfiguration(_FlagsCoreInternalProxy.configurationFromString(rulesWire()))
        testedProxy.setConfiguration(_FlagsCoreInternalProxy.configurationFromString("""{"version":1}"""))

        // Then
        assertThat(events).hasSize(3)
        assertThat(events[0]).isSameAs(_FlagsCoreInternalProxy.Event.Ready)
        assertThat(events[1]).isSameAs(_FlagsCoreInternalProxy.Event.ConfigurationChanged)
        val failure = (events[2] as _FlagsCoreInternalProxy.Event.Error).failure
        assertThat(failure.errorCode).isEqualTo(ErrorCode.PARSE_ERROR)
        assertThat(failure.errorMessage).isEqualTo("Flags configuration contains no usable capability")
    }

    @Test
    fun `M return the installed configuration W getConfiguration()`() {
        // Given
        val before = testedProxy.getConfiguration()
        testedProxy.setConfiguration(_FlagsCoreInternalProxy.configurationFromString(rulesWire()))

        // When
        val installed = checkNotNull(testedProxy.getConfiguration())

        // Then
        assertThat(before).isNull()
        assertThat(JsonParser.parseString(_FlagsCoreInternalProxy.configurationToString(installed)))
            .isEqualTo(JsonParser.parseString(rulesWire()))
    }

    @Test
    fun `M evaluate the context and return its tracking form W evaluate()`() {
        // Given
        testedProxy.setConfiguration(_FlagsCoreInternalProxy.configurationFromString(rulesWire()))
        val context = mapOf(
            "targetingKey" to fakeTargetingKey,
            "country" to "US",
            "age" to 30.0,
            "premium" to true,
            "tags" to listOf("a", null),
            "address" to mapOf("city" to "Paris"),
            "dd_assignment_token" to "header.payload.signature"
        )

        // When
        val evaluation = testedProxy.evaluate(TEST_FLAG, false, context)

        // Then
        assertThat(evaluation.details.value).isTrue()
        assertThat(evaluation.details.reason).isEqualTo(ResolutionReason.TARGETING_MATCH)
        assertThat(evaluation.flag?.allocationKey).isEqualTo("allocation")
        assertThat(evaluation.flag?.doLog).isTrue()
        assertThat(evaluation.errorCode).isNull()
        assertThat(evaluation.context).isEqualTo(
            EvaluationContext(
                fakeTargetingKey,
                mapOf(
                    "country" to "US",
                    "age" to "30",
                    "premium" to "true",
                    "tags" to "[\"a\",null]",
                    "address" to "{\"city\":\"Paris\"}"
                )
            )
        )
    }

    @Test
    fun `M return the exact error code W evaluate() {no targeting key for a sharded flag}`() {
        // Given
        testedProxy.setConfiguration(_FlagsCoreInternalProxy.configurationFromString(rulesWire()))

        // When
        val evaluation = testedProxy.evaluate(TEST_FLAG, false, mapOf("country" to "US"))

        // Then
        assertThat(evaluation.errorCode).isEqualTo("TARGETING_KEY_MISSING")
        assertThat(evaluation.details.errorCode).isEqualTo(ErrorCode.INVALID_CONTEXT)
        assertThat(evaluation.details.reason).isEqualTo(ResolutionReason.ERROR)
        assertThat(evaluation.flag).isNull()
        assertThat(evaluation.context).isEqualTo(EvaluationContext("", mapOf("country" to "US")))
    }

    // endregion

    // region Fetches

    @Test
    fun `M return the rules entry W fetchRulesConfiguration()`() {
        // Given
        stubResponse(body = BROWSER_RULES, headers = mapOf("ETag" to "\"v1\""))

        // When
        val result = _FlagsCoreInternalProxy.fetchRulesConfiguration(mockSdkCore, listOf("beta"), null)

        // Then
        val configuration = (result as _FlagsCoreInternalProxy.FetchResult.Success).configuration
        val written = JsonParser.parseString(_FlagsCoreInternalProxy.configurationToString(configuration)).asJsonObject
        val rules = written.getAsJsonObject("rules")
        assertThat(rules["response"].asString).isEqualTo(Base64.getEncoder().encodeToString(BROWSER_RULES))
        assertThat(rules["etag"].asString).isEqualTo("\"v1\"")
        assertThat(requests.single().url.toString()).isEqualTo("$RULES_URL?dd_env=test&selected_flag_tags=beta")
    }

    @Test
    fun `M fail with the browser's message W fetchRulesConfiguration() {status not OK}`() {
        // Given
        stubResponse(
            status = 404,
            body = """{"errors":[{"detail":"Environment not found"}]}""".toByteArray(),
            headers = mapOf("Content-Type" to "application/json")
        )

        // When
        val result = _FlagsCoreInternalProxy.fetchRulesConfiguration(mockSdkCore, null, null)

        // Then
        val failure = (result as _FlagsCoreInternalProxy.FetchResult.Error).failure
        assertThat(failure.errorCode).isEqualTo(ErrorCode.GENERAL)
        assertThat(failure.errorMessage).isEqualTo("Failed to fetch flag configuration: Environment not found")
    }

    @Test
    fun `M fail without a request W fetchRulesConfiguration() {Flags not enabled}`() {
        // Given
        whenever(mockSdkCore.getFeature(Feature.FLAGS_FEATURE_NAME)) doReturn null

        // When
        val result = _FlagsCoreInternalProxy.fetchRulesConfiguration(mockSdkCore, null, null)

        // Then
        val failure = (result as _FlagsCoreInternalProxy.FetchResult.Error).failure
        assertThat(failure.errorCode).isEqualTo(ErrorCode.PROVIDER_NOT_READY)
        assertThat(requests).isEmpty()
    }

    @Test
    fun `M return the precomputed entry for the context W fetchPrecomputedConfiguration()`() {
        // Given
        stubResponse(body = PRECOMPUTED_RESPONSE.toByteArray())
        val context = mapOf("targetingKey" to fakeTargetingKey, "dd_assignment_token" to "header.payload.signature")

        // When
        val result = _FlagsCoreInternalProxy.fetchPrecomputedConfiguration(
            mockSdkCore,
            context,
            ExperimentationOptOutMode.DISABLED
        )

        // Then
        val configuration = (result as _FlagsCoreInternalProxy.FetchResult.Success).configuration
        testedProxy.setConfiguration(configuration)
        val evaluation = testedProxy.evaluate(STATIC_FLAG, "default", mapOf("targetingKey" to fakeTargetingKey))
        assertThat(evaluation.details.value).isEqualTo("static-value")
        val written = JsonParser.parseString(_FlagsCoreInternalProxy.configurationToString(configuration))
        assertThat(written.asJsonObject.getAsJsonObject("precomputed")["context"])
            .isEqualTo(JsonObject().apply { addProperty("targetingKey", fakeTargetingKey) })
        assertThat(requests.single().header("dd-assignment-token")).isEqualTo("header.payload.signature")
    }

    @Test
    fun `M fail with the browser's message W fetchPrecomputedConfiguration() {status not OK}`() {
        // Given
        stubResponse(
            status = 404,
            body = """{"errors":[{"detail":"Environment not found"}]}""".toByteArray(),
            headers = mapOf("Content-Type" to "application/json")
        )

        // When
        val result = _FlagsCoreInternalProxy.fetchPrecomputedConfiguration(
            mockSdkCore,
            mapOf("targetingKey" to fakeTargetingKey),
            ExperimentationOptOutMode.DISABLED
        )

        // Then
        val failure = (result as _FlagsCoreInternalProxy.FetchResult.Error).failure
        assertThat(failure.errorCode).isEqualTo(ErrorCode.GENERAL)
        assertThat(failure.errorMessage).isEqualTo("Failed to fetch flag configuration: Environment not found")
    }

    @Test
    fun `M fail with INVALID_CONTEXT W fetchPrecomputedConfiguration() {invalid opt-out timestamp}`() {
        // Given
        stubResponse(body = PRECOMPUTED_RESPONSE.toByteArray())
        val context = mapOf("targetingKey" to fakeTargetingKey, ExperimentationOptOut.ATTRIBUTE to "yesterday")

        // When
        val result = _FlagsCoreInternalProxy.fetchPrecomputedConfiguration(
            mockSdkCore,
            context,
            ExperimentationOptOutMode.IMMEDIATE
        )

        // Then
        val failure = (result as _FlagsCoreInternalProxy.FetchResult.Error).failure
        assertThat(failure.errorCode).isEqualTo(ErrorCode.INVALID_CONTEXT)
        assertThat(failure.errorMessage).isEqualTo(ExperimentationOptOut.INVALID_CONTEXT_MESSAGE)
        assertThat(requests).isEmpty()
    }

    // endregion

    private fun stubResponse(status: Int = 200, body: ByteArray, headers: Map<String, String> = emptyMap()) {
        val callFactory = Call.Factory { request ->
            requests.add(request)
            val response = Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(status)
                .message("")
                .apply { headers.forEach { (name, value) -> header(name, value) } }
                .body(body.toResponseBody())
                .build()
            mock<Call>().apply { whenever(execute()) doReturn response }
        }
        whenever(mockSdkCore.createOkHttpCallFactory(any())) doReturn callFactory
    }

    private fun rulesWire(): String = JsonObject().apply {
        addProperty("version", 1)
        add("rules", JsonObject().apply { addProperty("response", RULES_RESPONSE) })
    }.toString()

    private companion object {
        const val TEST_FLAG = "test-flag"
        const val STATIC_FLAG = "static-flag"
        const val RULES_URL =
            "https://ufc-client.ff-cdn.datadoghq.com/api/v2/feature-flagging/config/rules-based/client"

        /**
         * The browser's rules fixture (`rules-v1-wire.json`): `test-flag` serves `on` (true) from `allocation`, which
         * logs exposures, to a subject in `US`, and from `fallback` to any other subject. Both allocations shard on
         * the targeting key.
         */
        const val RULES_RESPONSE = "CgQIABAAEgRwcm9kGm0KCXRlc3QtZmxhZxJgCAAQBBoECAAoASIsCgphbGxvY2F0aW9uEAAaDBIKCgRz" +
            "YWx0EAEYZCIMCgQIABBkEAAYByABKAEiJgoIZmFsbGJhY2saDBIKCgRzYWx0EAEYZCIMCgQIABBkEAAYByACIgYSBAoCCAMiAgoAKgJv" +
            "bioDb2ZmKgJVUyoHY291bnRyeTIEXlVTJDoJCgExCgEyCgEzSgYqBAgAEAJQAA=="
        val BROWSER_RULES: ByteArray = Base64.getDecoder().decode(RULES_RESPONSE)
        const val PRECOMPUTED_RESPONSE = """{"data":{"attributes":{"createdAt":"2026-07-06T23:01:56.822Z",
            "flags":{"static-flag":{"allocationKey":"static-allocation","variationKey":"static-variation",
            "variationType":"string","variationValue":"static-value","reason":"TARGETING_MATCH","doLog":true}}}}}"""
    }
}
