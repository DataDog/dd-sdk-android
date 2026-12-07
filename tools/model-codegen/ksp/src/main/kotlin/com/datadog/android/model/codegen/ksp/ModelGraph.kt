/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.model.codegen.ksp

import com.datadog.android.model.codegen.ConstantSpec
import com.datadog.android.model.codegen.EnumEntryModel
import com.datadog.android.model.codegen.ModelKind
import com.datadog.android.model.codegen.ModelSpec
import com.datadog.android.model.codegen.PropertyModel
import com.datadog.android.model.codegen.SupertypeModel
import com.google.devtools.ksp.getConstructors
import com.google.devtools.ksp.getVisibility
import com.google.devtools.ksp.processing.KSPLogger
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.symbol.ClassKind
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSAnnotation
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSDeclaration
import com.google.devtools.ksp.symbol.KSName
import com.google.devtools.ksp.symbol.KSPropertyDeclaration
import com.google.devtools.ksp.symbol.KSType
import com.google.devtools.ksp.symbol.Modifier
import com.google.devtools.ksp.symbol.Visibility
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.ParameterizedTypeName
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.STAR
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.WildcardTypeName
import com.squareup.kotlinpoet.ksp.toClassName
import com.squareup.kotlinpoet.ksp.toTypeName
import java.io.IOException
import java.io.StringReader

internal class ModelGraph(private val resolver: Resolver, private val logger: KSPLogger) {
    private data class Node(
        val declaration: KSClassDeclaration,
        var generateClass: Boolean,
        var json: Boolean,
        var constructorVisibility: KModifier
    )

    private val nodes = linkedMapOf<ClassName, Node>()
    private var invalid = false

    val origins: Map<ClassName, KSClassDeclaration>
        get() = nodes.mapValues { it.value.declaration }

    fun build(roots: List<KSClassDeclaration>): Map<ClassName, ModelSpec>? {
        roots.forEach { register(it, generateClass = false, json = false) }
        var previous: List<Pair<ClassName, Pair<Boolean, Boolean>>>
        do {
            previous = nodes.map { it.key to (it.value.generateClass to it.value.json) }
            nodes.values.toList().filter {
                it.json && it.declaration.classKind != ClassKind.ENUM_CLASS
            }.forEach { node ->
                properties(node.declaration).forEach { property ->
                    ensureType(property.type.resolve())
                }
                node.declaration.primaryConstructor?.parameters?.forEach { ensureType(it.type.resolve()) }
            }
        } while (previous != nodes.map { it.key to (it.value.generateClass to it.value.json) })

        nodes.values.filter { it.generateClass }.forEach { node ->
            val name = requestedName(node)
            if (name.isNotEmpty() && !isSimpleName(name)) {
                error(
                    "@ModelCodegen name must be a simple Kotlin class name, not a package or qualified name: $name.",
                    node.declaration
                )
            }
        }
        if (invalid) return null

        val names = nodes.mapValues { (_, node) -> targetName(node) }
        if (names.values.distinct().size != names.size) {
            error("Generated model names collide. Rename the conflicting templates.", roots.first())
        }
        nodes.values.filter { it.generateClass }.forEach { node ->
            val target = names.getValue(node.declaration.toClassName())
            if (target in nodes) {
                error(
                    "Generated class ${target.canonicalName} collides with a source model. " +
                        "Choose a different @ModelCodegen name.",
                    node.declaration
                )
            }
        }
        if (invalid) return null
        val result = nodes.values.map { node -> createModel(node, names) }.associateBy { it.targetName }.toMutableMap()

        // Existing JSON-only models keep their actual source property types. A type that also has
        // a generated builder implementation therefore needs a separate adapter for its original.
        val pending = java.util.ArrayDeque<ClassName>()
        result.values.filter { !it.generateClass && it.json }.forEach { pending.add(it.targetName) }
        val visited = mutableSetOf<ClassName>()
        while (pending.isNotEmpty()) {
            val name = pending.removeFirst()
            if (!visited.add(name)) continue
            val sourceNode = nodes[name]
            val model = if (sourceNode?.generateClass == true) {
                createModel(sourceNode.copy(generateClass = false, json = true), emptyMap()).also { result[name] = it }
            } else {
                result[name]?.takeIf { !it.generateClass && it.json }
            } ?: continue
            model.properties.forEach { property -> referencedClasses(property.type).forEach { pending.add(it) } }
            model.variants.forEach { pending.add(it) }
        }
        return result.takeUnless { invalid }
    }

