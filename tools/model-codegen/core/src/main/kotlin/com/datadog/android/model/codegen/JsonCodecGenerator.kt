/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.model.codegen

import com.google.gson.JsonParser
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.NameAllocator
import com.squareup.kotlinpoet.ParameterizedTypeName
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.STRING
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.TypeSpec
import com.squareup.kotlinpoet.WildcardTypeName
import com.squareup.kotlinpoet.jvm.throws

/** Emits explicit Gson tree codecs; it never asks Gson to reflect over a model. */
class JsonCodecGenerator(private val jsonSupportName: ClassName) {
    fun generate(model: ModelSpec, models: Map<ClassName, ModelSpec>): TypeSpec {
        validate(model)
        val adapter = TypeSpec.objectBuilder(adapterName(model)).addModifiers(model.visibility)
        adapter.addFunction(stringReader(model))
        when (model.kind) {
            ModelKind.SEALED_CLASS, ModelKind.SEALED_INTERFACE -> {
                adapter.addFunction(unionWriter(model, models))
                adapter.addFunction(unionReader(model, models))
            }
            ModelKind.ENUM -> {
                adapter.addFunction(enumWriter(model))
                adapter.addFunction(enumReader(model))
            }
            else -> {
                val scalar = model.properties.singleOrNull { it.jsonValue }
                if (scalar != null) {
                    adapter.addFunction(valueWriter(model, scalar, models))
                    adapter.addFunction(valueReader(model, scalar, models))
                } else {
                    if (model.properties.any { it.additionalProperties }) {
                        adapter.addProperty(
                            PropertySpec.builder(
                                "reservedNames",
                                ClassName("kotlin.collections", "Set").parameterizedBy(STRING),
                                KModifier.PRIVATE
                            )
                                .initializer(reservedNames(model))
                                .build()
                        )
                    }
                    adapter.addFunction(objectWriter(model, models))
                    adapter.addFunction(objectReader(model, models))
                    adapter.addFunction(objectElementReader(model))
                }
            }
        }
        return adapter.build()
    }

    fun addMembers(
        generated: TypeSpec.Builder,
        companion: TypeSpec.Builder,
        model: ModelSpec,
        models: Map<ClassName, ModelSpec>
    ) {
        val writer = FunSpec.builder("toJson").returns(jsonElement)
            .addStatement("return %T.toJson(this)", adapterName(model))
        if (model.kind == ModelKind.SEALED_CLASS) writer.addModifiers(KModifier.OPEN)
        if (model.supertypes.any { models[it.name]?.let { parent -> parent.generateClass && parent.json } == true }) {
            writer.addModifiers(KModifier.OVERRIDE)
        }
        generated.addFunction(writer.build())
        companion.addFunction(
            reader("fromJson", model).addParameter("json", STRING)
                .addStatement("return %T.fromJson(json)", adapterName(model)).build()
        )
        if (model.kind in setOf(ModelKind.CLASS, ModelKind.OBJECT) && model.properties.none { it.jsonValue }) {
            companion.addFunction(
                reader("fromJsonObject", model).addParameter("json", jsonObject)
                    .addStatement("return %T.fromJsonObject(json)", adapterName(model)).build()
            )
        }
        companion.addFunction(
            reader("fromJsonElement", model).addParameter("json", jsonElement)
                .addStatement("return %T.fromJsonElement(json)", adapterName(model)).build()
        )
    }

    private fun validate(model: ModelSpec) {
        val properties = model.properties.filterNot { it.abstract }
        require(properties.count { it.additionalProperties } <= 1) {
            "${model.sourceName}: only one additional-properties property is allowed."
        }
        properties.singleOrNull { it.additionalProperties }?.let { property ->
            require(!property.type.isNullable && rawName(property.type) in mapTypes) {
                "${model.sourceName}.${property.name}: additional properties require a non-null Map<String, V>."
            }
            mapValue(property.type)
            require(!property.jsonValue && property.constant == null) {
                "${model.sourceName}.${property.name}: additional properties cannot also be a constant or JSON value."
            }
        }
        val scalars = properties.filter { it.jsonValue }
        require(scalars.isEmpty() || (scalars.size == 1 && properties.size == 1 && scalars.single().constant == null)) {
            "${model.sourceName}: a JSON value requires exactly one non-constant property."
        }
        val names = properties.filterNot { it.additionalProperties }.map { it.jsonName }
        require(names.size == names.distinct().size) { "${model.sourceName}: duplicate JSON property names." }
        properties.mapNotNull { it.constant }.forEach { constant ->
            require(JsonParser.parseString(constant.json).let { it.isJsonPrimitive || it.isJsonNull }) {
                "${model.sourceName}: constants support only primitive or null JSON literals."
            }
        }
    }

