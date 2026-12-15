/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.openfeature.internal.adapters

import com.datadog.android.flags.model.ErrorCode
import com.datadog.android.flags.model.ResolutionDetails
import com.datadog.android.flags.model.ResolutionReason
import com.datadog.tools.unit.forge.BaseConfigurator
import dev.openfeature.kotlin.sdk.ImmutableContext
import dev.openfeature.kotlin.sdk.Value
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.BoolForgery
import fr.xgouchet.elmyr.annotation.DoubleForgery
import fr.xgouchet.elmyr.annotation.IntForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import dev.openfeature.kotlin.sdk.exceptions.ErrorCode as OpenFeatureErrorCode

@ExtendWith(ForgeExtension::class)
@ForgeConfiguration(BaseConfigurator::class)
internal class ConvertersTest {

    @Test
    fun `M preserve string assignment token for native extraction W toDatadogEvaluationContext()`() {
        // Given
        val token = "header.payload.signature"
        val context = ImmutableContext("subject", mapOf("dd_assignment_token" to Value.String(token)))

        // When
        val converted = context.toDatadogEvaluationContext()

        // Then
        assertThat(converted.attributes).isEqualTo(mapOf("dd_assignment_token" to token))
    }

    @Test
    fun `M omit null assignment token W toDatadogEvaluationContext()`() {
        // Given
        val context = ImmutableContext("subject", mapOf("dd_assignment_token" to Value.Null))

        // When
        val converted = context.toDatadogEvaluationContext()

        // Then
        assertThat(converted.attributes).doesNotContainKey("dd_assignment_token")
    }

    @Test
    fun `M preserve invalid typed assignment token for native rejection W toDatadogEvaluationContext()`() {
        // Given
        val context = ImmutableContext("subject", mapOf("dd_assignment_token" to Value.Boolean(true)))

        // When
        val converted = context.toDatadogEvaluationContext()

        // Then
        assertThat(converted.attributes["dd_assignment_token"]).isEqualTo("\u0000")
    }

    @Test
    fun `M return only HOOK features W hookFeatures()`(
        @StringForgery fakeAllocationKey: String,
        @StringForgery fakeFeatureValue: String,
        @DoubleForgery fakeRatio: Double,
        @StringForgery fakeInternalValue: String
    ) {
        // Given
        val details = ResolutionDetails(
            value = true,
            flagMetadata = mapOf(
                "allocationKey" to fakeAllocationKey,
                "__dd_feature.holdout.key" to fakeFeatureValue,
                "__dd_feature.ratio" to fakeRatio,
                "__dd_internal.exposure" to fakeInternalValue,
                "__dd_observe_full_evaluation_data" to true
            )
        )

        // When
        val features = details.hookFeatures()

        // Then
        assertThat(features).isEqualTo(mapOf("holdout.key" to fakeFeatureValue, "ratio" to fakeRatio))
    }

    @Test
    fun `M return no features W hookFeatures() {no HOOK features}`(@StringForgery fakeAllocationKey: String) {
        // When
        val features = ResolutionDetails(value = true, flagMetadata = mapOf("allocationKey" to fakeAllocationKey))
            .hookFeatures()

        // Then
        assertThat(features).isEmpty()
    }

    @Test
    fun `M keep feature value types W toProviderEvaluation() {feature metadata}`(
        @StringForgery fakeText: String,
        @DoubleForgery fakeNumber: Double,
        @BoolForgery fakeFlag: Boolean,
        @IntForgery fakeCount: Int
    ) {
        // Given
        val details = ResolutionDetails(
            value = true,
            flagMetadata = mapOf(
                "__dd_feature.text" to fakeText,
                "__dd_feature.number" to fakeNumber,
                "__dd_feature.flag" to fakeFlag,
                "count" to fakeCount
            )
        )

        // When
        val metadata = details.toProviderEvaluation().metadata

        // Then
        assertThat(metadata.getString("__dd_feature.text")).isEqualTo(fakeText)
        assertThat(metadata.getDouble("__dd_feature.number")).isEqualTo(fakeNumber)
        assertThat(metadata.getBoolean("__dd_feature.flag")).isEqualTo(fakeFlag)
        assertThat(metadata.getInt("count")).isEqualTo(fakeCount)
    }

