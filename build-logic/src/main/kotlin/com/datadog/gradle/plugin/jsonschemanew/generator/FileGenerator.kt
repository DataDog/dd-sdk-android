/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.gradle.plugin.jsonschemanew.generator

import com.datadog.gradle.plugin.jsonschemanew.JsonType
import com.datadog.gradle.plugin.jsonschemanew.TypeDefinition
import com.datadog.gradle.plugin.jsonschemanew.asKotlinTypeName
import com.datadog.gradle.plugin.jsonschemanew.nameString
import com.datadog.gradle.plugin.jsonschemanew.variableName
import com.google.gson.JsonPrimitive
import com.squareup.kotlinpoet.AnnotationSpec
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.FileSpec
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.MAP
import com.squareup.kotlinpoet.MUTABLE_MAP
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.STRING
import com.squareup.kotlinpoet.TypeSpec
import org.gradle.api.logging.Logger
import java.io.File
import java.math.BigDecimal

/** Emits source templates for KSP, with one self-contained private hierarchy per root schema. */
class FileGenerator(
    private val outputDir: File,
    private val packageName: String,
    private val logger: Logger
) {
    fun generate(definition: TypeDefinition) {
        val publicName = when (definition) {
            is TypeDefinition.Class -> definition.name
            is TypeDefinition.OneOfClass -> definition.name
            else -> error("Top level type $definition is not supported")
        }
        val templateName = "${publicName}Spec"
        val knownTypes = mutableSetOf(
            KotlinTypeWrapper(publicName, ClassName(packageName, templateName), definition).apply { written = true }
        )
        val generator = TemplateGenerator(packageName, knownTypes, templateName)
        val root = generator.generate(definition, publicName)
            .addModifiers(KModifier.PRIVATE)
            .addAnnotation(
                AnnotationSpec.builder(annotation("GenerateBuilder"))
                    .addMember("name = %S", publicName)
                    .build()
            )
            .addAnnotation(annotation("GenerateJson"))

        while (knownTypes.any { !it.written }) {
            knownTypes.filterNot { it.written }.toList().forEach { nested ->
                // A sealed union emits its own variants; other referenced types belong to the root.
                if (!nested.written) {
                    nested.written = true
                    root.addType(generator.generate(nested.type, publicName).build())
                }
            }
        }
        FileSpec.builder(packageName, templateName)
            .addFileComment("Generated from JSON Schema. Regenerate this template instead of editing it.\n")
            .addType(root.build())
            .indent("    ")
            .build()
            .writeTo(outputDir)
        logger.info("Generated KSP model template $packageName.$templateName for $publicName")
    }
}

