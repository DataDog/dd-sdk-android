/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.openfeature

import com.datadog.android.api.InternalLogger
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.flags.ExperimentalFlagsApi
import com.datadog.android.flags.openfeature.CoreProviderFixtures.ARRAY_RULES_RESPONSE
import com.datadog.android.flags.openfeature.CoreProviderFixtures.CONTEXT_MISMATCH
import com.datadog.android.flags.openfeature.CoreProviderFixtures.NO_CONFIGURATION
import com.datadog.android.flags.openfeature.CoreProviderFixtures.NO_USABLE_CAPABILITY
import com.datadog.android.flags.openfeature.CoreProviderFixtures.PRECOMPUTED_WIRE
import com.datadog.android.flags.openfeature.CoreProviderFixtures.RULES_WIRE
import com.datadog.android.flags.openfeature.CoreProviderFixtures.STATIC_FLAG
import com.datadog.android.flags.openfeature.CoreProviderFixtures.TEST_FLAG
import com.datadog.android.flags.openfeature.CoreProviderFixtures.UNDECODABLE_RULES
import com.datadog.android.flags.openfeature.CoreProviderFixtures.canadaSubject
import com.datadog.android.flags.openfeature.CoreProviderFixtures.context
import com.datadog.android.flags.openfeature.CoreProviderFixtures.flag
import com.datadog.android.flags.openfeature.CoreProviderFixtures.openFeatureErrorOf
import com.datadog.android.flags.openfeature.CoreProviderFixtures.precomputedEntry
import com.datadog.android.flags.openfeature.CoreProviderFixtures.rulesEntry
import com.datadog.android.flags.openfeature.CoreProviderFixtures.rulesWire
import com.datadog.android.flags.openfeature.CoreProviderFixtures.staticUser
import com.datadog.android.flags.openfeature.CoreProviderFixtures.usSubject
import com.datadog.android.flags.openfeature.CoreProviderFixtures.wire
import com.datadog.android.flags.openfeature.internal.exposure.DatadogProviderMetadata
import com.datadog.android.flags.openfeature.internal.exposure.ExposureAdmissionHook
import com.datadog.tools.unit.forge.BaseConfigurator
import dev.openfeature.kotlin.sdk.ImmutableContext
import dev.openfeature.kotlin.sdk.OpenFeatureAPI
import dev.openfeature.kotlin.sdk.OpenFeatureStatus
import dev.openfeature.kotlin.sdk.ProviderEvaluation
import dev.openfeature.kotlin.sdk.Value
import dev.openfeature.kotlin.sdk.events.OpenFeatureProviderEvents
import dev.openfeature.kotlin.sdk.exceptions.ErrorCode
import dev.openfeature.kotlin.sdk.exceptions.OpenFeatureError
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.assertj.core.api.Assertions.assertThat
import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.AfterEach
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

/**
 * The browser SDK's `DatadogCoreProvider` tests (`core-provider.spec.ts`), ported, with the cases of the iOS port.
 * The SDK instance has no Flags feature, so the provider tracks nothing. The browser's names are in the comments.
 */
@OptIn(ExperimentalCoroutinesApi::class, ExperimentalFlagsApi::class)
@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(BaseConfigurator::class)
internal class DatadogCoreProviderTest {

    @Mock
    lateinit var mockSdkCore: FeatureSdkCore

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @BeforeEach
    fun `set up`() {
        whenever(mockSdkCore.internalLogger) doReturn mockInternalLogger
    }

    @AfterEach
    fun `tear down`() = runTest {
        OpenFeatureAPI.shutdown()
    }

    @Test
    fun `M have the core provider metadata W metadata and hooks`() {
        // "has core provider metadata"
        val provider = provider(RULES_WIRE)

        // When / Then
        assertThat(provider.metadata.name).isEqualTo("datadog-core")
        assertThat(provider.metadata).isInstanceOf(DatadogProviderMetadata::class.java)
        assertThat(provider.hooks.single()).isInstanceOf(ExposureAdmissionHook::class.java)
    }

