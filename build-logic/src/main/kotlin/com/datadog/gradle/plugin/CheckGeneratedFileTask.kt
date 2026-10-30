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
        val generated = generatedFile.get().asFile.readLines()
        val checkedIn = checkedInFile.get().asFile.readLines()

        if (generated != checkedIn) {
            val remainingCheckedIn = checkedIn.toMutableList()
            val missingFromCheckedIn = generated.filter { !remainingCheckedIn.remove(it) }
            error(
                "Make sure you run the $updateTaskName task before you push your PR.\n" +
                    missingFromCheckedIn.joinToString("\n") { "+$it" } +
                    "\n" +
                    remainingCheckedIn.joinToString("\n") { "-$it" }
            )
        }

        checkMarker.get().asFile.parentFile.mkdirs()
        checkMarker.get().asFile.writeText("ok\n")
    }

    // endregion
}
