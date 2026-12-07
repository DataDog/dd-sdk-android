/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.model.codegen.schema

/** Compares normalized types for reuse, independently of their own name and description. */
internal fun JsonDefinition.matches(other: JsonDefinition): Boolean = when {
    !enum.isNullOrEmpty() || !other.enum.isNullOrEmpty() ->
        !enum.isNullOrEmpty() && !other.enum.isNullOrEmpty() && type == other.type && enum == other.enum
    constant != null || other.constant != null ->
        constant != null && other.constant != null && type == other.type && constant == other.constant
    !oneOf.isNullOrEmpty() || !other.oneOf.isNullOrEmpty() -> {
        val first = oneOf.orEmpty()
        val second = other.oneOf.orEmpty()
        first.isNotEmpty() && second.isNotEmpty() && first.size == second.size &&
            first.zip(second).all { (left, right) -> left.sameType(right) }
    }
    type == JsonType.OBJECT || other.type == JsonType.OBJECT ->
        isObject() && other.isObject() &&
            sameProperties(properties.orEmpty(), other.properties.orEmpty()) &&
            sameAdditionalProperties(other) && required.orEmpty().toSet() == other.required.orEmpty().toSet()
    type == JsonType.ARRAY || other.type == JsonType.ARRAY ->
        type == JsonType.ARRAY && other.type == JsonType.ARRAY &&
            items?.sameType(checkNotNull(other.items)) == true &&
            (uniqueItems ?: false) == (other.uniqueItems ?: false)
    else -> type == other.type
}

/** Includes nested names and descriptions, while ignoring this type's property use-site metadata. */
internal fun JsonDefinition.sameType(other: JsonDefinition): Boolean =
    matches(other) && description.orEmpty() == other.description.orEmpty() &&
        (!(isObject() || !enum.isNullOrEmpty() || !oneOf.isNullOrEmpty()) || title == other.title)

internal fun JsonDefinition.isEnum(): Boolean = !enum.isNullOrEmpty()

internal fun JsonDefinition.isUnion(): Boolean = !oneOf.isNullOrEmpty()

internal fun JsonDefinition.isObject(): Boolean =
    type == JsonType.OBJECT && !isEnum() && !isUnion() && constant == null

internal fun JsonDefinition.isPrimitive(): Boolean =
    type in setOf(JsonType.BOOLEAN, JsonType.NUMBER, JsonType.INTEGER, JsonType.STRING) &&
        !isEnum() && constant == null

internal fun JsonDefinition.sameProperty(other: JsonDefinition): Boolean =
    sameType(other) && (readOnly ?: true) == (other.readOnly ?: true) && default == other.default

private fun sameProperties(first: Map<String, JsonDefinition>, second: Map<String, JsonDefinition>): Boolean {
    if (first.keys.toList() != second.keys.toList()) return false
    return first.all { (name, property) -> property.sameProperty(second.getValue(name)) }
}

private fun JsonDefinition.sameAdditionalProperties(other: JsonDefinition): Boolean {
    val first = additionalProperties as? JsonDefinition
    val second = other.additionalProperties as? JsonDefinition
    return if (first == null || second == null) first == null && second == null else first.sameProperty(second)
}