    @Test
    fun `M evaluate the rules with the context W initialize() + onContextSet() {rules}`() = runTest {
        // "evaluates rules locally with the supplied context"
        val provider = provider(RULES_WIRE)

        // When
        provider.initialize(canadaSubject())
        val split = provider.getBooleanEvaluation(TEST_FLAG, false, canadaSubject())
        provider.onContextSet(canadaSubject(), usSubject())
        val match = provider.getBooleanEvaluation(TEST_FLAG, false, usSubject())

        // Then
        assertThat(split.value).isTrue()
        assertThat(split.variant).isEqualTo("on")
        assertThat(split.reason).isEqualTo("SPLIT")
        assertThat(split.errorCode).isNull()
        assertThat(split.metadata.getString("allocationKey")).isEqualTo("fallback")
        assertThat(split.metadata.getBoolean("doLog")).isFalse()
        assertThat(match.value).isTrue()
        assertThat(match.variant).isEqualTo("on")
        assertThat(match.reason).isEqualTo("TARGETING_MATCH")
        assertThat(match.metadata.getString("allocationKey")).isEqualTo("allocation")
        assertThat(match.metadata.getBoolean("doLog")).isTrue()
        assertThat(match.metadata.getString("__dd_allocation_key")).isEqualTo("allocation")
        assertThat(match.metadata.getBoolean("__dd_do_log")).isTrue()
        assertThat(match.metadata.getString("__dd_core_configuration_id")).isNotEmpty()
    }

    @Test
    fun `M evaluate the context that OpenFeature passes W getBooleanEvaluation() {assignment token}`() = runTest {
        // The iOS port of "excludes the reserved assignment token from local targeting rules"
        val provider = provider(RULES_WIRE)
        provider.initialize(canadaSubject())
        val context = context(
            "user-1",
            "country" to Value.String("US"),
            "dd_assignment_token" to Value.String("header.payload.signature")
        )

        // When
        val result = provider.getBooleanEvaluation(TEST_FLAG, false, context)

        // Then
        assertThat(result.reason).isEqualTo("TARGETING_MATCH")
    }

    @Test
    fun `M serve the rules W initialize() {invalid precomputed entry}`() = runTest {
        // "stays ready and evaluates valid rules when the precomputed branch is invalid"
        val provider = provider(wire(precomputed = JSONObject().put("response", "{}"), rules = rulesEntry()))

        // When
        provider.initialize(usSubject())
        val result = provider.getBooleanEvaluation(TEST_FLAG, false, usSubject())

        // Then
        assertThat(result.value).isTrue()
        assertThat(result.variant).isEqualTo("on")
        assertThat(result.reason).isEqualTo("TARGETING_MATCH")
    }

    @Test
    fun `M serve the matching precomputed entry W initialize() {invalid rules entry}`() = runTest {
        // "stays ready with matching precomputed data when the rules branch is invalid"
        val provider = provider(wire(precomputed = precomputedEntry(), rules = rulesEntry(response = "%")))

        // When
        provider.initialize(staticUser())
        val result = provider.getStringEvaluation(STATIC_FLAG, "default", staticUser())

        // Then
        assertThat(result.value).isEqualTo("static-value")
        assertThat(result.variant).isEqualTo("static-variation")
    }

    @Test
    fun `M throw and return the rules parse error W initialize() {other context, invalid rules entry}`() = runTest {
        // "uses a rules parse error when mismatched precomputed data cannot fall back to rules"
        val provider = provider(wire(precomputed = precomputedEntry(), rules = rulesEntry(response = "%")))
        val other = context("other-user")

        // When
        val error = openFeatureErrorOf { provider.initialize(other) }
        val result = provider.getStringEvaluation(STATIC_FLAG, "default", other)

        // Then
        assertThat(error).isInstanceOf(OpenFeatureError.ParseError::class.java).hasMessage(UNDECODABLE_RULES)
        assertError(result, "default", ErrorCode.PARSE_ERROR, "Flag '$STATIC_FLAG': $UNDECODABLE_RULES")
    }

    @Test
    fun `M serve the precomputed entry W getStringEvaluation() {matching context}`() = runTest {
        // "uses precomputed configuration only when the context matches"
        val provider = provider(PRECOMPUTED_WIRE)

        // When
        provider.initialize(staticUser())
        val result = provider.getStringEvaluation(STATIC_FLAG, "default", staticUser())

        // Then
        assertThat(result.value).isEqualTo("static-value")
        assertThat(result.variant).isEqualTo("static-variation")
        assertThat(result.reason).isEqualTo("TARGETING_MATCH")
        assertThat(result.metadata.getString("allocationKey")).isEqualTo("static-allocation")
        assertThat(result.metadata.getString("__dd_core_configuration_id")).isNotEmpty()
    }

