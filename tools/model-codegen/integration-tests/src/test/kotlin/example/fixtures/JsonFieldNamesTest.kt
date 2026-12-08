/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package example.fixtures

import com.google.gson.JsonNull
import com.google.gson.JsonPrimitive
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

internal class JsonFieldNamesTest {
    @Test
    fun `M retain colliding field names W build()+toJson()+fromJsonObject()`() {
        // Given
        val builder = JsonFieldNames.Builder(
            additionalValues = "additional values field",
            element = "element field",
            error = "error field",
            items = listOf("one", "two"),
            json = "json field",
            key = "key field",
            measurements = mapOf("duration" to 42L),
            reservedNames = "reserved names field",
            `when` = "keyword field"
        ).setLoadingTime(123L).setExtras(
            mapOf(
                "custom" to "extra",
                "nullable" to null,
                "json" to "injected json",
                "reservedNames" to "injected reserved names"
            )
        )

        // When
        val source = builder.build()
        val json = source.toJson().asJsonObject
        val restored = JsonFieldNames.fromJsonObject(json)

        // Then
        assertThat(json.get("json").asString).isEqualTo("json field")
        assertThat(json.get("reservedNames").asString).isEqualTo("reserved names field")
        assertThat(restored.json).isEqualTo(source.json)
        assertThat(restored.reservedNames).isEqualTo(source.reservedNames)
        assertThat(restored.additionalValues).isEqualTo(source.additionalValues)
        assertThat(restored.key).isEqualTo(source.key)
        assertThat(restored.element).isEqualTo(source.element)
        assertThat(restored.error).isEqualTo(source.error)
        assertThat(restored.loadingTime).isEqualTo(source.loadingTime)
        assertThat(restored.items).isEqualTo(source.items)
        assertThat(restored.measurements).isEqualTo(source.measurements)
        assertThat(restored.`when`).isEqualTo(source.`when`)
        assertThat(restored.extras).containsExactlyInAnyOrderEntriesOf(
            mapOf("custom" to JsonPrimitive("extra"), "nullable" to JsonNull.INSTANCE)
        )
        assertThat(restored.toJson()).isEqualTo(json)
    }
}
