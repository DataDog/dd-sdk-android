/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.model.codegen

import com.squareup.kotlinpoet.ANY
import com.squareup.kotlinpoet.AnnotationSpec
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.INT
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.LIST
import com.squareup.kotlinpoet.LambdaTypeName
import com.squareup.kotlinpoet.MAP
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.STRING
import com.squareup.kotlinpoet.TypeSpec
import com.squareup.kotlinpoet.UNIT
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

internal class KotlinModelGeneratorTest {

    private val testedGenerator = KotlinModelGenerator()

    @Test
    fun `M require alphabetical arguments and expose Kotlin builder API W generate`() {
        // Given
        val fakeProperty = model().properties.single()
        val fakeProperties = listOf(
            fakeProperty.copy(name = "zulu", jsonName = "zulu", doc = "The final value."),
            fakeProperty.copy(name = "optional", jsonName = "optional", type = STRING.copy(nullable = true)),
            fakeProperty.copy(name = "alpha", jsonName = "alpha", type = INT),
            fakeProperty.copy(
                name = "extras",
                jsonName = "extras",
                type = MAP.parameterizedBy(STRING, ANY.copy(nullable = true)),
                additionalProperties = true
            )
        )
        val fakeModel = model(properties = fakeProperties)

        // When
        val files = testedGenerator.generate(mapOf(fakeModel.targetName to fakeModel))

        // Then
        val generatedType = files.single { it.name == "Record" }.members.filterIsInstance<TypeSpec>().single()
        val builder = generatedType.typeSpecs.single { it.name == "Builder" }
        val constructor = checkNotNull(builder.primaryConstructor)
        assertThat(constructor.parameters.map { it.name }).containsExactly("alpha", "extras", "zulu")
        assertThat(constructor.parameters.map { it.type })
            .containsExactly(INT, MAP.parameterizedBy(STRING, ANY.copy(nullable = true)), STRING)
        assertThat(constructor.parameters.map { it.defaultValue }).containsOnlyNulls()
        assertThat(builder.propertySpecs.associate { it.name to it.type })
            .isEqualTo(fakeProperties.associate { it.name to it.type })
        builder.propertySpecs.forEach { property ->
            assertThat(property.mutable).isTrue()
            assertThat(property.modifiers).doesNotContain(KModifier.PRIVATE, KModifier.INTERNAL, KModifier.PROTECTED)
            val annotation = property.annotations.single()
            assertThat(annotation.typeName).isEqualTo(ClassName("kotlin.jvm", "JvmSynthetic"))
            assertThat(annotation.useSiteTarget).isEqualTo(AnnotationSpec.UseSiteTarget.SET)
        }
        assertThat(builder.propertySpecs.single { it.name == "zulu" }.initializer.toString()).isEqualTo("zulu")
        assertThat(builder.propertySpecs.single { it.name == "zulu" }.kdoc.toString()).contains("The final value.")
        assertThat(builder.propertySpecs.single { it.name == "optional" }.initializer.toString()).isEqualTo("null")
        assertThat(builder.propertySpecs.single { it.name == "extras" }.initializer.toString()).isEqualTo("extras")
        val companion = generatedType.typeSpecs.single { type -> type.funSpecs.any { it.name == "invoke" } }
        val factory = companion.funSpecs.single { it.name == "invoke" }
        assertThat(factory.modifiers).contains(KModifier.OPERATOR)
        assertThat(factory.annotations.single().typeName).isEqualTo(ClassName("kotlin.jvm", "JvmSynthetic"))
        assertThat(factory.parameters.map { it.name }).containsExactly("alpha", "extras", "zulu", "initializer")
        assertThat(factory.parameters.map { it.type }).containsExactly(
            INT,
            MAP.parameterizedBy(STRING, ANY.copy(nullable = true)),
            STRING,
            LambdaTypeName.get(receiver = fakeModel.targetName.nestedClass("Builder"), returnType = UNIT)
        )
        assertThat(factory.parameters.map { it.defaultValue }).containsOnlyNulls()
        assertThat(factory.returnType).isEqualTo(fakeModel.targetName)
        assertThat(factory.toString()).contains(").apply(initializer).build()")
        assertThat(factory.toString()).contains("extras = extras")
        assertThat(generatedType.toString()).doesNotContain("!!", "checkNotNull")
    }

