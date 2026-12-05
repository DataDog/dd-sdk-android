/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.model

import com.datadog.android.flags.model.ResolutionDetails
import com.datadog.tools.unit.forge.BaseConfigurator
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

@ExtendWith(ForgeExtension::class)
@ForgeConfiguration(BaseConfigurator::class)
internal class TelemetryPolicyTest {

    @Test
    fun `M distinguish cache hit miss and absent W normalize native details`() {
        fun normalize(cacheHit: Boolean?) = ResolutionDetails(
            value = true,
            flagMetadata = cacheHit?.let { mapOf(DatadogEvaluationMetadata.EXPOSURE_CACHE_HIT to it) }.orEmpty()
        ).toDatadogFlagEvaluationDetails("flag", 123)

        assertThat(normalize(false).exposureCacheHit).isFalse()
        assertThat(normalize(true).exposureCacheHit).isTrue()
        assertThat(normalize(null).exposureCacheHit).isNull()
    }

    @Test
    fun `M preserve supported numeric forms W normalize serial id`(forge: Forge) {
        // Given
        val preciseLong = Long.MAX_VALUE - 1
        val fakeFlagKey = forge.anAlphabeticalString()

        fun normalize(serialId: Any) = ResolutionDetails(
            value = true,
            flagMetadata = mapOf(DatadogEvaluationMetadata.SERIAL_ID to serialId)
        ).toDatadogFlagEvaluationDetails(fakeFlagKey, 123).serialId

        // When / Then
        assertThat(normalize(preciseLong)).isEqualTo(preciseLong)
        assertThat(normalize(preciseLong.toString())).isEqualTo(preciseLong)
        assertThat(normalize(42.0)).isEqualTo(42.0)
        assertThat(normalize(42.5)).isNull()
        assertThat(normalize(9_007_199_254_740_992.0)).isNull()
        assertThat(normalize(Double.NaN)).isNull()
        assertThat(normalize(Double.POSITIVE_INFINITY)).isNull()
    }

    @Test
    fun `M preserve exact boundaries or fallback W normalize evaluation timestamp`(forge: Forge) {
        // Given
        val fakeFlagKey = forge.anAlphabeticalString()
        val fallbackTimestampMs = forge.aLong(min = 1, max = Int.MAX_VALUE.toLong())

        fun normalize(timestamp: Any?) = ResolutionDetails(
            value = true,
            flagMetadata = timestamp?.let {
                mapOf(DatadogEvaluationMetadata.EVALUATION_TIMESTAMP to it)
            }.orEmpty()
        ).toDatadogFlagEvaluationDetails(fakeFlagKey, fallbackTimestampMs).evaluatedAtMs

        // When / Then
        assertThat(normalize(0L)).isZero()
        assertThat(normalize(MAX_SAFE_INTEGER_LONG)).isEqualTo(MAX_SAFE_INTEGER_LONG)
        assertThat(normalize(-1L)).isEqualTo(fallbackTimestampMs)
        assertThat(normalize(MAX_SAFE_INTEGER_LONG + 1)).isEqualTo(fallbackTimestampMs)
        assertThat(normalize(12.5)).isEqualTo(fallbackTimestampMs)
        assertThat(normalize(Double.NaN)).isEqualTo(fallbackTimestampMs)
        assertThat(normalize(Double.POSITIVE_INFINITY)).isEqualTo(fallbackTimestampMs)
        assertThat(normalize(null)).isEqualTo(fallbackTimestampMs)
    }

    @Test
    fun `M extract supported public hook features W normalize native details`(forge: Forge) {
        // Given
        val fakeFlagKey = forge.anAlphabeticalString()
        val details = ResolutionDetails(
            value = true,
            flagMetadata = mapOf(
                "__dd_feature.string" to "value",
                "__dd_feature.boolean" to true,
                "__dd_feature.number" to 42,
                "__dd_feature.invalid" to Double.NaN,
                "unrelated" to "ignored"
            )
        )

        // When
        val normalized = details.toDatadogFlagEvaluationDetails(fakeFlagKey, 123)

        // Then
        assertThat(normalized.features?.publicHook).containsExactlyEntriesOf(
            mapOf("string" to "value", "boolean" to true, "number" to 42)
        )
    }

    @Test
    fun `M omit empty feature maps W normalize native details`(forge: Forge) {
        // Given
        val fakeFlagKey = forge.anAlphabeticalString()
        val details = ResolutionDetails(
            value = true,
            flagMetadata = mapOf("__dd_feature.invalid" to Double.POSITIVE_INFINITY)
        )

        // When / Then
        assertThat(details.toDatadogFlagEvaluationDetails(fakeFlagKey, 123).features).isNull()
    }

