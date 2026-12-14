/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.persistence

import com.datadog.android.api.InternalLogger
import com.datadog.android.flags.internal.model.DependencyFlagKeyEncryption
import com.datadog.android.flags.internal.model.FlagKeyObfuscation
import com.datadog.android.flags.internal.model.FlagsStateEntry
import com.datadog.android.flags.internal.model.PrecomputedDependencyEvaluation
import com.datadog.android.flags.internal.model.PrecomputedFlag
import com.datadog.android.flags.internal.model.PrecomputedFlagEvaluationError
import com.datadog.android.flags.internal.model.SplitFeature
import com.datadog.android.flags.internal.selection.CanonicalFlagSelection
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.utils.forge.ForgeConfigurator
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.json.JSONObject
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension

@ExtendWith(MockitoExtension::class, ForgeExtension::class)
@ForgeConfiguration(ForgeConfigurator::class)
internal class FlagsStateSerializerTest {

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @LongForgery(min = 0L)
    private var fakeTimestamp = 0L

    private lateinit var testedSerializer: FlagsStateSerializer

    @BeforeEach
    fun `set up`() {
        testedSerializer = FlagsStateSerializer(mockInternalLogger)
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "jane.doe@datadoghq.com", "é", "e\u0301", "😀", "\uFFFD", "\\uD800"])
    fun `M preserve valid Unicode bytes W serialize()`(fakeKey: String) {
        // Given
        val fakeState = FlagsStateEntry(EvaluationContext(fakeKey), emptyMap(), fakeTimestamp)

        // When
        val serialized = testedSerializer.serialize(fakeState)

        // Then
        assertThat(serialized).contains(JSONObject.quote(fakeKey))
        val restored = checkNotNull(FlagsStateDeserializer(mockInternalLogger).deserialize(serialized))
        assertThat(restored.evaluationContext.targetingKey).isEqualTo(fakeKey)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "", "jane.doe@datadoghq.com", "é", "e\u0301", "😀", "\uFFFD", "\\uD800",
            "\uD800", "\uDC00", "a\uD800b", "\uD800\uD800", "\uDC00\uD800", "😀\uD800"
        ]
    )
    fun `M preserve context through UTF8 storage W serialize()`(fakeKey: String) {
        // Given
        val fakeContext = EvaluationContext(fakeKey, mapOf("value" to fakeKey))
        val encoding = FlagKeyObfuscation.fromSalt("000102030405060708090a0b0c0d0e0f")
        val fakeStates = listOf(null, encoding).map { obfuscation ->
            FlagsStateEntry(
                fakeContext,
                emptyMap(),
                fakeTimestamp,
                observeFullEvaluationData = true,
                obfuscation = obfuscation
            )
        }

        // When
        val restored = fakeStates.map { state ->
            val persistedBytes = testedSerializer.serialize(state).toByteArray(Charsets.UTF_8)
            checkNotNull(
                FlagsStateDeserializer(mockInternalLogger).deserialize(persistedBytes.toString(Charsets.UTF_8))
            )
        }

        // Then
        assertThat(restored.map { it.evaluationContext }).containsOnly(fakeContext)
        assertThat(restored.map { it.observeFullEvaluationData }).containsOnly(true)
        assertThat(restored.map { it.flags }).allMatch { it.isEmpty() }
        assertThat(restored.map { it.obfuscation }).containsExactly(null, encoding)
    }

    @Test
    fun `M separate encoded flags from legacy cache W serialize() {obfuscated state}`(forge: Forge) {
        // Given
        val encoding = FlagKeyObfuscation.fromSalt("000102030405060708090a0b0c0d0e0f")
        val key = forge.anAlphabeticalString()
        val encodedKey = checkNotNull(encoding.encode(key))
        val flag = PrecomputedFlag(
            "boolean",
            "true",
            true,
            forge.anAlphabeticalString(),
            forge.anAlphabeticalString(),
            JSONObject(),
            "TARGETING_MATCH"
        )
        val state = FlagsStateEntry(
            EvaluationContext(forge.anAlphabeticalString()),
            mapOf(encodedKey to flag),
            fakeTimestamp,
            obfuscation = encoding
        )

        // When
        val json = JSONObject(testedSerializer.serialize(state))

        // Then
        assertThat(json.has("flags")).isFalse()
        assertThat(json.getJSONObject("encodedFlags").keys().asSequence().toList()).containsExactly(encodedKey)
        assertThat(json.getBoolean("obfuscated")).isTrue()
        assertThat(json.getJSONObject("obfuscation").getString("salt")).isEqualTo(encoding.salt)
        assertThat(json.getJSONObject("obfuscation").getString("scheme")).isEqualTo(FlagKeyObfuscation.SCHEME)
    }

    @Test
    fun `M serialize complete flags state W serialize()`(forge: Forge) {
        // Given
        val targetingKey = forge.anAlphabeticalString()
        val attributes = mapOf(
            "string_attr" to forge.anAlphabeticalString(),
            "number_attr" to forge.anInt().toString(),
            "boolean_attr" to forge.aBool().toString()
        )
        val evaluationContext = EvaluationContext(targetingKey, attributes)

        val flags = mapOf(
            "flag1" to PrecomputedFlag(
                variationType = "boolean",
                variationValue = "true",
                doLog = true,
                allocationKey = forge.anAlphabeticalString(),
                variationKey = "variation1",
                extraLogging = JSONObject().apply { put("extra", "data") },
                reason = "TARGETING_MATCH"
            ),
            "flag2" to PrecomputedFlag(
                variationType = "string",
                variationValue = forge.anAlphabeticalString(),
                doLog = false,
                allocationKey = forge.anAlphabeticalString(),
                variationKey = "variation2",
                extraLogging = JSONObject(),
                reason = "DEFAULT"
            )
        )

        val flagsState = FlagsStateEntry(evaluationContext, flags, fakeTimestamp)

        // When
        val serialized = testedSerializer.serialize(flagsState)

        // Then
        assertThat(serialized).isNotEmpty()

        SerializedFlagsStateAssert.assertThatSerializedFlagsState(serialized)
            .hasTargetingKey(targetingKey)
            .hasFlag("flag1")
            .hasFlag("flag2")
            .hasTimestamp(fakeTimestamp)
    }

    @Test
    fun `M serialize the serial id W serialize() { flag carries a serial id }`(forge: Forge) {
        // Given
        val evaluationContext = EvaluationContext(forge.anAlphabeticalString(), emptyMap())
        val flags = mapOf(
            "flag1" to PrecomputedFlag(
                variationType = "boolean",
                variationValue = "true",
                doLog = true,
                allocationKey = forge.anAlphabeticalString(),
                variationKey = "variation1",
                extraLogging = JSONObject(),
                reason = "TARGETING_MATCH",
                serialId = 0L
            ),
            "flag2" to PrecomputedFlag(
                variationType = "string",
                variationValue = forge.anAlphabeticalString(),
                doLog = false,
                allocationKey = forge.anAlphabeticalString(),
                variationKey = "variation2",
                extraLogging = JSONObject(),
                reason = "DEFAULT",
                serialId = null
            )
        )
        val flagsState = FlagsStateEntry(evaluationContext, flags, fakeTimestamp)

        // When
        val serialized = testedSerializer.serialize(flagsState)

        // Then
        SerializedFlagsStateAssert.assertThatSerializedFlagsState(serialized)
            .hasFlagSerialId("flag1", 0L)
            .hasNoFlagSerialId("flag2")
    }

    @Test
    fun `M restore the features W serialize() + deserialize() { flag carries features }`(forge: Forge) {
        // Given
        val key = forge.anAlphabeticalString()
        val features = listOf(
            SplitFeature("holdout.key", forge.anAlphabeticalString(), listOf("HOOK")),
            SplitFeature("number", forge.aDouble(), listOf("EXPOSURE", "FUTURE")),
            SplitFeature("flag", forge.aBool(), listOf("EVALUATION"))
        )
        val flag = PrecomputedFlag(
            "boolean",
            "true",
            true,
            forge.anAlphabeticalString(),
            forge.anAlphabeticalString(),
            JSONObject(),
            "TARGETING_MATCH",
            features = features
        )
        val state = FlagsStateEntry(EvaluationContext(forge.anAlphabeticalString()), mapOf(key to flag), fakeTimestamp)

        // When
        val restored = FlagsStateDeserializer(mockInternalLogger).deserialize(testedSerializer.serialize(state))

        // Then
        assertThat(checkNotNull(restored).flags[key]?.features).isEqualTo(features)
    }

    @Test
    fun `M serialize empty flags state W serialize()`(forge: Forge) {
        // Given
        val targetingKey = forge.anAlphabeticalString()
        val evaluationContext = EvaluationContext(targetingKey, emptyMap())
        val flagsState = FlagsStateEntry(evaluationContext, emptyMap(), fakeTimestamp)

        // When
        val serialized = testedSerializer.serialize(flagsState)

        // Then
        assertThat(serialized).isNotEmpty()

        SerializedFlagsStateAssert.assertThatSerializedFlagsState(serialized)
            .hasEmptyFlags()
    }

    @Test
    fun `M return valid JSON W serialize() { edge case }`() {
        // Given
        // Create a state that could potentially cause serialization issues
        val evaluationContext = EvaluationContext("key", emptyMap())
        val flagsState = FlagsStateEntry(evaluationContext, emptyMap(), fakeTimestamp)

        // When
        val serialized = testedSerializer.serialize(flagsState)

        // Then
        assertThat(serialized).isNotEmpty()
        // Should still produce valid JSON even in edge cases
        SerializedFlagsStateAssert.assertThatSerializedFlagsState(serialized)
            .hasEmptyFlags()
    }

    @Test
    fun `M round trip the flag selection W serialize() + deserialize()`(forge: Forge) {
        // Given
        val flagSelection = CanonicalFlagSelection(
            tags = listOf("mobile", "\u00E9t\u00E9"),
            keyPatterns = listOf("checkout-*")
        )
        val flagsState = FlagsStateEntry(
            EvaluationContext(forge.anAlphabeticalString(), emptyMap()),
            emptyMap(),
            fakeTimestamp,
            flagSelection = flagSelection
        )

        // When
        val serialized = testedSerializer.serialize(flagsState)
        val deserialized = FlagsStateDeserializer(mockInternalLogger).deserialize(serialized)

        // Then
        checkNotNull(deserialized)
        assertThat(deserialized.flagSelection).isEqualTo(flagSelection)
    }

    @Test
    fun `M round trip dependency traces and root errors W serialize() + deserialize()`(
        @Forgery fakeContext: EvaluationContext,
        @Forgery fakeParent: PrecomputedFlag,
        forge: Forge
    ) {
        // Given
        val parentKey = forge.anAlphabeticalString()
        val failedParentKey = forge.anAlphabeticalString() + parentKey
        val rootKey = forge.anAlphabeticalString() + failedParentKey
        val errorRootKey = forge.anAlphabeticalString() + rootKey
        val dependencyTrace = listOf(
            PrecomputedDependencyEvaluation.Success(parentKey, true),
            PrecomputedDependencyEvaluation.Error(failedParentKey, "GENERAL", "safe message")
        )
        val parent = fakeParent.copy(dependencyEvaluations = emptyList())
        val root = parent.copy(dependencyEvaluations = dependencyTrace)
        val rootError = PrecomputedFlagEvaluationError("GENERAL", "root message", dependencyTrace)
        val state = FlagsStateEntry(
            fakeContext,
            mapOf(parentKey to parent, rootKey to root),
            fakeTimestamp,
            flagEvaluationErrors = mapOf(errorRootKey to rootError)
        )

        // When
        val restored = checkNotNull(
            FlagsStateDeserializer(mockInternalLogger).deserialize(testedSerializer.serialize(state))
        )

        // Then
        assertThat(restored.flags[rootKey]?.dependencyEvaluations).containsExactlyElementsOf(dependencyTrace)
        assertThat(restored.flagEvaluationErrors[errorRootKey]).isEqualTo(rootError)
    }

    @Test
    fun `M round trip encrypted dependency trace and descriptor W serialize() + deserialize()`(
        @Forgery fakeContext: EvaluationContext,
        @Forgery fakeParent: PrecomputedFlag
    ) {
        // Given
        val salt = "000102030405060708090a0b0c0d0e0f"
        val rootKey = "checkout-redesign"
        val parentKey = "new-payment-flow"
        val encryptedParentKey = "tATBHdKpF-zxZ2Fr70UGwTMfPcXSdulh78uKYPpNzVBoSlNnB6qMCTtI1o8"
        val encoding = FlagKeyObfuscation.fromSalt(salt, dependencyKeyEncryption = true)
        val encodedRootKey = checkNotNull(encoding.encode(rootKey))
        val encodedParentKey = checkNotNull(encoding.encode(parentKey))
        val dependencyTrace = listOf(PrecomputedDependencyEvaluation.Success(encryptedParentKey, true))
        val parent = fakeParent.copy(dependencyEvaluations = emptyList())
        val state = FlagsStateEntry(
            fakeContext,
            mapOf(encodedParentKey to parent, encodedRootKey to parent.copy(dependencyEvaluations = dependencyTrace)),
            fakeTimestamp,
            obfuscation = encoding
        )

        // When
        val serialized = testedSerializer.serialize(state)
        val restored = checkNotNull(FlagsStateDeserializer(mockInternalLogger).deserialize(serialized))

        // Then
        assertThat(restored.flags[encodedRootKey]?.dependencyEvaluations).containsExactlyElementsOf(dependencyTrace)
        assertThat(restored.obfuscation?.dependencyKeyEncryption).isTrue()
        assertThat(
            JSONObject(serialized).getJSONObject("obfuscation")
                .getJSONObject("dependencyKeyEncryption").getString("scheme")
        ).isEqualTo(DependencyFlagKeyEncryption.SCHEME)
    }

    @Test
    fun `M omit the flag selection W serialize() { no flag selection }`(forge: Forge) {
        // Given
        val flagsState = FlagsStateEntry(
            EvaluationContext(forge.anAlphabeticalString(), emptyMap()),
            emptyMap(),
            fakeTimestamp,
            flagSelection = null
        )

        // When
        val serialized = testedSerializer.serialize(flagsState)

        // Then
        assertThat(JSONObject(serialized).has("flagSelection")).isFalse()
    }
}