    private fun stringReader(model: ModelSpec): FunSpec = reader("fromJson", model)
        .addParameter("json", STRING)
        .addStatement("return fromJsonElement(%T.parseString(json))", jsonParser)
        .build()

    private fun objectElementReader(model: ModelSpec): FunSpec {
        val function = reader("fromJsonElement", model).addParameter("json", jsonElement)
        function.beginControlFlow("try")
            .addStatement("return fromJsonObject(json.asJsonObject)")
        wrapExceptions(function, model, listOf(illegalState))
        return function.build()
    }

    private fun objectWriter(model: ModelSpec, models: Map<ClassName, ModelSpec>): FunSpec {
        val function = writer(model).addStatement("val json = %T()", jsonObject)
        model.properties.filterNot { it.abstract || it.additionalProperties }.forEach { property ->
            val value = code("value.%N", property.name)
            when {
                property.constant != null -> function.addStatement(
                    "json.add(%S, %L)",
                    property.jsonName,
                    jsonLiteral(property.constant.json)
                )
                isNothing(property.type) -> function.addStatement(
                    "json.add(%S, %T.INSTANCE)",
                    property.jsonName,
                    jsonNull
                )
                property.type.isNullable -> {
                    function.beginControlFlow("%L?.let { propertyValue ->", value)
                    function.addStatement(
                        "json.add(%S, %L)",
                        property.jsonName,
                        writeValue(property.type.copy(nullable = false), code("propertyValue"), models)
                    )
                    function.endControlFlow()
                }
                else -> function.addStatement(
                    "json.add(%S, %L)",
                    property.jsonName,
                    writeValue(property.type, value, models)
                )
            }
        }
        model.properties.singleOrNull { it.additionalProperties }?.let { extras ->
            val valueType = mapValue(extras.type)
            function.beginControlFlow("for ((key, extraValue) in value.%N)", extras.name)
            function.beginControlFlow("if (key !in %T.reservedNames)", adapterName(model))
            function.addStatement("json.add(key, %L)", writeValue(valueType, code("extraValue"), models))
            function.endControlFlow().endControlFlow()
        }
        return function.addStatement("return json").build()
    }

    private fun objectReader(model: ModelSpec, models: Map<ClassName, ModelSpec>): FunSpec {
        val function = reader("fromJsonObject", model).addParameter("json", jsonObject)
        function.beginControlFlow("try")
        val properties = model.properties.filterNot { it.abstract }
        val names = NameAllocator().apply { newName("json") }
        val propertyNames = properties.associate { it.name to names.newName(it.name) }
        properties.filterNot { it.additionalProperties }.forEach { property ->
            val getter = code("json.get(%S)", property.jsonName)
            val parsed = when {
                property.constant != null && isNothing(property.type) -> code("null")
                property.constant != null && JsonParser.parseString(property.constant.json).isJsonNull -> getter
                property.constant != null && !property.constant.required -> code(
                    "%L?.let { element -> %L }",
                    getter,
                    readValue(property.type.copy(nullable = false), code("element"), models)
                )
                property.constant != null -> readValue(
                    property.type.copy(nullable = false),
                    getter,
                    models
                )
                else -> readProperty(property, getter, models)
            }
            function.addStatement("val %N = %L", propertyNames.getValue(property.name), parsed)
        }
        properties.singleOrNull { it.additionalProperties }?.let { extras ->
            val valueType = mapValue(extras.type)
            val name = propertyNames.getValue(extras.name)
            val keyName = names.newName("key")
            val elementName = names.newName("element")
            function.addStatement("val %N = mutableMapOf<%T, %T>()", name, STRING, valueType)
            function.beginControlFlow("for ((%N, %N) in json.entrySet())", keyName, elementName)
            function.beginControlFlow("if (%N !in %T.reservedNames)", keyName, adapterName(model))
            function.addStatement("%N[%N] = %L", name, keyName, readValue(valueType, code("%N", elementName), models))
            function.endControlFlow().endControlFlow()
        }
        properties.filterNot { it.additionalProperties }.forEach { property ->
            property.constant?.let { constant ->
                val name = propertyNames.getValue(property.name)
                if (!constant.required) function.beginControlFlow("if (%N != null)", name)
                val expected = constantValue(constant.json, property.type, models)
                val comparison = when {
                    JsonParser.parseString(constant.json).isJsonNull && !isNothing(property.type) ->
                        if (constant.required) {
                            code("%N?.isJsonNull == true", name)
                        } else {
                            code("%N.isJsonNull", name)
                        }
                    rawName(property.type) in setOf("kotlin.Number", "kotlin.Float", "kotlin.Double") &&
                        !JsonParser.parseString(constant.json).isJsonNull ->
                        code("%N.toDouble() == (%L).toDouble()", name, expected)
                    else -> code("%N == %L", name, expected)
                }
                function.addStatement("check(%L) { %S }", comparison, "Unexpected value for ${property.jsonName}")
                if (!constant.required) function.endControlFlow()
            }
        }
        function.addStatement(
            "return %L",
            construct(model) { property ->
                if (property.constant != null) {
                    constantValue(property.constant.json, property.type, models)
                } else {
                    code("%N", propertyNames.getValue(property.name))
                }
            }
        )
        wrapExceptions(function, model, listOf(illegalState, numberFormat, nullPointer))
        return function.build()
    }

