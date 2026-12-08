/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.model.codegen

import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.TypeName

/** Kotlin declaration shape to generate. */
enum class ModelKind { CLASS, SEALED_CLASS, SEALED_INTERFACE, ENUM, OBJECT }

/** A fixed property value that JSON writers emit and readers validate. */
data class ConstantSpec(
    /** Raw JSON primitive or null literal, such as `42` or `"view"`. */
    val json: String,
    /** Whether decoding must reject JSON that omits this value. */
    val required: Boolean
)

/** A property's Kotlin shape and JSON mapping, shared by model, builder, and JSON generation. */
data class PropertyModel(
    /** Kotlin name used for the property, constructor argument, and builder setter. */
    val name: String,
    /** JSON object key, which may differ from the Kotlin name. */
    val jsonName: String,
    /** Kotlin type, including nullability and collection element types. */
    val type: TypeName,
    /** KDoc copied to generated properties and builder setters; null means none. */
    val doc: String?,
    /** Whether the generated property is a `var`, allowing its value to be replaced. */
    val mutable: Boolean,
    /** Marks a map that collects unknown JSON keys and writes its entries beside the known keys. */
    val additionalProperties: Boolean,
    /** Uses this sole property's value as the whole JSON value, without a wrapping object. */
    val jsonValue: Boolean,
    /** Fixed wire value, exposed without a constructor argument or builder setter in generated models. */
    val constant: ConstantSpec?,
    /** Marks a constructor property; fixed values are omitted from generated constructors. */
    val constructorParameter: Boolean,
    /** A contract property implemented by subclasses, so this type's JSON methods skip it. */
    val abstract: Boolean,
    /** Adds `override` to satisfy an inherited property declaration. */
    val overrides: Boolean
)

/** Connects one Kotlin enum constant to its JSON representation. */
data class EnumEntryModel(
    /** Kotlin constant name, such as `SUCCESS`. */
    val name: String,
    /** Raw JSON literal, such as `"success"`, `2`, or `null`. */
    val json: String
)

/** A parent that the generated type must extend or implement. */
data class SupertypeModel(
    /** Parent type's output name, linking this model to its inheritance hierarchy. */
    val name: ClassName,
    /** Chooses interface implementation instead of a superclass constructor call. */
    val isInterface: Boolean
)

/** One type in the shared model graph consumed by the Kotlin generator. */
data class ModelSpec(
    /** Original input name, retained so validation errors can identify the source model. */
    val sourceName: ClassName,
    /** Name used in emitted Kotlin and as this model's key in the graph. */
    val targetName: ClassName,
    /** Selects which Kotlin declaration shape to generate. */
    val kind: ModelKind,
    /** Generates a new model when true; otherwise this describes an existing class for an external adapter. */
    val generateClass: Boolean,
    /** Whether to generate a JSON adapter and, for new models, public convenience methods. */
    val json: Boolean,
    /** Visibility of the emitted model declaration, such as public or internal. */
    val visibility: KModifier,
    /** Properties used for model members, builder setters, and JSON mappings. */
    val properties: List<PropertyModel>,
    /** Enum constants and their wire values; empty for other kinds of type. */
    val enumEntries: List<EnumEntryModel>,
    /** Parents used to generate inheritance and interface implementation. */
    val supertypes: List<SupertypeModel>,
    /** Nested declarations to emit inside this type, referenced by their graph keys. */
    val children: List<ClassName>,
    /** Direct sealed subtypes, tried in order when decoding until one succeeds. */
    val variants: List<ClassName>,
    /** KDoc copied to the generated type; null means none. */
    val doc: String?,
    /** Whether a concrete class gets a nested Builder with setters and a build method. */
    val generateBuilder: Boolean,
    /** Primary constructor visibility, for example private to require use of a builder. */
    val constructorVisibility: KModifier
)

/** Places adapters inside generated models, or beside existing classes that cannot be modified by KSP. */
fun adapterName(model: ModelSpec): ClassName = if (model.generateClass) {
    model.targetName.nestedClass("JsonAdapter")
} else {
    ClassName(model.targetName.packageName, model.targetName.simpleNames.joinToString("_") + "JsonAdapter")
}
