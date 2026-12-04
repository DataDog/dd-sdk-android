/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.gradle.plugin.jsonschemanew

import com.datadog.gradle.plugin.jsonschemanew.generator.FileGenerator
import org.assertj.core.api.Assertions.assertThat
import org.gradle.api.logging.Logging
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

internal class FileGeneratorTest {

    private val logger = Logging.getLogger(FileGeneratorTest::class.java)

    @Test
    fun `M emit private annotated root without runtime implementation W generate()`(@TempDir tempDir: File) {
        // Given
        val definition = readFixture("/input/minimal.json")
        val testedGenerator = FileGenerator(tempDir, "com.example.model", logger)

        // When
        testedGenerator.generate(definition)

        // Then
        val source = generatedSource(tempDir, "Person")
        assertThat(source).contains("@GenerateBuilder(name = \"Person\")", "@GenerateJson", "private class PersonSpec(")
        assertThat(source).contains("val firstName: String?", "val lastName: String?", "val age: Long?")
        assertThat(
            source
        ).doesNotContain("data class", "fun toJson", "fun fromJson", "class Builder", "com.google.gson")
    }

    @Test
    fun `M preserve wire names property docs nullability and mutability W generate()`(@TempDir tempDir: File) {
        // Given
        val definition = readFixture("/jsonschemanew/template-event.json")
        val testedGenerator = FileGenerator(tempDir, "com.example.model", logger)

        // When
        testedGenerator.generate(definition)

        // Then
        val source = generatedSource(tempDir, "TemplateEvent")
        assertThat(source).contains("@JsonName(\"build_version\")", "val buildVersion: String?")
        assertThat(source).contains("Build is 100% complete. Preserve %L as documentation, not a format placeholder.")
        assertThat(source).contains("@JsonName(\"mutable_count\")", "var mutableCount: Long", "val id: String")
        assertThat(source).contains("val `when`: String?")
    }

    @Test
    fun `M annotate typed and untyped flattened maps W generate()`(@TempDir tempDir: File) {
        // Given
        val definition = readFixture("/jsonschemanew/template-event.json")
        val testedGenerator = FileGenerator(tempDir, "com.example.model", logger)

        // When
        testedGenerator.generate(definition)

        // Then
        val source = generatedSource(tempDir, "TemplateEvent")
        assertThat(Regex("@AdditionalProperties\\b").findAll(source).count()).isEqualTo(3)
        assertThat(
            source
        ).contains("additionalProperties: MutableMap<String, Any?>", "additionalProperties: Map<String, Number>")
    }

    @Test
    fun `M preserve fixed literals and optional constant input policy W generate()`(@TempDir tempDir: File) {
        // Given
        val definition = readFixture("/jsonschemanew/template-event.json")
        val testedGenerator = FileGenerator(tempDir, "com.example.model", logger)

        // When
        testedGenerator.generate(definition)

        // Then
        val source = generatedSource(tempDir, "TemplateEvent")
        assertThat(source).contains("@JsonConstant", "\"\\\"view\\\"\"", "val kind: String")
        assertThat(source).containsPattern("@JsonConstant\\([^)]*\"7\"[^)]*required = false[^)]*\\)")
        assertThat(source).contains("val optionalRevision: Long")
        assertThat(source).doesNotContain("\"7.0\"")
    }

    @Test
    fun `M preserve string numeric and null enum wire values W generate()`(@TempDir tempDir: File) {
        // Given
        val definition = readFixture("/jsonschemanew/template-event.json")
        val testedGenerator = FileGenerator(tempDir, "com.example.model", logger)

        // When
        testedGenerator.generate(definition)

        // Then
        val source = generatedSource(tempDir, "TemplateEvent")
        assertThat(source).contains("enum class Status", "@JsonName(\"ok\")", "@JsonName(\"with-dash\")", "WITH_DASH")
        assertThat(source).containsPattern("@JsonEnumValue\\((?:json = )?\"null\"\\)")
        assertThat(source).containsPattern("@JsonEnumValue\\((?:json = )?\"1\"\\)")
        assertThat(source).containsPattern("@JsonEnumValue\\((?:json = )?\"2\"\\)")
    }

    @Test
    fun `M preserve sealed scalar and object alternatives without subtype lists W generate()`(@TempDir tempDir: File) {
        // Given
        val definition = readFixture("/jsonschemanew/template-event.json")
        val testedGenerator = FileGenerator(tempDir, "com.example.model", logger)

        // When
        testedGenerator.generate(definition)

        // Then
        val source = generatedSource(tempDir, "TemplateEvent")
        assertThat(
            source
        ).contains("sealed class Choice", "class String(", "class Long(", "class Details(", "val enabled: Boolean")
        assertThat(Regex("@JsonValue\\b").findAll(source).count()).isEqualTo(2)
        assertThat(source).containsPattern("val item: (?:kotlin\\.)?String")
        assertThat(source).containsPattern("val item: (?:kotlin\\.)?Long")
        assertThat(source).doesNotContain("@JsonUnion", "fun toJson", "fun fromJson")
    }

    @Test
    fun `M keep referenced types nested independently in each private root W generate()`(@TempDir tempDir: File) {
        // Given
        val first = readFixture("/input/cross_file_one_of_primitive_a.json")
        val second = readFixture("/input/cross_file_one_of_primitive_b.json")
        val testedGenerator = FileGenerator(tempDir, "com.example.model", logger)

        // When
        testedGenerator.generate(first)
        testedGenerator.generate(second)

        // Then
        val firstSource = generatedSource(tempDir, "CrossFileOneOfPrimitiveA")
        val secondSource = generatedSource(tempDir, "CrossFileOneOfPrimitiveB")
        assertThat(firstSource).contains("private class CrossFileOneOfPrimitiveASpec", "sealed class Path")
        assertThat(secondSource).contains("private class CrossFileOneOfPrimitiveBSpec", "sealed class Path")
        assertThat(firstSource).doesNotContain("CrossFileOneOfPrimitiveBSpec")
        assertThat(secondSource).doesNotContain("CrossFileOneOfPrimitiveASpec")
    }

    @Test
    fun `M keep identical object shapes in their own sealed parents W generate()`(@TempDir tempDir: File) {
        // Given
        val definition = readFixture("/jsonschemanew/variant-parents.json")
        val testedGenerator = FileGenerator(tempDir, "com.example.model", logger)

        // When
        testedGenerator.generate(definition)

        // Then
        val source = generatedSource(tempDir, "VariantParents")
        val objectVariantParents = Regex(
            """class\s+\w+\(\s*(?:public\s+)?val `?value`?: (?:kotlin\.)?String,?\s*\)\s*:\s*(FirstChoice|SecondChoice)\(\)"""
        ).findAll(source).map { it.groupValues[1] }.toList()
        assertThat(objectVariantParents).containsExactlyInAnyOrder("FirstChoice", "SecondChoice")
        val plainDeclaration = checkNotNull(Regex("""class Plain\([^)]*\)([^\n]*)""").find(source))
        assertThat(plainDeclaration.groupValues[1]).doesNotContain(":")
        assertThat(
            source
        ).contains("val plain: Plain", "val firstChoice: FirstChoice", "val secondChoice: SecondChoice")
    }

    private fun readFixture(path: String): TypeDefinition = JsonSchemaReader(emptyMap(), logger)
        .readSchema(File(checkNotNull(javaClass.getResource(path)).toURI()))

    private fun generatedSource(tempDir: File, rootName: String): String =
        File(tempDir, "com/example/model/${rootName}Spec.kt").readText(Charsets.UTF_8)
}
