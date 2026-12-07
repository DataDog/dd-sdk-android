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
import com.datadog.android.model.codegen.annotations.ConstructorVisibility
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
import java.util.ArrayDeque
import java.util.IdentityHashMap
import java.util.Locale

internal class SchemaModelMapper(
    private val packageName: String,
    private val config: ModelCodegenConfig
) {
    private val constructorVisibility = when (config.constructorVisibility) {
        ConstructorVisibility.PRIVATE -> KModifier.PRIVATE
        ConstructorVisibility.INTERNAL -> KModifier.INTERNAL
        ConstructorVisibility.PUBLIC -> KModifier.PUBLIC
    }

    fun map(definition: JsonDefinition): Map<ClassName, ModelSpec> = MappingSession().map(definition)

    private inner class MappingSession {
        private val declarations =
            IdentityHashMap<JsonDefinition, IdentityHashMap<RegisteredType?, RegisteredType>>()
        private val pending = ArrayDeque<RegisteredType>()
        private val allocatedTypes = mutableSetOf<ClassName>()
        private val models = linkedMapOf<ClassName, ModelSpec>()
        private lateinit var rootName: ClassName

        fun map(definition: JsonDefinition): Map<ClassName, ModelSpec> {
            require(definition.isObject() || definition.isUnion()) { "Top level type $definition is not supported" }
            rootName = ClassName(packageName, definition.typeName())
            val root = RegisteredType(rootName, definition)
            remember(definition, root)
            val children = mutableListOf<ClassName>()
            while (pending.isNotEmpty()) {
                val registered = pending.removeFirst()
                emit(registered)
                if (registered.parent == null && registered !== root) children += registered.name
            }
            val rootModel = models.getValue(root.name)
            models[root.name] = rootModel.copy(children = rootModel.children + children)
            return models
        }

        private fun emit(registered: RegisteredType) {
            models[registered.name] = when {
                registered.definition.isEnum() -> enumModel(registered.definition, registered.name)
                registered.definition.isUnion() -> unionModel(registered)
                registered.definition.isObject() -> objectModel(registered)
                registered.definition.isPrimitive() -> primitiveModel(registered)
                else -> error("Cannot declare model for ${registered.definition}")
            }
        }

        private fun objectModel(registered: RegisteredType): ModelSpec {
            val definition = registered.definition
            val supertypes = registered.parent?.let {
                listOf(SupertypeModel(it.name, isInterface = false))
            }.orEmpty()
            val properties = definition.properties.orEmpty().map { (wireName, property) ->
                val constant = property.constant != null
                val type = typeName(property).copy(
                    nullable = property.type == JsonType.NULL ||
                        (!constant && wireName !in definition.required.orEmpty())
                )
                PropertyModel(
                    name = wireName.variableName(),
                    jsonName = wireName,
                    type = type,
                    doc = property.description.asDoc(),
                    mutable = property.readOnly == false && !constant,
                    additionalProperties = false,
                    jsonValue = false,
                    constant = if (constant) {
                        ConstantSpec(constantLiteral(property), required = wireName in definition.required.orEmpty())
                    } else {
                        null
                    },
                    constructorParameter = true,
                    abstract = false,
                    overrides = false
                )
            }.toMutableList()
            (definition.additionalProperties as? JsonDefinition)?.let { additional ->
                var fieldName = "additionalProperties"
                while (properties.any { it.name == fieldName }) fieldName += "_"
                val map = if (additional.readOnly == true) MAP else MUTABLE_MAP
                val value = if (additional.isPrimitive()) typeName(additional) else ANY.copy(nullable = true)
                properties += PropertyModel(
                    name = fieldName,
                    jsonName = fieldName,
                    type = map.parameterizedBy(STRING, value),
                    doc = additional.description.asDoc(),
                    mutable = false,
                    additionalProperties = true,
                    jsonValue = false,
                    constant = null,
                    constructorParameter = true,
                    abstract = false,
                    overrides = false
                )
            }
            return model(
                registered.name,
                ModelKind.CLASS,
                definition.description,
                properties,
                supertypes = supertypes
            )
        }

        private fun unionModel(registered: RegisteredType): ModelSpec {
            val definition = registered.definition
            val name = registered.name
            val variants = definition.oneOf.orEmpty().map { option ->
                require(option.isObject() || option.isPrimitive()) { "Cannot create a union variant for $option" }
                register(option, parent = registered).name
            }.distinct()
            return model(
                name,
                ModelKind.SEALED_CLASS,
                definition.description,
                emptyList(),
                children = variants,
                variants = variants
            )
        }

        private fun primitiveModel(registered: RegisteredType): ModelSpec = model(
            name = registered.name,
            kind = ModelKind.CLASS,
            description = "",
            properties = listOf(
                PropertyModel(
                    name = "item",
                    jsonName = "item",
                    type = registered.definition.type.asKotlinTypeName(),
                    doc = registered.definition.description.asDoc(),
                    mutable = false,
                    additionalProperties = false,
                    jsonValue = true,
                    constant = null,
                    constructorParameter = true,
                    abstract = false,
                    overrides = false
                )
            ),
            supertypes = listOf(SupertypeModel(checkNotNull(registered.parent).name, isInterface = false))
        )

        private fun enumModel(definition: JsonDefinition, name: ClassName): ModelSpec = model(
            name,
            ModelKind.ENUM,
            definition.description,
            emptyList(),
            enumEntries = definition.enum.orEmpty().map { value ->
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
            description: String?,
            properties: List<PropertyModel>,
            enumEntries: List<EnumEntryModel> = emptyList(),
            supertypes: List<SupertypeModel> = emptyList(),
            children: List<ClassName> = emptyList(),
            variants: List<ClassName> = emptyList()
        ): ModelSpec = ModelSpec(
            sourceName = name,
            targetName = name,
            kind = kind,
            generateClass = true,
            json = config.json,
            visibility = KModifier.PUBLIC,
            properties = properties,
            enumEntries = enumEntries,
            supertypes = supertypes,
            children = children,
            variants = variants,
            doc = description.asDoc(),
            generateBuilder = config.builder,
            constructorVisibility = constructorVisibility
        )

        private fun typeName(definition: JsonDefinition): TypeName = when {
            definition.isEnum() || definition.isUnion() || definition.isObject() -> register(definition).name
            definition.type == JsonType.ARRAY -> {
                val collection = if (definition.uniqueItems == true) SET else LIST
                collection.parameterizedBy(typeName(definition.items ?: JsonDefinition.EMPTY))
            }
            definition.type == null || definition.type == JsonType.NULL -> NOTHING
            else -> definition.type.asKotlinTypeName()
        }

        private fun register(definition: JsonDefinition, parent: RegisteredType? = null): RegisteredType {
            lookup(definition, parent)?.let { return it }
            val requestedName = if (definition.isPrimitive()) definition.type.primitiveName() else definition.typeName()
            val name = uniqueName(parent?.name ?: rootName, requestedName)
            return RegisteredType(name, definition.copy(title = name.simpleName), parent)
                .also { remember(definition, it) }
        }

        private fun uniqueName(scope: ClassName, requestedName: String): ClassName {
            var name = scope.nestedClass(requestedName)
            var suffix = 0
            while (name in allocatedTypes) {
                suffix++
                name = scope.nestedClass("$requestedName$suffix")
            }
            return name
        }

        private fun lookup(definition: JsonDefinition, parent: RegisteredType?): RegisteredType? =
            declarations[definition.source ?: definition]?.get(parent)

        private fun remember(definition: JsonDefinition, registered: RegisteredType) {
            val source = definition.source ?: definition
            declarations.getOrPut(source) { IdentityHashMap() }[registered.parent] = registered
            allocatedTypes += registered.name
            pending.addLast(registered)
        }
    }

    private class RegisteredType(
        val name: ClassName,
        val definition: JsonDefinition,
        val parent: RegisteredType? = null
    )

    private fun constantLiteral(definition: JsonDefinition): String = when (definition.type) {
        JsonType.STRING -> JsonPrimitive(definition.constant.toString()).toString()
        JsonType.INTEGER -> BigDecimal(definition.constant.toString()).toBigIntegerExact().toString()
        JsonType.NUMBER -> BigDecimal(definition.constant.toString()).toString()
        JsonType.BOOLEAN -> JsonPrimitive(definition.constant as Boolean).toString()
        JsonType.NULL, null -> "null"
        JsonType.OBJECT, JsonType.ARRAY -> error("Only primitive JSON constants are supported: $definition")
    }

    private fun JsonDefinition.typeName(): String = checkNotNull(title) { "Missing normalized model title: $this" }

    private fun JsonDefinition.enumConstantName(value: String?): String = when {
        value == null -> "${typeName().uppercase(Locale.US)}_NULL"
        type == JsonType.NUMBER -> "${typeName().uppercase(Locale.US)}_${value.sanitizedEnumName()}"
        else -> value.sanitizedEnumName()
    }

    private fun String.sanitizedEnumName(): String = uppercase(Locale.US).replace(Regex("[^A-Z0-9]+"), "_")
    private fun JsonType?.primitiveName(): String = when (this) {
        JsonType.STRING -> "String"
        JsonType.BOOLEAN -> "Boolean"
        JsonType.INTEGER -> "Long"
        JsonType.NUMBER -> "Number"
        else -> error("Cannot create a primitive union variant for $this")
    }

    private fun String?.asDoc(): String? = this?.trimIndent()?.takeIf { it.isNotBlank() }
}
