/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package example.fixtures

import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.math.BigDecimal

internal class JsonGenerationTest {
    @Test
    fun `M round trip a generated hierarchy W toJson() and fromJson()`() {
        // Given
        val source = event()

        // When
        val json = source.toJson().asJsonObject
        val restored = EventImpl.fromJson(json.toString())

        // Then
        assertThat(json["type"].asString).isEqualTo("event")
        assertThat(json["state"].asString).isEqualTo("wire-ok")
        assertThat(json.has("build_version")).isFalse()
        assertThat(json.has("extras")).isFalse()
        assertThat(json["custom"].asString).isEqualTo("source")
        assertThat(restored.payload.name).isEqualTo("Ada")
        assertThat(restored.payload.counter.asBigDecimal()).isEqualTo(BigDecimal("1.25"))
        assertThat(restored.payload.flags).containsExactlyInAnyOrder("a", "b")
        assertThat(restored.payload.attributes).containsEntry("score", 42L)
        assertThat((restored.paths[0] as EventImpl.Path.Text).item).isEqualTo("users")
        assertThat((restored.paths[1] as EventImpl.Path.Index).item).isEqualTo(3L)
        assertThat((restored.paths[2] as EventImpl.Path.ObjectValue).id).isEqualTo("object")
        assertThat(restored.shared.value).isEqualTo("shared")
        assertThat(restored.extras).containsEntry("custom", JsonPrimitive("source"))
        assertThat(restored.toJson()).isEqualTo(json)
    }

    @Test
    fun `M flatten extras and protect reserved names W toJson() and fromJsonObject()`() {
        // Given
        val source = event(
            linkedMapOf(
                "custom" to "source",
                "build_version" to "injected",
                "type" to "wrong",
                "revision" to 999,
                "state" to "injected",
                "nullable_extra" to null
            )
        )

        // When
        val json = source.toJson().asJsonObject
        val restored = EventImpl.fromJsonObject(json)

        // Then
        assertThat(json.has("build_version")).isFalse()
        assertThat(json["type"].asString).isEqualTo("event")
        assertThat(json["revision"].asLong).isEqualTo(7L)
        assertThat(json["state"].asString).isEqualTo("wire-ok")
        assertThat(json["nullable_extra"]).isSameAs(JsonNull.INSTANCE)
        assertThat(restored.extras.keys).containsExactlyInAnyOrder("custom", "nullable_extra")
        assertThat(restored.extras["nullable_extra"]).isSameAs(JsonNull.INSTANCE)
    }

    @Test
    fun `M retain explicitly empty additional properties W build()`() {
        // When
        val result = EventImpl.Payload.Builder(
            attributes = emptyMap(),
            counter = 1L,
            flags = emptySet(),
            name = "Ada"
        ).build()

        // Then
        assertThat(result.attributes).isEmpty()
        assertThat(result.toJson().toString())
            .isEqualTo(jsonFixture("payload-empty-extras-01"))
    }

    @Test
    fun `M retain typed extras and protect renamed fields W fromJsonObject() and toJson()`() {
        // Given
        val input = JsonParser.parseString(jsonFixture("typed-extras-01")).asJsonObject

        // When
        val result = TypedExtras.fromJsonObject(input)
        val originalValues = result.values.toMap()
        result.values["wire_name"] = 123L
        val serialized = result.toJson()

        // Then
        assertThat(result.name).isEqualTo("test")
        assertThat(originalValues).containsExactlyInAnyOrderEntriesOf(mapOf("score" to 42L, "other" to 7L))
        assertThat(serialized).isEqualTo(input)
    }

    @Test
    fun `M deserialize generated models without builders W fromJson()`() {
        // When
        val result = InternalRecord.fromJson(jsonFixture("internal-record-01"))

        // Then
        assertThat(result.count).isEqualTo(5L)
        assertThat(result.label).isNull()
        val nested = checkNotNull(result.nested)
        assertThat(nested.enabled).isTrue()
        assertThat(result.numbers[1].asBigDecimal()).isEqualTo(BigDecimal("1.25"))
        assertThat(result.other["extra"]).isInstanceOf(JsonObject::class.java)
        assertThat(result.toJson().asJsonObject.has("label")).isFalse()
    }

    @Test
    fun `M reject missing required properties W fromJson() {constructor default}`() {
        // When / Then
        assertThrows(JsonParseException::class.java) {
            InternalRecord.fromJson(jsonFixture("missing-required-count-01"))
        }
    }

