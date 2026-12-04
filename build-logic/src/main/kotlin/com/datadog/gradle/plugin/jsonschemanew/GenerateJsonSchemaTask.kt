/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.gradle.plugin.jsonschemanew

import com.datadog.gradle.plugin.jsonschemanew.generator.FileGenerator
import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.FileSystemOperations
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import javax.inject.Inject

/** Explicit regeneration of committed model templates; registering this task does not wire compilation. */
@CacheableTask
abstract class GenerateJsonSchemaTask @Inject constructor(
    private val fileSystemOperations: FileSystemOperations
) : DefaultTask() {
    /** Schema directory. Watching its entire contents includes local referenced schemas in cache inputs. */
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val inputDir: DirectoryProperty

    /** Selected root schemas. Only files directly inside [inputDir] are emitted as template roots. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val inputFiles: ConfigurableFileCollection

    /** Additional directory to watch when schemas reference files outside [inputDir]. */
    @get:Optional
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val extraInputWatchDir: DirectoryProperty

    @get:Input
    abstract val targetPackageName: Property<String>

    @get:Input
    abstract val ignoredFiles: ListProperty<String>

    @get:Input
    abstract val inputNameMapping: MapProperty<String, String>

    /** Dedicated template source directory; successful regeneration replaces its entire contents. */
    @get:OutputDirectory
    abstract val destinationGenDirectory: DirectoryProperty

    init {
        group = "datadog"
        description = "Generate private annotated Kotlin model templates from JSON schemas"
        ignoredFiles.convention(emptyList())
        inputNameMapping.convention(emptyMap())
        inputFiles.from(inputDir.map { it.asFileTree.matching { include("**/*.json") } })
    }

    @TaskAction
    fun performTask() {
        require(targetPackageName.get().isNotBlank()) { "A targetPackageName is required." }
        val input = inputDir.get().asFile.canonicalFile
        val roots = inputFiles.files.filter {
            it.isFile && it.extension == "json" && it.parentFile.canonicalFile == input &&
                it.name !in ignoredFiles.get()
        }.sortedBy { it.name }
        require(roots.isNotEmpty()) { "No root JSON schemas selected in $input." }

        // Parse and emit before replacing committed files, so an invalid schema leaves them intact.
        val staging = temporaryDir.resolve("templates")
        fileSystemOperations.delete { delete(staging) }
        val reader = JsonSchemaReader(inputNameMapping.get(), logger)
        val generator = FileGenerator(staging, targetPackageName.get(), logger)
        roots.forEach { generator.generate(reader.readSchema(it)) }
        fileSystemOperations.sync {
            from(staging)
            into(destinationGenDirectory.get().asFile)
        }
    }
}
