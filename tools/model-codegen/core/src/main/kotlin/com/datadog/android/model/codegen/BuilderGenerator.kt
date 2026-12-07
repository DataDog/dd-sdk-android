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
import com.squareup.kotlinpoet.ParameterizedTypeName
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.TypeSpec
import java.math.BigDecimal

internal class BuilderGenerator(private val jsonGenerator: JsonCodecGenerator) {
    fun generate(model: ModelSpec, models: Map<ClassName, ModelSpec>): TypeSpec {
        val generated = when (model.kind) {
            ModelKind.SEALED_INTERFACE -> TypeSpec.interfaceBuilder(model.targetName).addModifiers(KModifier.SEALED)
            ModelKind.SEALED_CLASS -> TypeSpec.classBuilder(model.targetName).addModifiers(KModifier.SEALED)
            ModelKind.ENUM -> TypeSpec.enumBuilder(model.targetName)
            ModelKind.OBJECT -> TypeSpec.objectBuilder(model.targetName)
            ModelKind.CLASS -> TypeSpec.classBuilder(model.targetName)
        }.addModifiers(model.visibility)
        model.doc?.trimIndent()?.takeIf { it.isNotBlank() }?.let { generated.addKdoc("%L\n", it) }
        model.supertypes.forEach { parent ->
            if (parent.isInterface) {
                generated.addSuperinterface(parent.name)
            } else {
                generated.superclass(parent.name)
            }
        }
        when (model.kind) {
            ModelKind.ENUM -> model.enumEntries.forEach { generated.addEnumConstant(it.name) }
            ModelKind.CLASS -> addConcreteMembers(generated, model)
            ModelKind.SEALED_CLASS, ModelKind.SEALED_INTERFACE -> model.properties.forEach { property ->
                val modifiers = mutableListOf(KModifier.ABSTRACT)
                if (property.overrides) modifiers += KModifier.OVERRIDE
                generated.addProperty(
                    PropertySpec.builder(property.name, property.type, *modifiers.toTypedArray())
                        .mutable(property.mutable).build()
                )
            }
            ModelKind.OBJECT -> model.properties.filter { it.constant != null }.forEach { property ->
                generated.addProperty(constantProperty(property))
            }
        }
        model.children.forEach { name ->
            models[name]?.takeIf { it.generateClass }?.let { generated.addType(generate(it, models)) }
        }
        if (model.json && hasNestedAdapter(model)) generated.addType(jsonGenerator.generate(model, models))
        return generated.build()
    }

    private fun addConcreteMembers(generated: TypeSpec.Builder, model: ModelSpec) {
        val constructorProperties = model.properties.filter { it.constant == null && it.constructorParameter }
        val constructor = FunSpec.constructorBuilder().addModifiers(model.constructorVisibility)
        constructorProperties.forEach { property ->
            constructor.addParameter(property.name, property.type)
            val modifiers = if (property.overrides) arrayOf(KModifier.OVERRIDE) else emptyArray()
            generated.addProperty(
                PropertySpec.builder(property.name, property.type, *modifiers)
                    .mutable(property.mutable)
                    .initializer("%N", property.name)
                    .apply { property.doc?.let { addKdoc("%L\n", it) } }
                    .build()
            )
        }
        generated.primaryConstructor(constructor.build())
        model.properties.filter { it.constant != null }.forEach { generated.addProperty(constantProperty(it)) }

        if (!model.generateBuilder) return

        val builderName = model.targetName.nestedClass("Builder")
        val builder = TypeSpec.classBuilder(builderName)
        val buildBody = CodeBlock.builder().add("return %T(\n", model.targetName).indent()
        constructorProperties.forEach { property ->
            builder.addProperty(
                PropertySpec.builder(property.name, property.type.copy(nullable = true), KModifier.PRIVATE)
                    .mutable()
                    .initializer(if (property.additionalProperties) emptyMap(property.type) else CodeBlock.of("null"))
                    .build()
            )
            builder.addFunction(
                FunSpec.builder("set" + property.name.replaceFirstChar { it.uppercaseChar() })
                    .addKdoc("%L\n\n", property.doc ?: "Sets the ${property.name} property.")
                    .addKdoc("@param %L The value to set.\n", property.name)
                    .addKdoc("@return This builder.\n")
                    .addParameter(property.name, property.type)
                    .returns(builderName)
                    .addStatement("this.%N = %N", property.name, property.name)
                    .addStatement("return this")
                    .build()
            )
            buildBody.add("%N = ", property.name)
            if (property.type.isNullable) {
                buildBody.add("%N,\n", property.name)
            } else {
                buildBody.add(
                    "checkNotNull(%N) { %S },\n",
                    property.name,
                    "Missing required property: ${property.name}"
                )
            }
        }
        builder.addFunction(
            FunSpec.builder("build").returns(model.targetName)
                .addCode(buildBody.unindent().add(")\n").build()).build()
        )
        generated.addType(builder.build())
    }

    private fun emptyMap(type: TypeName): CodeBlock = when ((type as? ParameterizedTypeName)?.rawType?.canonicalName) {
        "kotlin.collections.MutableMap" -> CodeBlock.of("mutableMapOf()")
        else -> CodeBlock.of("emptyMap()")
    }

    private fun constantProperty(property: PropertyModel): PropertySpec =
        PropertySpec.builder(property.name, property.type)
            .apply { if (property.overrides) addModifiers(KModifier.OVERRIDE) }
            .initializer(constantInitializer(property))
            .apply { property.doc?.let { addKdoc("%L\n", it) } }
            .build()

    private fun constantInitializer(property: PropertyModel): CodeBlock {
        val value = JsonParser.parseString(property.constant!!.json)
        if (value.isJsonNull) return CodeBlock.of("null")
        return when ((property.type.copy(nullable = false) as? ClassName)?.canonicalName) {
            "kotlin.String" -> CodeBlock.of("%S", value.asString)
            "kotlin.Char" -> CodeBlock.of("%S.single()", value.asString)
            "kotlin.Boolean" -> CodeBlock.of("%L", value.asBoolean)
            "kotlin.Byte" -> CodeBlock.of("%S.toByte()", value.asByte.toString())
            "kotlin.Short" -> CodeBlock.of("%S.toShort()", value.asShort.toString())
            "kotlin.Int" -> CodeBlock.of("%S.toInt()", value.asInt.toString())
            "kotlin.Long" -> CodeBlock.of("%S.toLong()", value.asLong.toString())
            "kotlin.Float" -> CodeBlock.of("%S.toFloat()", value.asString)
            "kotlin.Double" -> CodeBlock.of("%S.toDouble()", value.asString)
            "kotlin.Number" -> CodeBlock.of("%T(%S)", BigDecimal::class, value.asString)
            else -> error("Unsupported constant property ${property.name}: ${property.type}")
        }
    }
}