    @Test
    fun `M preserve invalid typed opt out W toDatadogEvaluationContext()`() {
        // Given
        val key = "dd_experimentation_opt_out_at"
        val values =
            listOf(Value.Boolean(true), Value.Integer(1), Value.Double(1.0), Value.Null, Value.Structure(emptyMap()))

        // When
        val converted = values.map {
            ImmutableContext(
                "subject",
                mapOf(key to it)
            ).toDatadogEvaluationContext(experimentationOptOutEnabled = true)
        }

        // Then
        assertThat(converted.map { it.attributes[key] }).containsOnly("")
    }

    @Test
    fun `M preserve timestamp W toDatadogEvaluationContext()`() {
        // Given
        val key = "dd_experimentation_opt_out_at"
        val timestamp = "2026-10-21T10:00:00Z"
        val context = ImmutableContext("subject", mapOf(key to Value.String(timestamp)))

        // When
        val converted = context.toDatadogEvaluationContext(experimentationOptOutEnabled = true)

        // Then
        assertThat(converted.attributes).containsEntry(key, timestamp)
    }

    @Test
    fun `M retain telemetry attribute W toDatadogEvaluationContext()`(
        @StringForgery(regex = "[a-zA-Z]+") fakeKey: String,
        @StringForgery fakeValue: String,
        @StringForgery fakeTargetingKey: String
    ) {
        // Given
        val fakeControl = "dd_evaluation_telemetry_opt_out"
        val fakeContext = ImmutableContext(
            fakeTargetingKey,
            mapOf(fakeControl to Value.Boolean(true), fakeKey to Value.String(fakeValue))
        )

        // When
        val result = fakeContext.toDatadogEvaluationContext()

        // Then
        assertThat(result.attributes).containsOnlyKeys(fakeKey, fakeControl)
            .containsEntry(fakeKey, fakeValue).containsEntry(fakeControl, "true")
    }

    // region toProviderEvaluation

    @Test
    fun `M convert resolution W toProviderEvaluation() {successful boolean resolution}`(
        @BoolForgery fakeValue: Boolean,
        @StringForgery fakeVariant: String
    ) {
        // Given
        val resolution = ResolutionDetails(
            value = fakeValue,
            variant = fakeVariant,
            reason = ResolutionReason.TARGETING_MATCH
        )

        // When
        val result = resolution.toProviderEvaluation()

        // Then
        assertThat(result.value).isEqualTo(fakeValue)
        assertThat(result.variant).isEqualTo(fakeVariant)
        assertThat(result.reason).isEqualTo("TARGETING_MATCH")
        assertThat(result.errorCode).isNull()
        assertThat(result.errorMessage).isNull()
    }

    @Test
    fun `M convert resolution W toProviderEvaluation() {string resolution}`(
        @StringForgery value: String,
        @StringForgery variant: String
    ) {
        // Given
        val resolution = ResolutionDetails(
            value = value,
            variant = variant,
            reason = ResolutionReason.DEFAULT
        )

        // When
        val result = resolution.toProviderEvaluation()

        // Then
        assertThat(result.value).isEqualTo(value)
        assertThat(result.variant).isEqualTo(variant)
        assertThat(result.reason).isEqualTo("DEFAULT")
    }

    @Test
    fun `M convert resolution W toProviderEvaluation() {integer resolution}`(forge: Forge) {
        // Given
        val value = forge.anInt()
        val resolution = ResolutionDetails(
            value = value,
            reason = ResolutionReason.RULE_MATCH
        )

        // When
        val result = resolution.toProviderEvaluation()

        // Then
        assertThat(result.value).isEqualTo(value)
        assertThat(result.variant).isNull()
        assertThat(result.reason).isEqualTo("RULE_MATCH")
    }