    private fun createModel(node: Node, names: Map<ClassName, ClassName>): ModelSpec {
        val declaration = node.declaration
        val sourceName = declaration.toClassName()
        val kind = kind(declaration)
        validateDeclaration(node, kind)
        val modelProperties = if (kind == ModelKind.ENUM) emptyList() else readProperties(node, names)
        validateProperties(node, modelProperties)
        return ModelSpec(
            doc = declaration.docString?.trimIndent()?.takeIf { it.isNotBlank() },
            sourceName = sourceName,
            targetName = if (node.generateClass) names.getValue(sourceName) else sourceName,
            kind = kind,
            generateClass = node.generateClass,
            json = node.json,
            visibility = if (Modifier.INTERNAL in declaration.modifiers) KModifier.INTERNAL else KModifier.PUBLIC,
            properties = modelProperties,
            enumEntries = if (kind == ModelKind.ENUM) readEnumEntries(declaration) else emptyList(),
            supertypes = readSupertypes(node, if (node.generateClass) names else emptyMap()),
            children = if (node.generateClass) {
                declaration.declarations.filterIsInstance<KSClassDeclaration>()
                    .filter { !it.isCompanionObject && it.classKind != ClassKind.ENUM_ENTRY }
                    .mapNotNull { names[it.toClassName()] }.toList()
            } else {
                emptyList()
            },
            variants = if (kind == ModelKind.SEALED_CLASS || kind == ModelKind.SEALED_INTERFACE) {
                declaration.getSealedSubclasses().mapNotNull {
                    if (node.generateClass) names[it.toClassName()] else it.toClassName()
                }.toList()
            } else {
                emptyList()
            },
            generateBuilder = node.generateClass,
            constructorVisibility = if (node.generateClass) node.constructorVisibility else KModifier.INTERNAL
        )
    }

    private fun referencedClasses(type: TypeName): List<ClassName> = when (type) {
        is ClassName -> listOf(type.copy(nullable = false) as ClassName)
        is ParameterizedTypeName -> listOf(type.rawType) + type.typeArguments.flatMap(::referencedClasses)
        is WildcardTypeName -> (type.inTypes + type.outTypes).flatMap(::referencedClasses)
        else -> emptyList()
    }

    private fun register(
        declaration: KSClassDeclaration,
        generateClass: Boolean,
        json: Boolean,
        inheritedConstructorVisibility: KModifier = KModifier.PRIVATE
    ) {
        if (declaration.classKind == ClassKind.ENUM_ENTRY || declaration.isCompanionObject) return
        val name = declaration.toClassName()
        val existing = nodes[name]
        val configuration = declaration.annotations.toList().findAnnotation("ModelCodegen")
        val builderEnabled = configuration?.argument("builder") as? Boolean ?: false
        val jsonEnabled = configuration?.argument("json") as? Boolean ?: false
        if (configuration != null && !builderEnabled && !jsonEnabled) {
            error("@ModelCodegen requires builder = true or json = true.", declaration)
        }
        val useBuilder = generateClass || builderEnabled
        val useJson = json || jsonEnabled
        val visibility = if (configuration == null) {
            inheritedConstructorVisibility
        } else {
            constructorVisibility(configuration, declaration)
        }
        if (existing != null && (!useBuilder || existing.generateClass) && (!useJson || existing.json) &&
            (!useBuilder || visibility == existing.constructorVisibility)
        ) {
            return
        }
        val node = existing ?: Node(declaration, useBuilder, useJson, visibility).also { nodes[name] = it }
        node.generateClass = node.generateClass || useBuilder
        node.json = node.json || useJson
        if (useBuilder) node.constructorVisibility = visibility
        // Generated templates own the nested tree; JSON-only roots also process nested declarations.
        declaration.declarations.filterIsInstance<KSClassDeclaration>()
            .filter { !it.isCompanionObject && it.classKind != ClassKind.ENUM_ENTRY }
            .forEach { register(it, node.generateClass, node.json, node.constructorVisibility) }
        if (Modifier.SEALED in declaration.modifiers) {
            declaration.getSealedSubclasses().forEach {
                register(it, node.generateClass, node.json, node.constructorVisibility)
            }
        }
    }

