/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.model

import com.datadog.android.flags.model.ErrorCode
import com.datadog.android.flags.utils.forge.ForgeConfigurator
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.json.JSONObject
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

@ExtendWith(ForgeExtension::class)
@ForgeConfiguration(ForgeConfigurator::class)
internal class DependentEvaluationDetailsProducerTest {

    @Test
    fun `M skip parent projection W both telemetry channels disabled`(forge: Forge) {
        // Given

        // When
        val produced = DependentEvaluationDetailsProducer.produce(
            dependencies = listOf(
                ResolvedDependencyEvaluation(
                    forge.anAlphabeticalString(),
                    flag(forge, "not-json", VariationType.OBJECT.value),
                    isPresentInAssignment = true
                )
            ),
            evaluatedAtMs = forge.aPositiveLong(),
            telemetryPolicy = TelemetryPolicy(
                TelemetryDetailLevel.NONE,
                TelemetryDetailLevel.NONE
            )
        ) { _, _ -> error("cache verdict must not be read when telemetry is disabled") }

        // Then
        assertThat(produced.details).isEmpty()
        assertThat(produced.encode()).isNull()
    }

    @Test
    fun `M produce compact wire and runtime details W actual resolved parents`(forge: Forge) {
        // Given
        val parentKey = forge.anAlphabeticalString()
        val hookKey = forge.anAlphabeticalString()
        val hookValue = forge.anAlphabeticalString()
        val bothKey = forge.anAlphabeticalString()
        val parent = flag(
            forge = forge,
            value = "true",
            type = VariationType.BOOLEAN.value,
            features = listOf(
                SplitFeature(hookKey, hookValue, listOf(SplitFeatureDestinations.DESTINATION_HOOK)),
                SplitFeature(
                    bothKey,
                    2.0,
                    listOf(
                        SplitFeatureDestinations.DESTINATION_EXPOSURE,
                        SplitFeatureDestinations.DESTINATION_EVALUATION
                    )
                )
            )
        )

        // When
        val produced = DependentEvaluationDetailsProducer.produce(
            dependencies = listOf(
                ResolvedDependencyEvaluation(parentKey, parent, isPresentInAssignment = true)
            ),
            evaluatedAtMs = 1234L,
            telemetryPolicy = TelemetryPolicy()
        ) { key, value ->
            assertThat(key).isEqualTo(parentKey)
            assertThat(value).isSameAs(parent)
            false
        }

        // Then
        val encoded = checkNotNull(produced.encode())
        assertThat(encoded).doesNotContain("parentEvaluations", "flagKey", "publicHook")
        val json = JSONObject(encoded)
        val wireParent = json.getJSONArray("p").getJSONObject(0)
        assertThat(json.getInt("v")).isEqualTo(1)
        assertThat(wireParent.getString("k")).isEqualTo(parentKey)
        assertThat(wireParent.getBoolean("v")).isTrue()
        assertThat(wireParent.getLong("s")).isEqualTo(9_007_199_254_740_993L)
        assertThat(wireParent.getBoolean("c")).isFalse()
        val features = wireParent.getJSONObject("f")
        assertThat(features.getJSONArray("v").getJSONObject(0).getString("k")).isEqualTo(hookKey)
        assertThat(features.getJSONArray("v").getJSONObject(1).getString("k")).isEqualTo(bothKey)
        assertThat(features.getJSONArray("h").getInt(0)).isZero()
        assertThat(features.getJSONArray("x").getInt(0)).isEqualTo(1)
        assertThat(features.getJSONArray("e").getInt(0)).isEqualTo(1)

        val runtime = produced.details.single()
        assertThat(runtime.flagKey).isEqualTo(parentKey)
        assertThat(runtime.evaluatedAtMs).isEqualTo(1234L)
        assertThat(runtime.serialId).isEqualTo(9_007_199_254_740_993L)
        assertThat(runtime.exposureCacheHit).isFalse()
        assertThat(runtime.features?.publicHook).containsExactlyEntriesOf(mapOf(hookKey to hookValue))
        assertThat(runtime.features?.exposureEvent).containsExactlyEntriesOf(mapOf(bothKey to 2.0))
        assertThat(runtime.features?.evaluationEvent).containsExactlyEntriesOf(mapOf(bothKey to 2.0))
    }

    @Test
    fun `M preserve valid siblings W one parent value cannot be projected`(forge: Forge) {
        // Given
        val invalidKey = forge.anAlphabeticalString()
        val validKey = forge.anAlphabeticalString()

        // When
        val produced = DependentEvaluationDetailsProducer.produce(
            dependencies = listOf(
                ResolvedDependencyEvaluation(invalidKey, flag(forge, "NaN", VariationType.NUMBER.value)),
                ResolvedDependencyEvaluation(validKey, flag(forge, "7", VariationType.INTEGER.value))
            ),
            evaluatedAtMs = 1L,
            telemetryPolicy = TelemetryPolicy()
        ) { _, _ -> null }

        // Then
        assertThat(produced.details.map { it.flagKey }).containsExactly(validKey)
        assertThat(JSONObject(checkNotNull(produced.encode())).getJSONArray("p").length()).isEqualTo(1)
    }

