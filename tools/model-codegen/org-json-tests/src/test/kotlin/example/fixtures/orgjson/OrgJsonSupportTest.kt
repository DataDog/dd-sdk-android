/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package example.fixtures.orgjson

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import org.assertj.core.api.Assertions.assertThat
import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.util.Date
import example.fixtures.orgjson.internal.OrgJsonEnvelopeJsonValues as JsonValues

internal class OrgJsonSupportTest {
    @Test
    fun `M flatten org json containers and null sentinels W toJson()`() {
        // Given
        val source = OrgJsonEnvelope(
            name = "event",
            optional = null,
            extras = mapOf(
                "payload" to JSONObject()
                    .put("values", JSONArray().put("one").put(2).put(JSONObject.NULL))
                    .put("missing", JSONObject.NULL),
                "none" to JSONObject.NULL,
                "name" to "must not replace the known field",
                "optional" to "must not replace an omitted known field"
            )
        )
        val expected = JsonParser.parseString(jsonFixture("org-json-containers-01"))

        // When
        val result = OrgJsonEnvelopeJsonAdapter.toJson(source).asJsonObject

        // Then
        assertThat(result).isEqualTo(expected)
        assertThat(result.has("extras")).isFalse()
        assertThat(result.has("optional")).isFalse()
    }

    @Test
    fun `M retain raw Gson trees W fromJsonObject() and toJson()`() {
        // Given
        val json = JsonParser.parseString(jsonFixture("raw-gson-extras-01")).asJsonObject

        // When
        val restored = OrgJsonEnvelopeJsonAdapter.fromJsonObject(json)
        val serialized = OrgJsonEnvelopeJsonAdapter.toJson(restored)

        // Then
        assertThat(restored.extras.keys).containsExactlyInAnyOrder("obj", "list", "nil")
        assertThat(restored.extras.values).allSatisfy { assertThat(it).isInstanceOf(JsonElement::class.java) }
        assertThat(restored.extras["obj"]).isSameAs(json.get("obj"))
        assertThat(restored.extras["list"]).isSameAs(json.get("list"))
        assertThat(restored.extras["nil"]).isSameAs(JsonNull.INSTANCE)
        assertThat(serialized).isEqualTo(json)
    }

    @Test
    fun `M retain epoch milliseconds and unsupported number strings W toJsonElement()`() {
        // When
        val date = JsonValues.toJsonElement(Date(1_700_000_000_123L))
        val byte = JsonValues.toJsonElement(8.toByte())
        val short = JsonValues.toJsonElement(9.toShort())
        val decimal = JsonValues.toJsonElement(BigDecimal("12.50"))
        val double = JsonValues.toJsonElement(12.5)

        // Then
        assertThat(date).isEqualTo(JsonPrimitive(1_700_000_000_123L))
        assertThat(byte).isEqualTo(JsonPrimitive("8"))
        assertThat(short).isEqualTo(JsonPrimitive("9"))
        assertThat(decimal).isEqualTo(JsonPrimitive("12.50"))
        assertThat(double).isEqualTo(JsonPrimitive(12.5))
    }

    @Test
    fun `M preserve Gson values by identity W toJsonElement()`() {
        // Given
        val values = listOf(
            JsonArray().apply { add(1) },
            JsonObject().apply { addProperty("key", "value") },
            JsonPrimitive("text"),
            JsonNull.INSTANCE
        )

        // When
        val results = values.map { JsonValues.toJsonElement(it) }

        // Then
        results.zip(values).forEach { (actual, original) -> assertThat(actual).isSameAs(original) }
    }

    @Test
    fun `M convert maps and iterables recursively W toJsonElement()`() {
        // Given
        val source = mapOf(
            42 to listOf(Date(1000L), JSONObject.NULL, JSONObject().put("ok", true)),
            null to "nullable key"
        )
        val expected = JsonParser.parseString(jsonFixture("recursive-map-01"))

        // When
        val result = JsonValues.toJsonElement(source)

        // Then
        assertThat(result).isEqualTo(expected)
    }

    @Test
    fun `M stringify unknown values W toJsonElement()`() {
        // Given
        val value = object {
            override fun toString() = "custom representation"
        }

        // When
        val result = JsonValues.toJsonElement(value)

        // Then
        assertThat(result).isEqualTo(JsonPrimitive("custom representation"))
    }

    @Test
    fun `M propagate value conversion failures W toJsonElement()`() {
        // Given
        val expected = IllegalStateException("Cannot convert")
        val value = object {
            override fun toString(): String = throw expected
        }

        // When
        val actual = assertThrows(IllegalStateException::class.java) {
            JsonValues.toJsonElement(mapOf("value" to value))
        }

        // Then
        assertThat(actual).isSameAs(expected)
    }

    private fun jsonFixture(name: String): String =
        checkNotNull(javaClass.getResource("/json/$name.json")).readText().trim()
}