    @Test
    fun `M reject explicit scalar JSON null W fromJson()`() {
        // When / Then
        assertThrows(UnsupportedOperationException::class.java) {
            InternalRecord.fromJson(jsonFixture("explicit-scalar-null-01"))
        }
    }

    @Test
    fun `M serialize recursive extras without org json W toJson()`() {
        // Given
        val source = WeirdNames("escaped", mapOf("nested" to listOf(mapOf("x" to 1), null)))

        // When
        val json = source.toJson().asJsonObject
        val restored = WeirdNames.fromJsonObject(json)

        // Then
        assertThat(json["json\"key"].asString).isEqualTo("escaped")
        assertThat(json["nested"].asJsonArray[0].asJsonObject["x"].asInt).isEqualTo(1)
        assertThat(json["nested"].asJsonArray[1]).isSameAs(JsonNull.INSTANCE)
        assertThat(restored.toJson()).isEqualTo(json)
    }

    @Test
    fun `M select untagged object alternatives W fromJson()`() {
        // When
        val named = Untagged.fromJson(jsonFixture("untagged-union-01"))
        val sized = Untagged.fromJson(jsonFixture("untagged-union-02"))
        val failure = assertThrows(JsonParseException::class.java) {
            Untagged.fromJson(jsonFixture("untagged-union-03"))
        }

        // Then
        assertThat(named).isInstanceOf(Untagged.Named::class.java)
        assertThat((named as Untagged.Named).name).isEqualTo("Ada")
        assertThat(sized).isInstanceOf(Untagged.Sized::class.java)
        assertThat((sized as Untagged.Sized).size).isEqualTo(42L)
        assertThat(failure).hasMessageContaining("Untagged")
    }

    @Test
    fun `M accept an ambiguous union W fromJson()`() {
        // Given
        val json = jsonFixture("ambiguous-union-01")

        // When
        val result = Ambiguous.fromJson(json)

        // Then
        assertThat(result).isInstanceOfAny(Ambiguous.First::class.java, Ambiguous.Second::class.java)
        assertThat(result.toJson()).isEqualTo(JsonParser.parseString(json))
    }

    @Test
    fun `M validate tagged variant constants W fromJson()`() {
        // When
        val named = Tagged.fromJson(jsonFixture("tagged-union-01"))
        val sized = Tagged.fromJson(jsonFixture("tagged-union-02"))
        val failure = assertThrows(JsonParseException::class.java) {
            Tagged.fromJson(jsonFixture("tagged-union-03"))
        }

        // Then
        assertThat(named).isInstanceOf(Tagged.Named::class.java)
        assertThat((named as Tagged.Named).name).isEqualTo("Ada")
        assertThat(sized).isInstanceOf(Tagged.Sized::class.java)
        assertThat((sized as Tagged.Sized).size).isEqualTo(42L)
        assertThat(failure).hasMessageContaining("Tagged")
    }

    @Test
    fun `M preserve primitive union JSON kinds W fromJson() and toJson()`() {
        // When
        val text = EventImpl.Path.fromJson(jsonFixture("primitive-union-01"))
        val index = EventImpl.Path.fromJson(jsonFixture("primitive-union-02"))
        val textJson = text.toJson()
        val indexJson = index.toJson()
        val failure = assertThrows(JsonParseException::class.java) {
            EventImpl.Path.fromJson(jsonFixture("primitive-union-03"))
        }

        // Then
        assertThat(text).isInstanceOf(EventImpl.Path.Text::class.java)
        assertThat(index).isInstanceOf(EventImpl.Path.Index::class.java)
        assertThat(textJson).isEqualTo(JsonPrimitive("42"))
        assertThat(indexJson).isEqualTo(JsonPrimitive(42L))
        assertThat(failure).hasMessageContaining("Path")
    }

    @Test
    fun `M validate required constants W fromJson()`() {
        // When
        val result = ConstantArgument.fromJson(jsonFixture("constant-argument-01"))
        val failure = assertThrows(JsonParseException::class.java) {
            ConstantArgument.fromJson(jsonFixture("constant-argument-02"))
        }

        // Then
        assertThat(result.type).isEqualTo("constant")
        assertThat(result.value).isEqualTo("test")
        assertThat(failure).hasMessageContaining("ConstantArgument")
    }

