/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package example.fixtures

import com.datadog.android.model.codegen.annotations.AdditionalProperties
import com.datadog.android.model.codegen.annotations.ConstructorVisibility
import com.datadog.android.model.codegen.annotations.JsonConstant
import com.datadog.android.model.codegen.annotations.JsonEnumValue
import com.datadog.android.model.codegen.annotations.JsonName
import com.datadog.android.model.codegen.annotations.JsonValue
import com.datadog.android.model.codegen.annotations.ModelCodegen
import com.google.gson.JsonElement

@ModelCodegen(json = true, builder = true)
private data class Event(
    /** Version of the application build. */
    @JsonName("build_version") val buildVersion: String?,
    val payload: Payload,
    val paths: List<Path>,
    val state: State,
    val labels: MutableMap<String, String>,
    val shared: Shared,
    @AdditionalProperties val extras: MutableMap<String, Any?>
) {
    @JsonConstant("\"event\"")
    val type: String = "event"

    @JsonConstant("7", required = false)
    val revision: Long = 7

    data class Payload(
        val name: String,
        val counter: Number,
        val flags: Set<String>,
        @AdditionalProperties val attributes: Map<String, Long>
    )

    enum class State {
        @JsonEnumValue("\"wire-ok\"")
        OK,

        @JsonEnumValue("2")
        RETRY,

        @JsonEnumValue("null")
        NONE
    }

    sealed interface Path {
        data class Text(@JsonValue val item: String) : Path
        data class Index(@JsonValue val item: Long) : Path
        data class ObjectValue(val id: String) : Path
    }
}

@ModelCodegen(builder = true)
private data class Shared(val value: String)

@ModelCodegen(json = true, name = "InternalRecord")
private data class InternalRecordSpec(
    @JsonName("item_count") val count: Long = 999,
    val label: String? = "constructor default",
    val numbers: List<Number>,
    val nested: Nested?,
    @AdditionalProperties val other: MutableMap<String, Any?> = mutableMapOf()
) {
    data class Nested(val enabled: Boolean)
}

@ModelCodegen(json = true, name = "TypedExtras")
private data class TypedExtrasSpec(
    @JsonName("wire_name") val name: String?,
    @AdditionalProperties val values: MutableMap<String, Long>
)

@ModelCodegen(json = true, name = "Untagged")
private sealed interface UntaggedSpec {
    data class Named(val name: String) : UntaggedSpec
    data class Sized(val size: Long) : UntaggedSpec
}

@ModelCodegen(json = true, name = "Ambiguous")
private sealed interface AmbiguousSpec {
    data class First(val value: String) : AmbiguousSpec
    data class Second(val value: String) : AmbiguousSpec
}

@ModelCodegen(json = true, name = "Tagged")
private sealed class TaggedSpec {
    data class Named(val name: String) : TaggedSpec() {
        @JsonConstant("\"named\"")
        val kind: String = "named"
    }
    data class Sized(val size: Long) : TaggedSpec() {
        @JsonConstant("\"sized\"")
        val kind: String = "sized"
    }
}

@ModelCodegen(json = true, name = "WeirdNames", constructorVisibility = ConstructorVisibility.PUBLIC)
private data class WeirdNamesSpec(
    @JsonName("json\"key") val `when`: String,
    @AdditionalProperties val extras: Map<String, Any?>
)

@ModelCodegen(json = true, name = "ConstantArgument")
private data class ConstantArgumentSpec(
    @JsonConstant("\"constant\"") val type: String,
    val value: String
)

@ModelCodegen(json = true, builder = true)
private sealed class LegacyPath {
    data class String(@JsonValue val item: kotlin.String) : LegacyPath()
    data class Long(@JsonValue val item: kotlin.Long) : LegacyPath()
}

@ModelCodegen(json = true, name = "NumericConstant")
private data class NumericConstantSpec(
    @JsonConstant("1") val fixed: Number,
    val value: String
)

@ModelCodegen(json = true, name = "OnlyExtras")
private data class OnlyExtrasSpec(@AdditionalProperties val anyName: Map<String, Any?>)

@ModelCodegen(json = true, name = "ComplexCollections", constructorVisibility = ConstructorVisibility.PUBLIC)
private data class ComplexCollectionsSpec(
    val matrix: List<List<Long>>,
    val maps: List<Map<String, List<Long?>>>,
    @AdditionalProperties val flags: Map<String, Boolean>
)

@ModelCodegen(json = true, name = "NullConstant")
private data class NullConstantSpec(
    @JsonConstant("null") val fixed: String?,
    val value: String
)

@ModelCodegen(json = true, name = "OptionalNullConstant")
private data class OptionalNullConstantSpec(
    @JsonConstant("null", required = false) val fixed: String?,
    val value: String
)

@ModelCodegen(builder = true)
private data class MixedChild(val value: String)

@ModelCodegen(json = true, name = "JsonHolder", constructorVisibility = ConstructorVisibility.PUBLIC)
private data class JsonHolderSpec(val child: MixedChild, val children: List<MixedChild>)

@ModelCodegen(json = true, builder = true)
private sealed interface TopLevelShape

private data class Circle(val radius: Long) : TopLevelShape
private data class Rectangle(val width: Long, val height: Long) : TopLevelShape

@ModelCodegen(json = true, name = "RequiredTrees")
private data class RequiredTreesSpec(val anyValue: Any, val tree: JsonElement)

@ModelCodegen(json = true, name = "EmptyEvent")
private object EmptyEventSpec {
    @JsonConstant("\"empty\"")
    val type: String = "empty"
}