    @Test
    fun `M throw InvalidContextError W initialize() {no context, precomputed entry for a subject}`() = runTest {
        // "treats an empty initialization context literally"
        val provider = provider(
            wire(precomputed = precomputedEntry(context = JSONObject().put("targetingKey", "test-subject-key")))
        )

        // When
        val error = openFeatureErrorOf { provider.initialize(null) }
        val result = provider.getStringEvaluation(STATIC_FLAG, "default", null)

        // Then
        assertThat(error).isInstanceOf(OpenFeatureError.InvalidContextError::class.java).hasMessage(CONTEXT_MISMATCH)
        assertError(result, "default", ErrorCode.INVALID_CONTEXT, "Flag '$STATIC_FLAG': $CONTEXT_MISMATCH")
    }

    @Test
    fun `M throw InvalidContextError W onContextSet() {context the precomputed entry does not serve}`() = runTest {
        // "throws for precomputed-only context changes that do not match the configuration"
        val provider = provider(PRECOMPUTED_WIRE)
        provider.initialize(staticUser())
        val other = context("other-user", "plan" to Value.String("free"))

        // When
        val error = openFeatureErrorOf { provider.onContextSet(staticUser(), other) }
        val result = provider.getStringEvaluation(STATIC_FLAG, "default", other)

        // Then
        assertThat(error).isInstanceOf(OpenFeatureError.InvalidContextError::class.java).hasMessage(CONTEXT_MISMATCH)
        assertError(result, "default", ErrorCode.INVALID_CONTEXT, "Flag '$STATIC_FLAG': $CONTEXT_MISMATCH")
    }

    @Test
    fun `M serve the precomputed entry W initialize() + getStringEvaluation() {anonymous saved context}`() =
        runTest {
            // The browser saves an anonymous context without targetingKey, and matches it with an anonymous context
            val provider = provider(wire(precomputed = precomputedEntry(context = JSONObject().put("plan", "free"))))
            val anonymous = ImmutableContext(attributes = mapOf("plan" to Value.String("free")))

            // When
            val error = openFeatureErrorOf { provider.initialize(anonymous) }
            val result = provider.getStringEvaluation(STATIC_FLAG, "default", anonymous)

            // Then
            assertThat(error).isNull()
            assertThat(result.errorCode).isNull()
            assertThat(result.value).isEqualTo("static-value")
            assertThat(result.variant).isEqualTo("static-variation")
        }

    @Test
    fun `M serve the rules W getBooleanEvaluation() {precomputed entry for another context}`() = runTest {
        // "uses rules-based configuration when precomputed context does not match"
        val provider = provider(wire(precomputed = precomputedEntry(), rules = rulesEntry()))
        val other = usSubject("other-user")

        // When
        provider.initialize(other)
        val result = provider.getBooleanEvaluation(TEST_FLAG, false, other)

        // Then
        assertThat(result.value).isTrue()
        assertThat(result.variant).isEqualTo("on")
        assertThat(result.reason).isEqualTo("TARGETING_MATCH")
    }

    @Test
    fun `M be ready without events W setProviderAndWait() {configuration set before}`() = runTest {
        // "accepts configuration before registration and validates it against the initialization context"
        val provider = provider()
        val events = observe(provider)

        // When
        provider.setConfiguration(PortableFlagsConfiguration.fromString(PRECOMPUTED_WIRE))
        OpenFeatureAPI.setProviderAndWait(provider, staticUser(), UnconfinedTestDispatcher(testScheduler))

        // Then
        assertThat(events).isEmpty()
        assertThat(OpenFeatureAPI.getStatus()).isEqualTo(OpenFeatureStatus.Ready)
        assertThat(OpenFeatureAPI.getClient().getStringValue(STATIC_FLAG, "default")).isEqualTo("static-value")
    }

    @Test
    fun `M emit Ready then ConfigurationChanged W setConfiguration() {after a failed initialize}`() = runTest {
        // "emits Ready when setConfiguration recovers from an invalid configuration"
        val provider = provider()
        val events = observe(provider)
        val error = openFeatureErrorOf { provider.initialize(null) }

        // When
        provider.setConfiguration(PortableFlagsConfiguration.fromString(RULES_WIRE))

        // Then
        assertThat(error).isInstanceOf(OpenFeatureError.ProviderNotReadyError::class.java)
        assertThat(events).containsExactly(
            OpenFeatureProviderEvents.ProviderReady,
            OpenFeatureProviderEvents.ProviderConfigurationChanged
        )
    }

