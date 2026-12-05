/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.model

import com.datadog.android.flags.model.ErrorCode
import org.assertj.core.api.Assertions.assertThat
import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.Test

internal class ExtendedEvaluationDetailsWireTest {

    @Test
    fun `M encode compact abbreviated nested envelope W encode()`() {
        // Given / When
        val encoded = ExtendedEvaluationDetailsWireEncoder.encode(
            ExtendedEvaluationDetailsWire(
                parentEvaluations = listOf(
                    ParentFlagEvaluationDetailsWire(
                        flagKey = "parent",
                        value = mapOf("nested" to listOf(true, 7)),
                        valueType = FlagValueType.OBJECT,
                        variant = "variant",
                        reason = "TARGETING_MATCH",
                        errorCode = ErrorCode.GENERAL,
                        sanitizedErrorMessage = "safe",
                        allocationKey = "allocation",
                        targetingRuleKey = "rule",
                        serialId = Long.MAX_VALUE - 1,
                        doLog = true,
                        isPresentInAssignment = true,
                        exposureCacheHit = false,
                        features = RoutedFeaturesWire(
                            values = listOf(
                                RoutedFeatureWireEntry("first", "value"),
                                RoutedFeatureWireEntry("second", 2)
                            ),
                            publicHook = listOf(1, 0),
                            exposureEvent = listOf(0),
                            evaluationEvent = listOf(1)
                        )
                    )
                )
            )
        )

        // Then
        assertThat(encoded).isNotNull()
        assertThat(encoded).doesNotContain("\n", ": ", ", ")
        val envelope = JSONObject(encoded!!)
        assertThat(envelope.keysList()).containsExactlyInAnyOrder("v", "p")
        val parent = envelope.getJSONArray("p").getJSONObject(0)
        assertThat(parent.getLong("s")).isEqualTo(Long.MAX_VALUE - 1)
        assertThat(parent.keysList()).containsExactlyInAnyOrder(
            "k", "v", "t", "vr", "r", "ec", "em", "a", "tr", "s", "l", "p", "c", "f"
        )
        assertThat(parent.get("f")).isInstanceOf(JSONObject::class.java)
        val features = parent.getJSONObject("f")
        assertThat(features.keysList()).containsExactlyInAnyOrder("v", "h", "x", "e")
        assertThat(features.getJSONArray("h").valuesList()).containsExactly(1, 0)
        assertThat(features.getJSONArray("v").getJSONObject(0).keysList()).containsExactlyInAnyOrder("k", "v")
        assertThat(encoded).doesNotContain(
            "version",
            "parentEvaluations",
            "flagKey",
            "publicHook",
            "exposureEvent",
            "evaluationEvent"
        )
    }

    @Test
    fun `M omit absent optional fields W encode()`() {
        // Given / When
        val encoded = ExtendedEvaluationDetailsWireEncoder.encode(
            ExtendedEvaluationDetailsWire(
                parentEvaluations = listOf(
                    ParentFlagEvaluationDetailsWire(
                        flagKey = "parent",
                        reason = "DEFAULT",
                        doLog = false,
                        isPresentInAssignment = false
                    )
                )
            )
        )

        // Then
        assertThat(JSONObject(encoded!!).getJSONArray("p").getJSONObject(0).keysList())
            .containsExactlyInAnyOrder("k", "r", "l", "p")
    }

    @Test
    fun `M reject only portable envelope bounds W encode()`() {
        // Given
        val parent = ParentFlagEvaluationDetailsWire(
            flagKey = "parent",
            reason = "DEFAULT",
            doLog = false,
            isPresentInAssignment = false
        )

        // When / Then
        assertThat(
            ExtendedEvaluationDetailsWireEncoder.encode(
                ExtendedEvaluationDetailsWire(parentEvaluations = List(65) { parent })
            )
        ).isNull()
        assertThat(
            ExtendedEvaluationDetailsWireEncoder.encode(
                ExtendedEvaluationDetailsWire(
                    parentEvaluations = listOf(parent.copy(value = "x".repeat(64 * 1024)))
                )
            )
        ).isNull()
    }

    @Test
    fun `M stop encoding route indices at portable byte bound W oversized route`() {
        // Given
        val parent = ParentFlagEvaluationDetailsWire(
            flagKey = "parent",
            reason = "DEFAULT",
            doLog = false,
            isPresentInAssignment = false,
            features = RoutedFeaturesWire(
                values = listOf(RoutedFeatureWireEntry("feature", true)),
                publicHook = List(100_000) { 0 }
            )
        )

        // When
        val encoded = ExtendedEvaluationDetailsWireEncoder.encode(
            ExtendedEvaluationDetailsWire(parentEvaluations = listOf(parent))
        )

        // Then
        assertThat(encoded).isNull()
    }

    @Test
    fun `M reject before buffering a schema valid oversized scalar W encode`() {
        // Given
        val parent = ParentFlagEvaluationDetailsWire(
            flagKey = "parent",
            value = "x".repeat(10 * 1024 * 1024),
            valueType = FlagValueType.STRING,
            reason = "TARGETING_MATCH",
            doLog = false,
            isPresentInAssignment = true
        )

        // When
        val encoded = ExtendedEvaluationDetailsWireEncoder.encode(
            ExtendedEvaluationDetailsWire(parentEvaluations = listOf(parent))
        )

        // Then
        assertThat(encoded).isNull()
    }

    @Test
    fun `M enforce exact multibyte UTF8 boundary W encode`() {
        // Given
        val emptyMessage = parentWithMessage("")
        val emptyEncoded = ExtendedEvaluationDetailsWireEncoder.encode(emptyMessage)!!
        val remainingBytes = MAX_ENCODED_BYTES - emptyEncoded.toByteArray(Charsets.UTF_8).size
        val messageBytes = "é".toByteArray(Charsets.UTF_8).size
        val acceptedMessage = "é".repeat(remainingBytes / messageBytes) +
            "x".repeat(remainingBytes % messageBytes)

        // When
        val accepted = ExtendedEvaluationDetailsWireEncoder.encode(parentWithMessage(acceptedMessage))
        val rejected = ExtendedEvaluationDetailsWireEncoder.encode(parentWithMessage(acceptedMessage + "é"))

        // Then
        assertThat(accepted).isNotNull()
        assertThat(
            accepted!!.toByteArray(Charsets.UTF_8)
        ).hasSize(MAX_ENCODED_BYTES)
        assertThat(rejected).isNull()
    }

    private fun parentWithMessage(message: String) = ExtendedEvaluationDetailsWire(
        parentEvaluations = listOf(
            ParentFlagEvaluationDetailsWire(
                flagKey = "parent",
                reason = "ERROR",
                sanitizedErrorMessage = message,
                doLog = false,
                isPresentInAssignment = false
            )
        )
    )

    private fun JSONObject.keysList(): List<String> = buildList {
        val iterator = keys()
        while (iterator.hasNext()) add(iterator.next())
    }

    private fun JSONArray.valuesList(): List<Any> = buildList {
        for (index in 0 until length()) add(this@valuesList.get(index))
    }

    private companion object {
        const val MAX_ENCODED_BYTES = 64 * 1024
    }
}