    @Test
    fun `M validate an optional constant W fromJsonObject()`() {
        // Given
        val json = event().toJson().asJsonObject
        json.remove("revision")

        // When
        val result = EventImpl.fromJsonObject(json)
        json.addProperty("revision", 8L)
        val failure = assertThrows(JsonParseException::class.java) { EventImpl.fromJsonObject(json) }

        // Then
        assertThat(result.revision).isEqualTo(7L)
        assertThat(failure).hasMessageContaining("EventImpl")
    }

    @Test
    fun `M support enum string number and null values W toJson() and fromJson()`() {
        // When
        val ok = EventImpl.State.OK.toJson()
        val retry = EventImpl.State.RETRY.toJson()
        val none = EventImpl.State.NONE.toJson()
        val restoredNone = EventImpl.State.fromJson(jsonFixture("enum-wire-value-01"))
        val restoredRetry = EventImpl.State.fromJson(jsonFixture("enum-wire-value-02"))

        // Then
        assertThat(ok).isEqualTo(JsonPrimitive("wire-ok"))
        assertThat(retry).isEqualTo(JsonPrimitive(2))
        assertThat(none).isSameAs(JsonNull.INSTANCE)
        assertThat(restoredNone).isEqualTo(EventImpl.State.NONE)
        assertThat(restoredRetry).isEqualTo(EventImpl.State.RETRY)
    }

    @Test
    fun `M support variant names shadowing primitives W fromJson() and toJson()`() {
        // Given
        val text = LegacyPathImpl.String.Builder("users").build()
        val index = LegacyPathImpl.Long.Builder(42L).build()

        // When
        val restoredText =
            LegacyPathImpl.fromJson(jsonFixture("legacy-variant-01")) as LegacyPathImpl.String
        val restoredIndex = LegacyPathImpl.fromJson(jsonFixture("legacy-variant-02")) as LegacyPathImpl.Long
        val textJson = text.toJson()
        val indexJson = index.toJson()

        // Then
        assertThat(restoredText.item).isEqualTo("users")
        assertThat(restoredIndex.item).isEqualTo(42L)
        assertThat(textJson).isEqualTo(JsonPrimitive("users"))
        assertThat(indexJson).isEqualTo(JsonPrimitive(42L))
    }

    @Test
    fun `M compare number constants numerically W fromJson()`() {
        // When
        val result = NumericConstant.fromJson(jsonFixture("numeric-constant-01"))

        // Then
        assertThat(result.fixed.toDouble()).isEqualTo(1.0)
    }

    @Test
    fun `M capture all fields in extras only objects W fromJsonElement()`() {
        // Given
        val json = JsonParser.parseString(jsonFixture("only-extras-01"))

        // When
        val result = OnlyExtras.fromJsonElement(json)

        // Then
        assertThat(result.anyName.keys).containsExactlyInAnyOrder("anyName", "null")
        assertThat(result.toJson()).isEqualTo(json)
    }

    @Test
    fun `M retain nested collections and boolean extras W toJson() and fromJsonElement()`() {
        // Given
        val source = ComplexCollections(
            listOf(listOf(1L)),
            listOf(mapOf("a" to listOf(2L, null))),
            mapOf("enabled" to true)
        )

        // When
        val json = source.toJson()
        val restored = ComplexCollections.fromJsonElement(json)

        // Then
        assertThat(restored.matrix).isEqualTo(source.matrix)
        assertThat(restored.maps).isEqualTo(source.maps)
        assertThat(restored.flags).isEqualTo(source.flags)
        assertThat(json).isEqualTo(JsonParser.parseString(jsonFixture("nested-collections-01")))
    }

    @Test
    fun `M validate required and optional null constants W fromJson()`() {
        // Given
        val json = jsonFixture("null-constant-01")

        // When
        val result = NullConstant.fromJson(json)
        val missing = assertThrows(JsonParseException::class.java) {
            NullConstant.fromJson(jsonFixture("null-constant-02"))
        }
        val incorrect = assertThrows(JsonParseException::class.java) {
            NullConstant.fromJson(jsonFixture("null-constant-03"))
        }
        val optional = OptionalNullConstant.fromJson(jsonFixture("null-constant-04"))
        val incorrectOptional = assertThrows(JsonParseException::class.java) {
            OptionalNullConstant.fromJson(jsonFixture("null-constant-05"))
        }

        // Then
        assertThat(result.fixed).isNull()
        assertThat(result.value).isEqualTo("test")
        assertThat(result.toJson()).isEqualTo(JsonParser.parseString(json))
        assertThat(missing).hasMessageContaining("NullConstant")
        assertThat(incorrect).hasMessageContaining("NullConstant")
        assertThat(optional.fixed).isNull()
        assertThat(optional.value).isEqualTo("test")
        assertThat(incorrectOptional).hasMessageContaining("OptionalNullConstant")
    }

