/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package example.fixtures

import com.google.gson.JsonNull
import com.google.gson.JsonParseException
import com.google.gson.JsonPrimitive
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

internal class ExternalJsonAdapterTest {
    @Test
    fun `M preserve existing nested types and JSON mappings W toJson()+fromJsonObject()`() {
        // Given
        val source = ExternalEvent(
            type = "external",
            id = "event id",
            details = ExternalEvent.Details("details", mapOf("duration" to 42L)),
            state = ExternalEvent.State.READY,
            paths = listOf(ExternalEvent.Path.Text("text path"), ExternalEvent.Path.Index(7L)),
            extras = mapOf("custom" to "extra", "nullable" to null, "event_id" to "injected")
        )

        // When
        val json = ExternalEventJsonAdapter.toJson(source).asJsonObject
        val restored = ExternalEventJsonAdapter.fromJsonObject(json)

        // Then
        assertThat(json.get("type").asString).isEqualTo("external")
        assertThat(json.get("event_id").asString).isEqualTo(source.id)
        assertThat(json.get("state").asString).isEqualTo("wire-ready")
        assertThat(json.getAsJsonArray("paths").map { it.isJsonPrimitive }).containsOnly(true)
        assertThat(restored.type).isEqualTo(source.type)
        assertThat(restored.id).isEqualTo(source.id)
        assertThat(restored.details).isEqualTo(source.details)
        assertThat(restored.state).isSameAs(source.state)
        assertThat(restored.paths).isEqualTo(source.paths)
        assertThat(restored.extras).containsExactlyInAnyOrderEntriesOf(
            mapOf("custom" to JsonPrimitive("extra"), "nullable" to JsonNull.INSTANCE)
        )
        assertThat(ExternalEventJsonAdapter.toJson(restored)).isEqualTo(json)
    }

    @Test
    fun `M validate existing constant constructor parameters W toJson()+fromJsonObject()`() {
        // Given
        val source = ExternalEvent(
            type = "external",
            id = "id",
            details = ExternalEvent.Details("details", emptyMap()),
            state = ExternalEvent.State.DONE,
            paths = emptyList(),
            extras = emptyMap()
        )

        // When
        val json = ExternalEventJsonAdapter.toJson(source).asJsonObject
        json.addProperty("type", "wrong")

        // Then
        assertThatThrownBy { ExternalEventJsonAdapter.fromJsonObject(json) }
            .isInstanceOf(JsonParseException::class.java)
            .hasMessageContaining("ExternalEvent")
    }

    @Test
    fun `M preserve original references alongside generated models W toJson()+fromJson()`() {
        // Given
        val source = ExternalHolder(AdapterShared("original child"))
        val generated = AdapterSharedImpl.Builder("generated child").build()

        // When
        val json = ExternalHolderJsonAdapter.toJson(source)
        val restored = ExternalHolderJsonAdapter.fromJson(json.toString())
        val generatedJson = AdapterSharedImpl.JsonAdapter.toJson(generated)
        val restoredGenerated = AdapterSharedImpl.JsonAdapter.fromJson(generatedJson.toString())

        // Then
        assertThat(restored.child).isEqualTo(source.child)
        assertThat(restoredGenerated.value).isEqualTo(generated.value)
        assertThat(generated.toJson()).isEqualTo(generatedJson)
        assertThat(AdapterSharedImpl.fromJson(generatedJson.toString()).value).isEqualTo(generated.value)
    }

    @Test
    fun `M retain explicitly adapted original types in generated models W build()+toJson()+fromJsonObject()`() {
        // Given
        val token = ExternalToken("original token")

        // When
        val source = GeneratedWithExternal.Builder(token).build()
        val json = GeneratedWithExternal.JsonAdapter.toJson(source)
        val restored = GeneratedWithExternal.fromJsonObject(json.asJsonObject)

        // Then
        assertThat(source.token).isSameAs(token)
        assertThat(restored.token.value).isEqualTo(token.value)
        assertThat(source.toJson()).isEqualTo(json)
        assertThat(restored.toJson()).isEqualTo(json)
    }

    @Test
    fun `M expose static adapter methods to Java W external()+generated()`() {
        // When
        val original = JsonAdaptersJavaInterop.external()
        val generated = JsonAdaptersJavaInterop.generated()

        // Then
        assertThat(original.child.value).isEqualTo("java original")
        assertThat(generated.value).isEqualTo("java generated")
    }
}
