/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.evaluation

import com.datadog.android.flags.internal.evaluation.FlagsCoreEvaluator.ConfigurationError
import com.datadog.android.flags.internal.evaluation.FlagsCoreEvaluator.Event
import com.datadog.android.flags.internal.model.FlagKeyObfuscation
import com.datadog.android.flags.internal.rules.RulesHashes
import com.datadog.android.flags.internal.serialization.PortableFlagsConfiguration
import com.datadog.android.flags.internal.serialization.PortableFlagsConfiguration.Precomputed
import com.datadog.android.flags.internal.serialization.PortableFlagsConfigurationCodec
import com.datadog.android.flags.internal.toMap
import com.datadog.android.flags.model.ErrorCode
import com.datadog.android.flags.model.ResolutionDetails
import com.datadog.android.flags.model.ResolutionReason
import com.datadog.android.flags.utils.forge.ForgeConfigurator
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.quality.Strictness
import java.math.BigDecimal
import java.math.BigInteger
import java.math.MathContext

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(ForgeConfigurator::class)
internal class FlagsCoreEvaluatorTest {

    @Mock
    lateinit var mockOnEvent: (Event) -> Unit

    @StringForgery
    lateinit var fakeFlagKey: String

    @StringForgery
    lateinit var fakeTargetingKey: String

    @StringForgery
    lateinit var fakePlan: String

    @StringForgery
    lateinit var fakeDefaultValue: String

    private lateinit var fakeContext: JsonObject

    private lateinit var testedEvaluator: FlagsCoreEvaluator

    @BeforeEach
    fun `set up`() {
        fakeContext = context(fakeTargetingKey, fakePlan)
        testedEvaluator = FlagsCoreEvaluator(onEvent = mockOnEvent)
    }

    // region Not ready

    @Test
    fun `M return PROVIDER_NOT_READY W setContext() and resolve() {no configuration}`() {
        // When
        val error = testedEvaluator.setContext(fakeContext)
        val result = testedEvaluator.resolve(fakeFlagKey, fakeDefaultValue)

        // Then
        assertThat(error?.errorCode).isEqualTo(ErrorCode.PROVIDER_NOT_READY)
        assertThat(result).isEqualTo(
            errorResult(fakeDefaultValue, ErrorCode.PROVIDER_NOT_READY, "No flags configuration has been set")
        )
        verifyNoInteractions(mockOnEvent)
    }

    @Test
    fun `M return PROVIDER_NOT_READY and emit nothing W resolve() {no context}`() {
        // When
        testedEvaluator.setConfiguration(wire(mapOf(fakeFlagKey to stringFlag()), fakeContext))
        val result = testedEvaluator.resolve(fakeFlagKey, fakeDefaultValue)

        // Then
        assertThat(result).isEqualTo(
            errorResult(fakeDefaultValue, ErrorCode.PROVIDER_NOT_READY, "No evaluation context has been set")
        )
        verifyNoInteractions(mockOnEvent)
    }

    // endregion

    // region Events

    @Test
    fun `M emit Ready then ConfigurationChanged W setConfiguration() {first install with a context}`() {
        // Given
        testedEvaluator.setContext(fakeContext)

        // When
        testedEvaluator.setConfiguration(wire(mapOf(fakeFlagKey to stringFlag()), fakeContext))

        // Then
        verifyEvents(Event.Ready, Event.ConfigurationChanged)
    }

    @Test
    fun `M emit only ConfigurationChanged W setConfiguration() {second install}`() {
        // Given
        testedEvaluator.setContext(fakeContext)
        testedEvaluator.setConfiguration(wire(mapOf(fakeFlagKey to stringFlag("first")), fakeContext))
        clearInvocations(mockOnEvent)

        // When
        testedEvaluator.setConfiguration(wire(mapOf(fakeFlagKey to stringFlag("second")), fakeContext))

        // Then
        verifyEvents(Event.ConfigurationChanged)
        assertThat(testedEvaluator.resolve(fakeFlagKey, fakeDefaultValue).value).isEqualTo("second")
    }

    @Test
    fun `M emit only ConfigurationChanged W setConfiguration() {context set after the first install}`() {
        // Given
        testedEvaluator.setConfiguration(wire(mapOf(fakeFlagKey to stringFlag()), fakeContext))
        val contextError = testedEvaluator.setContext(fakeContext)

        // When
        testedEvaluator.setConfiguration(wire(mapOf(fakeFlagKey to stringFlag()), fakeContext))

        // Then
        assertThat(contextError).isNull()
        verifyEvents(Event.ConfigurationChanged)
    }

    @Test
    fun `M emit Error(INVALID_CONTEXT) W setConfiguration() {install does not match the context}`(
        @StringForgery otherTargetingKey: String
    ) {
        // Given
        testedEvaluator.setContext(fakeContext)

        // When
        testedEvaluator.setConfiguration(
            wire(mapOf(fakeFlagKey to stringFlag()), context(fakeTargetingKey + otherTargetingKey, fakePlan))
        )

        // Then
        val message = "Precomputed flags configuration does not match the current context"
        verifyEvents(Event.Error(ErrorCode.INVALID_CONTEXT, message))
    }

