/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.gradle.plugin.jsonschemanew

import org.assertj.core.api.Assertions.assertThat
import org.gradle.api.logging.Logging
import org.junit.jupiter.api.Test
import java.io.File

internal class JsonSchemaReaderTest {

    private val logger = Logging.getLogger(JsonSchemaReaderTest::class.java)

    @Test
    fun `M preserve required fields mutability constants and additional properties W readSchema()`() {
        // Given
        val testedReader = JsonSchemaReader(emptyMap(), logger)

        // When
        val definition = testedReader.readSchema(fixture("/jsonschemanew/template-event.json"))

        // Then
        assertThat(definition).isInstanceOf(TypeDefinition.Class::class.java)
        val root = definition as TypeDefinition.Class
        assertThat(root.name).isEqualTo("TemplateEvent")
        assertThat(root.required).containsExactly("context", "plan", "kind", "choice")
        assertThat(root.additionalProperties?.readOnly).isFalse()
        val context = root.properties.single { it.name == "context" }.type as TypeDefinition.Class
        assertThat(context.properties.single { it.name == "mutable_count" }.readOnly).isFalse()
        assertThat(context.required).containsExactly("id", "mutable_count")
        val metrics = root.properties.single { it.name == "metrics" }.type as TypeDefinition.Class
        val typedExtras = checkNotNull(metrics.additionalProperties)
        assertThat(typedExtras.readOnly).isTrue()
        assertThat(typedExtras.type).isEqualTo(TypeDefinition.Primitive(JsonPrimitiveType.NUMBER))
        val kind = root.properties.single { it.name == "kind" }.type as TypeDefinition.Constant
        assertThat(kind.type).isEqualTo(JsonType.STRING)
        assertThat(kind.value).isEqualTo("view")
        val plan = root.properties.single { it.name == "plan" }.type as TypeDefinition.Enum
        assertThat(plan.type).isEqualTo(JsonType.NUMBER)
        assertThat(plan.values).containsExactly("1", "2")
    }

    @Test
    fun `M merge referenced allOf properties and apply root name mapping W readSchema()`() {
        // Given
        val testedReader = JsonSchemaReader(mapOf("all_of_merged.json" to "RenamedUser"), logger)

        // When
        val definition = testedReader.readSchema(fixture("/input/all_of_merged.json"))

        // Then
        val root = definition as TypeDefinition.Class
        assertThat(root.name).isEqualTo("RenamedUser")
        assertThat(root.properties.map { it.name }).containsExactly("email", "phone", "info", "firstname", "lastname")
        assertThat(root.required).containsExactly("lastname")
        val info = root.properties.single { it.name == "info" }.type as TypeDefinition.Class
        assertThat(info.properties.map { it.name }).containsExactly("notes", "source")
    }

    @Test
    fun `M resolve cross-file primitive unions into independent root definitions W readSchema()`() {
        // Given
        val testedReader = JsonSchemaReader(emptyMap(), logger)

        // When
        val first = testedReader.readSchema(fixture("/input/cross_file_one_of_primitive_a.json"))
        val second = testedReader.readSchema(fixture("/input/cross_file_one_of_primitive_b.json"))

        // Then
        val firstRoot = first as TypeDefinition.Class
        val secondRoot = second as TypeDefinition.Class
        assertThat(firstRoot.name).isEqualTo("CrossFileOneOfPrimitiveA")
        assertThat(secondRoot.name).isEqualTo("CrossFileOneOfPrimitiveB")
        val firstPath = firstRoot.properties.single { it.name == "path" }.type as TypeDefinition.OneOfClass
        val secondPath = secondRoot.properties.single { it.name == "path" }.type as TypeDefinition.OneOfClass
        assertThat(firstPath.name).isEqualTo("Path")
        assertThat(firstPath.options).containsExactly(
            TypeDefinition.OneOfClass.Option.Primitive(
                TypeDefinition.Primitive(JsonPrimitiveType.STRING, "string element")
            ),
            TypeDefinition.OneOfClass.Option.Primitive(
                TypeDefinition.Primitive(JsonPrimitiveType.INTEGER, "integer element")
            )
        )
        assertThat(secondPath).isEqualTo(firstPath)
    }

    private fun fixture(path: String): File = File(checkNotNull(javaClass.getResource(path)).toURI())
}
