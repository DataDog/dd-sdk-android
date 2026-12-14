/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.openfeature.internal

import com.datadog.android.flags.internal.model.DatadogEvaluationMetadata
import com.datadog.android.flags.internal.model.FlagValueType
import com.datadog.android.flags.internal.model.TelemetryDetailLevel
import com.datadog.android.flags.internal.model.TelemetryPolicy
import com.datadog.android.flags.model.ResolutionDetails
import com.datadog.android.flags.openfeature.internal.adapters.toProviderEvaluation
import com.datadog.tools.unit.forge.BaseConfigurator
import dev.openfeature.kotlin.sdk.EvaluationMetadata
import dev.openfeature.kotlin.sdk.FlagEvaluationDetails
import dev.openfeature.kotlin.sdk.Value
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import dev.openfeature.kotlin.sdk.exceptions.ErrorCode as OpenFeatureErrorCode

@ExtendWith(ForgeExtension::class)
@ForgeConfiguration(BaseConfigurator::class)
internal class DatadogEvaluationDetailsAdapterTest {

    @Test
    fun `M rehydrate scalar policy and routed feature metadata W toDatadogFlagEvaluationDetails()`() {
        // Given
        val metadata = EvaluationMetadata.builder()
            .putDouble(DatadogEvaluationMetadata.EVALUATION_TIMESTAMP, 123.0)
            .putString(DatadogEvaluationMetadata.EVALUATIONS_POLICY, "PSEUDONYMOUS")
            .putString(DatadogEvaluationMetadata.EXPOSURES_POLICY, "NONE")
            .putString(DatadogEvaluationMetadata.VALUE_TYPE, "boolean")
            .putBoolean(DatadogEvaluationMetadata.DO_LOG, true)
            .putString("allocationKey", "allocation")
            .build()
        val details = FlagEvaluationDetails(
            flagKey = "flag",
            value = true,
            variant = "variant",
            reason = "TARGETING_MATCH",
            metadata = metadata
        )

        // When
        val result = details.toDatadogFlagEvaluationDetails(fallbackTimestampMs = 999)

        // Then
        assertThat(result.evaluatedAtMs).isEqualTo(123)
        assertThat(result.valueType).isEqualTo(FlagValueType.BOOLEAN)
        assertThat(result.telemetryPolicy).isEqualTo(
            TelemetryPolicy(TelemetryDetailLevel.PSEUDONYMOUS, TelemetryDetailLevel.NONE)
        )
        assertThat(result.features).isNull()
        assertThat(result.doLog).isTrue()
        assertThat(result.isPresentInAssignment).isTrue()
    }

    @Test
    fun `M fail malformed policy closed and retain root W toDatadogFlagEvaluationDetails()`() {
        // Given
        val warnings = mutableListOf<String>()
        val metadata = EvaluationMetadata.builder()
            .putBoolean(DatadogEvaluationMetadata.EVALUATIONS_POLICY, true)
            .putString(DatadogEvaluationMetadata.EXPOSURES_POLICY, "future")
            .build()
        val details = FlagEvaluationDetails(flagKey = "flag", value = false, metadata = metadata)

        // When
        val result = details.toDatadogFlagEvaluationDetails(100, warnings::add)

        // Then
        assertThat(result.telemetryPolicy).isEqualTo(
            TelemetryPolicy(TelemetryDetailLevel.NONE, TelemetryDetailLevel.NONE)
        )
        assertThat(warnings).hasSize(2)
    }

    @Test
    fun `M normalize nested OpenFeature values W adapter`(forge: Forge) {
        // Given
        val fakeFlagKey = forge.anAlphabeticalString()
        val fakeString = forge.anAlphabeticalString()
        val fakeInteger = forge.anInt()
        val fakeDouble = forge.aDouble()
        val details = FlagEvaluationDetails(
            flagKey = fakeFlagKey,
            value = Value.Structure(
                mapOf(
                    "nested" to Value.List(
                        listOf(
                            Value.String(fakeString),
                            Value.Integer(fakeInteger),
                            Value.Double(fakeDouble),
                            Value.Boolean(true),
                            Value.Null
                        )
                    )
                )
            )
        )

        // When
        val result = details.toDatadogFlagEvaluationDetails(fallbackTimestampMs = 1)

        // Then
        assertThat(result.value).isEqualTo(
            mapOf("nested" to listOf(fakeString, fakeInteger, fakeDouble, true, null))
        )
    }