    @Test
    fun `M emit Ready again W setConfiguration() {matching install after an error}`(
        @StringForgery otherTargetingKey: String
    ) {
        // Given
        testedEvaluator.setContext(fakeContext)
        testedEvaluator.setConfiguration(wire(mapOf(fakeFlagKey to stringFlag()), fakeContext))
        testedEvaluator.setConfiguration(
            wire(mapOf(fakeFlagKey to stringFlag()), context(fakeTargetingKey + otherTargetingKey, fakePlan))
        )
        clearInvocations(mockOnEvent)

        // When
        testedEvaluator.setConfiguration(wire(mapOf(fakeFlagKey to stringFlag()), fakeContext))

        // Then
        verifyEvents(Event.Ready, Event.ConfigurationChanged)
    }

    // endregion

    // region Context match

    @Test
    fun `M return INVALID_CONTEXT W setContext() and resolve() {targetingKey mismatch}`(
        @StringForgery otherTargetingKey: String
    ) {
        // Given
        testedEvaluator.setConfiguration(wire(mapOf(fakeFlagKey to stringFlag()), fakeContext))

        // When
        val error = testedEvaluator.setContext(context(fakeTargetingKey + otherTargetingKey, fakePlan))
        val result = testedEvaluator.resolve(fakeFlagKey, fakeDefaultValue)

        // Then
        assertThat(error).isEqualTo(CONTEXT_MISMATCH)
        assertThat(result).isEqualTo(
            errorResult(fakeDefaultValue, CONTEXT_MISMATCH.errorCode, CONTEXT_MISMATCH.errorMessage)
        )
    }

    @Test
    fun `M return INVALID_CONTEXT W setContext() and resolve() {attribute mismatch}`(
        @StringForgery otherPlan: String
    ) {
        // Given
        testedEvaluator.setConfiguration(wire(mapOf(fakeFlagKey to stringFlag()), fakeContext))

        // When
        val error = testedEvaluator.setContext(context(fakeTargetingKey, fakePlan + otherPlan))
        val result = testedEvaluator.resolve(fakeFlagKey, fakeDefaultValue)

        // Then
        assertThat(error).isEqualTo(CONTEXT_MISMATCH)
        assertThat(result.errorCode).isEqualTo(ErrorCode.INVALID_CONTEXT)
        assertThat(result.value).isEqualTo(fakeDefaultValue)
    }

    @Test
    fun `M match any context W setContext() and resolve() {saved configuration without context}`(
        @StringForgery otherTargetingKey: String
    ) {
        // Given
        testedEvaluator.setConfiguration(wire(mapOf(fakeFlagKey to stringFlag("served")), context = null))

        // When
        val firstError = testedEvaluator.setContext(fakeContext)
        val firstResult = testedEvaluator.resolve(fakeFlagKey, fakeDefaultValue)
        val secondError = testedEvaluator.setContext(context(otherTargetingKey, null))
        val secondResult = testedEvaluator.resolve(fakeFlagKey, fakeDefaultValue)

        // Then
        assertThat(firstError).isNull()
        assertThat(secondError).isNull()
        assertThat(firstResult.value).isEqualTo("served")
        assertThat(secondResult.value).isEqualTo("served")
    }

    @Test
    fun `M match an empty targetingKey W setContext() and resolve() {saved context without targetingKey}`() {
        // Given
        testedEvaluator.setConfiguration(wire(mapOf(fakeFlagKey to stringFlag("served")), anonymousContext(fakePlan)))

        // When
        val error = testedEvaluator.setContext(context("", fakePlan))
        val result = testedEvaluator.resolve(fakeFlagKey, fakeDefaultValue)

        // Then
        assertThat(error).isNull()
        assertThat(result.value).isEqualTo("served")
    }

    @Test
    fun `M match an empty targetingKey W setContext() and resolve() {saved context with an empty targetingKey}`() {
        // Given
        testedEvaluator.setConfiguration(wire(mapOf(fakeFlagKey to stringFlag("served")), context("", fakePlan)))

        // When
        val error = testedEvaluator.setContext(context("", fakePlan))
        val result = testedEvaluator.resolve(fakeFlagKey, fakeDefaultValue)

        // Then
        assertThat(error).isNull()
        assertThat(result.value).isEqualTo("served")
    }

    @Test
    fun `M return INVALID_CONTEXT W setContext() {saved context without targetingKey, targetingKey set}`() {
        // Given
        testedEvaluator.setConfiguration(wire(mapOf(fakeFlagKey to stringFlag()), anonymousContext(fakePlan)))

        // When
        val error = testedEvaluator.setContext(fakeContext)

        // Then
        assertThat(error).isEqualTo(CONTEXT_MISMATCH)
    }

    @Test
    fun `M remove the assignment token W setContext() {current context with a token}`(
        @StringForgery fakeToken: String
    ) {
        // Given
        testedEvaluator.setConfiguration(wire(mapOf(fakeFlagKey to stringFlag("served")), fakeContext))
        val callerContext = fakeContext.deepCopy().apply { addProperty("dd_assignment_token", fakeToken) }

        // When
        val error = testedEvaluator.setContext(callerContext)
        val result = testedEvaluator.resolve(fakeFlagKey, fakeDefaultValue)

        // Then
        assertThat(error).isNull()
        assertThat(result.value).isEqualTo("served")
        assertThat(callerContext.get("dd_assignment_token").asString).isEqualTo(fakeToken)
    }