    private fun constructorVisibility(annotation: KSAnnotation, declaration: KSClassDeclaration): KModifier {
        val value = annotation.argument("constructorVisibility") ?: return KModifier.PRIVATE
        val name = when (value) {
            is KSType -> value.declaration.simpleName.asString()
            is KSDeclaration -> value.simpleName.asString()
            is KSName -> value.asString().substringAfterLast('.')
            is Enum<*> -> value.name
            else -> value.toString().substringAfterLast('.')
        }
        return when (name) {
            "PRIVATE" -> KModifier.PRIVATE
            "INTERNAL" -> KModifier.INTERNAL
            "PUBLIC" -> KModifier.PUBLIC
            else -> {
                error("Unsupported @ModelCodegen constructor visibility: $value.", declaration)
                KModifier.PRIVATE
            }
        }
    }

    private fun ensureType(type: KSType) {
        type.arguments.forEach { it.type?.resolve()?.let(::ensureType) }
        val declaration = type.declaration as? KSClassDeclaration ?: return
        val name = declaration.toClassName()
        if (name.canonicalName in scalarTypes || name.canonicalName in collectionTypes ||
            name.canonicalName.startsWith("com.google.gson.")
        ) {
            return
        }
        nodes[name]?.let {
            register(declaration, it.generateClass, true, it.constructorVisibility)
            return
        }
        if (declaration.classKind == ClassKind.ENUM_CLASS || declaration.containingFile != null) {
            register(declaration, generateClass = false, json = true)
        } else {
            error(
                "No JSON codec for ${name.canonicalName}. " +
                    "Use a source model annotated with @ModelCodegen(json = true).",
                declaration
            )
        }
    }

    private fun targetName(node: Node): ClassName {
        if (!node.generateClass) return node.declaration.toClassName()
        val owner = node.declaration.parentDeclaration as? KSClassDeclaration
        val parent = owner?.let { nodes[it.toClassName()] }
        val requestedName = requestedName(node).takeIf { it.isNotEmpty() }
        return if (parent?.generateClass == true) {
            targetName(parent).nestedClass(requestedName ?: node.declaration.simpleName.asString())
        } else {
            val sourceName = node.declaration.toClassName()
            ClassName(sourceName.packageName, requestedName ?: (sourceName.simpleNames.joinToString("_") + "Impl"))
        }
    }

    private fun requestedName(node: Node): String =
        node.declaration.annotations.toList().findAnnotation("ModelCodegen")?.argument("name") as? String ?: ""

    private fun isSimpleName(name: String): Boolean =
        name.any { it != '_' } && '$' !in name && Character.isJavaIdentifierStart(name.first()) &&
            name.drop(1).all { Character.isJavaIdentifierPart(it) }

    private fun kind(declaration: KSClassDeclaration): ModelKind = when {
        declaration.classKind == ClassKind.ENUM_CLASS -> ModelKind.ENUM
        declaration.classKind == ClassKind.OBJECT -> ModelKind.OBJECT
        Modifier.SEALED in declaration.modifiers && declaration.classKind == ClassKind.INTERFACE ->
            ModelKind.SEALED_INTERFACE
        Modifier.SEALED in declaration.modifiers -> ModelKind.SEALED_CLASS
        else -> ModelKind.CLASS
    }

    private fun validateDeclaration(node: Node, kind: ModelKind) {
        val declaration = node.declaration
        if (declaration.typeParameters.isNotEmpty()) error("Generic model declarations are not supported.", declaration)
        if (Modifier.INNER in
            declaration.modifiers
        ) {
            error("Inner classes require an enclosing instance and are not supported.", declaration)
        }
        if (declaration.classKind == ClassKind.INTERFACE && kind != ModelKind.SEALED_INTERFACE) {
            error("Only sealed interfaces can be generated or serialized.", declaration)
        }
        if (Modifier.ABSTRACT in declaration.modifiers && kind == ModelKind.CLASS) {
            error("Abstract model classes must be sealed.", declaration)
        }
        val constructor = declaration.primaryConstructor
        if (kind == ModelKind.CLASS && constructor == null &&
            declaration.getConstructors().any { it.parameters.isNotEmpty() }
        ) {
            error("Models must have a primary constructor.", declaration)
        }
        if (constructor?.parameters?.any { !it.isVal && !it.isVar } == true) {
            error("Model primary-constructor parameters must be val/var properties.", declaration)
        }
        if ((kind == ModelKind.SEALED_CLASS || kind == ModelKind.SEALED_INTERFACE) &&
            constructor?.parameters?.isNotEmpty() == true
        ) {
            error(
                "Sealed model roots cannot have constructor parameters; put data in the concrete variants.",
                declaration
            )
        }
        if (!node.generateClass && node.json) {
            var owner: KSDeclaration? = declaration
            while (owner is KSClassDeclaration) {
                if (owner.getVisibility() == Visibility.PRIVATE || owner.getVisibility() == Visibility.PROTECTED) {
                    error(
                        "JSON-only models must be accessible to a generated adapter; " +
                            "use internal instead of private/protected.",
                        declaration
                    )
                    break
                }
                owner = owner.parentDeclaration
            }
            if (kind == ModelKind.CLASS &&
                constructor?.getVisibility() in setOf(Visibility.PRIVATE, Visibility.PROTECTED)
            ) {
                error("JSON-only model constructors must be accessible to the generated adapter.", declaration)
            }
        }
    }

