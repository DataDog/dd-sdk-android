/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.gradle.plugin

import com.datadog.gradle.plugin.apisurface.CheckApiSurfaceTask
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.gradle.api.Project
import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class GeneratedFileTasksTest {

    @TempDir
    lateinit var tempDir: File

    private lateinit var project: Project
    private lateinit var generatedFile: File
    private lateinit var checkedInFile: File
    private lateinit var markerFile: File

    @BeforeEach
    fun setUp() {
        project = ProjectBuilder.builder().withProjectDir(tempDir).build()
        generatedFile = File(tempDir, "build/generated.txt").apply {
            parentFile.mkdirs()
            writeText("a=1\nb=2\n")
        }
        checkedInFile = File(tempDir, "api/checked-in.txt").apply {
            parentFile.mkdirs()
            writeText("a=1\nb=2\n")
        }
        markerFile = File(tempDir, "build/check/check.ok")
    }

    @Test
    fun `M pass and write marker W generated matches checked-in file`() {
        val task = newCheckTask()
        task.applyTask()

        assertThat(markerFile).exists()
    }

    @Test
    fun `M fail with update task hint W generated differs from checked-in file`() {
        val task = newCheckTask()
        checkedInFile.writeText("a=1\nb=3\n")

        assertThatThrownBy { task.applyTask() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("generateApiSurface")
            .hasMessageContaining("+b=2")
            .hasMessageContaining("-b=3")

        // a failed check must not leave a marker behind
        assertThat(markerFile).doesNotExist()
    }

    @Test
    fun `M report both sides W lines are reordered between generated and checked-in`() {
        val task = newCheckTask()
        checkedInFile.writeText("b=2\na=1\n")

        assertThatThrownBy { task.applyTask() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("+a=1")
            .hasMessageContaining("-a=1")

        assertThat(markerFile).doesNotExist()
    }

    @Test
    fun `M fail on trailing newline difference only W files differ by trailing newline`() {
        val task = newCheckTask()
        checkedInFile.writeText("a=1\nb=2")

        assertThatThrownBy { task.applyTask() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("differ only by a trailing newline")

        assertThat(markerFile).doesNotExist()
    }

    @Test
    fun `M copy generated content W update task runs`() {
        val task = project.tasks.register("updateTask", UpdateGeneratedFileTask::class.java).get()
        task.generatedFile.set(generatedFile)
        task.checkedInFile.set(checkedInFile)

        checkedInFile.writeText("stale\n")
        task.applyTask()

        assertThat(checkedInFile).hasContent("a=1\nb=2\n")
    }

    // region Internal

    private fun newCheckTask(): CheckApiSurfaceTask {
        val task = project.tasks.register("checkTask", CheckApiSurfaceTask::class.java).get()
        task.generatedFile.set(generatedFile)
        task.checkedInFile.set(checkedInFile)
        task.checkMarker.set(markerFile)
        return task
    }

    // endregion
}