    @ParameterizedTest
    @ValueSource(strings = ["30", "30.0", "3e1", "9007199254740993"])
    fun `M match numbers by their double value W setContext() {saved number in another form}`(saved: String) {
        // Given
        val savedContext = JsonParser.parseString("""{"targetingKey":"$fakeTargetingKey","age":$saved}""").asJsonObject
        testedEvaluator.setConfiguration(wire(mapOf(fakeFlagKey to stringFlag("served")), savedContext))
        val current = JsonParser.parseString(saved).asDouble

        // When
        val error = testedEvaluator.setContext(
            JsonObject().apply {
                addProperty("targetingKey", fakeTargetingKey)
                addProperty("age", if (current == current.toLong().toDouble()) current.toLong() else current)
            }
        )

        // Then
        assertThat(error).isNull()
        assertThat(testedEvaluator.resolve(fakeFlagKey, fakeDefaultValue).value).isEqualTo("served")
    }

    @ParameterizedTest
    @MethodSource("typedNumbers")
    fun `M match the context W setConfiguration() and setContext() {saved configuration with a typed number}`(
        number: Number
    ) {
        // Given
        val codec = PortableFlagsConfigurationCodec()
        val source = checkNotNull(codec.decode(wire(mapOf(fakeFlagKey to stringFlag("served")), null)).precomputed)
        val context = JsonObject().apply {
            addProperty("targetingKey", fakeTargetingKey)
            addProperty("value", number)
            add("list", JsonArray().apply { add(number) })
        }
        val saved = Precomputed(source.response, context, null, null, source.assignments, emptyMap())
        val wire = codec.encode(PortableFlagsConfiguration(saved, null))

        // When
        testedEvaluator.setConfiguration(wire)
        val error = testedEvaluator.setContext(context)

        // Then
        assertThat(error).isNull()
        assertThat(testedEvaluator.resolve(fakeFlagKey, fakeDefaultValue).value).isEqualTo("served")
    }

    @ParameterizedTest
    @ValueSource(strings = ["\"30\"", "null", "[30]", "{\"value\":30}", "true"])
    fun `M return INVALID_CONTEXT W setContext() {saved value of another type}`(saved: String) {
        // Given
        val savedContext = JsonParser.parseString("""{"targetingKey":"$fakeTargetingKey","age":$saved}""").asJsonObject
        testedEvaluator.setConfiguration(wire(mapOf(fakeFlagKey to stringFlag()), savedContext))

        // When
        val error = testedEvaluator.setContext(
            JsonObject().apply {
                addProperty("targetingKey", fakeTargetingKey)
                addProperty("age", 30)
            }
        )

        // Then
        assertThat(error).isEqualTo(CONTEXT_MISMATCH)
    }

    @Test
    fun `M return INVALID_CONTEXT W setContext() {NaN in the current context}`() {
        // Given
        // A saved string holds null where the app's context had NaN, and NaN equals nothing in JavaScript.
        val savedContext = JsonParser.parseString("""{"targetingKey":"$fakeTargetingKey","score":null}""").asJsonObject
        testedEvaluator.setConfiguration(wire(mapOf(fakeFlagKey to stringFlag()), savedContext))

        // When
        val error = testedEvaluator.setContext(
            JsonObject().apply {
                addProperty("targetingKey", fakeTargetingKey)
                addProperty("score", Double.NaN)
            }
        )

        // Then
        assertThat(error).isEqualTo(CONTEXT_MISMATCH)
    }

    @Test
    fun `M compare lists and objects deeply W setContext() {nested attributes}`() {
        // Given
        val savedContext = JsonParser.parseString(
            """{"targetingKey":"$fakeTargetingKey","profile":{"tags":["a",1.0,{"b":true}],"plan":"pro"}}"""
        ).asJsonObject
        testedEvaluator.setConfiguration(wire(mapOf(fakeFlagKey to stringFlag("served")), savedContext))

        // When
        val sameError = testedEvaluator.setContext(
            JsonParser.parseString(
                """{"profile":{"plan":"pro","tags":["a",1,{"b":true}]},"targetingKey":"$fakeTargetingKey"}"""
            ).asJsonObject
        )
        val reorderedError = testedEvaluator.setContext(
            JsonParser.parseString(
                """{"targetingKey":"$fakeTargetingKey","profile":{"tags":[1,"a",{"b":true}],"plan":"pro"}}"""
            ).asJsonObject
        )

        // Then
        assertThat(sameError).isNull()
        assertThat(reorderedError).isEqualTo(CONTEXT_MISMATCH)
    }

    @Test
    fun `M keep the context it was given W setContext() {caller changes the context afterwards}`() {
        // Given
        testedEvaluator.setConfiguration(wire(mapOf(fakeFlagKey to stringFlag("served")), fakeContext))
        val callerContext = fakeContext.deepCopy()
        testedEvaluator.setContext(callerContext)

        // When
        callerContext.addProperty("targetingKey", "changed-$fakeTargetingKey")
        val result = testedEvaluator.resolve(fakeFlagKey, fakeDefaultValue)

        // Then
        assertThat(result.value).isEqualTo("served")
    }

    // endregion

    // region Resolution