    @Test
    fun `M rewrite referenced model types in generated JSON owners W toJson() and fromJsonElement()`() {
        // Given
        val child = MixedChildImpl.Builder("child").build()
        val source = JsonHolder(child, listOf(child))
        val generated = MixedChildImpl.Builder("generated").build()

        // When
        val json = source.toJson()
        val restored = JsonHolder.fromJsonElement(json)
        val generatedJson = generated.toJson()
        val restoredGenerated = MixedChildImpl.fromJsonElement(generatedJson)

        // Then
        assertThat(restored.child.value).isEqualTo("child")
        assertThat(restored.children.single().value).isEqualTo("child")
        assertThat(restored.toJson()).isEqualTo(json)
        assertThat(restoredGenerated.value).isEqualTo("generated")
    }

    @Test
    fun `M rewrite externally declared sealed variant parents W toJson() and fromJsonElement()`() {
        // Given
        val circle: TopLevelShapeImpl = CircleImpl.Builder(3L).build()
        val rectangle: TopLevelShapeImpl = RectangleImpl.Builder(height = 4L, width = 2L).build()

        // When
        val circleJson = circle.toJson()
        val restoredCircle = TopLevelShapeImpl.fromJsonElement(circleJson) as CircleImpl
        val rectangleJson = rectangle.toJson()
        val restoredRectangle = TopLevelShapeImpl.fromJsonElement(rectangleJson) as RectangleImpl

        // Then
        assertThat(restoredCircle.radius).isEqualTo(3L)
        assertThat(restoredRectangle.width).isEqualTo(2L)
        assertThat(restoredRectangle.height).isEqualTo(4L)
    }

    @Test
    fun `M preserve required raw tree values W fromJsonObject() and toJson()`() {
        // Given
        val json = JsonParser.parseString(jsonFixture("required-trees-valid")).asJsonObject

        // When
        val result = RequiredTrees.fromJsonObject(json)
        val serialized = result.toJson()

        // Then
        assertThat(result.anyValue).isSameAs(json.get("anyValue"))
        assertThat(result.tree).isSameAs(json.get("tree"))
        assertThat(serialized).isEqualTo(json)
    }

    @Test
    fun `M reject missing required Any W fromJsonObject()`() {
        // Given
        val json = JsonParser.parseString(jsonFixture("required-trees-missing-any")).asJsonObject

        // When / Then
        assertThrows(JsonParseException::class.java) { RequiredTrees.fromJsonObject(json) }
    }

    @Test
    fun `M reject missing required JsonElement W fromJsonObject()`() {
        // Given
        val json = JsonParser.parseString(jsonFixture("required-trees-missing-tree")).asJsonObject

        // When / Then
        assertThrows(JsonParseException::class.java) { RequiredTrees.fromJsonObject(json) }
    }

    @Test
    fun `M retain explicit JsonNull for required trees W fromJsonObject() and toJson()`() {
        // Given
        val json = JsonParser.parseString(jsonFixture("required-trees-null")).asJsonObject

        // When
        val result = RequiredTrees.fromJsonObject(json)
        val serialized = result.toJson()

        // Then
        assertThat(result.anyValue).isSameAs(JsonNull.INSTANCE)
        assertThat(result.tree).isSameAs(JsonNull.INSTANCE)
        assertThat(serialized).isEqualTo(json)
    }

    private fun event(extras: MutableMap<String, Any?> = linkedMapOf("custom" to "source")): EventImpl {
        val payload = EventImpl.Payload.Builder(
            attributes = mapOf("score" to 42L),
            counter = BigDecimal("1.25"),
            flags = setOf("a", "b"),
            name = "Ada"
        ).build()
        return EventImpl(
            extras = extras,
            labels = mutableMapOf("a" to "b"),
            paths = listOf(
                EventImpl.Path.Text.Builder("users").build(),
                EventImpl.Path.Index.Builder(3L).build(),
                EventImpl.Path.ObjectValue.Builder("object").build()
            ),
            payload = payload,
            shared = SharedImpl.Builder("shared").build(),
            state = EventImpl.State.OK
        ) {}
    }

    private fun Number.asBigDecimal(): BigDecimal = BigDecimal(toString())

    private fun jsonFixture(name: String): String =
        checkNotNull(javaClass.getResource("/json/$name.json")).readText().trim()
}