    private fun valueWriter(model: ModelSpec, property: PropertyModel, models: Map<ClassName, ModelSpec>): FunSpec =
        writer(model)
            .addStatement(
                "return %L",
                writeValue(property.type, code("value.%N", property.name), models)
            )
            .build()

    private fun valueReader(model: ModelSpec, property: PropertyModel, models: Map<ClassName, ModelSpec>): FunSpec {
        val function = reader("fromJsonElement", model).addParameter("json", jsonElement)
        function.beginControlFlow("try")
        val kind = when (rawName(property.type)) {
            "kotlin.String", "kotlin.Char" -> "isString"
            "kotlin.Boolean" -> "isBoolean"
            in numberTypes -> "isNumber"
            else -> null
        }
        if (kind != null) {
            val nullable = if (property.type.isNullable) "json.isJsonNull || " else ""
            function.beginControlFlow("if (!(%L(json is %T && json.%L)))", nullable, jsonPrimitive, kind)
                .addStatement(
                    "throw %T(%S)",
                    jsonParseException,
                    "Unexpected JSON kind for ${model.targetName.simpleName}"
                )
                .endControlFlow()
        } else if (rawName(property.type) in collectionTypes) {
            function.beginControlFlow("if (!json.isJsonArray)")
                .addStatement(
                    "throw %T(%S)",
                    jsonParseException,
                    "Expected an array for ${model.targetName.simpleName}"
                )
                .endControlFlow()
        }
        val names = NameAllocator().apply { newName("json") }
        val name = names.newName(property.name)
        function.addStatement("val %N = %L", name, readValue(property.type, code("json"), models))
        function.addStatement("return %L", construct(model) { code("%N", name) })
        wrapExceptions(function, model, listOf(illegalState, numberFormat, unsupportedOperation, nullPointer))
        return function.build()
    }

    private fun enumWriter(model: ModelSpec): FunSpec {
        require(model.enumEntries.isNotEmpty()) { "${model.sourceName}: an enum must have entries." }
        val function = writer(model).beginControlFlow("return when (value)")
        model.enumEntries.forEach { entry ->
            function.addStatement("%T.%N -> %L", model.targetName, entry.name, jsonLiteral(entry.json))
        }
        return function.endControlFlow().build()
    }

    private fun enumReader(model: ModelSpec): FunSpec {
        val function = reader("fromJsonElement", model).addParameter("json", jsonElement)
        model.enumEntries.firstOrNull { JsonParser.parseString(it.json).isJsonNull }?.let { entry ->
            function.beginControlFlow("if (json.isJsonNull)")
                .addStatement("return %T.%N", model.targetName, entry.name)
                .endControlFlow()
        }
        function.addStatement("val value = json.asString")
        function.beginControlFlow("return when (value)")
        model.enumEntries.filterNot { JsonParser.parseString(it.json).isJsonNull }.forEach { entry ->
            function.addStatement(
                "%S -> %T.%N",
                JsonParser.parseString(entry.json).asString,
                model.targetName,
                entry.name
            )
        }
        function.addStatement(
            "else -> throw %T(%S + value)",
            noSuchElement,
            "Unknown ${model.targetName.simpleName} value: "
        )
        return function.endControlFlow().build()
    }

