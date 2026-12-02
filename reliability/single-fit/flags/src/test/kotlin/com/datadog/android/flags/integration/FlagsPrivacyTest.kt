/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.integration

import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.StorageBackedFeature
import com.datadog.android.api.net.RequestExecutionContext
import com.datadog.android.api.storage.RawBatchEvent
import com.datadog.android.core.stub.StubSDKCore
import com.datadog.android.flags.ExperimentationOptOutMode
import com.datadog.android.flags.Flags
import com.datadog.android.flags.FlagsClient
import com.datadog.android.flags.FlagsConfiguration
import com.datadog.android.flags._FlagsInternalProxy
import com.datadog.android.flags.integration.FlagsClientTest.Companion.createStubSdkCore
import com.datadog.android.flags.integration.tests.elmyr.FlagsIntegrationForgeConfigurator
import com.datadog.android.flags.integration.tests.utils.FakeAssignment
import com.datadog.android.flags.integration.tests.utils.bodyAsJson
import com.datadog.android.flags.integration.tests.utils.httpResponse
import com.datadog.android.flags.integration.tests.utils.precomputedAssignmentsBody
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.model.UnparsedFlag
import com.datadog.android.flags.model.UnparsedFlagWithConsent
import com.datadog.android.flags.openfeature.asOpenFeatureProvider
import dev.openfeature.kotlin.sdk.FeatureProvider
import dev.openfeature.kotlin.sdk.ImmutableContext
import dev.openfeature.kotlin.sdk.OpenFeatureAPI
import dev.openfeature.kotlin.sdk.Value
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.assertj.core.api.Assertions.assertThat
import org.json.JSONObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import dev.openfeature.kotlin.sdk.EvaluationContext as OpenFeatureEvaluationContext

