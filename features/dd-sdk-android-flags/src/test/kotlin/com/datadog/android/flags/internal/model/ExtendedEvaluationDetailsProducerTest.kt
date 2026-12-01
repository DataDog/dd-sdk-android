/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.model

import org.assertj.core.api.Assertions.assertThat
import org.json.JSONObject
import org.junit.jupiter.api.Test
import java.math.BigDecimal

internal class ExtendedEvaluationDetailsProducerTest {

    @Test
    fun `M project ordered dependency trace W encode()`() {
        // Given
        val selected = flag(
            variationType = VariationType.OBJECT.value,
            variationValue = "{\"z\":2,\"a\":1}",
            doLog = true,
            features = listOf(
                SplitFeature("z", "hook", listOf(SplitFeature.DESTINATION_HOOK)),
                SplitFeature(
                    "a",
                    true,
                    listOf(
                        SplitFeature.DESTINATION_HOOK,
                        SplitFeature.DESTINATION_EXPOSURE,
                        SplitFeature.DESTINATION_EVALUATION
                    )
                )
            )
        )
        val reachedNotPresent = flag(
            variationType = VariationType.STRING.value,
            variationValue = "not-selected",
            doLog = false
        )
        val dependencies = listOf(
            ResolvedDependencyEvaluation("decrypted-parent", selected, isPresentInAssignment = true),
            ResolvedDependencyEvaluation("diamond-left", reachedNotPresent, isPresentInAssignment = false),
            ResolvedDependencyEvaluation("diamond-shared", errorCode = "NATIVE_ONLY", errorMessage = "secret")
        )
        val inspected = mutableListOf<String>()

        // When
        val encoded = ExtendedEvaluationDetailsProducer.encode(
            dependencies = dependencies,
            evaluatedAtMs = 1_700_000_000_123L,
            observeFullEvaluationData = true
        ) { key, _ ->
            inspected += key
            true
        }
        val result = ExtendedEvaluationDetailsCodec.decode(encoded)

        // Then
        assertThat(inspected).containsExactly("decrypted-parent")
        val envelope = checkNotNull(result) { "Expected a valid envelope" }
        assertThat(envelope.evaluatedAtMs).isEqualTo(1_700_000_000_123L)
        assertThat(envelope.observeFullEvaluationData).isTrue()
        assertThat(envelope.parentEvaluations.map { it.flagKey })
            .containsExactly("decrypted-parent", "diamond-left", "diamond-shared")
        val first = envelope.parentEvaluations[0]
        assertThat(first.valueType).isEqualTo(EvaluationValueType.OBJECT)
        assertThat(first.value.toString()).isEqualTo("{\"a\":1,\"z\":2}")
        assertThat(first.variant).isEqualTo("variant")
        assertThat(first.allocationKey).isEqualTo("allocation")
        assertThat(first.targetingRuleKey).isEqualTo("rule")
        assertThat(first.serialId).isEqualByComparingTo(BigDecimal.valueOf(7))
        assertThat(first.doLog).isTrue()
        assertThat(first.isPresentInAssignment).isTrue()
        assertThat(first.exposureCacheHit).isTrue()
        assertThat(first.features?.values?.map { it.first }).containsExactly("a", "z")
        assertThat(first.features?.publicHook).containsExactly(0, 1)
        assertThat(first.features?.exposureEvent).containsExactly(0)
        assertThat(first.features?.evaluationEvent).containsExactly(0)
        val second = envelope.parentEvaluations[1]
        assertThat(second.valueType).isEqualTo(EvaluationValueType.STRING)
        assertThat(second.isPresentInAssignment).isFalse()
        assertThat(second.exposureCacheHit).isNull()
        val failed = envelope.parentEvaluations[2]
        assertThat(failed.value).isNull()
        assertThat(failed.valueType).isNull()
        assertThat(failed.variant).isNull()
        assertThat(failed.errorCode).isEqualTo(OpenFeatureErrorCode.GENERAL)
        assertThat(failed.sanitizedErrorMessage).isNull()
        assertThat(failed.doLog).isFalse()
        assertThat(failed.isPresentInAssignment).isFalse()
    }

    @Test
    fun `M preserve produced scalar types W encode()`() {
        // Given
        val dependencies = listOf(
            dependency("boolean", VariationType.BOOLEAN.value, "true"),
            dependency("string", VariationType.STRING.value, "value"),
            dependency("integer", VariationType.INTEGER.value, "4"),
            dependency("double", VariationType.NUMBER.value, "4.5")
        )

        // When
        val result = ExtendedEvaluationDetailsProducer.encode(dependencies, 0, false) { _, _ -> null }
            ?.let { ExtendedEvaluationDetailsCodec.decode(it) }

        // Then
        assertThat(result?.parentEvaluations?.map { it.valueType }).containsExactly(
            EvaluationValueType.BOOLEAN,
            EvaluationValueType.STRING,
            EvaluationValueType.INTEGER,
            EvaluationValueType.DOUBLE
        )
    }

    @Test
    fun `M omit envelope W encode() {empty invalid or excessive trace}`() {
        // Given
        val invalid = dependency("invalid", VariationType.OBJECT.value, "not-json")
        val excessive = List(65) { dependency("parent-$it", VariationType.BOOLEAN.value, "true") }

        // When
        val results = listOf(
            ExtendedEvaluationDetailsProducer.encode(emptyList(), 0, false) { _, _ -> null },
            ExtendedEvaluationDetailsProducer.encode(listOf(invalid), 0, false) { _, _ -> null },
            ExtendedEvaluationDetailsProducer.encode(excessive, 0, false) { _, _ -> null }
        )

        // Then
        assertThat(results).containsOnlyNulls()
    }

    private fun dependency(flagKey: String, variationType: String, variationValue: String) =
        ResolvedDependencyEvaluation(
            flagKey = flagKey,
            flag = flag(variationType, variationValue, doLog = false),
            isPresentInAssignment = false
        )

    private fun flag(
        variationType: String,
        variationValue: String,
        doLog: Boolean,
        features: List<SplitFeature> = emptyList()
    ) = PrecomputedFlag(
        variationType = variationType,
        variationValue = variationValue,
        doLog = doLog,
        allocationKey = "allocation",
        variationKey = "variant",
        extraLogging = JSONObject(mapOf("targetingRuleKey" to "rule")),
        reason = "TARGETING_MATCH",
        serialId = 7,
        features = features
    )
}