    @Test
    fun `M emit ConfigurationChanged W setConfiguration() {replacement configuration}`() = runTest {
        // "emits ConfigurationChanged for replacement configuration"
        val provider = provider(RULES_WIRE)
        provider.initialize(null)
        val events = observe(provider)

        // When
        provider.setConfiguration(PortableFlagsConfiguration.fromString(rulesWire(etag = "new-rules-etag")))

        // Then
        assertThat(events).containsExactly(OpenFeatureProviderEvents.ProviderConfigurationChanged)
    }

    @Test
    fun `M emit Error and return the parse error W setConfiguration() {no usable capability}`() = runTest {
        // "emits Error when setConfiguration receives an invalid configuration"
        val provider = provider(RULES_WIRE)
        provider.initialize(null)
        val events = observe(provider)

        // When
        provider.setConfiguration(PortableFlagsConfiguration.fromString(wire()))
        val result = provider.getBooleanEvaluation("missing-flag", true, null)

        // Then
        val error = (events.single() as OpenFeatureProviderEvents.ProviderError).error
        assertThat(error).isInstanceOf(OpenFeatureError.ParseError::class.java).hasMessage(NO_USABLE_CAPABILITY)
        assertThat(error.errorCode()).isEqualTo(ErrorCode.PARSE_ERROR)
        assertError(result, true, ErrorCode.PARSE_ERROR, "Flag 'missing-flag': $NO_USABLE_CAPABILITY")
    }

    @Test
    fun `M throw ParseError and emit nothing W initialize() {malformed rules entry}`() = runTest {
        // "uses parse errors for malformed configured capabilities"
        val provider = provider()
        val events = observe(provider)
        provider.setConfiguration(PortableFlagsConfiguration.fromString(wire(rules = rulesEntry(response = "%"))))

        // When
        val error = openFeatureErrorOf { provider.initialize(null) }
        val result = provider.getBooleanEvaluation("missing-flag", true, null)

        // Then
        assertThat(events).isEmpty()
        assertThat(error).isInstanceOf(OpenFeatureError.ParseError::class.java).hasMessage(UNDECODABLE_RULES)
        assertError(result, true, ErrorCode.PARSE_ERROR, "Flag 'missing-flag': $UNDECODABLE_RULES")
    }

    @Test
    fun `M return PROVIDER_NOT_READY W getBooleanEvaluation() {no configuration}`() {
        // "returns provider not ready when no evaluatable configuration is available"
        val provider = provider()

        // When
        val result = provider.getBooleanEvaluation("missing-flag", true, null)

        // Then
        assertError(result, true, ErrorCode.PROVIDER_NOT_READY, "Flag 'missing-flag': $NO_CONFIGURATION")
    }

    @Test
    fun `M throw ProviderNotReadyError W initialize() {no configuration}`() = runTest {
        // "throws ProviderNotReadyError when initialized without evaluatable configuration"
        val provider = provider()

        // When
        val error = openFeatureErrorOf { provider.initialize(null) }

        // Then
        assertThat(error).isInstanceOf(OpenFeatureError.ProviderNotReadyError::class.java).hasMessage(NO_CONFIGURATION)
    }

    @Test
    fun `M report an error, then recover W setEvaluationContextAndWait() {empty, then matching context}`() =
        runTest {
            // "treats a cleared OpenFeature context as an empty context"
            val provider = provider(PRECOMPUTED_WIRE)
            OpenFeatureAPI.setProviderAndWait(provider, staticUser(), UnconfinedTestDispatcher(testScheduler))
            val client = OpenFeatureAPI.getClient()
            val served = client.getStringValue(STATIC_FLAG, "default")

            // When
            OpenFeatureAPI.setEvaluationContextAndWait(ImmutableContext())
            val errorStatus = OpenFeatureAPI.getStatus()
            val cleared = client.getStringDetails(STATIC_FLAG, "default")
            OpenFeatureAPI.setEvaluationContextAndWait(staticUser())

            // Then
            assertThat(served).isEqualTo("static-value")
            assertThat(errorStatus).isInstanceOf(OpenFeatureStatus.Error::class.java)
            assertThat(cleared.value).isEqualTo("default")
            assertThat(cleared.reason).isEqualTo("ERROR")
            assertThat(cleared.errorCode).isEqualTo(ErrorCode.INVALID_CONTEXT)
            assertThat(OpenFeatureAPI.getStatus()).isEqualTo(OpenFeatureStatus.Ready)
            assertThat(client.getStringValue(STATIC_FLAG, "default")).isEqualTo("static-value")
        }

