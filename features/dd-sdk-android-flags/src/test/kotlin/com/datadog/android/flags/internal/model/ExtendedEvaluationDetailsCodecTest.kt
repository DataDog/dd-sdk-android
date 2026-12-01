/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.model

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.math.BigDecimal

internal class ExtendedEvaluationDetailsCodecTest {
    @Test
    fun `M match golden and roundtrip W encode+decode()`() {
        // Given
        val golden = checkNotNull(javaClass.classLoader?.getResource("extended-evaluation-details-v1-golden.json"))
            .readText().trim()

        // When
        val decoded = ExtendedEvaluationDetailsCodec.decode(golden)
        val encoded = decoded?.let { ExtendedEvaluationDetailsCodec.encode(it) }

        // Then
        assertThat(encoded).isEqualTo(golden)
    }

    @Test
    fun `M canonicalize object keys and feature table W encode()`() {
        // Given
        val parent = parent(
            value = JsonParser.parseString("{\"z\":1,\"a\":2}"),
            features = RoutedFeaturesWire(
                values = listOf("z" to JsonPrimitive("v"), "a" to JsonPrimitive(true)),
                publicHook = listOf(0),
                exposureEvent = listOf(1)
            )
        )

        // When
        val encoded = ExtendedEvaluationDetailsCodec.encode(envelope(listOf(parent)))

        // Then
        assertThat(encoded).contains("\"value\":{\"a\":2,\"z\":1}")
            .contains("\"values\":[[\"a\",true],[\"z\",\"v\"]],\"publicHook\":[1],\"exposureEvent\":[0]")
    }

    @Test
    fun `M preserve dependency order and feature routes W rehydrate()`() {
        // Given
        val first =
            parent(
                flagKey = "first",
                features = RoutedFeaturesWire(listOf("x" to JsonPrimitive(true)), listOf(0), listOf(0), listOf(0))
            )
        val second = parent(flagKey = "second")
        val metadata = mapOf(
            EXTENDED_EVALUATION_DETAILS_METADATA_KEY to
                checkNotNull(ExtendedEvaluationDetailsCodec.encode(envelope(listOf(first, second))))
        )

        // When
        val result = ExtendedEvaluationDetailsCodec.rehydrate(root(metadata))

        // Then
        assertThat(result.parentEvaluations.map { it.flagKey }).containsExactly("first", "second")
        assertThat(result.parentEvaluations.first().features?.publicHook).containsEntry("x", JsonPrimitive(true))
    }

    @Test
    fun `M preserve root and omit parents W envelope absent or invalid()`() {
        // Given
        val roots = listOf(root(emptyMap()), root(mapOf(EXTENDED_EVALUATION_DETAILS_METADATA_KEY to "{bad")))

        // When
        val results = roots.map { ExtendedEvaluationDetailsCodec.rehydrate(it) }

        // Then
        assertThat(results.map { it.root.flagKey }).containsOnly("root")
        assertThat(results).allSatisfy { assertThat(it.parentEvaluations).isEmpty() }
    }

    @Test
    fun `M reject unsupported version error types and routes W decode()`() {
        // Given
        val valid = checkNotNull(ExtendedEvaluationDetailsCodec.encode(envelope(listOf(parent()))))
        val invalid = listOf(
            valid.replace("\"version\":1", "\"version\":2"),
            valid.replace("\"reason\":\"STATIC\"", "\"reason\":\"STATIC\",\"errorCode\":\"NOPE\""),
            valid.replace("\"reason\":\"STATIC\"", "\"reason\":\"STATIC\",\"variant\":null"),
            valid.replace("\"doLog\":true", "\"doLog\":\"true\""),
            valid.replace(
                "\"isPresentInAssignment\":true",
                "\"isPresentInAssignment\":true,\"features\":{\"values\":[[\"x\",true]],\"publicHook\":[1]}"
            )
        )

        // When / Then
        assertThat(invalid.map { ExtendedEvaluationDetailsCodec.decode(it) }).containsOnlyNulls()
    }

    @Test
    fun `M accept 64 and reject 65 parents W encode()`() {
        // Given
        val parents = (0..64).map { parent(flagKey = "p$it") }

        // When / Then
        assertThat(ExtendedEvaluationDetailsCodec.encode(envelope(parents.take(64)))).isNotNull()
        assertThat(ExtendedEvaluationDetailsCodec.encode(envelope(parents))).isNull()
    }