    private fun unionReader(model: ModelSpec, models: Map<ClassName, ModelSpec>): FunSpec {
        require(model.variants.isNotEmpty()) { "${model.sourceName}: a JSON union needs concrete subclasses." }
        val function = reader("fromJsonElement", model).addParameter("json", jsonElement)
            .addStatement("val errors = mutableListOf<%T>()", jsonParseException)
        model.variants.forEach { variant ->
            function.beginControlFlow("try")
                .addStatement("return %T.fromJsonElement(json)", adapterName(requireModel(variant, models)))
                .nextControlFlow("catch (error: %T)", jsonParseException)
                .addStatement("errors.add(error)")
                .endControlFlow()
        }
        function.addStatement(
            "throw %T(%S + errors.joinToString(%S) { it.message.orEmpty() })",
            jsonParseException,
            "Unable to parse JSON into ${model.targetName.simpleName}: ",
            "; "
        )
        return function.build()
    }

    private fun readProperty(property: PropertyModel, getter: CodeBlock, models: Map<ClassName, ModelSpec>): CodeBlock {
        if (isNothing(property.type)) return code("null")
        val enum = modelFor(property.type, models)?.takeIf { it.kind == ModelKind.ENUM }
        if (enum != null && enum.enumEntries.any { JsonParser.parseString(it.json).isJsonNull }) {
            return code("%T.fromJsonElement(%L ?: %T.INSTANCE)", adapterName(enum), getter, jsonNull)
        }
        if (property.type.isNullable) {
            return code(
                "%L?.let { element -> %L }",
                getter,
                readValue(property.type.copy(nullable = false), code("element"), models)
            )
        }
        return readValue(property.type, getter, models)
    }

    private fun unionWriter(model: ModelSpec, models: Map<ClassName, ModelSpec>): FunSpec {
        val function = writer(model).beginControlFlow("return when (value)")
        model.variants.forEach { variant ->
            val child = requireModel(variant, models)
            function.addStatement("is %T -> %T.toJson(value)", child.targetName, adapterName(child))
        }
        return function.endControlFlow().build()
    }

    private fun writeValue(
        type: TypeName,
        value: CodeBlock,
        models: Map<ClassName, ModelSpec>,
        depth: Int = 0
    ): CodeBlock {
        val resolved = unproject(type)
        if (isNothing(resolved)) return code("%T.INSTANCE", jsonNull)
        if (rawName(resolved) == "kotlin.Any") return code("%T.toJsonElement(%L)", jsonSupportName, value)
        if (resolved.isNullable) {
            val itemName = "jsonNonNullValue$depth"
            return code(
                "%L?.let { %N -> %L } ?: %T.INSTANCE",
                value,
                itemName,
                writeValue(resolved.copy(nullable = false), code("%N", itemName), models, depth + 1),
                jsonNull
            )
        }
        val name = rawName(resolved)
        return when {
            name in primitiveTypes -> code("%T(%L)", jsonPrimitive, value)
            name in gsonTypes -> value
            name in collectionTypes -> {
                val item = collectionItem(resolved)
                val itemName = "jsonItem$depth"
                code(
                    "%T().apply { for (%N in %L) add(%L) }",
                    jsonArray,
                    itemName,
                    value,
                    writeValue(item, code("%N", itemName), models, depth + 1)
                )
            }
            name in mapTypes -> {
                val item = mapValue(resolved)
                val keyName = "jsonKey$depth"
                val itemName = "jsonMapValue$depth"
                code(
                    "%T().apply { for ((%N, %N) in %L) add(%N, %L) }",
                    jsonObject,
                    keyName,
                    itemName,
                    value,
                    keyName,
                    writeValue(item, code("%N", itemName), models, depth + 1)
                )
            }
            else -> code("%T.toJson(%L)", adapterName(requireModel(resolved, models)), value)
        }
    }