@ExtendWith(ForgeExtension::class)
@ForgeConfiguration(FlagsIntegrationForgeConfigurator::class)
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal class FlagsPrivacyTest {
    private lateinit var stubSdkCore: StubSDKCore

    @BeforeEach
    fun `set up`(forge: Forge) {
        stubSdkCore = createStubSdkCore(forge)
        stubSdkCore.stubDataStore(Feature.FLAGS_FEATURE_NAME)
    }

    @AfterEach
    fun `tear down`() = runTest {
        OpenFeatureAPI.shutdown()
        stubSdkCore.stopFeatures()
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M enforce five state consent on the wire W resolve + stop`(fakeOpenFeature: Boolean) = runTest {
        // Given
        val client = buildClient()
        val provider = client.asOpenFeatureProvider()
        val fakeConsentValues = listOf(null, false, JSONObject.NULL, "true", true)

        // When
        fakeConsentValues.forEachIndexed { index, consent ->
            stubAssignments(consent)
            val key = "flag-$index"
            if (fakeOpenFeature) {
                val context = ImmutableContext(
                    TARGETING_KEY,
                    mapOf("email" to Value.String(CONTEXT_CANARY), "consent_case" to Value.Integer(index))
                )
                if (index == 0) {
                    OpenFeatureAPI.setProviderAndWait(
                        provider,
                        context,
                        UnconfinedTestDispatcher(testScheduler)
                    )
                } else {
                    OpenFeatureAPI.setEvaluationContextAndWait(context)
                }
                repeat(2) { assertThat(OpenFeatureAPI.getClient().getBooleanValue(key, false)).isTrue() }
            } else {
                client.setEvaluationContext(EvaluationContext(TARGETING_KEY, mapOf("email" to CONTEXT_CANARY)))
                repeat(2) { assertThat(client.resolveBooleanValue(key, false)).isTrue() }
            }
        }
        stubSdkCore.stopFeatures()
        val wire = wireBody()
        val events = wire.lineSequence().filter { it.isNotBlank() }.map(::JSONObject).toList()

        // Then
        assertThat(stubSdkCore.requestsSent()).hasSize(5)
        assertThat(events).hasSize(5)
        events.forEachIndexed { index, event ->
            assertThat(event.getString("targeting_key")).isEqualTo(if (index == 4) TARGETING_KEY else HASHED_KEY)
            assertThat(event.getInt("evaluation_count")).isEqualTo(2)
            assertThat(event.getJSONObject("context").has("evaluation")).isFalse()
            assertThat(event.has("error")).isFalse()
        }
        assertThat(wire).doesNotContain(CONTEXT_CANARY)
        assertThat(wireBody(attempt = 2)).isEqualTo(wire)
        assertThat(
            stubSdkCore.requestsSent().first().bodyAsJson()
                .getJSONObject("data").getJSONObject("attributes")
                .getJSONObject("subject").getString("targeting_key")
        ).isEqualTo(TARGETING_KEY)
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M keep evaluation time consent and errors W resolve + refresh + stop`(fakeOpenFeature: Boolean) = runTest {
        // Given
        val client = buildClient()
        val provider = client.asOpenFeatureProvider()
        stubAssignments(false)
        OpenFeatureAPI.setProviderAndWait(
            provider,
            ImmutableContext(TARGETING_KEY),
            UnconfinedTestDispatcher(testScheduler)
        )

        // When
        listOf(false, true, false).forEach { consent ->
            stubAssignments(consent)
            client.setEvaluationContext(EvaluationContext(TARGETING_KEY))
            if (fakeOpenFeature) {
                val ofClient = OpenFeatureAPI.getClient()
                ofClient.getBooleanValue("flag-0", false)
                ofClient.getBooleanValue("missing", false)
                ofClient.getBooleanValue("hostile", false)
                ofClient.getIntegerValue("broken", 0)
            } else {
                client.resolveBooleanValue("flag-0", false)
                client.resolveBooleanValue("missing", false)
                client.resolveBooleanValue("hostile", false)
                client.resolveIntValue("broken", 0)
            }
        }
        stubSdkCore.stopFeatures()
        val events = wireBody().lineSequence().filter { it.isNotBlank() }.map(::JSONObject).toList()

        // Then
        assertThat(events).hasSize(8)
        assertThat(events.sumOf { it.getInt("evaluation_count") }).isEqualTo(12)
        listOf(HASHED_KEY to 2, TARGETING_KEY to 1).forEach { (targetingKey, count) ->
            val group = events.filter { it.getString("targeting_key") == targetingKey }
            assertThat(group).hasSize(4)
            assertThat(group.map { it.getInt("evaluation_count") }).containsOnly(count)
            assertThat(group.filter { it.has("error") }.map { it.getJSONObject("error").getString("message") })
                .containsExactlyInAnyOrder("FLAG_NOT_FOUND", "TYPE_MISMATCH", "PARSE_ERROR")
        }
        assertThat(wireBody()).doesNotContain(ERROR_CANARY)
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M preserve consent offline W build + resolve + stop`(fakeConsent: Boolean, forge: Forge) {
        // Given
        val dataStore = stubSdkCore.stubDataStore(Feature.FLAGS_FEATURE_NAME)
        stubAssignments(fakeConsent)
        buildClient().setEvaluationContext(EvaluationContext(TARGETING_KEY))
        stubSdkCore.stopFeatures()
        stubSdkCore = createStubSdkCore(forge)
        stubSdkCore.stubDataStore(Feature.FLAGS_FEATURE_NAME, dataStore)
        stubSdkCore.stubNetworkResponses { null }
        val client = buildClient()

        // When
        val details = client.resolve("flag-0", false)
        val missing = client.resolve("missing", false)
        client.setEvaluationContext(EvaluationContext(TARGETING_KEY))
        client.resolveBooleanValue("flag-0", false)
        stubSdkCore.stopFeatures()

        // Then
        assertThat(details.value).isTrue()
        assertThat(details.flagMetadata).containsEntry("__dd_observe_full_evaluation_data", fakeConsent)
        assertThat(missing.flagMetadata).containsEntry("__dd_observe_full_evaluation_data", fakeConsent)
        val events = wireBody().lineSequence().filter { it.isNotBlank() }.map(::JSONObject).toList()
        assertThat(events.map { it.getString("targeting_key") })
            .containsOnly(if (fakeConsent) TARGETING_KEY else HASHED_KEY)
        assertThat(events.sumOf { it.getInt("evaluation_count") }).isEqualTo(3)
    }

    @ParameterizedTest
    @MethodSource("malformedKeysAndConsent")
    fun `M omit malformed cached keys without losing counts W build + resolve + stop`(
        fakeKey: String,
        fakeConsent: Boolean,
        forge: Forge
    ) {
        // Given
        val dataStore = stubSdkCore.stubDataStore(Feature.FLAGS_FEATURE_NAME)
        stubAssignments(fakeConsent)
        buildClient().setEvaluationContext(EvaluationContext(fakeKey))
        stubSdkCore.stopFeatures()
        stubSdkCore = createStubSdkCore(forge)
        stubSdkCore.stubDataStore(Feature.FLAGS_FEATURE_NAME, dataStore)
        stubSdkCore.stubNetworkResponses { null }
        val client = buildClient()

        // When
        val success = client.resolve("flag-0", false)
        val missing = client.resolve("missing", false)
        client.setEvaluationContext(EvaluationContext(fakeKey))
        val afterFailedRefresh = client.resolveBooleanValue("flag-0", false)
        stubSdkCore.stopFeatures()
        val events = wireBody().lineSequence().filter { it.isNotBlank() }.map(::JSONObject).toList()

        // Then
        assertThat(success.value).isTrue()
        assertThat(missing.value).isFalse()
        assertThat(afterFailedRefresh).isTrue()
        assertThat(success.flagMetadata).containsEntry("__dd_observe_full_evaluation_data", fakeConsent)
        assertThat(missing.flagMetadata).containsEntry("__dd_observe_full_evaluation_data", fakeConsent)
        assertThat(events.map { it.getJSONObject("context").has("evaluation") }).containsOnly(false)
        assertThat(events).hasSize(2)
        assertThat(events.map { it.has("targeting_key") }).containsOnly(false)
        assertThat(events.sumOf { it.getInt("evaluation_count") }).isEqualTo(3)
        val error = events.single { it.has("error") }
        assertThat(error.getJSONObject("error").getString("message")).isEqualTo("FLAG_NOT_FOUND")
        assertThat(error.getInt("evaluation_count")).isEqualTo(1)
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M retain valid and omit malformed or missing keys W resolve + stop`(fakeConsent: Boolean) {
        // Given
        val client = buildClient()
        stubAssignments(fakeConsent)

        // When
        client.resolveBooleanValue("not-ready", false)
        listOf("", "\uD800", "\uDC00", UNICODE_KEY).forEachIndexed { index, key ->
            client.setEvaluationContext(EvaluationContext(key))
            client.resolveBooleanValue("flag-$index", false)
        }
        stubSdkCore.stopFeatures()
        val events = wireBody().lineSequence().filter { it.isNotBlank() }.map(::JSONObject).toList()

        // Then
        assertThat(events).hasSize(5)
        assertThat(events[0].has("targeting_key")).isFalse()
        assertThat(events[0].getJSONObject("error").getString("message")).isEqualTo("PROVIDER_NOT_READY")
        assertThat(events[1].getString("targeting_key")).isEmpty()
        assertThat(events.subList(2, 4).map { it.has("targeting_key") }).containsOnly(false)
        assertThat(events[4].getString("targeting_key"))
            .isEqualTo(if (fakeConsent) UNICODE_KEY else HASHED_UNICODE_KEY)
        assertThat(events.sumOf { it.getInt("evaluation_count") }).isEqualTo(5)
        assertThat(events.map { it.getJSONObject("context").has("evaluation") }).containsOnly(false)
    }

    @Test
    fun `M protect retained native snapshot W trackFlagSnapshotEvaluation + stop`() {
        // Given
        stubAssignments(false)
        val client = buildClient()
        val context = EvaluationContext(TARGETING_KEY)
        client.setEvaluationContext(context)
        val proxy = _FlagsInternalProxy(client)
        val oldFlag = checkNotNull(proxy.getFlagAssignmentsSnapshot()["flag-0"])
        stubAssignments(true)
        client.setEvaluationContext(context)

        // When
        proxy.trackFlagSnapshotEvaluation("flag-0", oldFlag, context)
        stubSdkCore.stopFeatures()

        // Then
        assertThat((oldFlag as UnparsedFlagWithConsent).observeFullEvaluationData).isFalse()
        assertThat(JSONObject(wireBody()).getString("targeting_key")).isEqualTo(HASHED_KEY)
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M preserve separate telemetry identity and snapshot consent W trackFlagSnapshotEvaluation + stop`(
        fakeConsent: Boolean
    ) {
        // Given
        stubAssignments(fakeConsent)
        val client = buildClient()
        val context = EvaluationContext(TARGETING_KEY, mapOf("email" to CONTEXT_CANARY))
        client.setEvaluationContext(context)
        val proxy = _FlagsInternalProxy(client)
        val flag = checkNotNull(proxy.getFlagAssignmentsSnapshot()["flag-0"])
        stubAssignments(!fakeConsent)
        client.setEvaluationContext(context)

        // When
        listOf(null, "", "abc").forEach { telemetryTargetingKey ->
            repeat(2) {
                proxy.trackFlagSnapshotEvaluation("flag-0", flag, context, telemetryTargetingKey)
            }
        }
        stubSdkCore.stopFeatures()
        val wire = wireBody()
        val events = wire.lineSequence().filter { it.isNotBlank() }.map(::JSONObject).toList()

        // Then
        assertThat(events).hasSize(3)
        assertThat(events.map { it.getInt("evaluation_count") }).containsOnly(2)
        assertThat(events.count { !it.has("targeting_key") }).isEqualTo(1)
        assertThat(events.filter { it.has("targeting_key") }.map { it.getString("targeting_key") })
            .containsExactlyInAnyOrder(
                "",
                if (fakeConsent) "abc" else "sha256_ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
            )
        assertThat(wire).doesNotContain(TARGETING_KEY, CONTEXT_CANARY)
        assertThat(events.map { it.getJSONObject("context").has("evaluation") }).containsOnly(false)
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M omit malformed telemetry identity W trackFlagSnapshotEvaluation + stop`(fakeConsent: Boolean) {
        // Given
        stubAssignments(fakeConsent)
        val client = buildClient()
        val context = EvaluationContext(TARGETING_KEY)
        client.setEvaluationContext(context)
        val proxy = _FlagsInternalProxy(client)
        val flag = checkNotNull(proxy.getFlagAssignmentsSnapshot()["flag-0"])

        // When
        listOf("\uD800", "\uDC00", "a\uD800b").forEach { telemetryTargetingKey ->
            proxy.trackFlagSnapshotEvaluation("flag-0", flag, context, telemetryTargetingKey)
        }
        stubSdkCore.stopFeatures()
        val event = JSONObject(wireBody())

        // Then
        assertThat(event.has("targeting_key")).isFalse()
        assertThat(event.getJSONObject("context").has("evaluation")).isFalse()
        assertThat(event.getInt("evaluation_count")).isEqualTo(3)
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M honor tracking disable W resolve + stop`(fakeConsent: Boolean) {
        // Given
        stubAssignments(fakeConsent)
        val client = buildClient(trackEvaluations = false)
        client.setEvaluationContext(EvaluationContext(TARGETING_KEY))

        // When
        client.resolveBooleanValue("flag-0", false)
        client.resolveBooleanValue("missing", false)
        stubSdkCore.stopFeatures()

        // Then
        assertThat(stubSdkCore.eventsWritten(Feature.FLAGS_EVALUATIONS_FEATURE_NAME)).isEmpty()
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M preserve object metadata W getObjectEvaluation`(fakeConsent: Boolean) = runTest {
        // Given
        stubAssignments(fakeConsent)
        val client = buildClient()
        client.setEvaluationContext(EvaluationContext(TARGETING_KEY))
        val provider = client.asOpenFeatureProvider()

        // When
        val success = provider.getObjectEvaluation("object", Value.Structure(emptyMap()), null)
        val missing = provider.getObjectEvaluation("missing", Value.Structure(emptyMap()), null)

        // Then
        assertThat(success.metadata.getBoolean("__dd_observe_full_evaluation_data")).isEqualTo(fakeConsent)
        assertThat(missing.metadata.getBoolean("__dd_observe_full_evaluation_data")).isEqualTo(fakeConsent)
        assertThat(success.errorCode).isNull()
        assertThat(missing.errorCode?.name).isEqualTo("FLAG_NOT_FOUND")
    }

    @Test
    fun `M default old bridge implementations to protected W trackFlagSnapshotEvaluation + stop`() {
        // Given
        stubAssignments(true)
        val client = buildClient()
        client.setEvaluationContext(EvaluationContext(TARGETING_KEY))
        val proxy = _FlagsInternalProxy(client)
        val assignment = checkNotNull(proxy.getFlagAssignmentsSnapshot()["flag-0"])
        val oldBridgeFlag = object : UnparsedFlag by assignment {}

        // When
        proxy.trackFlagSnapshotEvaluation("flag-0", oldBridgeFlag, EvaluationContext(TARGETING_KEY))
        stubSdkCore.stopFeatures()

        // Then
        assertThat(JSONObject(wireBody()).getString("targeting_key")).isEqualTo(HASHED_KEY)
    }

    @Test
    fun `M preserve consent without assignments W setEvaluationContext + resolve + stop`() {
        // Given
        val client = buildClient()
        val response = JSONObject(precomputedAssignmentsBody(emptyMap()))
        response.getJSONObject("data").getJSONObject("attributes").put("observeFullEvaluationData", true)
        stubSdkCore.stubNetworkResponses { httpResponse(it, body = response.toString()) }

        // When
        client.setEvaluationContext(EvaluationContext(TARGETING_KEY))
        val result = client.resolve("missing", false)
        stubSdkCore.stopFeatures()

        // Then
        assertThat(result.flagMetadata).containsEntry("__dd_observe_full_evaluation_data", true)
        val event = JSONObject(wireBody())
        assertThat(event.getString("targeting_key")).isEqualTo(TARGETING_KEY)
        assertThat(event.getJSONObject("error").getString("message")).isEqualTo("FLAG_NOT_FOUND")
    }

    @ParameterizedTest
    @MethodSource("requestedSubjectErrors")
    fun `M respect response consent for requested subject errors W setEvaluationContext + resolve + stop`(
        fakeMode: ExperimentationOptOutMode,
        fakeOpenFeature: Boolean,
        fakeInvalid: Boolean,
        fakeConsent: Boolean?
    ) = runTest {
        // Given
        val client = buildClient(experimentationOptOutMode = fakeMode)
        if (fakeConsent != null) {
            stubAssignments(fakeConsent)
            client.setEvaluationContext(EvaluationContext(CONTEXT_CANARY))
        }
        val expectedConsent = fakeConsent == true
        val provider = client.asOpenFeatureProvider()
        val attributes = if (fakeInvalid) mapOf("dd_experimentation_opt_out_at" to "invalid") else emptyMap()
        val expectedError = if (fakeInvalid) "INVALID_CONTEXT" else "PROVIDER_NOT_READY"
        stubSdkCore.stubNetworkResponses { null }

        // When
        client.setEvaluationContext(EvaluationContext(TARGETING_KEY, attributes))
        if (fakeOpenFeature) {
            val preparedProvider = object : FeatureProvider by provider {
                override suspend fun initialize(initialContext: OpenFeatureEvaluationContext?) = Unit

                override suspend fun onContextSet(
                    oldContext: OpenFeatureEvaluationContext?,
                    newContext: OpenFeatureEvaluationContext
                ) = Unit
            }
            OpenFeatureAPI.setProviderAndWait(
                preparedProvider,
                ImmutableContext(
                    TARGETING_KEY,
                    attributes.mapValues { Value.String(it.value) }
                ),
                UnconfinedTestDispatcher(testScheduler)
            )
        }
        repeat(2) {
            if (fakeOpenFeature) {
                val result = OpenFeatureAPI.getClient().getBooleanDetails("flag-0", false)
                assertThat(result.value).isFalse()
                assertThat(result.errorCode?.name).isEqualTo(expectedError)
                assertThat(result.metadata.getBoolean("__dd_observe_full_evaluation_data")).isEqualTo(expectedConsent)
            } else {
                val result = client.resolve("flag-0", false)
                assertThat(result.value).isFalse()
                assertThat(result.errorCode?.name).isEqualTo(expectedError)
                assertThat(result.flagMetadata).containsEntry("__dd_observe_full_evaluation_data", expectedConsent)
            }
        }
        stubSdkCore.stopFeatures()
        val wire = wireBody()
        val event = JSONObject(wire)

        // Then
        assertThat(event.getString("targeting_key")).isEqualTo(if (expectedConsent) TARGETING_KEY else HASHED_KEY)
        assertThat(event.getInt("evaluation_count")).isEqualTo(2)
        assertThat(event.getJSONObject("error").getString("message")).isEqualTo(expectedError)
        assertThat(event.getJSONObject("context").has("evaluation")).isFalse()
        assertThat(wire).doesNotContain(CONTEXT_CANARY)
        if (!expectedConsent) assertThat(wire).doesNotContain(TARGETING_KEY)
    }

    private fun buildClient(
        trackEvaluations: Boolean = true,
        experimentationOptOutMode: ExperimentationOptOutMode = ExperimentationOptOutMode.DISABLED
    ): FlagsClient {
        Flags.enable(
            FlagsConfiguration.Builder()
                .useCustomFlagEndpoint("https://flags.example.test/precompute-assignments")
                .trackEvaluations(trackEvaluations)
                .trackExposures(false)
                .build(),
            stubSdkCore
        )
        return FlagsClient.Builder(sdkCore = stubSdkCore).experimentationOptOutMode(experimentationOptOutMode).build()
    }

    private fun stubAssignments(consent: Any?) {
        val flag = FakeAssignment("boolean", true, "variant", "allocation", doLog = false)
        val assignments = (0..4).associate { "flag-$it" to flag } + mapOf(
            "object" to flag.copy(variationType = "object", variationValue = JSONObject().put("enabled", true)),
            "hostile" to flag.copy(variationType = "string", variationValue = ERROR_CANARY),
            "broken" to flag.copy(variationType = "integer", variationValue = ERROR_CANARY)
        )
        val response = JSONObject(precomputedAssignmentsBody(assignments))
        response.getJSONObject("data").getJSONObject("attributes").put("observeFullEvaluationData", consent)
        stubSdkCore.stubNetworkResponses { httpResponse(it, body = response.toString()) }
    }

    private fun wireBody(attempt: Int = 1): String {
        val feature = checkNotNull(stubSdkCore.getFeature(Feature.FLAGS_EVALUATIONS_FEATURE_NAME))
            .unwrap<StorageBackedFeature>()
        val batch = stubSdkCore.eventsWritten(Feature.FLAGS_EVALUATIONS_FEATURE_NAME)
            .map { RawBatchEvent(it.eventData.toByteArray(Charsets.UTF_8)) }
        val request = checkNotNull(
            feature.requestFactory.create(
                stubSdkCore.getDatadogContext(emptySet()),
                RequestExecutionContext(attempt, if (attempt == 1) null else 503),
                batch,
                null
            )
        )
        return request.body.toString(Charsets.UTF_8)
    }

    private companion object {
        const val UNICODE_KEY = "café-\uD83D\uDE00"
        const val HASHED_UNICODE_KEY = "sha256_8b6ed8e437d3dd3fe8b31c664aaa82cb983764a56c2f81cb7d5319d011e9895d"
        const val TARGETING_KEY = "jane.doe@datadoghq.com"
        const val HASHED_KEY = "sha256_b4698f9b6d186781fa8dc59e533578fa2d8379a46b1cf6db85cda6aa9c99e51b"
        const val CONTEXT_CANARY = "private-context-canary@example.com"
        const val ERROR_CANARY = "private-error-canary@example.com"

        @JvmStatic
        fun requestedSubjectErrors(): List<Arguments> = listOf(
            ExperimentationOptOutMode.IMMEDIATE,
            ExperimentationOptOutMode.FUTURE_EXPERIMENTS_ONLY
        ).flatMap { mode ->
            listOf(false, true).flatMap { openFeature ->
                listOf(false, true).flatMap { invalid ->
                    listOf(null, false, true).map { consent -> Arguments.of(mode, openFeature, invalid, consent) }
                }
            }
        }

        @JvmStatic
        fun malformedKeysAndConsent(): List<Arguments> = listOf(false, true).flatMap { consent ->
            listOf("\uD800", "\uDC00", "a\uD800b").map { key -> Arguments.of(key, consent) }
        }
    }
}