    @Test
    fun `M read required values without non-null assertions W generate`() {
        // Given
        val fakeModel = model()
        val constant = fakeModel.properties.single().copy(
            name = "version",
            jsonName = "version",
            type = INT,
            constant = ConstantSpec("42", required = true)
        )
        val fakeProperties = fakeModel.properties + constant

        // When
        val files = testedGenerator.generate(
            mapOf(fakeModel.targetName to fakeModel.copy(properties = fakeProperties))
        )

        // Then
        val generatedType = files.single { it.name == "Record" }.members.filterIsInstance<TypeSpec>().single()
        val adapter = generatedType.typeSpecs.single { it.name == "JsonAdapter" }
        assertThat(adapter.funSpecs.single { it.name == "fromJsonObject" }.toString())
            .contains("val name = json.get(\"name\").asString", "val version = json.get(\"version\").asInt")
            .doesNotContain("!!", "property0", "property1")
    }

    @Test
    fun `M use adapter argument without receiver labels W generate`() {
        // Given
        val fakeProperty = model().properties.single()
        val fakeModel = model(
            properties = listOf(
                fakeProperty,
                fakeProperty.copy(name = "loadingTime", jsonName = "loading_time", type = INT.copy(nullable = true)),
                fakeProperty.copy(name = "items", jsonName = "items", type = LIST.parameterizedBy(STRING)),
                fakeProperty.copy(name = "values", jsonName = "values", type = MAP.parameterizedBy(STRING, INT)),
                fakeProperty.copy(
                    name = "optionalItems",
                    jsonName = "optional_items",
                    type = LIST.parameterizedBy(STRING).copy(nullable = true)
                )
            )
        )

        // When
        val files = testedGenerator.generate(mapOf(fakeModel.targetName to fakeModel))

        // Then
        val generatedType = files.first().members.filterIsInstance<TypeSpec>().single()
        val adapter = generatedType.typeSpecs.single { it.name == "JsonAdapter" }
        val writer = adapter.funSpecs.single { it.name == "toJson" }.toString()
        assertThat(writer)
            .contains("value.name", "value.loadingTime?.let", "value.optionalItems?.let", "value.items", "value.values")
            .doesNotContain("this@")
    }

    @Test
    fun `M exclude constants from constructor and builder W generate`() {
        // Given
        val fakeModel = model(
            properties = listOf(
                PropertyModel(
                    name = "name",
                    jsonName = "name",
                    type = STRING,
                    doc = null,
                    mutable = false,
                    additionalProperties = false,
                    jsonValue = false,
                    constant = null,
                    constructorParameter = true,
                    abstract = false,
                    overrides = false
                ),
                PropertyModel(
                    name = "version",
                    jsonName = "version",
                    type = INT,
                    doc = null,
                    mutable = false,
                    additionalProperties = false,
                    jsonValue = false,
                    constant = ConstantSpec("42", required = true),
                    constructorParameter = true,
                    abstract = false,
                    overrides = false
                )
            )
        )

        // When
        val files = testedGenerator.generate(mapOf(fakeModel.targetName to fakeModel))

        // Then
        val generatedType = files.single { it.name == "Record" }.members.filterIsInstance<TypeSpec>().single()
        val constructor = checkNotNull(generatedType.primaryConstructor)
        assertThat(constructor.modifiers).contains(KModifier.PRIVATE)
        assertThat(constructor.parameters.map { it.name }).containsExactly("name")
        assertThat(generatedType.propertySpecs.map { it.name }).containsExactly("name", "version")
        val builder = generatedType.typeSpecs.single { it.name == "Builder" }
        assertThat(builder.funSpecs.map { it.name }).containsExactly("setName", "build")
        assertThat(generatedType.funSpecs.map { it.name }).contains("toJson")
        assertThat(generatedType.typeSpecs.map { it.name }).contains("JsonAdapter")
    }