    @Test
    fun `M convert STATIC reason W toProviderEvaluation() {resolution with STATIC reason}`(
        @StringForgery variant: String,
        forge: Forge
    ) {
        // Given
        val value = forge.aBool()
        val resolution = ResolutionDetails(
            value = value,
            variant = variant,
            reason = ResolutionReason.STATIC
        )

        // When
        val result = resolution.toProviderEvaluation()

        // Then
        assertThat(result.value).isEqualTo(value)
        assertThat(result.variant).isEqualTo(variant)
        assertThat(result.reason).isEqualTo("STATIC")
        assertThat(result.errorCode).isNull()
        assertThat(result.errorMessage).isNull()
    }

    @Test
    fun `M convert SPLIT reason W toProviderEvaluation() {resolution with SPLIT reason}`(
        @StringForgery variant: String,
        forge: Forge
    ) {
        // Given
        val value = forge.aBool()
        val resolution = ResolutionDetails(
            value = value,
            variant = variant,
            reason = ResolutionReason.SPLIT
        )

        // When
        val result = resolution.toProviderEvaluation()

        // Then
        assertThat(result.value).isEqualTo(value)
        assertThat(result.variant).isEqualTo(variant)
        assertThat(result.reason).isEqualTo("SPLIT")
        assertThat(result.errorCode).isNull()
        assertThat(result.errorMessage).isNull()
    }

    @Test
    fun `M convert CACHED reason W toProviderEvaluation() {resolution with CACHED reason}`(
        @StringForgery variant: String,
        forge: Forge
    ) {
        // Given
        val value = forge.aBool()
        val resolution = ResolutionDetails(
            value = value,
            variant = variant,
            reason = ResolutionReason.CACHED
        )

        // When
        val result = resolution.toProviderEvaluation()

        // Then
        assertThat(result.value).isEqualTo(value)
        assertThat(result.variant).isEqualTo(variant)
        assertThat(result.reason).isEqualTo("CACHED")
        assertThat(result.errorCode).isNull()
        assertThat(result.errorMessage).isNull()
    }

    @Test
    fun `M convert error resolution W toProviderEvaluation() {with error code}`(@StringForgery errorMessage: String) {
        // Given
        val resolution = ResolutionDetails(
            value = false,
            errorCode = ErrorCode.FLAG_NOT_FOUND,
            errorMessage = errorMessage,
            reason = ResolutionReason.ERROR
        )

        // When
        val result = resolution.toProviderEvaluation()

        // Then
        assertThat(result.value).isFalse()
        assertThat(result.errorCode).isEqualTo(OpenFeatureErrorCode.FLAG_NOT_FOUND)
        assertThat(result.errorMessage).isEqualTo(errorMessage)
        assertThat(result.reason).isEqualTo("ERROR")
    }

    @Test
    fun `M surface allocationKey in metadata W toProviderEvaluation() {flagMetadata contains allocationKey}`(
        @BoolForgery fakeValue: Boolean,
        @StringForgery fakeAllocationKey: String
    ) {
        // Given
        val resolution = ResolutionDetails(
            value = fakeValue,
            reason = ResolutionReason.TARGETING_MATCH,
            flagMetadata = mapOf("allocationKey" to fakeAllocationKey)
        )

        // When
        val result = resolution.toProviderEvaluation()

        // Then
        assertThat(result.metadata.getString("allocationKey")).isEqualTo(fakeAllocationKey)
    }

    @Test
    fun `M serialize Long to string W toProviderEvaluation() {flagMetadata contains Long value}`(
        @BoolForgery fakeValue: Boolean
    ) {
        // Given — Builder has no putLong (only putInt/putDouble/putString/putBoolean);
        // Long values fall through to the else branch and are stored as their toString() representation.
        val resolution = ResolutionDetails(
            value = fakeValue,
            reason = ResolutionReason.TARGETING_MATCH,
            flagMetadata = mapOf("count" to 42L)
        )

        // When
        val result = resolution.toProviderEvaluation()

        // Then — Long stored as string via putString fallback
        assertThat(result.metadata.getString("count")).isEqualTo("42")
    }

