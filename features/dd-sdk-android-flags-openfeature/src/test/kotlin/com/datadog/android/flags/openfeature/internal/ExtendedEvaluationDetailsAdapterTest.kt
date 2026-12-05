/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.openfeature.internal

import com.datadog.android.flags.internal.model.DatadogEvaluationMetadata
import com.datadog.android.flags.internal.model.TelemetryDetailLevel
import com.datadog.android.flags.internal.model.TelemetryPolicy
import com.datadog.android.flags.model.ErrorCode
import dev.openfeature.kotlin.sdk.EvaluationMetadata
import dev.openfeature.kotlin.sdk.FlagEvaluationDetails
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

internal class ExtendedEvaluationDetailsAdapterTest {

    @Test
    fun `M rehydrate parents and copy root runtime fields W valid envelope()`() {
        // Given
        val preciseSerial = Long.MAX_VALUE - 1
        val envelope = JSONObject()
            .put("v", 1)
            .put(
                "p",
                JSONArray()
                    .put(parent("first").put("s", preciseSerial).put("c", true))
                    .put(parent("second").put("ec", "FUTURE_ERROR").put("em", "safe").put("c", false))
                    .put(parent("third"))
            )
            .toString()
        val details = rootDetails(envelope)

        // When
        val result = details.rehydrateEvaluationDetails(fallbackTimestampMs = 999)

        // Then
        assertThat(result.root.evaluatedAtMs).isEqualTo(123)
        assertThat(result.root.telemetryPolicy).isEqualTo(
            TelemetryPolicy(TelemetryDetailLevel.ANONYMOUS, TelemetryDetailLevel.FULL)
        )
        assertThat(result.parentEvaluations.map { it.flagKey }).containsExactly("first", "second", "third")
        assertThat(result.parentEvaluations).allSatisfy {
            assertThat(it.evaluatedAtMs).isEqualTo(result.root.evaluatedAtMs)
            assertThat(it.telemetryPolicy).isSameAs(result.root.telemetryPolicy)
        }
        assertThat(result.parentEvaluations.map { it.exposureCacheHit }).containsExactly(true, false, null)
        assertThat(result.parentEvaluations[0].serialId).isEqualTo(preciseSerial)
        assertThat(result.parentEvaluations[1].errorCode).isEqualTo(ErrorCode.GENERAL)
        assertThat(result.parentEvaluations[1].errorMessage).isEqualTo("safe")
    }

    @ParameterizedTest
    @EnumSource(TelemetryDetailLevel::class)
    fun `M inherit root evaluation policy W rehydrate parents`(level: TelemetryDetailLevel) {
        // Given / When
        val result = rootDetails(
            JSONObject()
                .put("v", 1)
                .put("p", JSONArray().put(parent("parent")))
                .toString(),
            level
        ).rehydrateEvaluationDetails(fallbackTimestampMs = 999)

        // Then
        assertThat(result.root.telemetryPolicy.evaluations).isEqualTo(level)
        assertThat(result.parentEvaluations.single().telemetryPolicy).isSameAs(result.root.telemetryPolicy)
    }

    @Test
    fun `M drop only malformed parents and preserve optional nulls W rehydrate()`() {
        // Given
        val envelope = JSONObject()
            .put("v", 1)
            .put(
                "p",
                JSONArray()
                    .put(parent("valid-before").put("vr", JSONObject.NULL).put("c", JSONObject.NULL))
                    .put(parent("missing-required").apply { remove("l") })
                    .put(parent("wrong-optional").put("s", "not-a-number"))
                    .put(parent("fractional-serial").put("s", 1.5))
                    .put(parent("unsafe-double-serial").put("s", 1e20))
                    .put(parent("null-required").put("r", JSONObject.NULL))
                    .put(parent("valid-after"))
            )
        val warnings = mutableListOf<String>()

        // When
        val result = rootDetails(envelope.toString()).rehydrateEvaluationDetails(999, warnings::add)

        // Then
        assertThat(result.parentEvaluations.map { it.flagKey }).containsExactly("valid-before", "valid-after")
        assertThat(result.parentEvaluations.first().variant).isNull()
        assertThat(result.parentEvaluations.first().exposureCacheHit).isNull()
        assertThat(warnings).hasSize(5)
    }

