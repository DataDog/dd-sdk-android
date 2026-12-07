/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.model.codegen.schema

import com.datadog.android.model.codegen.ConstantSpec
import com.datadog.android.model.codegen.EnumEntryModel
import com.datadog.android.model.codegen.ModelKind
import com.datadog.android.model.codegen.ModelSpec
import com.datadog.android.model.codegen.PropertyModel
import com.datadog.android.model.codegen.SupertypeModel
import com.google.gson.JsonPrimitive
import com.squareup.kotlinpoet.ANY
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.LIST
import com.squareup.kotlinpoet.MAP
import com.squareup.kotlinpoet.MUTABLE_MAP
import com.squareup.kotlinpoet.NOTHING
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.SET
import com.squareup.kotlinpoet.STRING
import com.squareup.kotlinpoet.TypeName
import java.math.BigDecimal

internal class SchemaModelMapper(
    private val packageName: String,
    private val generateBuilder: Boolean = true,
    private val generateJson: Boolean = true
) {
    fun map(definition: TypeDefinition): Map<ClassName, ModelSpec> = MappingSession().map(definition)

    private inner class MappingSession {
        private val knownTypes = mutableListOf<RegisteredType>()
        private val models = linkedMapOf<ClassName, ModelSpec>()
        private lateinit var rootName: String

        fun map(definition: TypeDefinition): Map<ClassName, ModelSpec> {
            rootName = when (definition) {
                is TypeDefinition.Class -> definition.name
                is TypeDefinition.OneOfClass -> definition.name
                else -> error("Top level type $definition is not supported")
            }
            val root = RegisteredType(rootName, ClassName(packageName, rootName), definition)
            knownTypes += root
            emit(root)
            val children = mutableListOf<ClassName>()
            while (knownTypes.any { !it.emitted }) {
                knownTypes.filterNot { it.emitted }.toList().forEach { nested ->
                    // Object alternatives are emitted by their sealed parent, not again at the root.
                    if (!nested.emitted) {
                        emit(nested)
                        children += nested.name
                    }
                }
            }
            val rootModel = models.getValue(root.name)
            models[root.name] = rootModel.copy(children = rootModel.children + children)
            return models
        }

        private fun emit(registered: RegisteredType) {
            registered.emitted = true
            models[registered.name] = when (val definition = registered.definition) {
                is TypeDefinition.Class -> objectModel(definition, registered.name)
                is TypeDefinition.OneOfClass -> unionModel(definition, registered.name)
                is TypeDefinition.Enum -> enumModel(definition, registered.name)
                else -> error("Cannot declare model for $definition")
            }
        }

        private fun objectModel(definition: TypeDefinition.Class, name: ClassName): ModelSpec {
            val supertypes = definition.parentType?.let {
                listOf(SupertypeModel(typeName(it) as ClassName, isInterface = false))
            }.orEmpty()
            val properties = definition.properties.map { property ->
                val type = typeName(property.type).copy(
                    nullable = property.type is TypeDefinition.Null ||
                        (property.type !is TypeDefinition.Constant && property.name !in definition.required)
                )
                PropertyModel(
                    name = property.name.variableName(),
                    jsonName = property.name,
                    type = type,
                    doc = property.type.description.asDoc(),
                    mutable = !property.readOnly && property.type !is TypeDefinition.Constant,
                    constant = (property.type as? TypeDefinition.Constant)?.let {
                        ConstantSpec(constantLiteral(it), required = property.name in definition.required)
                    }
                )
            }.toMutableList()
            definition.additionalProperties?.let { additional ->
                var fieldName = "additionalProperties"
                while (properties.any { it.name == fieldName }) fieldName += "_"
                val map = if (additional.readOnly) MAP else MUTABLE_MAP
                val value = if (additional.type is TypeDefinition.Primitive) {
                    typeName(additional.type)
                } else {
                    ANY.copy(nullable = true)
                }
                properties += PropertyModel(
                    name = fieldName,
                    jsonName = fieldName,
                    type = map.parameterizedBy(STRING, value),
                    doc = additional.type.description.asDoc(),
                    additionalProperties = true
                )
            }
            return model(name, ModelKind.CLASS, definition.description, properties, supertypes = supertypes)
        }

        private fun unionModel(definition: TypeDefinition.OneOfClass, name: ClassName): ModelSpec {
            val variants = definition.options.map { option ->
                when (option) {
                    is TypeDefinition.OneOfClass.Option.Class -> {
                        val nested = register(option.cls.copy(parentType = definition))
                        emit(nested)
                        nested.name
                    }
                    is TypeDefinition.OneOfClass.Option.Primitive -> {
                        val primitive = option.primitive
                        val nested = name.nestedClass(primitive.type.nameString())
                        models[nested] = model(
                            name = nested,
                            kind = ModelKind.CLASS,
                            description = "",
                            properties = listOf(
                                PropertyModel(
                                    name = "item",
                                    jsonName = "item",
                                    type = primitive.type.asKotlinTypeName(),
                                    doc = primitive.description.asDoc(),
                                    jsonValue = true
                                )
                            ),
                            supertypes = listOf(SupertypeModel(name, isInterface = false))
                        )
                        nested
                    }
                }
            }
            return model(
                name,
                ModelKind.SEALED_CLASS,
                definition.description,
                emptyList(),
                children = variants,
                variants = variants
            )
        }

        private fun enumModel(definition: TypeDefinition.Enum, name: ClassName): ModelSpec = model(
            name,
            ModelKind.ENUM,
            definition.description,
            emptyList(),
            enumEntries = definition.values.map { value ->
                val literal = when {
                    value == null -> "null"
                    definition.type == JsonType.INTEGER -> BigDecimal(value).toBigIntegerExact().toString()
                    definition.type in setOf(JsonType.NUMBER, JsonType.BOOLEAN) -> value
                    else -> JsonPrimitive(value).toString()
                }
                EnumEntryModel(definition.enumConstantName(value), literal)
            }
        )

        private fun model(
            name: ClassName,
            kind: ModelKind,
            description: String,
            properties: List<PropertyModel>,
            enumEntries: List<EnumEntryModel> = emptyList(),
            supertypes: List<SupertypeModel> = emptyList(),
            children: List<ClassName> = emptyList(),
            variants: List<ClassName> = emptyList()
        ): ModelSpec = ModelSpec(
            sourceName = name,
            targetName = name,
            kind = kind,
            generated = true,
            json = generateJson,
            visibility = KModifier.PUBLIC,
            properties = properties,
            enumEntries = enumEntries,
            supertypes = supertypes,
            children = children,
            variants = variants,
            doc = description.asDoc(),
            generateBuilder = generateBuilder
        )

        private fun typeName(definition: TypeDefinition): TypeName = when (definition) {
            is TypeDefinition.Null -> NOTHING
            is TypeDefinition.Primitive -> definition.type.asKotlinTypeName()
            is TypeDefinition.Constant -> definition.type.asKotlinTypeName()
            is TypeDefinition.Array -> {
                val collection = if (definition.uniqueItems) SET else LIST
                collection.parameterizedBy(typeName(definition.items))
            }
            is TypeDefinition.Class,
            is TypeDefinition.Enum,
            is TypeDefinition.OneOfClass -> register(definition).name
        }

        private fun register(definition: TypeDefinition): RegisteredType {
            val existing = knownTypes.firstOrNull {
                it.definition.matches(definition) &&
                    (
                        definition !is TypeDefinition.Class ||
                            (it.definition as TypeDefinition.Class).parentType == definition.parentType
                        )
            }
            if (existing != null) return existing
            val requestedName = when (definition) {
                is TypeDefinition.Class -> definition.name
                is TypeDefinition.Enum -> definition.name
                is TypeDefinition.OneOfClass -> definition.name
                else -> error("Cannot register $definition")
            }
            var uniqueName = requestedName
            var suffix = 0
            while (knownTypes.any { it.simpleName == uniqueName }) {
                suffix++
                uniqueName = "$requestedName$suffix"
            }
            val parent = (definition as? TypeDefinition.Class)?.parentType
            val name = if (parent == null || parent.name == rootName) {
                ClassName(packageName, rootName, uniqueName)
            } else {
                ClassName(packageName, rootName, parent.name, uniqueName)
            }
            val renamed = when (definition) {
                is TypeDefinition.Class -> definition.copy(name = uniqueName)
                is TypeDefinition.Enum -> definition.copy(name = uniqueName)
                is TypeDefinition.OneOfClass -> definition.copy(name = uniqueName)
                else -> error("Cannot rename $definition")
            }
            return RegisteredType(uniqueName, name, renamed).also { knownTypes += it }
        }
    }

    private data class RegisteredType(
        val simpleName: String,
        val name: ClassName,
        val definition: TypeDefinition,
        var emitted: Boolean = false
    )

    private fun constantLiteral(constant: TypeDefinition.Constant): String = when (constant.type) {
        JsonType.STRING -> JsonPrimitive(constant.value.toString()).toString()
        JsonType.INTEGER -> BigDecimal(constant.value.toString()).toBigIntegerExact().toString()
        JsonType.NUMBER -> BigDecimal(constant.value.toString()).toString()
        JsonType.BOOLEAN -> JsonPrimitive(constant.value as Boolean).toString()
        JsonType.NULL, null -> "null"
        JsonType.OBJECT, JsonType.ARRAY -> error("Only primitive JSON constants are supported: $constant")
    }

    private fun String.asDoc(): String? = trimIndent().takeIf { it.isNotBlank() }
}