    @Test
    fun `M preserve Float as numeric metadata W toProviderEvaluation()`() {
        // When
        val result = ResolutionDetails(
            value = true,
            flagMetadata = mapOf("serial" to 42f, "timestamp" to 0f)
        ).toProviderEvaluation()

        // Then
        assertThat(result.metadata.getDouble("serial")).isEqualTo(42.0)
        assertThat(result.metadata.getDouble("timestamp")).isZero()
    }

    // endregion

    // region toDatadogEvaluationContext

    @Test
    fun `M extract raw string W toDatadogEvaluationContext() {Value_String attribute}`(forge: Forge) {
        // Given
        val fakeKey = forge.anAlphabeticalString()
        val fakeVersion = forge.aStringMatching("[0-9]+\\.[0-9]+\\.[0-9]+")
        val fakeTargetingKey = forge.anAlphabeticalString()
        val context = ImmutableContext(
            targetingKey = fakeTargetingKey,
            attributes = mapOf(fakeKey to Value.String(fakeVersion))
        )

        // When
        val result = context.toDatadogEvaluationContext()

        // Then - must be raw semver string, not "String(string=<version>)"
        assertThat(result.attributes[fakeKey]).isEqualTo(fakeVersion)
    }

    @Test
    fun `M extract raw boolean W toDatadogEvaluationContext() {Value_Boolean attribute}`(forge: Forge) {
        // Given
        val fakeKey = forge.anAlphabeticalString()
        val fakeBool = forge.aBool()
        val fakeTargetingKey = forge.anAlphabeticalString()
        val context = ImmutableContext(
            targetingKey = fakeTargetingKey,
            attributes = mapOf(fakeKey to Value.Boolean(fakeBool))
        )

        // When
        val result = context.toDatadogEvaluationContext()

        // Then - must be "true"/"false", not "Boolean(boolean=<value>)"
        assertThat(result.attributes[fakeKey]).isEqualTo(fakeBool.toString())
    }

    @Test
    fun `M extract raw integer W toDatadogEvaluationContext() {Value_Integer attribute}`(forge: Forge) {
        // Given
        val fakeKey = forge.anAlphabeticalString()
        val fakeInt = forge.anInt()
        val fakeTargetingKey = forge.anAlphabeticalString()
        val context = ImmutableContext(
            targetingKey = fakeTargetingKey,
            attributes = mapOf(fakeKey to Value.Integer(fakeInt))
        )

        // When
        val result = context.toDatadogEvaluationContext()

        // Then - must be raw integer string, not "Integer(integer=<value>)"
        assertThat(result.attributes[fakeKey]).isEqualTo(fakeInt.toString())
    }

    @Test
    fun `M extract raw double W toDatadogEvaluationContext() {Value_Double attribute}`(forge: Forge) {
        // Given
        val fakeKey = forge.anAlphabeticalString()
        val fakeDouble = forge.aDouble()
        val fakeTargetingKey = forge.anAlphabeticalString()
        val context = ImmutableContext(
            targetingKey = fakeTargetingKey,
            attributes = mapOf(fakeKey to Value.Double(fakeDouble))
        )

        // When
        val result = context.toDatadogEvaluationContext()

        // Then - must be raw double string, not "Double(double=<value>)"
        assertThat(result.attributes[fakeKey]).isEqualTo(fakeDouble.toString())
    }

    @Test
    fun `M produce same shape as native EvaluationContext W toDatadogEvaluationContext() {output matches raw strings}`(
        forge: Forge
    ) {
        // Given
        val fakeTargetingKey = forge.anAlphabeticalString()
        val fakeVersion = forge.aStringMatching("[0-9]+\\.[0-9]+\\.[0-9]+")
        val fakeTimestamp = forge.aLong(min = 0).toString()
        val context = ImmutableContext(
            targetingKey = fakeTargetingKey,
            attributes = mapOf(
                "ld_application.versionName" to Value.String(fakeVersion),
                "dogfooding.refreshTimestamp" to Value.String(fakeTimestamp)
            )
        )

        // When
        val result = context.toDatadogEvaluationContext()

        // Then - output must equal what the caller would write using the native SDK directly:
        //   EvaluationContext(targetingKey = ..., attributes = mapOf("ld_application.versionName" to fakeVersion, ...))
        assertThat(result.attributes).isEqualTo(
            mapOf(
                "ld_application.versionName" to fakeVersion,
                "dogfooding.refreshTimestamp" to fakeTimestamp
            )
        )
    }