    @Test
    fun `M omit builder and allow internal construction W generate {builder disabled}`() {
        // Given
        val fakeModel = model(json = false, generateBuilder = false)

        // When
        val files = testedGenerator.generate(mapOf(fakeModel.targetName to fakeModel))

        // Then
        assertThat(files).hasSize(1)
        val generatedType = files.single().members.filterIsInstance<TypeSpec>().single()
        assertThat(generatedType.name).isEqualTo("Record")
        assertThat(generatedType.typeSpecs).isEmpty()
        val constructor = checkNotNull(generatedType.primaryConstructor)
        assertThat(constructor.modifiers).contains(KModifier.INTERNAL)
        assertThat(constructor.parameters.map { it.name }).containsExactly("name")
        assertThat(generatedType.propertySpecs.map { it.name }).containsExactly("name")
    }

    @Test
    fun `M honor explicit constructor visibility W generate`() {
        // Given
        val fakeModel = model(json = false, generateBuilder = false)
            .copy(constructorVisibility = KModifier.PUBLIC)

        // When
        val files = testedGenerator.generate(mapOf(fakeModel.targetName to fakeModel))

        // Then
        val generatedType = files.single().members.filterIsInstance<TypeSpec>().single()
        val constructor = checkNotNull(generatedType.primaryConstructor)
        assertThat(constructor.modifiers).contains(KModifier.PUBLIC)
    }

    @Test
    fun `M emit public JSON members without a builder W generate`() {
        // Given
        val fakeModel = model(json = true, generateBuilder = false)
            .copy(constructorVisibility = KModifier.PRIVATE)

        // When
        val files = testedGenerator.generate(mapOf(fakeModel.targetName to fakeModel))

        // Then
        assertThat(files.map { it.name }).containsExactly("Record", "RecordJsonValues")
        val generatedType = files.first().members.filterIsInstance<TypeSpec>().single()
        assertThat(checkNotNull(generatedType.primaryConstructor).modifiers).contains(KModifier.PRIVATE)
        val writer = generatedType.funSpecs.single { it.name == "toJson" }
        assertThat(writer.parameters).isEmpty()
        assertThat(writer.returnType).isEqualTo(ClassName("com.google.gson", "JsonElement"))
        assertThat(writer.toString()).contains("public fun toJson()", "JsonAdapter.toJson(this)")
        val companion = generatedType.typeSpecs.single { it.isCompanion }
        assertThat(companion.toString()).contains("public companion object")
        assertThat(companion.funSpecs.map { it.name })
            .containsExactly("fromJson", "fromJsonObject", "fromJsonElement")
        companion.funSpecs.forEach { reader ->
            assertThat(reader.annotations.map { it.typeName }).contains(ClassName("kotlin.jvm", "JvmStatic"))
            assertThat(reader.toString()).contains("public fun " + reader.name)
        }
        assertThat(companion.funSpecs.single { it.name == "fromJsonObject" }.toString())
            .contains("JsonAdapter.fromJsonObject(json)")
        val adapter = generatedType.typeSpecs.single { it.name == "JsonAdapter" }
        assertThat(adapter.funSpecs.single { it.name == "fromJsonObject" }.toString())
            .contains("return example.model.Record(", "name = name")
        assertThat(generatedType.toString()).doesNotContain("class Builder", "operator fun invoke")
    }