    @Test
    fun `M evaluate every value type and keep the configuration W getObjectEvaluation() + getConfiguration()`() {
        // The iOS port: "evaluates every value type and keeps the configuration"
        val flags = JSONObject()
            .put("integer-flag", flag("integer", 42))
            .put("numeric-flag", flag("number", 3.14))
            .put("json-flag", flag("object", JSONObject().put("key", "value")))
        val configuration = wire(precomputed = precomputedEntry(context = null, flags = flags))
        val provider = provider(configuration)

        // When
        val integer = provider.getIntegerEvaluation("integer-flag", 0, null)
        val numeric = provider.getDoubleEvaluation("numeric-flag", 0.0, null)
        val json = provider.getObjectEvaluation("json-flag", Value.Null, null)
        val defaultObject = provider.getObjectEvaluation("missing-flag", Value.String("default"), null)
        val mismatch = provider.getStringEvaluation("integer-flag", "default", null)
        val saved = checkNotNull(provider.getConfiguration()).toConfigurationString()

        // Then
        assertThat(integer.value).isEqualTo(42)
        assertThat(numeric.value).isEqualTo(3.14)
        assertThat(json.value).isEqualTo(Value.Structure(mapOf("key" to Value.String("value"))))
        assertThat(defaultObject.value).isEqualTo(Value.String("default"))
        assertThat(defaultObject.errorCode).isEqualTo(ErrorCode.FLAG_NOT_FOUND)
        assertThat(mismatch.value).isEqualTo("default")
        assertThat(mismatch.errorCode).isEqualTo(ErrorCode.TYPE_MISMATCH)
        assertThat(CoreProviderFixtures.jsonValue(JSONObject(saved)))
            .isEqualTo(CoreProviderFixtures.jsonValue(JSONObject(configuration)))
    }

    @Test
    fun `M serve the JSON array W getObjectEvaluation() {precomputed array variation}`(
        @StringForgery fakeItems: List<String>
    ) {
        // The browser serves the variationValue of an object flag, an array too
        val flags = JSONObject().put("array-flag", flag("object", JSONArray(fakeItems)))
        val provider = provider(wire(precomputed = precomputedEntry(context = null, flags = flags)))

        // When
        val result = provider.getObjectEvaluation("array-flag", Value.Null, null)

        // Then
        assertThat(result.errorCode).isNull()
        assertThat(result.value).isEqualTo(Value.List(fakeItems.map { Value.String(it) }))
    }

    @Test
    fun `M serve the JSON array W getObjectEvaluation() {rules array variation}`() {
        // The browser's rules evaluation serves the parsed JSON variation, an array too
        val provider = provider(wire(rules = rulesEntry(response = ARRAY_RULES_RESPONSE)))

        // When
        val result = provider.getObjectEvaluation("array-flag", Value.Null, usSubject())

        // Then
        assertThat(result.errorCode).isNull()
        assertThat(result.variant).isEqualTo("list")
        assertThat(result.value).isEqualTo(Value.List(listOf(Value.String("a"), Value.String("b"))))
    }

    @Test
    fun `M shard on the empty targeting key W getBooleanEvaluation() {no targeting key}`() {
        // As in the iOS port, OpenFeature has no unset targeting key, so TARGETING_KEY_MISSING never happens.
        val provider = provider(RULES_WIRE)

        // When
        val result = provider.getBooleanEvaluation(TEST_FLAG, false, usSubject(""))

        // Then
        assertThat(result.value).isTrue()
        assertThat(result.reason).isEqualTo("TARGETING_MATCH")
        assertThat(result.errorCode).isNull()
    }

    private fun provider(wire: String? = null): DatadogCoreProvider {
        val provider = DatadogCoreProvider.Builder(mockSdkCore).build()
        wire?.let { provider.setConfiguration(PortableFlagsConfiguration.fromString(it)) }
        return provider
    }

    private fun TestScope.observe(provider: DatadogCoreProvider): List<OpenFeatureProviderEvents> {
        val events = mutableListOf<OpenFeatureProviderEvents>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { provider.observe().collect { events += it } }
        return events
    }

    private fun <T> assertError(result: ProviderEvaluation<T>, value: T, errorCode: ErrorCode, message: String) {
        assertThat(result.value).isEqualTo(value)
        assertThat(result.variant).isNull()
        assertThat(result.reason).isEqualTo("ERROR")
        assertThat(result.errorCode).isEqualTo(errorCode)
        assertThat(result.errorMessage).isEqualTo(message)
    }
}