    @Test
    fun `M report the same details as the client W resolve() {served flag}`() {
        // Given
        val flag = stringFlag("served").apply {
            add("extraLogging", JsonObject().apply { addProperty("experiment", "checkout") })
        }
        val fakeWire = wire(mapOf(fakeFlagKey to flag), fakeContext, consent = true)
        testedEvaluator.setConfiguration(fakeWire)
        testedEvaluator.setContext(fakeContext)
        val codec = PortableFlagsConfigurationCodec()
        val configurationId = RulesHashes.md5Hex(checkNotNull(codec.identity(codec.decode(fakeWire))))

        // When
        val result = testedEvaluator.resolve(fakeFlagKey, fakeDefaultValue)

        // Then
        // The allocation logs exposures, so the value also has the configuration ID, as in the browser.
        assertThat(result).isEqualTo(
            ResolutionDetails(
                value = "served",
                variant = "variant-served",
                reason = ResolutionReason.TARGETING_MATCH,
                errorCode = null,
                errorMessage = null,
                flagMetadata = mapOf(
                    "experiment" to "checkout",
                    "allocationKey" to "allocation",
                    OBSERVE_FULL_EVALUATION_DATA to true,
                    FlagsCoreEvaluator.CONFIGURATION_ID_METADATA_KEY to checkNotNull(configurationId)
                )
            )
        )
    }

    @Test
    fun `M return PARSE_ERROR and serve siblings W resolve() {malformed flag next to valid flags}`(
        @StringForgery fakeBadKey: String
    ) {
        // Given
        val badKey = "$fakeFlagKey.$fakeBadKey"
        val flags = mapOf(fakeFlagKey to stringFlag("served"), badKey to JsonObject(), "$badKey.on" to booleanFlag())
        testedEvaluator.setConfiguration(wire(flags, fakeContext))
        testedEvaluator.setContext(fakeContext)

        // When
        val bad = testedEvaluator.resolve(badKey, fakeDefaultValue)
        val sibling = testedEvaluator.resolve(fakeFlagKey, fakeDefaultValue)
        val otherSibling = testedEvaluator.resolve("$badKey.on", false)

        // Then
        assertThat(bad).isEqualTo(
            errorResult(fakeDefaultValue, ErrorCode.PARSE_ERROR, "Invalid precomputed flag configuration", badKey)
        )
        assertThat(sibling.value).isEqualTo("served")
        assertThat(sibling.errorCode).isNull()
        assertThat(otherSibling.value).isTrue()
        assertThat(otherSibling.errorCode).isNull()
    }

    @Test
    fun `M return FLAG_NOT_FOUND W resolve() {missing flag}`(
        @StringForgery fakeMissingKey: String
    ) {
        // Given
        testedEvaluator.setConfiguration(wire(mapOf(fakeFlagKey to stringFlag()), fakeContext))
        testedEvaluator.setContext(fakeContext)
        val missingKey = "$fakeFlagKey.$fakeMissingKey"

        // When
        val result = testedEvaluator.resolve(missingKey, fakeDefaultValue)

        // Then
        assertThat(result).isEqualTo(
            errorResult(fakeDefaultValue, ErrorCode.FLAG_NOT_FOUND, "Flag not found", missingKey)
        )
    }

    @Test
    fun `M return TYPE_MISMATCH W resolve() {value does not convert}`() {
        // Given
        testedEvaluator.setConfiguration(wire(mapOf(fakeFlagKey to stringFlag()), fakeContext))
        testedEvaluator.setContext(fakeContext)

        // When
        val result = testedEvaluator.resolve(fakeFlagKey, 42)

        // Then
        assertThat(result).isEqualTo(
            errorResult(42, ErrorCode.TYPE_MISMATCH, "Flag has type 'string' but Int was requested")
        )
    }

    @ParameterizedTest
    @ValueSource(strings = ["all-types-success", "type-mismatch-all-types"])
    fun `M report shared corpus results W resolve()`(fixture: String) {
        // Given
        // An evaluator case of ffe-system-test-data (`precomputed-assignments/cases/evaluator/`), fetched at the commit
        // pinned in `ci/feature-flags-precomputed-fixtures.json`.
        val fixtureJson = requireNotNull(javaClass.getResourceAsStream("/precomputed/$fixture.json")) {
            "Missing /precomputed/$fixture.json: run the pullFeatureFlagsFixtures task"
        }.bufferedReader().use { JsonParser.parseString(it.readText()).asJsonObject }
        // The portable context has the attributes at the top level, not under "attributes".
        val fixtureContext = fixtureJson.getAsJsonObject("context")
        val portableContext = JsonObject().apply {
            add("targetingKey", fixtureContext.get("targetingKey"))
            fixtureContext.getAsJsonObject("attributes").entrySet().forEach { (key, value) -> add(key, value) }
        }
        testedEvaluator.setConfiguration(envelope(fixtureJson.getAsJsonObject("response"), portableContext))
        testedEvaluator.setContext(portableContext)

        fixtureJson.getAsJsonArray("evaluations").map { it.asJsonObject }.forEach { evaluation ->
            val flagKey = evaluation.get("flag").asString
            val type = evaluation.get("variationType").asString
            val expected = evaluation.getAsJsonObject("expectedResult")

            // When
            val result = testedEvaluator.resolve(flagKey, typedValue(type, evaluation.get("defaultValue")))

            // Then
            assertThat(result.value).isEqualTo(typedValue(type, expected.get("value")))
            assertThat(result.reason?.name).isEqualTo(expected.get("reason").asString)
            assertThat(result.errorCode?.name).isEqualTo(optionalString(expected.get("errorCode")))
            assertThat(result.variant).isEqualTo(optionalString(expected.get("variantKey")))
        }
    }