    @Test
    fun `M preserve exact exponent serial and isolate unused nonfinite token W rehydrate()`() {
        // Given
        val envelope = """
            {
              "v": 1,
              "p": [
                {
                  "k": "exact",
                  "r": "DEFAULT",
                  "v": 1e0,
                  "s": 9.223372036854775806e18,
                  "l": false,
                  "p": false,
                  "f": {"v": [{"k": "unused", "v": 1e309}]}
                },
                {
                  "k": "structured",
                  "r": "DEFAULT",
                  "v": {"decimal": 1.5, "nested": [2e0]},
                  "l": false,
                  "p": false
                },
                {"k": "malformed", "r": "DEFAULT", "s": 1e309, "l": false, "p": false},
                {"k": "neighbor", "r": "DEFAULT", "l": false, "p": false}
              ]
            }
        """.trimIndent()

        // When
        val result = rootDetails(envelope).rehydrateEvaluationDetails(999)

        // Then
        assertThat(result.parentEvaluations.map { it.flagKey }).containsExactly("exact", "structured", "neighbor")
        assertThat(result.parentEvaluations.first().value).isEqualTo(1.0)
            .isInstanceOf(Double::class.javaObjectType)
        assertThat(result.parentEvaluations.first().serialId).isEqualTo(Long.MAX_VALUE - 1)
        assertThat(result.parentEvaluations.first().features).isNull()
        val structured = result.parentEvaluations[1].value as Map<*, *>
        assertThat(structured["decimal"]).isEqualTo(1.5).isInstanceOf(Double::class.javaObjectType)
        assertThat((structured["nested"] as List<*>).single()).isEqualTo(2.0)
            .isInstanceOf(Double::class.javaObjectType)
    }

    @Test
    fun `M recover routed features lazily without dropping parent W malformed descendants()`() {
        // Given
        val table = JSONArray()
            .put(JSONObject().put("k", "valid").put("v", "one"))
            .put(JSONObject().put("k", 7).put("v", "bad-key"))
            .put(JSONObject().put("k", "bad-value").put("v", JSONObject()))
            .put("not-an-entry")
        val features = JSONObject()
            .put("v", table)
            .put("h", JSONArray().put(0).put(1).put(0).put(99).put(1.5))
            .put("x", "wrong-type")
            .put("e", JSONArray().put(2).put(3))
        val envelope = JSONObject()
            .put("v", 1)
            .put("p", JSONArray().put(parent("parent").put("f", features)))
        val warnings = mutableListOf<String>()

        // When
        val result = rootDetails(envelope.toString()).rehydrateEvaluationDetails(999, warnings::add)

        // Then
        assertThat(result.parentEvaluations).hasSize(1)
        assertThat(result.parentEvaluations.single().features?.publicHook).isEqualTo(mapOf("valid" to "one"))
        assertThat(result.parentEvaluations.single().features?.exposureEvent).isNull()
        assertThat(result.parentEvaluations.single().features?.evaluationEvent).isNull()
        assertThat(warnings).hasSize(1)
    }

