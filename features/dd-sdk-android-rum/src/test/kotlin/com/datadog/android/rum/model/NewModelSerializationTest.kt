/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.rum.model

import com.datadog.android.rum.utils.forge.Configurator
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

@ExtendWith(ForgeExtension::class)
@ForgeConfiguration(Configurator::class)
internal class NewModelSerializationTest {

    @Test
    fun `M flatten extras and reserve nullable wire names W build()+toJson()`(
        @StringForgery fakeId: String,
        @StringForgery fakeValue: String,
        @LongForgery fakeCount: Long
    ) {
        // Given
        val extras = mutableMapOf<String, Any?>(
            "id" to "reserved id",
            "name" to "reserved name",
            "email" to "reserved email",
            "anonymous_id" to "reserved anonymous id",
            "anonymousId" to fakeValue,
            "custom_context" to mapOf("count" to fakeCount, "flags" to listOf(true, null)),
            "custom_null" to null
        )
        val expected = ViewEvent.Usr(id = fakeId, additionalProperties = extras).toJson()

        // When
        val user = NewViewEvent.Usr.Builder().setId(fakeId).setAdditionalProperties(extras).build()
        val result = NewViewEvent.Usr.JsonAdapter.toJson(user).asJsonObject

        // Then
        assertThat(result).isEqualTo(expected)
        assertThat(result.keySet()).containsExactlyInAnyOrder("id", "anonymousId", "custom_context", "custom_null")
        assertThat(result.get("id").asString).isEqualTo(fakeId)
        assertThat(result.get("anonymousId").asString).isEqualTo(fakeValue)
        assertThat(result.getAsJsonObject("custom_context").get("count").asLong).isEqualTo(fakeCount)
        assertThat(result.get("custom_null").isJsonNull).isTrue()
    }

    @Test
    fun `M retain raw unknown JSON values W fromJsonObject()+toJson()`(
        @StringForgery fakeId: String,
        @StringForgery fakeValue: String,
        @LongForgery fakeCount: Long
    ) {
        // Given
        val json = JsonObject().apply {
            addProperty("id", fakeId)
            add("details", JsonObject().apply { addProperty("label", fakeValue) })
            add(
                "items",
                JsonArray().apply {
                    add(fakeCount)
                    add(false)
                    add(JsonNull.INSTANCE)
                }
            )
            add("empty", JsonNull.INSTANCE)
        }
        val expected = ViewEvent.Usr.fromJsonObject(json)

        // When
        val result = NewViewEvent.Usr.JsonAdapter.fromJsonObject(json)
        val reencoded = NewViewEvent.Usr.JsonAdapter.toJson(result)

        // Then
        assertThat(result.id).isEqualTo(fakeId)
        assertThat(result.additionalProperties).isEqualTo(expected.additionalProperties)
        assertThat(result.additionalProperties.keys).containsExactlyInAnyOrder("details", "items", "empty")
        assertThat(result.additionalProperties.values).allSatisfy {
            assertThat(it).isInstanceOf(JsonElement::class.java)
        }
        assertThat(reencoded).isEqualTo(json)
        assertThat(reencoded).isEqualTo(expected.toJson())
    }

    @Test
    fun `M round trip unwrapped union alternatives W build()+toJson()+fromJsonElement()`(
        @StringForgery fakeValue: String,
        @LongForgery fakeIndex: Long
    ) {
        // Given
        val expectedText = ResourceEvent.Path.String(fakeValue).toJson()
        val expectedIndex = ResourceEvent.Path.Long(fakeIndex).toJson()

        // When
        val text = NewResourceEvent.Graphql.Error.Path.String.Builder(fakeValue).build()
        val index = NewResourceEvent.Graphql.Error.Path.Long.Builder(fakeIndex).build()
        val textJson = NewResourceEvent.Graphql.Error.Path.JsonAdapter.toJson(text)
        val indexJson = NewResourceEvent.Graphql.Error.Path.JsonAdapter.toJson(index)
        val decodedText = NewResourceEvent.Graphql.Error.Path.JsonAdapter.fromJsonElement(textJson)
        val decodedIndex = NewResourceEvent.Graphql.Error.Path.JsonAdapter.fromJsonElement(indexJson)

        // Then
        assertThat(textJson).isEqualTo(expectedText)
        assertThat(indexJson).isEqualTo(expectedIndex)
        assertThat(decodedText).isInstanceOf(NewResourceEvent.Graphql.Error.Path.String::class.java)
        assertThat((decodedText as NewResourceEvent.Graphql.Error.Path.String).item).isEqualTo(fakeValue)
        assertThat(decodedIndex).isInstanceOf(NewResourceEvent.Graphql.Error.Path.Long::class.java)
        assertThat((decodedIndex as NewResourceEvent.Graphql.Error.Path.Long).item).isEqualTo(fakeIndex)
    }
}