    private fun readValue(type: TypeName, json: CodeBlock, models: Map<ClassName, ModelSpec>): CodeBlock {
        val resolved = unproject(type)
        if (isNothing(resolved)) return code("null")
        if (rawName(resolved) == "kotlin.Any") return json
        if (resolved.isNullable) {
            return code(
                "if (%L.isJsonNull) null else %L",
                json,
                readValue(resolved.copy(nullable = false), json, models)
            )
        }
        return when (rawName(resolved)) {
            "kotlin.String" -> code("%L.asString", json)
            "kotlin.Char" -> code("%L.asString.single()", json)
            "kotlin.Boolean" -> code("%L.asBoolean", json)
            "kotlin.Byte" -> code("%L.asByte", json)
            "kotlin.Short" -> code("%L.asShort", json)
            "kotlin.Int" -> code("%L.asInt", json)
            "kotlin.Long" -> code("%L.asLong", json)
            "kotlin.Float" -> code("%L.asFloat", json)
            "kotlin.Double" -> code("%L.asDouble", json)
            "kotlin.Number" -> code("%L.asNumber", json)
            "com.google.gson.JsonElement" -> json
            "com.google.gson.JsonObject" -> code("%L.asJsonObject", json)
            "com.google.gson.JsonArray" -> code("%L.asJsonArray", json)
            "com.google.gson.JsonPrimitive" -> code("%L.asJsonPrimitive", json)
            "com.google.gson.JsonNull" -> code("%L.asJsonNull", json)
            in collectionTypes -> {
                val item = collectionItem(resolved)
                val collection = if (rawName(resolved) in setTypes) hashSet else arrayList
                code(
                    "%L.asJsonArray.mapTo(%T()) { element -> %L }",
                    json,
                    collection.parameterizedBy(item),
                    readValue(item, code("element"), models)
                )
            }
            in mapTypes -> {
                val item = mapValue(resolved)
                code(
                    "%L.asJsonObject.entrySet().associateTo(linkedMapOf<%T, %T>()) { entry -> entry.key to %L }",
                    json,
                    STRING,
                    item,
                    readValue(item, code("entry.value"), models)
                )
            }
            else -> code("%T.fromJsonElement(%L)", adapterName(requireModel(resolved, models)), json)
        }
    }

    private fun constantValue(json: String, type: TypeName, models: Map<ClassName, ModelSpec>): CodeBlock =
        if (JsonParser.parseString(json).isJsonNull) {
            code("null")
        } else {
            readValue(type.copy(nullable = false), jsonLiteral(json), models)
        }

    private fun construct(model: ModelSpec, value: (PropertyModel) -> CodeBlock): CodeBlock {
        if (model.kind == ModelKind.OBJECT) return code("%T", model.targetName)
        val result = CodeBlock.builder().add("%T(\n", model.targetName).indent()
        model.properties.filter {
            it.constructorParameter && !it.abstract && (!model.generateClass || it.constant == null)
        }
            .forEach { property -> result.add("%N = %L,\n", property.name, value(property)) }
        return result.unindent().add(")").build()
    }

    private fun reservedNames(model: ModelSpec): CodeBlock {
        val result = CodeBlock.builder().add("setOf<String>(")
        model.properties.filterNot { it.additionalProperties || it.abstract }.forEachIndexed { index, property ->
            if (index > 0) result.add(", ")
            result.add("%S", property.jsonName)
        }
        return result.add(")").build()
    }

    private fun wrapExceptions(function: FunSpec.Builder, model: ModelSpec, exceptions: List<ClassName>) {
        exceptions.forEach { exception ->
            function.nextControlFlow("catch (error: %T)", exception)
                .addStatement(
                    "throw %T(%S, error)",
                    jsonParseException,
                    "Unable to parse JSON into ${model.targetName.simpleName}"
                )
        }
        function.endControlFlow()
    }

    private fun reader(name: String, model: ModelSpec): FunSpec.Builder = FunSpec.builder(name)
        .addAnnotation(JvmStatic::class)
        .returns(model.targetName).throws(jsonParseException)

    private fun writer(model: ModelSpec): FunSpec.Builder = FunSpec.builder("toJson")
        .addAnnotation(JvmStatic::class)
        .addParameter("value", model.targetName)
        .returns(jsonElement)

    private fun modelFor(type: TypeName, models: Map<ClassName, ModelSpec>): ModelSpec? =
        (unproject(type).copy(nullable = false) as? ClassName)?.let { models[it] }

    private fun requireModel(type: TypeName, models: Map<ClassName, ModelSpec>): ModelSpec =
        requireNotNull(modelFor(type, models)?.takeIf { it.json }) {
            "No JSON codec for $type. Enable JSON generation for the model."
        }

    private fun mapValue(type: TypeName): TypeName {
        val map = type.copy(nullable = false) as? ParameterizedTypeName
        require(
            map != null && rawName(map) in mapTypes && map.typeArguments.size == 2 &&
                map.typeArguments.first().copy(nullable = false) == STRING && !map.typeArguments.first().isNullable
        ) {
            "JSON maps require String keys: $type"
        }
        return unproject(map.typeArguments[1])
    }