    @Test
    fun `M reuse native lossless conversion W integer parent has decimal representation`(forge: Forge) {
        // Given

        // When
        val produced = DependentEvaluationDetailsProducer.produce(
            dependencies = listOf(
                ResolvedDependencyEvaluation(
                    forge.anAlphabeticalString(),
                    flag(forge, "5.0", VariationType.INTEGER.value),
                    isPresentInAssignment = true
                )
            ),
            evaluatedAtMs = 1L,
            telemetryPolicy = TelemetryPolicy()
        ) { _, _ -> false }

        // Then
        val parent = produced.details.single()
        assertThat(parent.value).isEqualTo(5)
        assertThat(parent.valueType).isEqualTo(FlagValueType.INTEGER)
        assertThat(JSONObject(checkNotNull(produced.encode())).getJSONArray("p").getJSONObject(0).getInt("v"))
            .isEqualTo(5)
    }

    @Test
    fun `M reuse native normalized conversion W boolean parent is uppercase`(forge: Forge) {
        // Given

        // When
        val produced = DependentEvaluationDetailsProducer.produce(
            dependencies = listOf(
                ResolvedDependencyEvaluation(
                    forge.anAlphabeticalString(),
                    flag(forge, "TRUE", VariationType.BOOLEAN.value),
                    isPresentInAssignment = true
                )
            ),
            evaluatedAtMs = forge.aLong(min = 0),
            telemetryPolicy = TelemetryPolicy()
        ) { _, _ -> false }

        // Then
        assertThat(produced.details.single().value).isEqualTo(true)
        assertThat(produced.details.single().valueType).isEqualTo(FlagValueType.BOOLEAN)
    }

    @Test
    fun `M preserve native parents and omit wire W more than 64 parents`(forge: Forge) {
        // Given

        // When
        val produced = DependentEvaluationDetailsProducer.produce(
            dependencies = (0..64).map { index ->
                ResolvedDependencyEvaluation(
                    flagKey = "${forge.anAlphabeticalString()}-$index",
                    flag = flag(forge, "true", VariationType.BOOLEAN.value),
                    isPresentInAssignment = true
                )
            },
            evaluatedAtMs = forge.aLong(min = 0),
            telemetryPolicy = TelemetryPolicy()
        ) { _, _ -> false }

        // Then
        assertThat(produced.details).hasSize(65)
        assertThat(produced.encode()).isNull()
    }

    @Test
    fun `M skip OpenFeature projection W more than 64 parents include an unprojectable parent`(forge: Forge) {
        // Given
        val dependencies = (0..64).map { index ->
            ResolvedDependencyEvaluation(
                flagKey = "${forge.anAlphabeticalString()}-$index",
                flag = flag(
                    forge,
                    if (index == 64) "not-json" else "true",
                    if (index == 64) VariationType.OBJECT.value else VariationType.BOOLEAN.value
                ),
                isPresentInAssignment = true
            )
        }

        // When
        val produced = DependentEvaluationDetailsProducer.produceForOpenFeature(
            dependencies = dependencies,
            evaluatedAtMs = forge.aLong(min = 0),
            telemetryPolicy = TelemetryPolicy()
        ) { _, _ -> error("cache verdict must not be read for an oversized OpenFeature trace") }

        // Then
        assertThat(produced.details).isEmpty()
        assertThat(produced.encode()).isNull()
    }

    @Test
    fun `M preserve native parent details W wire exceeds byte limit`(forge: Forge) {
        // Given

        // When
        val produced = DependentEvaluationDetailsProducer.produce(
            dependencies = listOf(
                ResolvedDependencyEvaluation(
                    flagKey = forge.anAlphabeticalString(),
                    flag = flag(forge, "x".repeat(64 * 1024), VariationType.STRING.value),
                    isPresentInAssignment = true
                )
            ),
            evaluatedAtMs = forge.aLong(min = 0),
            telemetryPolicy = TelemetryPolicy()
        ) { _, _ -> false }

        // Then
        assertThat(produced.details).hasSize(1)
        assertThat(produced.encode()).isNull()
    }

    @Test
    fun `M produce sanitized error parent W resolved dependency failed`(forge: Forge) {
        // Given

        // When
        val produced = DependentEvaluationDetailsProducer.produce(
            dependencies = listOf(
                ResolvedDependencyEvaluation(
                    flagKey = forge.anAlphabeticalString(),
                    errorCode = "NOT_A_NATIVE_CODE",
                    errorMessage = "safe producer message",
                    isPresentInAssignment = false
                )
            ),
            evaluatedAtMs = 9L,
            telemetryPolicy = TelemetryPolicy()
        ) { _, _ -> error("cache lookup must not run for errors") }

        // Then
        val parent = produced.details.single()
        assertThat(parent.errorCode).isEqualTo(ErrorCode.GENERAL)
        assertThat(parent.errorMessage).isNull()
        assertThat(parent.doLog).isFalse()
        assertThat(parent.isPresentInAssignment).isFalse()
        assertThat(parent.exposureCacheHit).isNull()
    }

    private fun flag(
        forge: Forge,
        value: String,
        type: String,
        features: List<SplitFeature> = emptyList()
    ) = forge.getForgery<PrecomputedFlag>().copy(
        variationType = type,
        variationValue = value,
        doLog = true,
        allocationKey = forge.anAlphabeticalString(),
        variationKey = forge.anAlphabeticalString(),
        serialId = 9_007_199_254_740_993L,
        features = features
    )
}
