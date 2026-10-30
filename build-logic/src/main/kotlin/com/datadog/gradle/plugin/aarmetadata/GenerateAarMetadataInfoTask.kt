/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.gradle.plugin.aarmetadata

import org.gradle.api.DefaultTask
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

/**
 * Normalizes the AAR metadata properties produced by AGP's `writeReleaseAarMetadata` task
 * into the checked-in format: comments (holding the unstable generation time) dropped,
 * entries sorted.
 */
@CacheableTask
abstract class GenerateAarMetadataInfoTask : DefaultTask() {

    @get:PathSensitive(PathSensitivity.NONE)
    @get:InputFile
    abstract val aarMetadataPropertiesFile: RegularFileProperty

    @get:OutputFile
    abstract val aarMetadataFile: RegularFileProperty

    init {
        group = "datadog"
        description = "List the AAR metadata properties of the produced AAR"
    }

    // region Task

    @TaskAction
    fun applyTask() {
        val propertiesFile = aarMetadataPropertiesFile.get().asFile
        val properties = propertiesFile.readLines()
            // comment lines are holding generation time, which is not stable
            .filterNot { it.isBlank() || it.trimStart().startsWith("#") }
            .sorted()

        logger.lifecycle(
            "AAR metadata of ${project.name}:\n" +
                properties.joinToString("\n")
        )

        aarMetadataFile.get().asFile
            .writeText(properties.joinToString(separator = "\n", postfix = "\n"))
    }

    // endregion
}