    private fun readProperties(node: Node, names: Map<ClassName, ClassName>): List<PropertyModel> {
        val declaration = node.declaration
        val declared = declaration.declarations.filterIsInstance<KSPropertyDeclaration>().associateBy {
            it.simpleName.asString()
        }
        val result = declaration.primaryConstructor?.parameters.orEmpty().mapNotNull { parameter ->
            val name = parameter.name?.asString() ?: return@mapNotNull null
            val property = declared[name]
            val annotations = parameter.annotations.toList() + property?.annotations.orEmpty().toList()
            if (!node.generateClass && property != null &&
                (
                    property.getVisibility() in setOf(Visibility.PRIVATE, Visibility.PROTECTED) ||
                        property.getter?.modifiers?.any { it == Modifier.PRIVATE || it == Modifier.PROTECTED } == true
                    )
            ) {
                error("JSON properties must have accessible getters: $name.", property)
            }
            readProperty(name, parameter.type.resolve(), property, annotations, true, node, names)
        }.toMutableList()
        declared.values.filter { property ->
            result.none { it.name == property.simpleName.asString() } &&
                (
                    property.hasAnnotation("JsonConstant") || Modifier.ABSTRACT in property.modifiers ||
                        (declaration.classKind == ClassKind.INTERFACE && Modifier.SEALED in declaration.modifiers)
                    )
        }.forEach { property ->
            result +=
                readProperty(
                    property.simpleName.asString(),
                    property.type.resolve(),
                    property,
                    property.annotations.toList(),
                    false,
                    node,
                    names
                )
        }
        return result
    }

    private fun readProperty(
        name: String,
        type: KSType,
        property: KSPropertyDeclaration?,
        annotations: List<KSAnnotation>,
        constructorParameter: Boolean,
        node: Node,
        names: Map<ClassName, ClassName>
    ): PropertyModel {
        val constantAnnotation = annotations.findAnnotation("JsonConstant")
        val constant = constantAnnotation?.let {
            ConstantSpec(it.argument("json") as String, it.argument("required") as? Boolean ?: true)
        }
        constant?.let { validateLiteral(it.json, property ?: node.declaration) }
        return PropertyModel(
            name = name,
            jsonName = annotations.findAnnotation("JsonName")?.argument("value") as? String ?: name,
            type = if (node.generateClass) rewrite(type.toTypeName(), names) else type.toTypeName(),
            doc = property?.docString?.trimIndent()?.takeIf { it.isNotBlank() },
            mutable = property?.isMutable ?: false,
            additionalProperties = annotations.findAnnotation("AdditionalProperties") != null,
            jsonValue = annotations.findAnnotation("JsonValue") != null,
            constant = constant,
            constructorParameter = constructorParameter,
            abstract =
                property != null &&
                    (Modifier.ABSTRACT in property.modifiers || node.declaration.classKind == ClassKind.INTERFACE),
            overrides = property != null && Modifier.OVERRIDE in property.modifiers
        )
    }