private class TemplateGenerator(
    packageName: String,
    knownTypes: MutableSet<KotlinTypeWrapper>,
    templateName: String
) : KotlinSpecGenerator<TypeDefinition, TypeSpec.Builder>(packageName, knownTypes, templateName) {
    override fun generate(definition: TypeDefinition, rootTypeName: String): TypeSpec.Builder {
        val name = knownTypes.first { it.type === definition }.typeName as ClassName
        return when (definition) {
            is TypeDefinition.Class -> objectTemplate(definition, name, rootTypeName)
            is TypeDefinition.OneOfClass -> unionTemplate(definition, name, rootTypeName)
            is TypeDefinition.Enum -> enumTemplate(definition, name)
            else -> error("Cannot declare model template for $definition")
        }
    }

    private fun objectTemplate(
        definition: TypeDefinition.Class,
        name: ClassName,
        rootTypeName: String
    ): TypeSpec.Builder {
        val result = TypeSpec.classBuilder(name.simpleName)
        description(result, definition.description)
        definition.parentType?.let { result.superclass(it.asKotlinTypeName(rootTypeName)) }
        val constructor = FunSpec.constructorBuilder()
        definition.properties.forEach { property ->
            val type = property.type.asKotlinTypeName(rootTypeName).copy(
                nullable = property.type is TypeDefinition.Null ||
                    (property.type !is TypeDefinition.Constant && property.name !in definition.required)
            )
            val propertyName = property.name.variableName()
            constructor.addParameter(propertyName, type)
            val field = PropertySpec.builder(propertyName, type)
                .initializer("%N", propertyName)
                .mutable(!property.readOnly && property.type !is TypeDefinition.Constant)
            if (property.type.description.isNotBlank()) field.addKdoc("%L\n", property.type.description)
            if (propertyName != property.name) {
                field.addAnnotation(
                    AnnotationSpec.builder(annotation("JsonName")).addMember("%S", property.name).build()
                )
            }
            (property.type as? TypeDefinition.Constant)?.let { constant ->
                field.addAnnotation(
                    AnnotationSpec.builder(annotation("JsonConstant"))
                        .addMember("%S", constantLiteral(constant))
                        .apply { if (property.name !in definition.required) addMember("required = false") }
                        .build()
                )
            }
            result.addProperty(field.build())
        }
        definition.additionalProperties?.let { additional ->
            val map = if (additional.readOnly) MAP else MUTABLE_MAP
            val type = map.parameterizedBy(STRING, additional.type.additionalPropertyTypeName(rootTypeName))
            val existingNames = definition.properties.map { it.name.variableName() }.toSet()
            var fieldName = "additionalProperties"
            while (fieldName in existingNames) fieldName += "_"
            constructor.addParameter(fieldName, type)
            result.addProperty(
                PropertySpec.builder(fieldName, type)
                    .initializer("%N", fieldName)
                    .addAnnotation(annotation("AdditionalProperties"))
                    .apply {
                        if (additional.type.description.isNotBlank()) addKdoc("%L\n", additional.type.description)
                    }
                    .build()
            )
        }
        return result.primaryConstructor(constructor.build())
    }

    private fun unionTemplate(
        definition: TypeDefinition.OneOfClass,
        name: ClassName,
        rootTypeName: String
    ): TypeSpec.Builder {
        val result = TypeSpec.classBuilder(name.simpleName).addModifiers(KModifier.SEALED)
        description(result, definition.description)
        definition.options.forEach { option ->
            when (option) {
                is TypeDefinition.OneOfClass.Option.Class -> {
                    val nested = option.cls.copy(parentType = definition).withUniqueTypeName(rootTypeName)
                    nested.written = true
                    result.addType(generate(nested.type, rootTypeName).build())
                }
                is TypeDefinition.OneOfClass.Option.Primitive -> {
                    val primitive = option.primitive
                    val type = primitive.type.asKotlinTypeName()
                    val nested = TypeSpec.classBuilder(primitive.type.nameString())
                        .superclass(name)
                        .primaryConstructor(FunSpec.constructorBuilder().addParameter("item", type).build())
                        .addProperty(
                            PropertySpec.builder("item", type)
                                .initializer("item")
                                .addAnnotation(annotation("JsonValue"))
                                .apply {
                                    if (primitive.description.isNotBlank()) addKdoc("%L\n", primitive.description)
                                }
                                .build()
                        )
                    result.addType(nested.build())
                }
            }
        }
        return result
    }

    private fun enumTemplate(definition: TypeDefinition.Enum, name: ClassName): TypeSpec.Builder {
        val result = TypeSpec.enumBuilder(name.simpleName)
        description(result, definition.description)
        definition.values.forEach { value ->
            val entry = TypeSpec.anonymousClassBuilder()
            if (value == null || definition.type in setOf(JsonType.NUMBER, JsonType.INTEGER, JsonType.BOOLEAN)) {
                val literal = when {
                    value == null -> "null"
                    definition.type == JsonType.INTEGER -> BigDecimal(value).toBigIntegerExact().toString()
                    else -> value
                }
                entry.addAnnotation(
                    AnnotationSpec.builder(annotation("JsonEnumValue")).addMember("%S", literal).build()
                )
            } else {
                entry.addAnnotation(
                    AnnotationSpec.builder(annotation("JsonName")).addMember("%S", value).build()
                )
            }
            result.addEnumConstant(definition.enumConstantName(value), entry.build())
        }
        return result
    }

    private fun description(builder: TypeSpec.Builder, text: String) {
        if (text.isNotBlank()) builder.addKdoc("%L\n", text)
    }

    private fun constantLiteral(constant: TypeDefinition.Constant): String = when (constant.type) {
        JsonType.STRING -> JsonPrimitive(constant.value.toString()).toString()
        JsonType.INTEGER -> BigDecimal(constant.value.toString()).toBigIntegerExact().toString()
        JsonType.NUMBER -> BigDecimal(constant.value.toString()).toString()
        JsonType.BOOLEAN -> JsonPrimitive(constant.value as Boolean).toString()
        JsonType.NULL, null -> "null"
        JsonType.OBJECT, JsonType.ARRAY -> error("Only primitive JSON constants are supported: $constant")
    }
}

private fun annotation(name: String): ClassName = ClassName("example.ksp", name)