    @Test
    fun `M preserve targeting key W toDatadogEvaluationContext() {targeting key set}`(forge: Forge) {
        // Given
        val fakeTargetingKey = forge.anAlphabeticalString()
        val fakeVersion = forge.aStringMatching("[0-9]+\\.[0-9]+\\.[0-9]+")
        val context = ImmutableContext(
            targetingKey = fakeTargetingKey,
            attributes = mapOf("version" to Value.String(fakeVersion))
        )

        // When
        val result = context.toDatadogEvaluationContext()

        // Then
        assertThat(result.targetingKey).isEqualTo(fakeTargetingKey)
    }

    // endregion

    // region toOpenFeatureErrorCode

    @ParameterizedTest
    @MethodSource("errorCodeMappings")
    fun `M map error codes W toOpenFeatureErrorCode() {all error codes}`(
        datadogErrorCode: ErrorCode,
        expectedOpenFeatureErrorCode: OpenFeatureErrorCode
    ) {
        // When
        val result = datadogErrorCode.toOpenFeatureErrorCode()

        // Then
        assertThat(result).isEqualTo(expectedOpenFeatureErrorCode)
    }

    @ParameterizedTest
    @MethodSource("openFeatureErrorCodeMappings")
    fun `M map error codes W toDatadogErrorCode() {all error codes}`(
        openFeatureErrorCode: OpenFeatureErrorCode,
        expectedDatadogErrorCode: ErrorCode
    ) {
        // When
        val result = openFeatureErrorCode.toDatadogErrorCode()

        // Then
        assertThat(result).isEqualTo(expectedDatadogErrorCode)
    }

    // endregion

    companion object {
        @JvmStatic
        fun errorCodeMappings() = listOf(
            Arguments.of(ErrorCode.GENERAL, OpenFeatureErrorCode.GENERAL),
            Arguments.of(ErrorCode.PROVIDER_NOT_READY, OpenFeatureErrorCode.PROVIDER_NOT_READY),
            Arguments.of(ErrorCode.FLAG_NOT_FOUND, OpenFeatureErrorCode.FLAG_NOT_FOUND),
            Arguments.of(ErrorCode.PARSE_ERROR, OpenFeatureErrorCode.PARSE_ERROR),
            Arguments.of(ErrorCode.TYPE_MISMATCH, OpenFeatureErrorCode.TYPE_MISMATCH)
        )

        @JvmStatic
        fun openFeatureErrorCodeMappings() = listOf(
            Arguments.of(OpenFeatureErrorCode.GENERAL, ErrorCode.GENERAL),
            Arguments.of(OpenFeatureErrorCode.PROVIDER_NOT_READY, ErrorCode.PROVIDER_NOT_READY),
            Arguments.of(OpenFeatureErrorCode.FLAG_NOT_FOUND, ErrorCode.FLAG_NOT_FOUND),
            Arguments.of(OpenFeatureErrorCode.PARSE_ERROR, ErrorCode.PARSE_ERROR),
            Arguments.of(OpenFeatureErrorCode.TYPE_MISMATCH, ErrorCode.TYPE_MISMATCH),
            Arguments.of(OpenFeatureErrorCode.INVALID_CONTEXT, ErrorCode.INVALID_CONTEXT),
            Arguments.of(OpenFeatureErrorCode.TARGETING_KEY_MISSING, ErrorCode.GENERAL),
            Arguments.of(OpenFeatureErrorCode.PROVIDER_FATAL, ErrorCode.GENERAL)
        )
    }
}
