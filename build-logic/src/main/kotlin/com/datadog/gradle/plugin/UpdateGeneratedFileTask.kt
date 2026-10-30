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
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

/**
 * Developer-facing "update the checked-in generated file" task: copies the freshly
 * generated content (produced under `build/` by the matching `*Content` generation
 * task) into the checked-in file in `api/`.
 */
@CacheableTask
abstract class UpdateGeneratedFileTask : DefaultTask() {

    @get:PathSensitive(PathSensitivity.NONE)
    @get:InputFile
    abstract val generatedFile: RegularFileProperty

    @get:OutputFile
    abstract val checkedInFile: RegularFileProperty

    init {
        group = "datadog"
    }

    // region Task

    @TaskAction
    fun applyTask() {
        val target = checkedInFile.get().asFile
        target.parentFile.mkdirs()
        target.writeBytes(generatedFile.get().asFile.readBytes())
    }

    // endregion
}
