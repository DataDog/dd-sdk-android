/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.model.codegen.schema

import com.google.gson.annotations.SerializedName

/**
 * JSON Schema input, also used after reference resolution and composition normalization.
 * Normalized named definitions carry their resolved Kotlin name in [title].
 *
 * @property additionalProperties A boolean or map when parsed; null or a normalized [JsonDefinition]
 * after reading. The nested definition retains the additional properties' mutability in [readOnly].
 * @property source Original parsed node used to identify explicit references after normalization.
 * It is null on parsed nodes and on synthetic nodes introduced while merging compositions.
 * @property referenced Whether this use resolves a `$ref`, including a transparent `allOf` wrapper.
 * Referenced definitions need a shared declaration scope rather than a particular property's owner.
 */
internal data class JsonDefinition(
    @SerializedName("title") val title: String?,
    @SerializedName("description") val description: String?,
    @SerializedName("type") val type: JsonType?,
    @SerializedName("format") val format: String?,
    @SerializedName("enum") val enum: List<String?>?,
    @SerializedName("const") val constant: Any?,
    @SerializedName("\$ref") val ref: String?,
    @SerializedName("\$id") val id: String?,
    @SerializedName("required") val required: List<String>?,
    @SerializedName("uniqueItems") val uniqueItems: Boolean?,
    @SerializedName("items") val items: JsonDefinition?,
    @SerializedName("allOf") val allOf: List<JsonDefinition>?,
    @SerializedName("oneOf") val oneOf: List<JsonDefinition>?,
    @SerializedName("anyOf") val anyOf: List<JsonDefinition>?,
    @SerializedName("properties") val properties: Map<String, JsonDefinition>?,
    @SerializedName("definitions") val definitions: Map<String, JsonDefinition>?,
    @SerializedName("\$defs") val defs: Map<String, JsonDefinition>?,
    @SerializedName("readOnly") val readOnly: Boolean?,
    @SerializedName("additionalProperties") val additionalProperties: Any?,
    @SerializedName("default") val default: Any?,
    @Transient val source: JsonDefinition?,
    @Transient val referenced: Boolean
) {

    fun isEnum(): Boolean = !enum.isNullOrEmpty()

    fun isUnion(): Boolean = !oneOf.isNullOrEmpty()

    fun isObject(): Boolean = type == JsonType.OBJECT && !isEnum() && !isUnion() && constant == null

    fun isPrimitive(): Boolean =
        type in setOf(JsonType.BOOLEAN, JsonType.NUMBER, JsonType.INTEGER, JsonType.STRING) &&
            !isEnum() && constant == null

    companion object {
        val EMPTY = JsonDefinition(
            title = null,
            description = null,
            type = null,
            format = null,
            enum = null,
            constant = null,
            ref = null,
            id = null,
            required = null,
            uniqueItems = null,
            items = null,
            allOf = null,
            oneOf = null,
            anyOf = null,
            properties = null,
            definitions = null,
            defs = null,
            readOnly = null,
            additionalProperties = null,
            default = null,
            source = null,
            referenced = false
        )

        val ANY = JsonDefinition(
            title = null,
            description = null,
            type = JsonType.OBJECT,
            format = null,
            enum = null,
            constant = null,
            ref = null,
            id = null,
            required = null,
            uniqueItems = null,
            items = null,
            allOf = null,
            oneOf = null,
            anyOf = null,
            properties = null,
            definitions = null,
            defs = null,
            readOnly = null,
            additionalProperties = null,
            default = null,
            source = null,
            referenced = false
        )
    }
}