    @Test
    fun `M serve hashed keys W resolve() {version 2 obfuscated configuration}`(
        @StringForgery fakeBadKey: String,
        @StringForgery fakeMissingKey: String
    ) {
        // Given
        val obfuscation = FlagKeyObfuscation.fromSalt(SALT)
        val badKey = "$fakeFlagKey.$fakeBadKey"
        val flags = mapOf(
            checkNotNull(obfuscation.encode(fakeFlagKey)) to stringFlag("served"),
            checkNotNull(obfuscation.encode(badKey)) to JsonObject()
        )
        val encoding = JsonObject().apply {
            addProperty("obfuscated", true)
            add(
                "obfuscation",
                JsonObject().apply {
                    addProperty("scheme", FlagKeyObfuscation.SCHEME)
                    addProperty("salt", SALT)
                }
            )
        }
        testedEvaluator.setConfiguration(wire(flags, fakeContext, version = 2, attributes = encoding))
        testedEvaluator.setContext(fakeContext)

        // When
        val served = testedEvaluator.resolve(fakeFlagKey, fakeDefaultValue)
        val bad = testedEvaluator.resolve(badKey, fakeDefaultValue)
        val missing = testedEvaluator.resolve("$fakeFlagKey.$fakeMissingKey", fakeDefaultValue)

        // Then
        assertThat(served.value).isEqualTo("served")
        assertThat(served.errorCode).isNull()
        assertThat(bad.errorCode).isEqualTo(ErrorCode.PARSE_ERROR)
        assertThat(missing.errorCode).isEqualTo(ErrorCode.FLAG_NOT_FOUND)
    }

    // endregion

    // region Server error records

    @Test
    fun `M return GENERAL with the server's message W resolve() {flag with a server error record}`(
        @StringForgery fakeMessage: String
    ) {
        // Given
        val errors = JsonObject().apply {
            add(fakeFlagKey, evaluationError(JsonPrimitive(fakeMessage)))
        }
        val flags = mapOf("$fakeFlagKey.sibling" to stringFlag("served"))
        testedEvaluator.setConfiguration(wire(flags, fakeContext, attributes = errorsAttributes(errors)))
        testedEvaluator.setContext(fakeContext)

        // When
        val result = testedEvaluator.resolve(fakeFlagKey, fakeDefaultValue)
        val sibling = testedEvaluator.resolve("$fakeFlagKey.sibling", fakeDefaultValue)

        // Then
        assertThat(result).isEqualTo(errorResult(fakeDefaultValue, ErrorCode.GENERAL, fakeMessage))
        assertThat(sibling.value).isEqualTo("served")
    }

    @Test
    fun `M return GENERAL W resolve() {server error record without a message}`() {
        // Given
        val errors = JsonObject().apply { add(fakeFlagKey, evaluationError(message = null)) }
        testedEvaluator.setConfiguration(wire(emptyMap(), fakeContext, attributes = errorsAttributes(errors)))
        testedEvaluator.setContext(fakeContext)

        // When
        val result = testedEvaluator.resolve(fakeFlagKey, fakeDefaultValue)

        // Then
        assertThat(result).isEqualTo(
            errorResult(fakeDefaultValue, ErrorCode.GENERAL, "The server could not evaluate the flag")
        )
    }

    @Test
    fun `M return GENERAL and FLAG_NOT_FOUND W resolve() {server error record with dependency evaluations}`() {
        // Given
        // The browser's case: the root keeps GENERAL, and a dependency without an assignment is not found alone.
        val errors = JsonParser.parseString(
            """{"root":{"reason":"ERROR","errorCode":"GENERAL","dependencyEvaluations":[
                {"flagKey":"parent","isPresentInAssignment":true},
                {"flagKey":"no-assignment-parent","reason":"ERROR","errorCode":"GENERAL"}]}}"""
        ).asJsonObject
        val flags = mapOf("parent" to booleanFlag())
        testedEvaluator.setConfiguration(wire(flags, fakeContext, attributes = errorsAttributes(errors)))
        testedEvaluator.setContext(fakeContext)

        // When
        val root = testedEvaluator.resolve("root", false)
        val standalone = testedEvaluator.resolve("no-assignment-parent", false)

        // Then
        assertThat(root).isEqualTo(
            errorResult(false, ErrorCode.GENERAL, "The server could not evaluate the flag", flagKey = "root")
        )
        assertThat(standalone).isEqualTo(
            errorResult(false, ErrorCode.FLAG_NOT_FOUND, "Flag not found", flagKey = "no-assignment-parent")
        )
    }