    @Test
    fun `M delegate union and variant writers to their adapters W generate`() {
        // Given
        val fakeParentName = ClassName("example.model", "Choice")
        val fakeChildName = fakeParentName.nestedClass("Child")
        val fakeParent = model(generateBuilder = false).copy(
            sourceName = fakeParentName,
            targetName = fakeParentName,
            kind = ModelKind.SEALED_CLASS,
            properties = emptyList(),
            children = listOf(fakeChildName),
            variants = listOf(fakeChildName)
        )
        val fakeChild = model(generateBuilder = false).copy(
            sourceName = fakeChildName,
            targetName = fakeChildName,
            supertypes = listOf(SupertypeModel(fakeParentName, isInterface = false))
        )

        // When
        val files = testedGenerator.generate(linkedMapOf(fakeParentName to fakeParent, fakeChildName to fakeChild))

        // Then
        val parent = files.single { it.name == "Choice" }.members.filterIsInstance<TypeSpec>().single()
        val parentWriter = parent.funSpecs.single { it.name == "toJson" }
        assertThat(parentWriter.modifiers).contains(KModifier.OPEN).doesNotContain(KModifier.ABSTRACT)
        assertThat(parentWriter.parameters).isEmpty()
        assertThat(parentWriter.toString()).contains("JsonAdapter.toJson(this)")
        val child = parent.typeSpecs.single { it.name == "Child" }
        val childWriter = child.funSpecs.single { it.name == "toJson" }
        assertThat(childWriter.modifiers).contains(KModifier.OVERRIDE)
        assertThat(childWriter.parameters).isEmpty()
        val adapter = parent.typeSpecs.single { it.name == "JsonAdapter" }
        assertThat(adapter.funSpecs.single { it.name == "fromJsonElement" }.toString())
            .contains("return example.model.Choice.Child.JsonAdapter.fromJsonElement(json)")
        assertThat(adapter.funSpecs.single { it.name == "toJson" }.toString())
            .contains("example.model.Choice.Child.JsonAdapter.toJson(value)")
    }

    @Test
    fun `M emit external adapter without a replacement model W generate`() {
        // Given
        val fakeModel = model(generateBuilder = false).copy(generateClass = false)

        // When
        val files = testedGenerator.generate(mapOf(fakeModel.targetName to fakeModel))

        // Then
        assertThat(files.map { it.name }).containsExactly("RecordJsonAdapter", "RecordJsonValues")
        val adapter = files.first().members.filterIsInstance<TypeSpec>().single()
        assertThat(adapter.modifiers).contains(KModifier.INTERNAL)
        val writer = adapter.funSpecs.single { it.name == "toJson" }
        assertThat(writer.parameters.map { it.name }).containsExactly("value")
        assertThat(writer.annotations.map { it.typeName }).contains(ClassName("kotlin.jvm", "JvmStatic"))
        assertThat(adapter.funSpecs.single { it.name == "fromJsonObject" }.toString())
            .contains("return example.model.Record(", "name = name")
    }

    @Test
    fun `M emit nothing W generate {empty graph}`() {
        // When / Then
        assertThat(testedGenerator.generate(emptyMap())).isEmpty()
    }

    @Test
    fun `M scope helper to first target W generate {independent model graphs}`() {
        // Given
        val fakeModel = model()
        val fakeFirstName = ClassName("example.model", "Alpha")
        val fakeLastName = ClassName("example.model", "Zulu")
        val fakeOtherName = ClassName("example.model", "Beta")
        val fakeFirst = fakeModel.copy(sourceName = fakeFirstName, targetName = fakeFirstName)
        val fakeLast = fakeModel.copy(sourceName = fakeLastName, targetName = fakeLastName)
        val fakeOther = fakeModel.copy(sourceName = fakeOtherName, targetName = fakeOtherName)

        // When
        val firstFiles = testedGenerator.generate(
            linkedMapOf(fakeLastName to fakeLast, fakeFirstName to fakeFirst)
        )
        val otherFiles = testedGenerator.generate(mapOf(fakeOtherName to fakeOther))

        // Then
        val helpers = listOf(firstFiles.last(), otherFiles.last()).map { ClassName(it.packageName, it.name) }
        assertThat(helpers).containsExactly(
            ClassName("example.model.internal", "AlphaJsonValues"),
            ClassName("example.model.internal", "BetaJsonValues")
        )
    }