    private fun validateProperties(node: Node, properties: List<PropertyModel>) {
        val declaration = node.declaration
        if (properties.count { it.additionalProperties } >
            1
        ) {
            error("Only one @AdditionalProperties map is allowed per model.", declaration)
        }
        properties.filter { it.additionalProperties }.forEach { property ->
            val type = property.type as? ParameterizedTypeName
            if (type == null || type.rawType.canonicalName !in mapTypes || type.isNullable ||
                type.typeArguments.firstOrNull()?.copy(nullable = false)?.toString() != "kotlin.String" ||
                type.typeArguments.firstOrNull()?.isNullable == true
            ) {
                error("@AdditionalProperties requires a non-null Map<String, V> or MutableMap<String, V>.", declaration)
            }
            if (property.constant != null || property.jsonValue || !property.constructorParameter) {
                error("@AdditionalProperties must be an ordinary constructor property.", declaration)
            }
        }
        val values = properties.filter { it.jsonValue }
        if (values.isNotEmpty() &&
            (
                values.size != 1 || properties.size != 1 || values.single().additionalProperties ||
                    values.single().constant != null
                )
        ) {
            error(
                "@JsonValue requires exactly one constructor property and cannot be combined with constants or extras.",
                declaration
            )
        }
        val names = properties.filterNot { it.additionalProperties }.map { it.jsonName }
        if (names.distinct().size != names.size) error("Declared JSON field names must be unique.", declaration)
        properties.filter { it.constant != null }.forEach { property ->
            val rawName = (property.type.copy(nullable = false) as? ClassName)?.canonicalName
            if (rawName !in
                scalarTypes - "kotlin.Any"
            ) {
                error("@JsonConstant supports primitive or null properties only.", declaration)
            }
            if (property.constant!!.json.trim() == "null" &&
                !property.type.isNullable
            ) {
                error("A null @JsonConstant requires a nullable property.", declaration)
            }
            validateConstantType(property, declaration)
        }
    }

    private fun readEnumEntries(declaration: KSClassDeclaration): List<EnumEntryModel> =
        declaration.declarations.filterIsInstance<KSClassDeclaration>().filter {
            it.classKind == ClassKind.ENUM_ENTRY
        }.map { entry ->
            val literal = entry.annotations.toList().findAnnotation("JsonEnumValue")?.argument("json") as? String
                ?: JsonPrimitive(
                    entry.annotations.toList().findAnnotation("JsonName")?.argument("value") as? String
                        ?: entry.simpleName.asString()
                ).toString()
            validateLiteral(literal, entry)
            EnumEntryModel(entry.simpleName.asString(), literal)
        }.toList()

    private fun readSupertypes(node: Node, names: Map<ClassName, ClassName>): List<SupertypeModel> =
        node.declaration.superTypes.mapNotNull { reference ->
            val declaration = reference.resolve().declaration as? KSClassDeclaration ?: return@mapNotNull null
            if (declaration.qualifiedName?.asString() in
                setOf("kotlin.Any", "kotlin.Enum", "java.lang.Enum")
            ) {
                return@mapNotNull null
            }
            val sourceName = declaration.toClassName()
            val target = names[sourceName]
            if (node.generateClass && target == null) {
                error(
                    "Generated model supertypes must belong to the generated hierarchy: ${sourceName.canonicalName}.",
                    node.declaration
                )
            }
            if (node.generateClass && target != null && Modifier.SEALED !in declaration.modifiers) {
                error("Generated model inheritance is supported only through sealed roots.", node.declaration)
            }
            SupertypeModel(target ?: sourceName, declaration.classKind == ClassKind.INTERFACE)
        }.toList()

    private fun validateLiteral(json: String, declaration: KSDeclaration): Boolean {
        try {
            JsonReader(StringReader(json)).use { reader ->
                reader.isLenient = false
                when (reader.peek()) {
                    JsonToken.STRING, JsonToken.NUMBER -> reader.nextString()
                    JsonToken.BOOLEAN -> reader.nextBoolean()
                    JsonToken.NULL -> reader.nextNull()
                    else -> throw IllegalArgumentException("Expected a primitive or null literal")
                }
                require(reader.peek() == JsonToken.END_DOCUMENT)
            }
            return true
        } catch (_: IllegalArgumentException) {
            error("Invalid JSON primitive/null literal: $json", declaration)
        } catch (_: IllegalStateException) {
            error("Invalid JSON primitive/null literal: $json", declaration)
        } catch (_: IOException) {
            error("Invalid JSON primitive/null literal: $json", declaration)
        }
        return false
    }