    @Test
    fun `M return the prerequisites W evaluate() {served flag with dependency evaluations}`() {
        // Given
        // The browser binds them: each prerequisite with its top-level assignment, in the server's order.
        val root = booleanFlag().apply {
            add(
                "dependencyEvaluations",
                JsonParser.parseString(
                    """[{"flagKey":"parent","isPresentInAssignment":true},
                    {"flagKey":"other","isPresentInAssignment":false}]"""
                )
            )
        }
        val flags = mapOf("root" to root, "parent" to booleanFlag(), "other" to booleanFlag())
        testedEvaluator.setConfiguration(wire(flags, fakeContext))
        testedEvaluator.setContext(fakeContext)

        // When
        val evaluation = testedEvaluator.evaluate("root", false)

        // Then
        assertThat(evaluation.details.value).isTrue()
        assertThat(evaluation.dependencies.map { it.flagKey to it.isSelected })
            .containsExactly("parent" to true, "other" to false)
        assertThat(evaluation.dependencies.map { it.flag?.variationKey }).containsExactly("on", "on")
        assertThat(evaluation.dependencies.map { it.errorCode }).containsOnlyNulls()
    }

    @Test
    fun `M return PARSE_ERROR W evaluate() {served flag with a failed dependency}`() {
        // Given
        val root = booleanFlag().apply {
            add(
                "dependencyEvaluations",
                JsonParser.parseString("""[{"flagKey":"parent","reason":"ERROR","errorCode":"GENERAL"}]""")
            )
        }
        testedEvaluator.setConfiguration(wire(mapOf("root" to root), fakeContext))
        testedEvaluator.setContext(fakeContext)

        // When
        val result = testedEvaluator.resolve("root", false)

        // Then
        assertThat(result).isEqualTo(
            errorResult(
                false,
                ErrorCode.PARSE_ERROR,
                "Successful root assignment contains a failed dependency evaluation",
                flagKey = "root"
            )
        )
    }

    @Test
    fun `M return PARSE_ERROR W evaluate() {successful dependency without its top-level assignment}`() {
        // Given
        val root = booleanFlag().apply {
            add(
                "dependencyEvaluations",
                JsonParser.parseString("""[{"flagKey":"missing","isPresentInAssignment":true}]""")
            )
        }
        testedEvaluator.setConfiguration(wire(mapOf("root" to root), fakeContext))
        testedEvaluator.setContext(fakeContext)

        // When
        val result = testedEvaluator.resolve("root", false)

        // Then
        assertThat(result).isEqualTo(
            errorResult(
                false,
                ErrorCode.PARSE_ERROR,
                "Successful dependency evaluation is missing its top-level assignment",
                flagKey = "root"
            )
        )
    }

    @Test
    fun `M return the failed prerequisites W evaluate() {server error record with dependency evaluations}`() {
        // Given
        val errors = JsonParser.parseString(
            """{"root":{"reason":"ERROR","errorCode":"GENERAL","dependencyEvaluations":[
                {"flagKey":"parent","isPresentInAssignment":true},
                {"flagKey":"no-assignment-parent","reason":"ERROR","errorCode":"GENERAL"}]}}"""
        ).asJsonObject
        testedEvaluator.setConfiguration(
            wire(mapOf("parent" to booleanFlag()), fakeContext, attributes = errorsAttributes(errors))
        )
        testedEvaluator.setContext(fakeContext)

        // When
        val evaluation = testedEvaluator.evaluate("root", false)

        // Then
        // A server error record serves no value, so no prerequisite is on the served path.
        assertThat(evaluation.errorCode).isEqualTo("GENERAL")
        assertThat(evaluation.dependencies.map { Triple(it.flagKey, it.errorCode, it.isSelected) }).containsExactly(
            Triple("parent", null, false),
            Triple("no-assignment-parent", "GENERAL", false)
        )
    }

