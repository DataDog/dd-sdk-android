/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.gradle.plugin.jsonschemanew

import com.datadog.android.model.codegen.annotations.ConstructorVisibility
import com.datadog.android.model.codegen.schema.ModelCodegenConfig
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

internal class GenerateJsonSchemaTaskTest {
    @Test
    fun `M apply per-file options to nested paths W performTask()`(@TempDir fakeTempDir: File) {
        // Given
        val testedTask = task(fakeTempDir)
        fixture("task-model.json", testedTask.inputDir.file("nested/model.json").get().asFile)
        testedTask.inputFiles.set(
            listOf(
                "nested/model.json" to ModelCodegenConfig(
                    json = true,
                    name = "First",
                    constructorVisibility = ConstructorVisibility.INTERNAL
                ),
                "nested/model.json" to ModelCodegenConfig(builder = true, name = "Second"),
                "nested/model.json" to ModelCodegenConfig(
                    name = "Plain",
                    constructorVisibility = ConstructorVisibility.PUBLIC
                )
            )
        )

        // When
        testedTask.performTask()

        // Then
        val output = testedTask.destinationGenDirectory.get().asFile.resolve("com/example/model")
        assertThat(output.resolve("First.kt").readText())
            .contains(
                "class First internal constructor",
                "public fun toJson(): JsonElement",
                "public companion object",
                "@JvmStatic",
                "public fun fromJson(json: String): First",
                "object JsonAdapter",
                "JsonAdapter.toJson(this)",
                "JsonAdapter.fromJsonObject(json)"
            )
            .doesNotContain("class Builder")
        assertThat(output.resolve("Second.kt").readText())
            .contains("class Second private constructor", "class Builder")
            .doesNotContain("fun toJson(", "fun fromJson", "object JsonAdapter")
        assertThat(output.resolve("Plain.kt").readText())
            .contains("class Plain")
            .doesNotContain(
                "private constructor",
                "internal constructor",
                "class Builder",
                "fun toJson(",
                "fun fromJson",
                "object JsonAdapter"
            )
        assertThat(output.walkTopDown().filter { it.isFile && it.name.endsWith("JsonAdapter.kt") }.toList())
            .isEmpty()
        assertThat(output.resolve("internal/FirstJsonValues.kt")).exists()
    }

    @Test
    fun `M remove stale output W performTask() {empty root list}`(@TempDir fakeTempDir: File) {
        // Given
        val testedTask = task(fakeTempDir)
        val output = testedTask.destinationGenDirectory.get().asFile
        output.mkdirs()
        val oldModel = output.resolve("Old.kt").apply { writeText("old generated model") }
        testedTask.inputFiles.set(emptyList())

        // When
        testedTask.performTask()

        // Then
        assertThat(oldModel).doesNotExist()
    }

    @Test
    fun `M preserve output when reference leaves tracked directory W performTask()`(@TempDir fakeTempDir: File) {
        // Given
        val testedTask = task(fakeTempDir)
        fixture("outside-reference.json", testedTask.inputDir.file("model.json").get().asFile)
        fixture("task-model.json", fakeTempDir.resolve("outside.json"))
        val output = testedTask.destinationGenDirectory.get().asFile
        output.mkdirs()
        val oldModel = output.resolve("Old.kt").apply { writeText("old generated model") }
        testedTask.inputFiles.set(listOf("model.json" to ModelCodegenConfig(json = true)))

        // When / Then
        assertThatThrownBy { testedTask.performTask() }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("inputDir")
        assertThat(oldModel).hasContent("old generated model")
    }

    private fun task(directory: File): GenerateJsonSchemaTask {
        val project = ProjectBuilder.builder().withProjectDir(directory).build()
        return project.tasks.register("generateModels", GenerateJsonSchemaTask::class.java).get().apply {
            inputDir.set(directory.resolve("schemas").apply { mkdirs() })
            targetPackageName.set("com.example.model")
            destinationGenDirectory.set(directory.resolve("models"))
        }
    }

    private fun fixture(name: String, destination: File) {
        destination.parentFile.mkdirs()
        destination.writeText(checkNotNull(javaClass.getResource("/jsonschemanew/$name")).readText())
    }
}