    private fun validateConstantType(property: PropertyModel, declaration: KSDeclaration) {
        val literal = property.constant!!.json
        if (!validateLiteral(literal, declaration)) return
        val value = JsonParser.parseString(literal)
        if (value.isJsonNull) return
        val primitive = value.asJsonPrimitive
        val type = (property.type.copy(nullable = false) as? ClassName)?.canonicalName
        val valid = try {
            when (type) {
                "kotlin.String" -> primitive.isString
                "kotlin.Char" -> primitive.isString && primitive.asString.length == 1
                "kotlin.Boolean" -> primitive.isBoolean
                "kotlin.Byte" ->
                    primitive.isNumber &&
                        primitive.asBigDecimal.toBigIntegerExact().intValueExact() in Byte.MIN_VALUE..Byte.MAX_VALUE
                "kotlin.Short" ->
                    primitive.isNumber &&
                        primitive.asBigDecimal.toBigIntegerExact().intValueExact() in Short.MIN_VALUE..Short.MAX_VALUE
                "kotlin.Int" ->
                    primitive.isNumber &&
                        primitive.asBigDecimal.toBigIntegerExact().intValueExact().let { true }
                "kotlin.Long" ->
                    primitive.isNumber &&
                        primitive.asBigDecimal.toBigIntegerExact().longValueExact().let { true }
                "kotlin.Float" -> primitive.isNumber && primitive.asFloat.isFinite()
                "kotlin.Double" -> primitive.isNumber && primitive.asDouble.isFinite()
                "kotlin.Number" -> primitive.isNumber
                else -> false
            }
        } catch (_: ArithmeticException) {
            false
        } catch (_: NumberFormatException) {
            false
        }
        if (!valid) {
            error(
                "@JsonConstant literal $literal does not match property ${property.name}: ${property.type}.",
                declaration
            )
        }
    }

    private fun rewrite(type: TypeName, names: Map<ClassName, ClassName>): TypeName = when (type) {
        is ClassName -> (
            names[
                type.copy(
                    nullable = false
                )
            ] ?: type
            ).copy(nullable = type.isNullable, annotations = type.annotations)
        is ParameterizedTypeName -> (
            (names[type.rawType] ?: type.rawType).parameterizedBy(
                type.typeArguments.map {
                    rewrite(it, names)
                }
            )
            )
            .copy(nullable = type.isNullable, annotations = type.annotations)
        is WildcardTypeName -> when {
            type == STAR -> STAR
            type.inTypes.isNotEmpty() -> WildcardTypeName.consumerOf(rewrite(type.inTypes.single(), names))
            else -> WildcardTypeName.producerOf(rewrite(type.outTypes.single(), names))
        }
        else -> type
    }

    private fun properties(declaration: KSClassDeclaration): List<KSPropertyDeclaration> {
        val constructorNames = declaration.primaryConstructor?.parameters.orEmpty().mapNotNull {
            it.name?.asString()
        }.toSet()
        return declaration.declarations.filterIsInstance<KSPropertyDeclaration>().filter {
            it.simpleName.asString() in constructorNames || it.hasAnnotation("JsonConstant") ||
                Modifier.ABSTRACT in it.modifiers || declaration.classKind == ClassKind.INTERFACE
        }.toList()
    }

    private fun error(message: String, declaration: KSDeclaration) {
        invalid = true
        logger.error(message, declaration)
    }

    private fun KSAnnotated.hasAnnotation(name: String): Boolean = annotations.any { it.isAnnotation(name) }
    private fun List<KSAnnotation>.findAnnotation(name: String): KSAnnotation? = firstOrNull { it.isAnnotation(name) }
    private fun KSAnnotation.isAnnotation(name: String): Boolean =
        annotationType.resolve().declaration.qualifiedName?.asString() ==
            "com.datadog.android.model.codegen.annotations.$name"
    private fun KSAnnotation.argument(name: String): Any? = arguments.firstOrNull { it.name?.asString() == name }?.value

    private companion object {
        val mapTypes = setOf("kotlin.collections.Map", "kotlin.collections.MutableMap")
        val collectionTypes =
            mapTypes +
                setOf(
                    "kotlin.collections.List",
                    "kotlin.collections.MutableList",
                    "kotlin.collections.Set",
                    "kotlin.collections.MutableSet"
                )
        val scalarTypes =
            setOf(
                "kotlin.String",
                "kotlin.Boolean",
                "kotlin.Byte",
                "kotlin.Short",
                "kotlin.Int",
                "kotlin.Long",
                "kotlin.Float",
                "kotlin.Double",
                "kotlin.Number",
                "kotlin.Char",
                "kotlin.Any",
                "kotlin.Nothing"
            )
    }
}
