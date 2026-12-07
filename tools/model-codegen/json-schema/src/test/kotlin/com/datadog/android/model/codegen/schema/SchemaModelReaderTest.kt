/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.model.codegen.schema

import com.datadog.android.model.codegen.annotations.ConstructorVisibility
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.STRING
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

internal class SchemaModelReaderTest {

    @TempDir
    lateinit var temporaryDir: File

    @Test
    fun `M isolate cross-file referenced types within mapped roots W readSchemas()`() {
        // Given
        val first = fixture("/input/cross_file_one_of_primitive_a.json")
        val second = fixture("/input/cross_file_one_of_primitive_b.json")
        val testedReader = SchemaModelReader(PACKAGE_NAME)

        // When
        val models = testedReader.readSchemas(
            listOf(
                second to ModelCodegenConfig(json = true, builder = true, name = "NewSecond"),
                first to ModelCodegenConfig(json = true, builder = true, name = "NewFirst")
            )
        )

        // Then
        val firstRoot = models.getValue(ClassName(PACKAGE_NAME, "NewFirst"))
        val secondRoot = models.getValue(ClassName(PACKAGE_NAME, "NewSecond"))
        assertThat(firstRoot.properties.single().type).isEqualTo(firstRoot.targetName.nestedClass("Path"))
        assertThat(secondRoot.properties.single().type).isEqualTo(secondRoot.targetName.nestedClass("Path"))
        assertThat(models.values.map { it.targetName.topLevelClassName().simpleName })
            .containsOnly("NewFirst", "NewSecond")
        assertThat(models.keys.first()).isEqualTo(firstRoot.targetName)
        assertThat(models.values).allSatisfy {
            assertThat(it.sourceName).isEqualTo(it.targetName)
        }
    }

    @Test
    fun `M configure roots and nested models independently W readSchemas()`() {
        // Given
        val file = fixture("/jsonschemanew/template-event.json")
        val testedReader = SchemaModelReader(PACKAGE_NAME)
        val builderConfig = ModelCodegenConfig(
            builder = true,
            name = "BuilderOnly",
            constructorVisibility = ConstructorVisibility.PUBLIC
        )
        val jsonConfig = ModelCodegenConfig(json = true, name = "JsonOnly")
        val plainConfig = ModelCodegenConfig(
            name = "Plain",
            constructorVisibility = ConstructorVisibility.INTERNAL
        )

        // When
        val models = testedReader.readSchemas(
            listOf(file to builderConfig, file to jsonConfig, file to plainConfig)
        )

        // Then
        val builderModels = models.values.filter { it.targetName.topLevelClassName().simpleName == "BuilderOnly" }
        val jsonModels = models.values.filter { it.targetName.topLevelClassName().simpleName == "JsonOnly" }
        val plainModels = models.values.filter { it.targetName.topLevelClassName().simpleName == "Plain" }
        assertThat(builderModels).hasSizeGreaterThan(1).allSatisfy {
            assertThat(it.generateClass).isTrue()
            assertThat(it.generateBuilder).isTrue()
            assertThat(it.json).isFalse()
            assertThat(it.constructorVisibility).isEqualTo(KModifier.PUBLIC)
        }
        assertThat(jsonModels).hasSizeGreaterThan(1).allSatisfy {
            assertThat(it.generateClass).isTrue()
            assertThat(it.generateBuilder).isFalse()
            assertThat(it.json).isTrue()
            assertThat(it.constructorVisibility).isEqualTo(KModifier.PRIVATE)
        }
        assertThat(plainModels).hasSizeGreaterThan(1).allSatisfy {
            assertThat(it.generateClass).isTrue()
            assertThat(it.generateBuilder).isFalse()
            assertThat(it.json).isFalse()
            assertThat(it.constructorVisibility).isEqualTo(KModifier.INTERNAL)
        }
    }

    @Test
    fun `M reject duplicate target roots W readSchemas()`() {
        // Given
        val file = fixture("/input/minimal.json")
        val config = ModelCodegenConfig(json = true, builder = true)
        val testedReader = SchemaModelReader(PACKAGE_NAME)

        // When / Then
        assertThatThrownBy { testedReader.readSchemas(listOf(file to config, file to config)) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("Duplicate generated model name")
    }

    @Test
    fun `M preserve explicit model names W readSchema()`() {
        // Given
        val testedReader = SchemaModelReader(PACKAGE_NAME)
        val file = fixture("/input/root-reference.json")
        val config = ModelCodegenConfig(builder = true, name = "custom_name")

        // When
        val models = testedReader.readSchema(file, config)

        // Then
        assertThat(models.keys).containsExactly(ClassName(PACKAGE_NAME, "custom_name"))
    }

    @Test
    fun `M reject qualified model names W readSchema()`() {
        // Given
        val testedReader = SchemaModelReader(PACKAGE_NAME)
        val file = fixture("/input/minimal.json")
        val config = ModelCodegenConfig(builder = true, name = "other.Person")

        // When / Then
        assertThatThrownBy { testedReader.readSchema(file, config) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("simple Kotlin class name")
    }

    @Test
    fun `M reject references outside the tracked schema directory W readSchema()`() {
        // Given
        val inputDir = temporaryDir.resolve("input").apply { mkdirs() }
        val file = fixture("/input/outside-reference.json").copyTo(inputDir.resolve("root.json"))
        fixture("/input/minimal.json").copyTo(temporaryDir.resolve("shared.json"))
        val testedReader = SchemaModelReader(PACKAGE_NAME, inputDir = inputDir)
        val config = ModelCodegenConfig(json = true)

        // When / Then
        assertThatThrownBy { testedReader.readSchema(file, config) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("must be inside inputDir")
            .hasMessageContaining("shared.json")
    }

    @Test
    fun `M apply required-only allOf fragments before choosing nullability W readSchema()`() {
        // Given
        val file = fixture("/jsonschemanew/required-all-of.json")
        val testedReader = SchemaModelReader(PACKAGE_NAME)
        val config = ModelCodegenConfig(json = true, builder = true)

        // When
        val models = testedReader.readSchema(file, config)

        // Then
        val rootName = ClassName(PACKAGE_NAME, "RequiredFragments")
        val root = models.getValue(rootName)
        assertThat(root.properties.single { it.name == "id" }.type).isEqualTo(STRING)
        assertThat(root.properties.single { it.name == "optional" }.type).isEqualTo(STRING.copy(nullable = true))
        val detailsName = rootName.nestedClass("Details")
        assertThat(root.properties.single { it.name == "details" }.type).isEqualTo(detailsName.copy(nullable = true))
        assertThat(models.getValue(detailsName).properties.single().type).isEqualTo(STRING)
    }

    private fun fixture(path: String): File = File(checkNotNull(javaClass.getResource(path)).toURI())

    companion object {
        private const val PACKAGE_NAME = "com.example.model"
    }
}
