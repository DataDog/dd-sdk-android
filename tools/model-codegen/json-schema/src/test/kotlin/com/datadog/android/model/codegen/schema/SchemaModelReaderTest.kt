/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.model.codegen.schema

import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.STRING
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.io.File

internal class SchemaModelReaderTest {

    @Test
    fun `M isolate cross-file referenced types within mapped roots W readSchemas()`() {
        // Given
        val first = fixture("/input/cross_file_one_of_primitive_a.json")
        val second = fixture("/input/cross_file_one_of_primitive_b.json")
        val testedReader = SchemaModelReader(
            PACKAGE_NAME,
            inputNameMapping = mapOf(first.name to "NewFirst", second.name to "NewSecond")
        )

        // When
        val models = testedReader.readSchemas(listOf(second, first))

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
    fun `M configure builders and JSON independently W readSchema()`() {
        // Given
        val file = fixture("/input/minimal.json")
        val testedBuilderReader = SchemaModelReader(PACKAGE_NAME, generateJson = false)
        val testedJsonReader = SchemaModelReader(PACKAGE_NAME, generateBuilder = false)

        // When
        val builderModels = testedBuilderReader.readSchema(file)
        val jsonModels = testedJsonReader.readSchema(file)

        // Then
        assertThat(builderModels.values).allSatisfy {
            assertThat(it.generateClass).isTrue()
            assertThat(it.generateBuilder).isTrue()
            assertThat(it.json).isFalse()
        }
        assertThat(jsonModels.values).allSatisfy {
            assertThat(it.generateClass).isTrue()
            assertThat(it.generateBuilder).isFalse()
            assertThat(it.json).isTrue()
        }
    }

    @Test
    fun `M reject duplicate target roots W readSchemas()`() {
        // Given
        val file = fixture("/input/minimal.json")
        val testedReader = SchemaModelReader(PACKAGE_NAME)

        // When / Then
        assertThatThrownBy { testedReader.readSchemas(listOf(file, file)) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("Duplicate generated model name")
    }

    @Test
    fun `M apply required-only allOf fragments before choosing nullability W readSchema()`() {
        // Given
        val file = fixture("/jsonschemanew/required-all-of.json")
        val testedReader = SchemaModelReader(PACKAGE_NAME)

        // When
        val models = testedReader.readSchema(file)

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