    private fun collectionItem(type: TypeName): TypeName {
        val collection = type.copy(nullable = false) as? ParameterizedTypeName
        require(collection != null && collection.typeArguments.size == 1) {
            "A concrete collection element type is required: $type"
        }
        return unproject(collection.typeArguments.single())
    }

    private fun unproject(type: TypeName): TypeName {
        if (type !is WildcardTypeName) return type
        require(
            type.inTypes.isEmpty() && type.outTypes.size == 1 &&
                type.outTypes.single().copy(nullable = false).toString() != "kotlin.Any"
        ) {
            "Star projections and contravariant JSON value types are unsupported: $type"
        }
        return type.outTypes.single()
    }

    private fun rawName(type: TypeName): String = when (val resolved = type.copy(nullable = false)) {
        is ClassName -> resolved.canonicalName
        is ParameterizedTypeName -> resolved.rawType.canonicalName
        else -> resolved.toString()
    }

    private fun isNothing(type: TypeName): Boolean = rawName(type) == "kotlin.Nothing"
    private fun jsonLiteral(json: String): CodeBlock {
        val literal = JsonParser.parseString(json)
        if (literal.isJsonNull) return code("%T.INSTANCE", jsonNull)
        val primitive = literal.asJsonPrimitive
        return when {
            primitive.isString -> code("%T(%S)", jsonPrimitive, primitive.asString)
            primitive.isBoolean -> code("%T(%L)", jsonPrimitive, primitive.asBoolean)
            else -> {
                val number = primitive.asString
                val long = number.takeUnless { it.contains('.') || it.contains('e', ignoreCase = true) }?.toLongOrNull()
                when (long) {
                    Long.MIN_VALUE -> code("%T(%T.MIN_VALUE)", jsonPrimitive, ClassName("kotlin", "Long"))
                    null -> code("%T(%T(%S))", jsonPrimitive, ClassName("java.math", "BigDecimal"), number)
                    else -> code("%T(%LL)", jsonPrimitive, long)
                }
            }
        }
    }
    private fun code(format: String, vararg values: Any?): CodeBlock = CodeBlock.of(format, *values)

    companion object {
        private val jsonElement = ClassName("com.google.gson", "JsonElement")
        private val jsonObject = ClassName("com.google.gson", "JsonObject")
        private val jsonArray = ClassName("com.google.gson", "JsonArray")
        private val jsonPrimitive = ClassName("com.google.gson", "JsonPrimitive")
        private val jsonNull = ClassName("com.google.gson", "JsonNull")
        private val jsonParser = ClassName("com.google.gson", "JsonParser")
        private val jsonParseException = ClassName("com.google.gson", "JsonParseException")
        private val illegalState = ClassName("java.lang", "IllegalStateException")
        private val numberFormat = ClassName("java.lang", "NumberFormatException")
        private val nullPointer = ClassName("java.lang", "NullPointerException")
        private val unsupportedOperation = ClassName("java.lang", "UnsupportedOperationException")
        private val noSuchElement = ClassName("kotlin", "NoSuchElementException")
        private val arrayList = ClassName("kotlin.collections", "ArrayList")
        private val hashSet = ClassName("kotlin.collections", "HashSet")
        private val setTypes = setOf("kotlin.collections.Set", "kotlin.collections.MutableSet")
        private val collectionTypes = setOf(
            "kotlin.collections.List",
            "kotlin.collections.MutableList",
            "kotlin.collections.Collection",
            "kotlin.collections.MutableCollection",
            "kotlin.collections.Iterable"
        ) + setTypes
        private val mapTypes = setOf("kotlin.collections.Map", "kotlin.collections.MutableMap")
        private val numberTypes = setOf(
            "kotlin.Byte",
            "kotlin.Short",
            "kotlin.Int",
            "kotlin.Long",
            "kotlin.Float",
            "kotlin.Double",
            "kotlin.Number"
        )
        private val primitiveTypes = setOf("kotlin.String", "kotlin.Char", "kotlin.Boolean") + numberTypes
        private val gsonTypes = setOf(
            "com.google.gson.JsonElement",
            "com.google.gson.JsonObject",
            "com.google.gson.JsonArray",
            "com.google.gson.JsonPrimitive",
            "com.google.gson.JsonNull"
        )
    }
}