    @Test
    fun `M preserve exact numbers W native metadata crosses OpenFeature transport`(forge: Forge) {
        // Given
        val fakeFlagKey = forge.anAlphabeticalString()
        val preciseSerialId = Long.MAX_VALUE - 1
        val providerEvaluation = ResolutionDetails(
            value = true,
            flagMetadata = mapOf(
                DatadogEvaluationMetadata.SERIAL_ID to preciseSerialId,
                DatadogEvaluationMetadata.EVALUATION_TIMESTAMP to MAX_SAFE_INTEGER_DOUBLE
            )
        ).toProviderEvaluation()
        val details = FlagEvaluationDetails(
            flagKey = fakeFlagKey,
            value = providerEvaluation.value,
            variant = providerEvaluation.variant,
            reason = providerEvaluation.reason,
            errorCode = providerEvaluation.errorCode,
            errorMessage = providerEvaluation.errorMessage,
            metadata = providerEvaluation.metadata
        )

        // When
        val result = details.toDatadogFlagEvaluationDetails(fallbackTimestampMs = 1)

        // Then
        assertThat(providerEvaluation.metadata.getString(DatadogEvaluationMetadata.SERIAL_ID))
            .isEqualTo(preciseSerialId.toString())
        assertThat(result.serialId).isEqualTo(preciseSerialId)
        assertThat(result.evaluatedAtMs).isEqualTo(MAX_SAFE_INTEGER_LONG)
    }

    @Test
    fun `M preserve integral Float metadata W native metadata crosses OpenFeature transport`(forge: Forge) {
        // Given
        val fakeFlagKey = forge.anAlphabeticalString()
        val providerEvaluation = ResolutionDetails(
            value = true,
            flagMetadata = mapOf(
                DatadogEvaluationMetadata.SERIAL_ID to 42f,
                DatadogEvaluationMetadata.EVALUATION_TIMESTAMP to 0f
            )
        ).toProviderEvaluation()
        val details = FlagEvaluationDetails(
            flagKey = fakeFlagKey,
            value = providerEvaluation.value,
            metadata = providerEvaluation.metadata
        )

        // When
        val result = details.toDatadogFlagEvaluationDetails(fallbackTimestampMs = 99)

        // Then
        assertThat(result.serialId?.toLong()).isEqualTo(42L)
        assertThat(result.evaluatedAtMs).isZero()
    }

    @Test
    fun `M report object value type W failed evaluation has list default`(forge: Forge) {
        // Given
        val details = FlagEvaluationDetails<Value>(
            flagKey = forge.anAlphabeticalString(),
            value = Value.List(listOf(Value.String(forge.anAlphabeticalString()))),
            errorCode = OpenFeatureErrorCode.GENERAL
        )

        // When
        val result = details.toDatadogFlagEvaluationDetails(fallbackTimestampMs = forge.aPositiveLong())

        // Then
        assertThat(result.valueType).isEqualTo(FlagValueType.OBJECT)
    }

    @Test
    fun `M reject inexact floating serials W adapter`(forge: Forge) {
        // Given
        val fakeFlagKey = forge.anAlphabeticalString()
        val invalidSerialIds = listOf(
            42.5,
            9_007_199_254_740_992.0,
            Double.NaN,
            Double.POSITIVE_INFINITY
        )

        // When / Then
        invalidSerialIds.forEach { serialId ->
            val details = FlagEvaluationDetails(
                flagKey = fakeFlagKey,
                value = true,
                metadata = EvaluationMetadata.builder()
                    .putDouble(DatadogEvaluationMetadata.SERIAL_ID, serialId)
                    .build()
            )

            assertThat(details.toDatadogFlagEvaluationDetails(1).serialId).isNull()
        }
    }

    @Test
    fun `M preserve exact boundaries or fallback W adapt evaluation timestamp`(forge: Forge) {
        // Given
        val fakeFlagKey = forge.anAlphabeticalString()
        val fallbackTimestampMs = forge.aLong(min = 1, max = Int.MAX_VALUE.toLong())

        fun adapt(timestamp: Double): Long {
            val details = FlagEvaluationDetails(
                flagKey = fakeFlagKey,
                value = true,
                metadata = EvaluationMetadata.builder()
                    .putDouble(DatadogEvaluationMetadata.EVALUATION_TIMESTAMP, timestamp)
                    .build()
            )
            return details.toDatadogFlagEvaluationDetails(fallbackTimestampMs).evaluatedAtMs
        }

        // When / Then
        assertThat(adapt(0.0)).isZero()
        assertThat(adapt(MAX_SAFE_INTEGER_DOUBLE)).isEqualTo(MAX_SAFE_INTEGER_LONG)
        assertThat(adapt(-1.0)).isEqualTo(fallbackTimestampMs)
        assertThat(adapt(MAX_SAFE_INTEGER_DOUBLE + 1)).isEqualTo(fallbackTimestampMs)
        assertThat(adapt(12.5)).isEqualTo(fallbackTimestampMs)
        assertThat(adapt(Double.NaN)).isEqualTo(fallbackTimestampMs)
        assertThat(adapt(Double.POSITIVE_INFINITY)).isEqualTo(fallbackTimestampMs)
        assertThat(
            FlagEvaluationDetails(flagKey = fakeFlagKey, value = true)
                .toDatadogFlagEvaluationDetails(fallbackTimestampMs)
                .evaluatedAtMs
        ).isEqualTo(fallbackTimestampMs)
    }
}

private const val MAX_SAFE_INTEGER_LONG = 9_007_199_254_740_991L
private const val MAX_SAFE_INTEGER_DOUBLE = 9_007_199_254_740_991.0
