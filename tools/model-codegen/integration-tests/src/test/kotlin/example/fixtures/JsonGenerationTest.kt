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
        val json = EventImpl.JsonAdapter.toJson(source).asJsonObject
        val restored = EventImpl.JsonAdapter.fromJson(json.toString())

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
        assertThat(EventImpl.JsonAdapter.toJson(restored)).isEqualTo(json)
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
        val json = EventImpl.JsonAdapter.toJson(source).asJsonObject
        val restored = EventImpl.JsonAdapter.fromJsonObject(json)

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
    fun `M default additional properties to an empty map W build()`() {
        // When
        val result = EventImpl.Payload.Builder().setName("Ada").setCounter(1L).setFlags(emptySet()).build()

        // Then
        assertThat(result.attributes).isEmpty()
        assertThat(EventImpl.Payload.JsonAdapter.toJson(result).toString())
            .isEqualTo(jsonFixture("payload-empty-extras-01"))
    }

    @Test
    fun `M retain typed extras and protect renamed fields W fromJsonObject() and toJson()`() {
        // Given
        val input = JsonParser.parseString(jsonFixture("typed-extras-01")).asJsonObject

        // When
        val result = TypedExtrasJsonAdapter.fromJsonObject(input)
        val originalValues = result.values.toMap()
        result.values["wire_name"] = 123L
        val serialized = TypedExtrasJsonAdapter.toJson(result)

        // Then
        assertThat(result.name).isEqualTo("test")
        assertThat(originalValues).containsExactlyInAnyOrderEntriesOf(mapOf("score" to 42L, "other" to 7L))
        assertThat(serialized).isEqualTo(input)
    }

    @Test
    fun `M deserialize existing internal models W fromJson()`() {
        // When
        val result = InternalRecordJsonAdapter.fromJson(jsonFixture("internal-record-01"))

        // Then
        assertThat(result.count).isEqualTo(5L)
        assertThat(result.label).isNull()
        val nested = checkNotNull(result.nested)
        assertThat(nested.enabled).isTrue()
        assertThat(result.numbers[1].asBigDecimal()).isEqualTo(BigDecimal("1.25"))
        assertThat(result.other["extra"]).isInstanceOf(JsonObject::class.java)
        assertThat(InternalRecordJsonAdapter.toJson(result).asJsonObject.has("label")).isFalse()
    }

    @Test
    fun `M reject missing required properties W fromJson() {constructor default}`() {
        // When / Then
        assertThrows(JsonParseException::class.java) {
            InternalRecordJsonAdapter.fromJson(jsonFixture("missing-required-count-01"))
        }
    }

    @Test
    fun `M reject explicit scalar JSON null W fromJson()`() {
        // When / Then
        assertThrows(UnsupportedOperationException::class.java) {
            InternalRecordJsonAdapter.fromJson(jsonFixture("explicit-scalar-null-01"))
        }
    }

    @Test
    fun `M serialize recursive extras without org json W toJson()`() {
        // Given
        val source = WeirdNames("escaped", mapOf("nested" to listOf(mapOf("x" to 1), null)))

        // When
        val json = WeirdNamesJsonAdapter.toJson(source).asJsonObject
        val restored = WeirdNamesJsonAdapter.fromJsonObject(json)

        // Then
        assertThat(json["json\"key"].asString).isEqualTo("escaped")
        assertThat(json["nested"].asJsonArray[0].asJsonObject["x"].asInt).isEqualTo(1)
        assertThat(json["nested"].asJsonArray[1]).isSameAs(JsonNull.INSTANCE)
        assertThat(WeirdNamesJsonAdapter.toJson(restored)).isEqualTo(json)
    }

    @Test
    fun `M select untagged object alternatives W fromJson()`() {
        // When
        val named = UntaggedJsonAdapter.fromJson(jsonFixture("untagged-union-01"))
        val sized = UntaggedJsonAdapter.fromJson(jsonFixture("untagged-union-02"))
        val failure = assertThrows(JsonParseException::class.java) {
            UntaggedJsonAdapter.fromJson(jsonFixture("untagged-union-03"))
        }

        // Then
        assertThat(named).isEqualTo(Untagged.Named("Ada"))
        assertThat(sized).isEqualTo(Untagged.Sized(42L))
        assertThat(failure).hasMessageContaining("Untagged")
    }

    @Test
    fun `M accept an ambiguous union W fromJson()`() {
        // Given
        val json = jsonFixture("ambiguous-union-01")

        // When
        val result = AmbiguousJsonAdapter.fromJson(json)

        // Then
        assertThat(result).isInstanceOfAny(Ambiguous.First::class.java, Ambiguous.Second::class.java)
        assertThat(AmbiguousJsonAdapter.toJson(result)).isEqualTo(JsonParser.parseString(json))
    }

    @Test
    fun `M validate tagged variant constants W fromJson()`() {
        // When
        val named = TaggedJsonAdapter.fromJson(jsonFixture("tagged-union-01"))
        val sized = TaggedJsonAdapter.fromJson(jsonFixture("tagged-union-02"))
        val failure = assertThrows(JsonParseException::class.java) {
            TaggedJsonAdapter.fromJson(jsonFixture("tagged-union-03"))
        }

        // Then
        assertThat(named).isEqualTo(Tagged.Named("Ada"))
        assertThat(sized).isEqualTo(Tagged.Sized(42L))
        assertThat(failure).hasMessageContaining("Tagged")
    }

    @Test
    fun `M preserve primitive union JSON kinds W fromJson() and toJson()`() {
        // When
        val text = EventImpl_PathJsonAdapter.fromJson(jsonFixture("primitive-union-01"))
        val index = EventImpl_PathJsonAdapter.fromJson(jsonFixture("primitive-union-02"))
        val textJson = EventImpl_PathJsonAdapter.toJson(text)
        val indexJson = EventImpl_PathJsonAdapter.toJson(index)
        val failure = assertThrows(JsonParseException::class.java) {
            EventImpl_PathJsonAdapter.fromJson(jsonFixture("primitive-union-03"))
        }

        // Then
        assertThat(text).isInstanceOf(EventImpl.Path.Text::class.java)
        assertThat(index).isInstanceOf(EventImpl.Path.Index::class.java)
        assertThat(textJson).isEqualTo(JsonPrimitive("42"))
        assertThat(indexJson).isEqualTo(JsonPrimitive(42L))
        assertThat(failure).hasMessageContaining("Path")
    }

    @Test
    fun `M supply constant constructor arguments W fromJson()`() {
        // When
        val result = ConstantArgumentJsonAdapter.fromJson(jsonFixture("constant-argument-01"))
        val failure = assertThrows(JsonParseException::class.java) {
            ConstantArgumentJsonAdapter.fromJson(jsonFixture("constant-argument-02"))
        }

        // Then
        assertThat(result).isEqualTo(ConstantArgument("constant", "test"))
        assertThat(failure).hasMessageContaining("ConstantArgument")
    }

    @Test
    fun `M validate an optional constant W fromJsonObject()`() {
        // Given
        val json = EventImpl.JsonAdapter.toJson(event()).asJsonObject
        json.remove("revision")

        // When
        val result = EventImpl.JsonAdapter.fromJsonObject(json)
        json.addProperty("revision", 8L)
        val failure = assertThrows(JsonParseException::class.java) { EventImpl.JsonAdapter.fromJsonObject(json) }

        // Then
        assertThat(result.revision).isEqualTo(7L)
        assertThat(failure).hasMessageContaining("EventImpl")
    }

    @Test
    fun `M support enum string number and null values W toJson() and fromJson()`() {
        // When
        val ok = EventImpl.State.JsonAdapter.toJson(EventImpl.State.OK)
        val retry = EventImpl.State.JsonAdapter.toJson(EventImpl.State.RETRY)
        val none = EventImpl.State.JsonAdapter.toJson(EventImpl.State.NONE)
        val restoredNone = EventImpl.State.JsonAdapter.fromJson(jsonFixture("enum-wire-value-01"))
        val restoredRetry = EventImpl.State.JsonAdapter.fromJson(jsonFixture("enum-wire-value-02"))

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
        val text = LegacyPathImpl.String.Builder().setItem("users").build()
        val index = LegacyPathImpl.Long.Builder().setItem(42L).build()

        // When
        val restoredText =
            LegacyPathImpl.JsonAdapter.fromJson(jsonFixture("legacy-variant-01")) as LegacyPathImpl.String
        val restoredIndex = LegacyPathImpl.JsonAdapter.fromJson(jsonFixture("legacy-variant-02")) as LegacyPathImpl.Long
        val textJson = LegacyPathImpl.JsonAdapter.toJson(text)
        val indexJson = LegacyPathImpl.JsonAdapter.toJson(index)

        // Then
        assertThat(restoredText.item).isEqualTo("users")
        assertThat(restoredIndex.item).isEqualTo(42L)
        assertThat(textJson).isEqualTo(JsonPrimitive("users"))
        assertThat(indexJson).isEqualTo(JsonPrimitive(42L))
    }

    @Test
    fun `M compare number constants numerically W fromJson()`() {
        // When
        val result = NumericConstantJsonAdapter.fromJson(jsonFixture("numeric-constant-01"))

        // Then
        assertThat(result.fixed.toDouble()).isEqualTo(1.0)
    }

    @Test
    fun `M capture all fields in extras only objects W fromJsonElement()`() {
        // Given
        val json = JsonParser.parseString(jsonFixture("only-extras-01"))

        // When
        val result = OnlyExtrasJsonAdapter.fromJsonElement(json)

        // Then
        assertThat(result.anyName.keys).containsExactlyInAnyOrder("anyName", "null")
        assertThat(OnlyExtrasJsonAdapter.toJson(result)).isEqualTo(json)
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
        val json = ComplexCollectionsJsonAdapter.toJson(source)
        val restored = ComplexCollectionsJsonAdapter.fromJsonElement(json)

        // Then
        assertThat(restored).isEqualTo(source)
        assertThat(json).isEqualTo(JsonParser.parseString(jsonFixture("nested-collections-01")))
    }

    @Test
    fun `M validate required and optional null constants W fromJson()`() {
        // Given
        val json = jsonFixture("null-constant-01")

        // When
        val result = NullConstantJsonAdapter.fromJson(json)
        val missing = assertThrows(JsonParseException::class.java) {
            NullConstantJsonAdapter.fromJson(jsonFixture("null-constant-02"))
        }
        val incorrect = assertThrows(JsonParseException::class.java) {
            NullConstantJsonAdapter.fromJson(jsonFixture("null-constant-03"))
        }
        val optional = OptionalNullConstantJsonAdapter.fromJson(jsonFixture("null-constant-04"))
        val incorrectOptional = assertThrows(JsonParseException::class.java) {
            OptionalNullConstantJsonAdapter.fromJson(jsonFixture("null-constant-05"))
        }

        // Then
        assertThat(result).isEqualTo(NullConstant(null, "test"))
        assertThat(NullConstantJsonAdapter.toJson(result)).isEqualTo(JsonParser.parseString(json))
        assertThat(missing).hasMessageContaining("NullConstant")
        assertThat(incorrect).hasMessageContaining("NullConstant")
        assertThat(optional).isEqualTo(OptionalNullConstant(null, "test"))
        assertThat(incorrectOptional).hasMessageContaining("OptionalNullConstant")
    }

    @Test
    fun `M preserve original types in JSON only owners W toJson() and fromJsonElement()`() {
        // Given
        val source = JsonHolder(MixedChild("original"), listOf(MixedChild("list")))
        val generated = MixedChildImpl.Builder().setValue("generated").build()

        // When
        val json = JsonHolderJsonAdapter.toJson(source)
        val restored = JsonHolderJsonAdapter.fromJsonElement(json)
        val generatedJson = MixedChildImpl.JsonAdapter.toJson(generated)
        val restoredGenerated = MixedChildImpl.JsonAdapter.fromJsonElement(generatedJson)

        // Then
        assertThat(restored).isEqualTo(source)
        assertThat(restoredGenerated.value).isEqualTo("generated")
    }

    @Test
    fun `M rewrite externally declared sealed variant parents W toJson() and fromJsonElement()`() {
        // Given
        val circle: TopLevelShapeImpl = CircleImpl.Builder().setRadius(3L).build()
        val rectangle: TopLevelShapeImpl = RectangleImpl.Builder().setWidth(2L).setHeight(4L).build()

        // When
        val circleJson = TopLevelShapeImplJsonAdapter.toJson(circle)
        val restoredCircle = TopLevelShapeImplJsonAdapter.fromJsonElement(circleJson) as CircleImpl
        val rectangleJson = TopLevelShapeImplJsonAdapter.toJson(rectangle)
        val restoredRectangle = TopLevelShapeImplJsonAdapter.fromJsonElement(rectangleJson) as RectangleImpl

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
        val result = RequiredTreesJsonAdapter.fromJsonObject(json)
        val serialized = RequiredTreesJsonAdapter.toJson(result)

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
        assertThrows(JsonParseException::class.java) { RequiredTreesJsonAdapter.fromJsonObject(json) }
    }

    @Test
    fun `M reject missing required JsonElement W fromJsonObject()`() {
        // Given
        val json = JsonParser.parseString(jsonFixture("required-trees-missing-tree")).asJsonObject

        // When / Then
        assertThrows(JsonParseException::class.java) { RequiredTreesJsonAdapter.fromJsonObject(json) }
    }

    @Test
    fun `M retain explicit JsonNull for required trees W fromJsonObject() and toJson()`() {
        // Given
        val json = JsonParser.parseString(jsonFixture("required-trees-null")).asJsonObject

        // When
        val result = RequiredTreesJsonAdapter.fromJsonObject(json)
        val serialized = RequiredTreesJsonAdapter.toJson(result)

        // Then
        assertThat(result.anyValue).isSameAs(JsonNull.INSTANCE)
        assertThat(result.tree).isSameAs(JsonNull.INSTANCE)
        assertThat(serialized).isEqualTo(json)
    }

    private fun event(extras: MutableMap<String, Any?> = linkedMapOf("custom" to "source")): EventImpl {
        val payload = EventImpl.Payload.Builder().setName("Ada").setCounter(BigDecimal("1.25"))
            .setFlags(setOf("a", "b")).setAttributes(mapOf("score" to 42L)).build()
        return EventImpl.Builder().setBuildVersion(null).setPayload(payload)
            .setPaths(
                listOf(
                    EventImpl.Path.Text.Builder().setItem("users").build(),
                    EventImpl.Path.Index.Builder().setItem(3L).build(),
                    EventImpl.Path.ObjectValue.Builder().setId("object").build()
                )
            )
            .setState(EventImpl.State.OK).setLabels(mutableMapOf("a" to "b"))
            .setShared(SharedImpl.Builder().setValue("shared").build()).setExtras(extras).build()
    }

    private fun Number.asBigDecimal(): BigDecimal = BigDecimal(toString())

    private fun jsonFixture(name: String): String =
        checkNotNull(javaClass.getResource("/json/$name.json")).readText().trim()
}
