/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.model.codegen

import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.TypeName

enum class ModelKind { CLASS, SEALED_CLASS, SEALED_INTERFACE, ENUM, OBJECT }

data class ConstantSpec(val json: String, val required: Boolean = true)

data class PropertyModel(
    val name: String,
    val jsonName: String,
    val type: TypeName,
    val doc: String? = null,
    val mutable: Boolean = false,
    val additionalProperties: Boolean = false,
    val jsonValue: Boolean = false,
    val constant: ConstantSpec? = null,
    val constructorParameter: Boolean = true,
    val abstract: Boolean = false,
    val overrides: Boolean = false
)

data class EnumEntryModel(val name: String, val json: String)
data class SupertypeModel(val name: ClassName, val isInterface: Boolean)

data class ModelSpec(
    val sourceName: ClassName,
    val targetName: ClassName,
    val kind: ModelKind,
    val generated: Boolean,
    val json: Boolean,
    val visibility: KModifier,
    val properties: List<PropertyModel>,
    val enumEntries: List<EnumEntryModel> = emptyList(),
    val supertypes: List<SupertypeModel> = emptyList(),
    val children: List<ClassName> = emptyList(),
    val variants: List<ClassName> = emptyList(),
    val doc: String? = null,
    val generateBuilder: Boolean = generated,
    val constructorVisibility: KModifier = if (generateBuilder) KModifier.PRIVATE else KModifier.INTERNAL
)

fun hasNestedAdapter(model: ModelSpec): Boolean = model.generated && model.kind != ModelKind.SEALED_INTERFACE

fun adapterName(model: ModelSpec): ClassName = if (hasNestedAdapter(model)) {
    model.targetName.nestedClass("JsonAdapter")
} else {
    ClassName(model.targetName.packageName, model.targetName.simpleNames.joinToString("_") + "JsonAdapter")
}