    @Test
    fun `M preserve explicit or inferred value type W normalize native details`(forge: Forge) {
        // Given
        val fakeFlagKey = forge.anAlphabeticalString()

        fun normalize(value: Any, variationType: String? = null) = ResolutionDetails(
            value = value,
            flagMetadata = variationType?.let { mapOf(VALUE_TYPE_METADATA_KEY to it) }.orEmpty()
        ).toDatadogFlagEvaluationDetails(fakeFlagKey, 123).valueType

        // When / Then
        assertThat(normalize(false, "boolean")).isEqualTo(FlagValueType.BOOLEAN)
        assertThat(normalize(false, "string")).isEqualTo(FlagValueType.STRING)
        assertThat(normalize(false, "integer")).isEqualTo(FlagValueType.INTEGER)
        assertThat(normalize(false, "double")).isEqualTo(FlagValueType.DOUBLE)
        assertThat(normalize(false, "json")).isEqualTo(FlagValueType.OBJECT)
        assertThat(normalize(true)).isEqualTo(FlagValueType.BOOLEAN)
        assertThat(normalize("value")).isEqualTo(FlagValueType.STRING)
        assertThat(normalize(42)).isEqualTo(FlagValueType.INTEGER)
        assertThat(normalize(42.5)).isEqualTo(FlagValueType.DOUBLE)
        assertThat(normalize(mapOf("key" to "value"))).isEqualTo(FlagValueType.OBJECT)
    }

    @Test
    fun `M resolve categories independently W resolve()`() {
        assertThat(
            TelemetryPolicyResolver.resolve(
                observeFullEvaluationData = true,
                evaluationTelemetryOptedOut = true,
                trackEvaluations = true,
                trackExposures = false
            )
        ).isEqualTo(
            TelemetryPolicy(
                evaluations = TelemetryDetailLevel.ANONYMOUS,
                exposures = TelemetryDetailLevel.NONE
            )
        )
    }

    @Test
    fun `M prefer client category controls W resolve()`() {
        assertThat(
            TelemetryPolicyResolver.resolve(
                observeFullEvaluationData = true,
                evaluationTelemetryOptedOut = false,
                trackEvaluations = false,
                trackExposures = false
            )
        ).isEqualTo(TelemetryPolicy(TelemetryDetailLevel.NONE, TelemetryDetailLevel.NONE))
    }

    @Test
    fun `M write only non-full categories W writeTo()`() {
        val metadata = mutableMapOf<String, Any>()

        TelemetryPolicyMetadata.writeTo(
            metadata,
            TelemetryPolicy(TelemetryDetailLevel.PSEUDONYMOUS, TelemetryDetailLevel.FULL)
        )

        assertThat(metadata).containsExactlyEntriesOf(
            mapOf(EVALUATIONS_POLICY_METADATA_KEY to TelemetryDetailLevel.PSEUDONYMOUS.name)
        )
    }

    @Test
    fun `M use legacy evaluation fallback and full exposure fallback W fields absent()`() {
        assertThat(TelemetryPolicyMetadata.readFrom(emptyMap())).isEqualTo(
            TelemetryPolicy(TelemetryDetailLevel.PSEUDONYMOUS, TelemetryDetailLevel.FULL)
        )
        assertThat(
            TelemetryPolicyMetadata.readFrom(mapOf(OBSERVE_FULL_EVALUATION_DATA_METADATA_KEY to true))
        ).isEqualTo(TelemetryPolicy(TelemetryDetailLevel.FULL, TelemetryDetailLevel.FULL))
    }

    @Test
    fun `M fail malformed categories closed independently W readFrom()`() {
        val warnings = mutableListOf<String>()

        val policy = TelemetryPolicyMetadata.readFrom(
            mapOf(
                EVALUATIONS_POLICY_METADATA_KEY to 1,
                EXPOSURES_POLICY_METADATA_KEY to "future",
                OBSERVE_FULL_EVALUATION_DATA_METADATA_KEY to true
            ),
            warnings::add
        )

        assertThat(policy).isEqualTo(TelemetryPolicy(TelemetryDetailLevel.NONE, TelemetryDetailLevel.NONE))
        assertThat(warnings).hasSize(2)
    }
}

private const val MAX_SAFE_INTEGER_LONG = 9_007_199_254_740_991L