    @Test
    fun `M reject unsafe timestamps W encode()`() {
        // Given
        val unsafe = listOf(-1L, 9_007_199_254_740_992L)

        // When / Then
        assertThat(
            unsafe.map {
                ExtendedEvaluationDetailsCodec.encode(envelope(listOf(parent()), it))
            }
        ).containsOnlyNulls()
    }

    @Test
    fun `M preserve fractional serial W encode+decode()`() {
        // Given
        val wire = envelope(listOf(parent(serialId = BigDecimal("7.5"))))

        // When
        val decoded = ExtendedEvaluationDetailsCodec.encode(wire)?.let { ExtendedEvaluationDetailsCodec.decode(it) }

        // Then
        assertThat(decoded?.parentEvaluations?.single()?.serialId).isEqualByComparingTo("7.5")
    }

    @Test
    fun `M enforce UTF8 byte and multibyte bounds W decode()`() {
        // Given
        val header = "{\"version\":1,\"evaluatedAtMs\":1,\"observeFullEvaluationData\":false,\"parentEvaluations\":[]"
        val exact = header + " ".repeat(65_536 - header.toByteArray().size - 1) + "}"
        val over = exact + "é"

        // When / Then
        assertThat(exact.toByteArray().size).isEqualTo(65_536)
        assertThat(ExtendedEvaluationDetailsCodec.decode(exact)).isNotNull()
        assertThat(ExtendedEvaluationDetailsCodec.decode(over)).isNull()
    }

    @Test
    fun `M reject field feature and value bounds W encode()`() {
        // Given
        val tooLong = "x".repeat(2_049)
        var deep: JsonElement = JsonPrimitive(true)
        repeat(17) { deep = JsonArray().also { array -> array.add(deep) } }
        val nodesAtLimit = JsonArray().also { array -> repeat(2_047) { array.add(JsonPrimitive(true)) } }
        val nodesOverLimit = JsonArray().also { array -> repeat(2_048) { array.add(JsonPrimitive(true)) } }

        // When / Then
        assertThat(ExtendedEvaluationDetailsCodec.encode(envelope(listOf(parent(flagKey = tooLong))))).isNull()
        assertThat(ExtendedEvaluationDetailsCodec.encode(envelope(listOf(parent(value = deep))))).isNull()
        assertThat(ExtendedEvaluationDetailsCodec.encode(envelope(listOf(parent(value = nodesAtLimit))))).isNotNull()
        assertThat(ExtendedEvaluationDetailsCodec.encode(envelope(listOf(parent(value = nodesOverLimit))))).isNull()
        assertThat(
            ExtendedEvaluationDetailsCodec.encode(
                envelope(
                    listOf(parent(features = RoutedFeaturesWire(listOf("feature" to JsonPrimitive("x".repeat(2_048))))))
                )
            )
        ).isNotNull()
        assertThat(
            ExtendedEvaluationDetailsCodec.encode(
                envelope(
                    listOf(parent(features = RoutedFeaturesWire(listOf("feature" to JsonPrimitive("x".repeat(2_049))))))
                )
            )
        ).isNull()
        assertThat(
            ExtendedEvaluationDetailsCodec.encode(
                envelope(
                    listOf(
                        parent(
                            features = RoutedFeaturesWire(
                                (0..128).map {
                                    "k$it" to
                                        JsonPrimitive(true)
                                }
                            )
                        )
                    )
                )
            )
        ).isNull()
    }

    private fun envelope(parents: List<ParentEvaluationDetailsWire>, timestamp: Long = 1) =
        ExtendedEvaluationDetailsWire(timestamp, false, parents)

    private fun parent(
        flagKey: String = "parent",
        value: JsonElement? = null,
        serialId: BigDecimal? = null,
        features: RoutedFeaturesWire? = null
    ) = ParentEvaluationDetailsWire(
        flagKey = flagKey,
        value = value,
        reason = "STATIC",
        serialId = serialId,
        doLog = true,
        isPresentInAssignment = true,
        features = features
    )

    private fun root(metadata: Map<String, Any>) = RootEvaluationDetails(
        flagKey = "root",
        reason = "STATIC",
        evaluatedAtMs = 2,
        observeFullEvaluationData = false,
        doLog = false,
        isPresentInAssignment = true,
        flagMetadata = metadata
    )
}