    @Test
    fun `M reject inexact version and route indices W public metadata is replaced`() {
        // Given
        val invalidVersion = rootDetails(
            "{\"v\":1.0000000000000001,\"p\":[${parent("hidden")}]}"
        )
        val invalidIndices = rootDetails(
            """
                {"v":1,"p":[{"k":"parent","r":"DEFAULT","l":false,"p":false,
                "f":{"v":[{"k":"zero","v":true},{"k":"one","v":false}],
                "h":[-1e-400,0.99999999999999999]}}]}
            """.trimIndent()
        )
        val warnings = mutableListOf<String>()

        // When
        val versionResult = invalidVersion.rehydrateEvaluationDetails(999, warnings::add)
        val indicesResult = invalidIndices.rehydrateEvaluationDetails(999, warnings::add)

        // Then
        assertThat(versionResult.parentEvaluations).isEmpty()
        assertThat(indicesResult.parentEvaluations.single().features).isNull()
        assertThat(warnings).hasSize(2)
    }

    @Test
    fun `M reject huge exponent without expanding it W public metadata is replaced`() {
        // Given
        val invalidVersion = rootDetails("{\"v\":1e10000000,\"p\":[]}")
        val invalidIndex = rootDetails(
            """
                {"v":1,"p":[{"k":"parent","r":"DEFAULT","l":false,"p":false,
                "f":{"v":[{"k":"value","v":true}],"h":[1e10000000]}}]}
            """.trimIndent()
        )
        val invalidSerial = rootDetails(
            """
                {"v":1,"p":[
                {"k":"invalid","r":"DEFAULT","s":1e10000000,"l":false,"p":false},
                {"k":"neighbor","r":"DEFAULT","l":false,"p":false}]}
            """.trimIndent()
        )
        val warnings = mutableListOf<String>()

        // When
        val versionResult = invalidVersion.rehydrateEvaluationDetails(999, warnings::add)
        val indexResult = invalidIndex.rehydrateEvaluationDetails(999, warnings::add)
        val serialResult = invalidSerial.rehydrateEvaluationDetails(999, warnings::add)

        // Then
        assertThat(versionResult.parentEvaluations).isEmpty()
        assertThat(indexResult.parentEvaluations.single().features).isNull()
        assertThat(serialResult.parentEvaluations.map { it.flagKey }).containsExactly("neighbor")
        assertThat(warnings).hasSize(3)
    }

    @Test
    fun `M keep parents without routed features W feature object or values table malformed`() {
        // Given
        val envelope = JSONObject()
            .put("v", 1)
            .put(
                "p",
                JSONArray()
                    .put(parent("non-object").put("f", "wrong-type"))
                    .put(parent("missing-values").put("f", JSONObject().put("h", JSONArray().put(0))))
                    .put(parent("neighbor"))
            )
        val warnings = mutableListOf<String>()

        // When
        val result = rootDetails(envelope.toString()).rehydrateEvaluationDetails(999, warnings::add)

        // Then
        assertThat(result.parentEvaluations.map { it.flagKey })
            .containsExactly("non-object", "missing-values", "neighbor")
        assertThat(result.parentEvaluations).allSatisfy { assertThat(it.features).isNull() }
        assertThat(warnings).hasSize(1)
    }

    @Test
    fun `M preserve root and reject unsupported or malformed envelopes W rehydrate()`() {
        // Given
        val payloads = listOf(
            "{}",
            "{\"v\":2,\"p\":[]}",
            "{\"v\":1,\"p\":{}}",
            "not-json",
            JSONObject().put("v", 1).put("p", JSONArray(List(65) { parent("p$it") })).toString(),
            "{\"v\":1,\"p\":[],\"padding\":\"${"x".repeat(64 * 1024)}\"}"
        )

        // When / Then
        payloads.forEach { payload ->
            val warnings = mutableListOf<String>()
            val result = rootDetails(payload).rehydrateEvaluationDetails(999, warnings::add)
            assertThat(result.root.flagKey).isEqualTo("root")
            assertThat(result.parentEvaluations).isEmpty()
            assertThat(warnings).isNotEmpty()
        }
    }

