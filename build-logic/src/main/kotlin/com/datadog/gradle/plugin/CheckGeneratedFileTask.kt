/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.gradle.plugin

import org.gradle.api.DefaultTask
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

/**
 * Compares the freshly generated file (produced under `build/` by the matching
 * `*Content` generation task) with the checked-in file in `api/`, failing the
 * build when they differ. No git access is needed: the checked-in file is read
 * from the working tree, and nothing in a check build writes into `api/`.
 */
@CacheableTask
abstract class CheckGeneratedFileTask(
    /**
     * Name of the task that updates the checked-in file (shown in the failure
     * message, e.g. `generateApiSurface`).
     */
    @Internal val updateTaskName: String
) : DefaultTask() {

    @get:PathSensitive(PathSensitivity.NONE)
    @get:InputFile
    abstract val generatedFile: RegularFileProperty

    @get:PathSensitive(PathSensitivity.NONE)
    @get:InputFile
    abstract val checkedInFile: RegularFileProperty

    @get:OutputFile
    abstract val checkMarker: RegularFileProperty

    // region Task

    @TaskAction
    fun applyTask() {
        val generated = generatedFile.get().asFile.readText()
        val checkedIn = checkedInFile.get().asFile.readText()

        if (generated != checkedIn) {
            val differences = describeDifferences(generated, checkedIn)
            error(
                "Make sure you run the $updateTaskName task before you push your PR.\n$differences"
            )
        }

        checkMarker.get().asFile.parentFile.mkdirs()
        checkMarker.get().asFile.writeText("ok\n")
    }

    // endregion

    // region Internal

    /** Same semantics as `File.readLines`: a trailing newline does not add an empty line. */
    private fun String.toLines(): List<String> =
        if (isEmpty()) {
            emptyList()
        } else if (endsWith("\n")) {
            dropLast(1).split("\n")
        } else {
            split("\n")
        }

    private fun describeDifferences(generated: String, checkedIn: String): String {
        val diff = lineDiff(generated.toLines(), checkedIn.toLines())
        if (diff.isEmpty()) {
            return "the generated file and the checked-in file differ only by a trailing newline"
        }
        return diff.joinToString("\n")
    }

    /**
     * Simple ordered line diff: `+` lines are in the generated file and missing from the
     * checked-in file, `-` lines the other way around. Reordered lines show up as a `-`/`+` pair
     * in order.
     *
     * ponytail: O(n*m) LCS table; generated files are at most a few hundred lines, so this is
     * instant. Switch to a streaming diff if file sizes grow by orders of magnitude.
     */
    private fun lineDiff(generated: List<String>, checkedIn: List<String>): List<String> {
        val lcs = Array(generated.size + 1) { IntArray(checkedIn.size + 1) }
        for (i in generated.indices.reversed()) {
            for (j in checkedIn.indices.reversed()) {
                lcs[i][j] = if (generated[i] == checkedIn[j]) {
                    lcs[i + 1][j + 1] + 1
                } else {
                    maxOf(lcs[i + 1][j], lcs[i][j + 1])
                }
            }
        }

        val differences = mutableListOf<String>()
        var i = 0
        var j = 0
        while (i < generated.size && j < checkedIn.size) {
            when {
                generated[i] == checkedIn[j] -> {
                    i++
                    j++
                }
                lcs[i + 1][j] >= lcs[i][j + 1] -> {
                    differences.add("+${generated[i]}")
                    i++
                }
                else -> {
                    differences.add("-${checkedIn[j]}")
                    j++
                }
            }
        }
        while (i < generated.size) {
            differences.add("+${generated[i]}")
            i++
        }
        while (j < checkedIn.size) {
            differences.add("-${checkedIn[j]}")
            j++
        }
        return differences
    }

    // endregion
}
