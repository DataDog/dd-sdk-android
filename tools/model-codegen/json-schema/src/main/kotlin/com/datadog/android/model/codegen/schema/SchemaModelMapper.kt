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
import java.util.Collections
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
        private val declarations = IdentityHashMap<JsonDefinition, MutableMap<DeclarationScope, RegisteredType>>()
        private val referencedDefinitions = Collections.newSetFromMap(IdentityHashMap<JsonDefinition, Boolean>())
        private val pending = ArrayDeque<RegisteredType>()
        private val registeredTypes = linkedMapOf<ClassName, RegisteredType>()
        private val models = linkedMapOf<ClassName, ModelSpec>()
        private lateinit var root: RegisteredType

        fun map(definition: JsonDefinition): Map<ClassName, ModelSpec> {
            require(definition.isObject() || definition.isUnion()) { "Top level type $definition is not supported" }
            collectReferences(definition)
            root = RegisteredType(
                name = ClassName(packageName, definition.typeName()),
                definition = definition,
                owner = null,
                supertype = null
            )
            remember(definition, root)
            while (pending.isNotEmpty()) {
                emit(pending.removeFirst())
            }
            val childrenByOwner = registeredTypes.values.groupBy { it.owner?.name }
            return models.mapValues { (name, model) ->
                model.copy(children = childrenByOwner[name].orEmpty().map { it.name })
            }
        }

        private fun collectReferences(definition: JsonDefinition, throughArray: Boolean = false) {
            val referenced = definition.referenced || throughArray
            if (referenced) referencedDefinitions += definition.source ?: definition
            definition.items?.let { collectReferences(it, throughArray = referenced) }
            definition.properties.orEmpty().values.forEach { collectReferences(it) }
            definition.oneOf.orEmpty().forEach { collectReferences(it) }
            (definition.additionalProperties as? JsonDefinition)?.let { collectReferences(it) }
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
            val supertypes = registered.supertype?.let {
                listOf(SupertypeModel(it.name, isInterface = false))
            }.orEmpty()
            val properties = definition.properties.orEmpty().map { (wireName, property) ->
                val constant = property.constant != null
                val type = typeName(property, registered).copy(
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
                val value = if (additional.isPrimitive()) {
                    additional.asKotlinTypeName()
                } else {
                    ANY.copy(
                        nullable = true
                    )
                }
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
                register(option, owner = registered, supertype = registered).name
            }.distinct()
            return model(
                name,
                ModelKind.SEALED_CLASS,
                definition.description,
                emptyList(),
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
                    type = registered.definition.asKotlinTypeName(),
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
            supertypes = listOf(SupertypeModel(checkNotNull(registered.supertype).name, isInterface = false))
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
            children = emptyList(),
            variants = variants,
            doc = description.asDoc(),
            generateBuilder = config.builder,
            constructorVisibility = constructorVisibility
        )

        private fun typeName(definition: JsonDefinition, owner: RegisteredType): TypeName = when {
            definition.isEnum() || definition.isUnion() || definition.isObject() -> register(definition, owner).name
            definition.type == JsonType.ARRAY -> {
                val collection = if (definition.uniqueItems == true) SET else LIST
                collection.parameterizedBy(typeName(definition.items ?: JsonDefinition.EMPTY, owner))
            }
            definition.type == null || definition.type == JsonType.NULL -> NOTHING
            else -> definition.asKotlinTypeName()
        }

        private fun register(
            definition: JsonDefinition,
            owner: RegisteredType,
            supertype: RegisteredType? = null
        ): RegisteredType {
            val source = definition.source ?: definition
            val declarationOwner = if (supertype == null && source in referencedDefinitions) root else owner
            val scope = DeclarationScope(declarationOwner.name, supertype?.name)
            declarations[source]?.get(scope)?.let { return it }
            val requestedName = if (definition.isPrimitive()) definition.primitiveName() else definition.typeName()
            val name = uniqueName(declarationOwner.name, requestedName)
            return RegisteredType(name, definition.copy(title = name.simpleName), declarationOwner, supertype)
                .also { remember(definition, it) }
        }

        private fun uniqueName(scope: ClassName, requestedName: String): ClassName {
            var name = scope.nestedClass(requestedName)
            var suffix = 0
            while (name in registeredTypes || (config.json && name.simpleName == "JsonAdapter")) {
                suffix++
                name = scope.nestedClass("$requestedName$suffix")
            }
            return name
        }

        private fun remember(definition: JsonDefinition, registered: RegisteredType) {
            val source = definition.source ?: definition
            val scope = DeclarationScope(registered.owner?.name, registered.supertype?.name)
            declarations.getOrPut(source) { mutableMapOf() }[scope] = registered
            registeredTypes[registered.name] = registered
            pending.addLast(registered)
        }
    }

    private class RegisteredType(
        val name: ClassName,
        val definition: JsonDefinition,
        val owner: RegisteredType?,
        val supertype: RegisteredType?
    )

    // Sharing a schema declaration must not change its enclosing class or sealed superclass.
    private data class DeclarationScope(val owner: ClassName?, val supertype: ClassName?)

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
    private fun JsonDefinition.primitiveName(): String = when (type) {
        JsonType.STRING -> "String"
        JsonType.BOOLEAN -> "Boolean"
        JsonType.INTEGER -> if (format == "int32") "Int" else "Long"
        JsonType.NUMBER -> "Number"
        else -> error("Cannot create a primitive union variant for $this")
    }

    private fun String?.asDoc(): String? = this?.trimIndent()?.takeIf { it.isNotBlank() }
}