    @Test
    fun `M accept exact multibyte UTF8 boundary and reject next character W rehydrate`() {
        // Given
        val prefix = "{\"v\":1,\"p\":[{\"k\":\"parent\",\"r\":\"ERROR\",\"em\":\""
        val suffix = "\",\"l\":false,\"p\":false}]}"
        val overheadBytes = (prefix + suffix).toByteArray(Charsets.UTF_8).size
        val remainingBytes = MAX_ENCODED_BYTES - overheadBytes
        val message = "é".repeat(remainingBytes / 2) + "x".repeat(remainingBytes % 2)
        val acceptedEnvelope = prefix + message + suffix
        val rejectedEnvelope = prefix + message + "é" + suffix
        val warnings = mutableListOf<String>()

        // When
        val accepted = rootDetails(acceptedEnvelope).rehydrateEvaluationDetails(999, warnings::add)
        val rejected = rootDetails(rejectedEnvelope).rehydrateEvaluationDetails(999, warnings::add)

        // Then
        assertThat(acceptedEnvelope.toByteArray(Charsets.UTF_8)).hasSize(MAX_ENCODED_BYTES)
        assertThat(accepted.parentEvaluations.map { it.flagKey }).containsExactly("parent")
        assertThat(accepted.parentEvaluations.single().errorMessage).isEqualTo(message)
        assertThat(rejectedEnvelope.toByteArray(Charsets.UTF_8).size).isGreaterThan(MAX_ENCODED_BYTES)
        assertThat(rejected.parentEvaluations).isEmpty()
        assertThat(warnings).hasSize(1)
    }

    @Test
    fun `M preserve root when metadata type or nested value is hostile W rehydrate()`() {
        // Given
        val wrongType = FlagEvaluationDetails(
            flagKey = "root",
            value = true,
            metadata = EvaluationMetadata.builder()
                .putBoolean(DatadogEvaluationMetadata.EXTENDED_EVALUATION_DETAILS, true)
                .build()
        )
        val nested = "[".repeat(10_000) + "0" + "]".repeat(10_000)
        val hostile = rootDetails(
            "{\"v\":1,\"p\":[" +
                "{\"k\":\"hostile\",\"v\":$nested,\"r\":\"DEFAULT\",\"l\":false,\"p\":false}," +
                "{\"k\":\"neighbor\",\"r\":\"DEFAULT\",\"l\":false,\"p\":false}]}"
        )

        // When / Then
        assertThatCode { wrongType.rehydrateEvaluationDetails(999) }.doesNotThrowAnyException()
        assertThatCode { hostile.rehydrateEvaluationDetails(999) }.doesNotThrowAnyException()
        assertThat(wrongType.rehydrateEvaluationDetails(999).parentEvaluations).isEmpty()
        assertThat(hostile.rehydrateEvaluationDetails(999).root.flagKey).isEqualTo("root")
        assertThat(hostile.rehydrateEvaluationDetails(999).parentEvaluations.map { it.flagKey })
            .contains("neighbor")
    }

    private fun rootDetails(
        envelope: String,
        evaluationsPolicy: TelemetryDetailLevel = TelemetryDetailLevel.ANONYMOUS
    ): FlagEvaluationDetails<Boolean> = FlagEvaluationDetails(
        flagKey = "root",
        value = true,
        variant = "root-variant",
        reason = "TARGETING_MATCH",
        metadata = EvaluationMetadata.builder()
            .putString(DatadogEvaluationMetadata.EXTENDED_EVALUATION_DETAILS, envelope)
            .putDouble(DatadogEvaluationMetadata.EVALUATION_TIMESTAMP, 123.0)
            .putString(DatadogEvaluationMetadata.EVALUATIONS_POLICY, evaluationsPolicy.name)
            .build()
    )

    private fun parent(key: String): JSONObject = JSONObject()
        .put("k", key)
        .put("v", true)
        .put("t", "boolean")
        .put("vr", "$key-variant")
        .put("r", "TARGETING_MATCH")
        .put("a", "$key-allocation")
        .put("l", true)
        .put("p", true)

    private companion object {
        const val MAX_ENCODED_BYTES = 64 * 1024
    }
}
