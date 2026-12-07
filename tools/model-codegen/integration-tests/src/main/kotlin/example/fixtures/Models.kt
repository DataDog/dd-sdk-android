/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package example.fixtures

import com.datadog.android.model.codegen.annotations.AdditionalProperties
import com.datadog.android.model.codegen.annotations.GenerateBuilder
import com.datadog.android.model.codegen.annotations.GenerateJson
import com.datadog.android.model.codegen.annotations.JsonConstant
import com.datadog.android.model.codegen.annotations.JsonEnumValue
import com.datadog.android.model.codegen.annotations.JsonName
import com.datadog.android.model.codegen.annotations.JsonValue

@GenerateBuilder
@GenerateJson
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

@GenerateBuilder
private data class Shared(val value: String)

@GenerateJson
internal data class InternalRecord(
    @JsonName("item_count") val count: Long = 999,
    val label: String? = "constructor default",
    val numbers: List<Number>,
    val nested: Nested?,
    @AdditionalProperties val other: MutableMap<String, Any?> = mutableMapOf()
) {
    data class Nested(val enabled: Boolean)
}

@GenerateJson
internal data class TypedExtras(
    @JsonName("wire_name") val name: String?,
    @AdditionalProperties val values: MutableMap<String, Long>
)

@GenerateJson
internal sealed interface Untagged {
    data class Named(val name: String) : Untagged
    data class Sized(val size: Long) : Untagged
}

@GenerateJson
internal sealed interface Ambiguous {
    data class First(val value: String) : Ambiguous
    data class Second(val value: String) : Ambiguous
}

@GenerateJson
internal sealed class Tagged {
    data class Named(val name: String) : Tagged() {
        @JsonConstant("\"named\"")
        val kind: String = "named"
    }
    data class Sized(val size: Long) : Tagged() {
        @JsonConstant("\"sized\"")
        val kind: String = "sized"
    }
}

@GenerateJson
internal data class WeirdNames(
    @JsonName("json\"key") val `when`: String,
    @AdditionalProperties val extras: Map<String, Any?>
)

@GenerateJson
internal data class ConstantArgument(
    @JsonConstant("\"constant\"") val type: String,
    val value: String
)

@GenerateBuilder
@GenerateJson
private sealed class LegacyPath {
    data class String(@JsonValue val item: kotlin.String) : LegacyPath()
    data class Long(@JsonValue val item: kotlin.Long) : LegacyPath()
}

@GenerateJson
internal data class NumericConstant(
    @JsonConstant("1") val fixed: Number,
    val value: String
)

@GenerateJson
internal data class OnlyExtras(@AdditionalProperties val anyName: Map<String, Any?>)

@GenerateJson
internal data class ComplexCollections(
    val matrix: List<List<Long>>,
    val maps: List<Map<String, List<Long?>>>,
    @AdditionalProperties val flags: Map<String, Boolean>
)

@GenerateJson
internal data class NullConstant(
    @JsonConstant("null") val fixed: String?,
    val value: String
)

@GenerateJson
internal data class OptionalNullConstant(
    @JsonConstant("null", required = false) val fixed: String?,
    val value: String
)

@GenerateBuilder
internal data class MixedChild(val value: String)

@GenerateJson
internal data class JsonHolder(val child: MixedChild, val children: List<MixedChild>)

@GenerateBuilder
@GenerateJson
private sealed interface TopLevelShape

private data class Circle(val radius: Long) : TopLevelShape
private data class Rectangle(val width: Long, val height: Long) : TopLevelShape