    @Test
    fun `M reject non-map additional properties W generate`() {
        // Given
        val fakeModel = model(
            properties = listOf(
                PropertyModel(
                    name = "extras",
                    jsonName = "extras",
                    type = STRING,
                    doc = null,
                    mutable = false,
                    additionalProperties = true,
                    jsonValue = false,
                    constant = null,
                    constructorParameter = true,
                    abstract = false,
                    overrides = false
                )
            )
        )

        // When / Then
        assertThatThrownBy { testedGenerator.generate(mapOf(fakeModel.targetName to fakeModel)) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("Map<String, V>")
    }

    @Test
    fun `M reject nullable additional-properties map W generate`() {
        // Given
        val fakeModel = model(
            properties = listOf(
                PropertyModel(
                    name = "extras",
                    jsonName = "extras",
                    type = MAP.parameterizedBy(STRING, ANY.copy(nullable = true)).copy(nullable = true),
                    doc = null,
                    mutable = false,
                    additionalProperties = true,
                    jsonValue = false,
                    constant = null,
                    constructorParameter = true,
                    abstract = false,
                    overrides = false
                )
            )
        )

        // When / Then
        assertThatThrownBy { testedGenerator.generate(mapOf(fakeModel.targetName to fakeModel)) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("Map<String, V>")
    }

    @Test
    fun `M emit self contained conversion with org json support W generate`() {
        // Given
        val fakeModel = model(
            properties = listOf(
                PropertyModel(
                    name = "extras",
                    jsonName = "extras",
                    type = MAP.parameterizedBy(STRING, ANY.copy(nullable = true)),
                    doc = null,
                    mutable = false,
                    additionalProperties = true,
                    jsonValue = false,
                    constant = null,
                    constructorParameter = true,
                    abstract = false,
                    overrides = false
                )
            )
        )

        // When
        val files = testedGenerator.generate(mapOf(fakeModel.targetName to fakeModel))

        // Then
        assertThat(files.map { it.name }).containsExactly("Record", "RecordJsonValues")
        val helperFile = files.single { it.name == "RecordJsonValues" }
        assertThat(helperFile.packageName).isEqualTo("example.model.internal")
        val helper = helperFile.members.filterIsInstance<TypeSpec>().single()
        assertThat(helper.funSpecs.single { it.name == "toJsonElement" }.toString())
            .contains("org.json.JSONObject.NULL", "is org.json.JSONObject", "is org.json.JSONArray")
        val modelFile = files.single { it.name == "Record" }
        assertThat(modelFile.toString())
            .contains(
                "import example.model.`internal`.RecordJsonValues",
                "RecordJsonValues.toJsonElement(extraValue)"
            )
    }

    private fun model(
        json: Boolean = true,
        generateBuilder: Boolean = true,
        properties: List<PropertyModel> = listOf(
            PropertyModel(
                name = "name",
                jsonName = "name",
                type = STRING,
                doc = null,
                mutable = false,
                additionalProperties = false,
                jsonValue = false,
                constant = null,
                constructorParameter = true,
                abstract = false,
                overrides = false
            )
        )
    ): ModelSpec {
        val name = ClassName("example.model", "Record")
        return ModelSpec(
            sourceName = name,
            targetName = name,
            kind = ModelKind.CLASS,
            generateClass = true,
            json = json,
            visibility = KModifier.INTERNAL,
            properties = properties,
            enumEntries = emptyList(),
            supertypes = emptyList(),
            children = emptyList(),
            variants = emptyList(),
            doc = null,
            generateBuilder = generateBuilder,
            constructorVisibility = if (generateBuilder) KModifier.PRIVATE else KModifier.INTERNAL
        )
    }
}
