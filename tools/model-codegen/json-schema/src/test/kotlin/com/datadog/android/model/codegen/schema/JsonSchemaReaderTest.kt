/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.model.codegen.schema

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File

internal class JsonSchemaReaderTest {

    @Test
    fun `M preserve reference ownership through transparent wrappers W readSchema()`() {
        // Given
        val testedReader = JsonSchemaReader()

        // When
        val definition = testedReader.readSchema(fixture("/jsonschemanew/distinct-definitions.json"))

        // Then
        val properties = checkNotNull(definition.properties)
        val first = properties.getValue("first")
        val firstSource = checkNotNull(first.source)
        assertThat(definition.referenced).isFalse()
        assertThat(first.referenced).isTrue()
        listOf("firstAgain", "firstAlias", "firstWrapped", "firstNestedWrapper").forEach { name ->
            val alias = properties.getValue(name)
            assertThat(alias.referenced).isTrue()
            assertThat(alias.source).isSameAs(firstSource)
        }
        val extended = properties.getValue("extended")
        assertThat(extended.referenced).isFalse()
        assertThat(extended.source).isNotSameAs(firstSource)
        assertThat(checkNotNull(extended.properties).keys).containsExactly("value", "extra")
    }

    @Test
    fun `M preserve required fields mutability constants and additional properties W readSchema()`() {
        // Given
        val testedReader = JsonSchemaReader()

        // When
        val definition = testedReader.readSchema(fixture("/jsonschemanew/template-event.json"))

        // Then
        val root = definition
        assertThat(root.type).isEqualTo(JsonType.OBJECT)
        assertThat(root.title).isEqualTo("TemplateEvent")
        assertThat(root.required).containsExactly("context", "plan", "kind", "choice")
        assertThat((root.additionalProperties as JsonDefinition).readOnly).isFalse()
        val context = checkNotNull(root.properties).getValue("context")
        assertThat(checkNotNull(context.properties).getValue("mutable_count").readOnly).isFalse()
        assertThat(context.required).containsExactly("id", "mutable_count")
        val metrics = checkNotNull(root.properties).getValue("metrics")
        val typedExtras = metrics.additionalProperties as JsonDefinition
        assertThat(typedExtras.readOnly).isTrue()
        assertThat(typedExtras.type).isEqualTo(JsonType.NUMBER)
        val kind = checkNotNull(root.properties).getValue("kind")
        assertThat(kind.type).isEqualTo(JsonType.STRING)
        assertThat(kind.constant).isEqualTo("view")
        val plan = checkNotNull(root.properties).getValue("plan")
        assertThat(plan.type).isEqualTo(JsonType.NUMBER)
        assertThat(plan.enum).containsExactly("1", "2")
    }

    @Test
    fun `M merge referenced allOf properties and apply explicit root name W readSchema()`() {
        // Given
        val testedReader = JsonSchemaReader()

        // When
        val definition = testedReader.readSchema(fixture("/input/all_of_merged.json"), name = "RenamedUser")

        // Then
        val root = definition
        assertThat(root.title).isEqualTo("RenamedUser")
        assertThat(
            checkNotNull(root.properties).keys
        ).containsExactly("email", "phone", "info", "firstname", "lastname")
        assertThat(root.required).containsExactly("lastname")
        val info = checkNotNull(root.properties).getValue("info")
        assertThat(checkNotNull(info.properties).keys).containsExactly("notes", "source")
    }

    @Test
    fun `M resolve cross-file primitive unions into independent root definitions W readSchema()`() {
        // Given
        val testedReader = JsonSchemaReader()

        // When
        val first = testedReader.readSchema(fixture("/input/cross_file_one_of_primitive_a.json"))
        val second = testedReader.readSchema(fixture("/input/cross_file_one_of_primitive_b.json"))

        // Then
        assertThat(first.title).isEqualTo("CrossFileOneOfPrimitiveA")
        assertThat(second.title).isEqualTo("CrossFileOneOfPrimitiveB")
        val firstPath = checkNotNull(first.properties).getValue("path")
        val secondPath = checkNotNull(second.properties).getValue("path")
        assertThat(firstPath.title).isEqualTo("Path")
        val options = checkNotNull(firstPath.oneOf)
        assertThat(options.map { it.type }).containsExactly(JsonType.STRING, JsonType.INTEGER)
        assertThat(options.map { it.description }).containsExactly("string element", "integer element")
        assertThat(secondPath).isEqualTo(firstPath)
    }

    private fun fixture(path: String): File = File(checkNotNull(javaClass.getResource(path)).toURI())
}