    @Test
    fun `M return PARSE_ERROR W evaluate() {dependency with an invalid top-level error record}`() {
        // Given
        val errors = JsonParser.parseString(
            """{"root":{"reason":"ERROR","errorCode":"GENERAL","dependencyEvaluations":[
                {"flagKey":"broken","reason":"ERROR","errorCode":"GENERAL"}]},
                "broken":{"reason":"ERROR","errorCode":"FLAG_NOT_FOUND"}}"""
        ).asJsonObject
        testedEvaluator.setConfiguration(wire(emptyMap(), fakeContext, attributes = errorsAttributes(errors)))
        testedEvaluator.setContext(fakeContext)

        // When
        val result = testedEvaluator.resolve("root", false)

        // Then
        assertThat(result).isEqualTo(
            errorResult(false, ErrorCode.PARSE_ERROR, "Invalid precomputed flag evaluation error", flagKey = "root")
        )
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "{\"reason\":\"ERROR\"}", "{\"reason\":\"STATIC\",\"errorCode\":\"GENERAL\"}",
            "{\"reason\":\"ERROR\",\"errorCode\":\"\"}", "{\"reason\":\"ERROR\",\"errorCode\":\"FLAG_NOT_FOUND\"}",
            "{\"reason\":\"ERROR\",\"errorCode\":12}",
            "{\"reason\":\"ERROR\",\"errorCode\":\"GENERAL\",\"errorMessage\":\"\"}",
            "{\"reason\":\"ERROR\",\"errorCode\":\"GENERAL\",\"errorMessage\":12}",
            "null", "false", "0", "\"\""
        ]
    )
    fun `M return PARSE_ERROR W resolve() {malformed server error record}`(record: String) {
        // Given
        // The browser's malformed records. A code other than GENERAL makes a record malformed.
        val errors = JsonObject().apply { add(fakeFlagKey, JsonParser.parseString(record)) }
        testedEvaluator.setConfiguration(wire(emptyMap(), fakeContext, attributes = errorsAttributes(errors)))
        testedEvaluator.setContext(fakeContext)

        // When
        val result = testedEvaluator.resolve(fakeFlagKey, fakeDefaultValue)

        // Then
        assertThat(result).isEqualTo(
            errorResult(fakeDefaultValue, ErrorCode.PARSE_ERROR, "Invalid precomputed flag evaluation error")
        )
    }

    @Test
    fun `M return GENERAL W resolve() {server error record under a hashed key}`() {
        // Given
        val obfuscation = FlagKeyObfuscation.fromSalt(SALT)
        val attributes = obfuscationAttributes().apply {
            add(
                "flagEvaluationErrors",
                JsonObject().apply { add(checkNotNull(obfuscation.encode(fakeFlagKey)), evaluationError(null)) }
            )
        }
        testedEvaluator.setConfiguration(wire(emptyMap(), fakeContext, version = 2, attributes = attributes))
        testedEvaluator.setContext(fakeContext)

        // When
        val result = testedEvaluator.resolve(fakeFlagKey, fakeDefaultValue)

        // Then
        assertThat(result.errorCode).isEqualTo(ErrorCode.GENERAL)
        assertThat(result.reason).isEqualTo(ResolutionReason.ERROR)
        assertThat(result.value).isEqualTo(fakeDefaultValue)
    }

    // endregion

    // region Staleness

    @Test
    fun `M report the flag's own reason W resolve() {configuration fetched long ago}`() {
        // Given
        // Like the browser's core provider, a saved configuration is never reported as stale.
        val wire = JsonParser.parseString(wire(mapOf(fakeFlagKey to stringFlag("served")), fakeContext)).asJsonObject
        wire.getAsJsonObject("precomputed").addProperty("fetchedAt", 0)
        testedEvaluator.setConfiguration(wire.toString())
        testedEvaluator.setContext(fakeContext)

        // When
        val result = testedEvaluator.resolve(fakeFlagKey, fakeDefaultValue)

        // Then
        assertThat(result.value).isEqualTo("served")
        assertThat(result.reason).isEqualTo(ResolutionReason.TARGETING_MATCH)
        assertThat(result.errorCode).isNull()
    }

    // endregion

    // region Invalid configurations

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "not JSON|Invalid flags configuration wire format",
            "{\"version\":999}|Invalid flags configuration wire format",
            "{\"version\":1,\"precomputed\":{\"response\":\"not JSON\"}}|Invalid precomputed configuration wire entry",
            "{\"version\":1,\"rules\":{}}|Invalid rules configuration wire entry",
            "{\"version\":1,\"rules\":{\"response\":\"AAAA\"}}|Rules configuration response could not be decoded"
        ]
    )
    fun `M install the error and return PARSE_ERROR W setConfiguration() {invalid wire}`(
        invalidWire: String,
        message: String
    ) {
        // Given
        testedEvaluator.setContext(fakeContext)
        testedEvaluator.setConfiguration(wire(mapOf(fakeFlagKey to stringFlag("served")), fakeContext))
        clearInvocations(mockOnEvent)

        // When
        testedEvaluator.setConfiguration(invalidWire)
        val contextError = testedEvaluator.setContext(fakeContext)
        val result = testedEvaluator.resolve(fakeFlagKey, fakeDefaultValue)

        // Then
        // Like the browser, the invalid configuration replaces the one that served the flag.
        verifyEvents(Event.Error(ErrorCode.PARSE_ERROR, message))
        assertThat(contextError).isEqualTo(ConfigurationError(ErrorCode.PARSE_ERROR, message))
        assertThat(result).isEqualTo(errorResult(fakeDefaultValue, ErrorCode.PARSE_ERROR, message))
    }

    @Test
    fun `M return PARSE_ERROR and emit nothing W setContext() {invalid wire installed before the context}`() {
        // Given
        testedEvaluator.setConfiguration("not JSON")

        // When
        val contextError = testedEvaluator.setContext(fakeContext)
        val result = testedEvaluator.resolve(fakeFlagKey, fakeDefaultValue)

        // Then
        verifyNoInteractions(mockOnEvent)
        assertThat(contextError).isEqualTo(
            ConfigurationError(ErrorCode.PARSE_ERROR, "Invalid flags configuration wire format")
        )
        assertThat(result).isEqualTo(
            errorResult(fakeDefaultValue, ErrorCode.PARSE_ERROR, "Invalid flags configuration wire format")
        )
    }

    @Test
    fun `M emit Ready again W setConfiguration() {valid install after an invalid wire}`() {
        // Given
        testedEvaluator.setContext(fakeContext)
        testedEvaluator.setConfiguration(wire(mapOf(fakeFlagKey to stringFlag("first")), fakeContext))
        testedEvaluator.setConfiguration("not JSON")
        clearInvocations(mockOnEvent)

        // When
        testedEvaluator.setConfiguration(wire(mapOf(fakeFlagKey to stringFlag("second")), fakeContext))

        // Then
        verifyEvents(Event.Ready, Event.ConfigurationChanged)
        assertThat(testedEvaluator.resolve(fakeFlagKey, fakeDefaultValue).value).isEqualTo("second")
    }

    @Test
    fun `M return PARSE_ERROR W setConfiguration(), setContext() and resolve() {no precomputed entry}`() {
        // Given
        testedEvaluator.setContext(fakeContext)

        // When
        testedEvaluator.setConfiguration("{\"version\":1}")
        val contextError = testedEvaluator.setContext(fakeContext)
        val result = testedEvaluator.resolve(fakeFlagKey, fakeDefaultValue)

        // Then
        verifyEvents(Event.Error(ErrorCode.PARSE_ERROR, "Flags configuration contains no usable capability"))
        assertThat(contextError).isEqualTo(
            ConfigurationError(ErrorCode.PARSE_ERROR, "Flags configuration contains no usable capability")
        )
        assertThat(result).isEqualTo(
            errorResult(fakeDefaultValue, ErrorCode.PARSE_ERROR, "Flags configuration contains no usable capability")
        )
    }

    // endregion

    private fun verifyEvents(vararg expected: Event) {
        argumentCaptor<Event> {
            verify(mockOnEvent, times(expected.size)).invoke(capture())
            assertThat(allValues).containsExactly(*expected)
        }
    }

    private fun <T : Any> errorResult(
        defaultValue: T,
        errorCode: ErrorCode,
        message: String,
        flagKey: String = fakeFlagKey
    ) = ResolutionDetails(
        value = defaultValue,
        variant = null,
        reason = ResolutionReason.ERROR,
        errorCode = errorCode,
        errorMessage = "Flag '$flagKey': $message",
        flagMetadata = mapOf(OBSERVE_FULL_EVALUATION_DATA to false)
    )

    private fun evaluationError(message: JsonElement?) = JsonObject().apply {
        addProperty("reason", "ERROR")
        addProperty("errorCode", "GENERAL")
        message?.let { add("errorMessage", it) }
    }

    private fun errorsAttributes(errors: JsonObject) = JsonObject().apply { add("flagEvaluationErrors", errors) }

    private fun obfuscationAttributes() = JsonObject().apply {
        addProperty("obfuscated", true)
        add(
            "obfuscation",
            JsonObject().apply {
                addProperty("scheme", FlagKeyObfuscation.SCHEME)
                addProperty("salt", SALT)
            }
        )
    }

    private fun optionalString(value: JsonElement): String? = value.takeUnless { it.isJsonNull }?.asString

    private fun typedValue(type: String, value: JsonElement): Any = when (type) {
        "boolean" -> value.asBoolean
        "string" -> value.asString
        "integer" -> value.asInt
        "float" -> value.asDouble
        else -> value.toString().toMap()
    }

    private fun context(targetingKey: String, plan: String?) = JsonObject().apply {
        addProperty("targetingKey", targetingKey)
        plan?.let { addProperty("plan", it) }
    }

    // An anonymous context, as the browser saves it: no targetingKey member.
    private fun anonymousContext(plan: String) = JsonObject().apply { addProperty("plan", plan) }

    private fun stringFlag(value: String = "value") = flag("string", JsonPrimitive(value), "variant-$value")

    private fun booleanFlag() = flag("boolean", JsonPrimitive(true), "on")

    private fun flag(type: String, value: JsonElement, variationKey: String) = JsonObject().apply {
        addProperty("allocationKey", "allocation")
        addProperty("variationKey", variationKey)
        addProperty("variationType", type)
        add("variationValue", value)
        addProperty("reason", "TARGETING_MATCH")
        addProperty("doLog", true)
    }

    private fun wire(
        flags: Map<String, JsonElement>,
        context: JsonObject?,
        version: Int = 1,
        consent: Boolean = false,
        attributes: JsonObject = JsonObject()
    ): String {
        val response = JsonObject().apply {
            add(
                "data",
                JsonObject().apply {
                    add(
                        "attributes",
                        attributes.deepCopy().apply {
                            addProperty("createdAt", "2026-01-01T00:00:00Z")
                            addProperty("observeFullEvaluationData", consent)
                            add("flags", JsonObject().apply { flags.forEach { (key, flag) -> add(key, flag) } })
                        }
                    )
                }
            )
        }
        return envelope(response, context, version)
    }

    private fun envelope(response: JsonObject, context: JsonObject?, version: Int = 1): String = JsonObject().apply {
        addProperty("version", version)
        add(
            "precomputed",
            JsonObject().apply {
                addProperty("response", response.toString())
                context?.let { add("context", it) }
            }
        )
    }.toString()

    companion object {
        private const val OBSERVE_FULL_EVALUATION_DATA = "__dd_observe_full_evaluation_data"
        private const val SALT = "000102030405060708090a0b0c0d0e0f"
        private val CONTEXT_MISMATCH = ConfigurationError(
            ErrorCode.INVALID_CONTEXT,
            "Precomputed flags configuration does not match the current context"
        )

        /** One number of each type that a context can hold, two of them with literals of 256 characters or more. */
        @JvmStatic
        fun typedNumbers(): List<Number> = listOf(
            30,
            9_007_199_254_740_993L,
            30.0,
            0.1f,
            BigInteger.TEN.pow(255),
            BigDecimal.ONE.divide(BigDecimal(3), MathContext(300))
        )
    }
}
