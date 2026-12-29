/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.gradle.plugin.jsonschema

import com.datadog.android.model.codegen.schema.ModelCodegenConfig
import com.datadog.gradle.plugin.jsonschema.generator.FileGenerator
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.FileSystemOperations
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.Nested
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import javax.inject.Inject

@CacheableTask
abstract class GenerateJsonSchemaTask @Inject constructor(
    private val fileSystemOperations: FileSystemOperations
) : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val inputDir: DirectoryProperty

    @get:Nested
    abstract val inputFiles: ListProperty<ModelCodegenConfig>

    @get:Input
    abstract val targetPackageName: Property<String>

    @get:OutputDirectory
    abstract val destinationGenDirectory: DirectoryProperty

    /** Tracks references outside inputDir, as configured by the SDK module. */
    @get:InputDirectory
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val extraInputWatchDir: DirectoryProperty

    init {
        group = "datadog"
        description = "Read source JSON schema files and generate the relevant Kotlin data classes"
        inputFiles.convention(emptyList())
    }

    @TaskAction
    fun performTask() {
        val outputDir = destinationGenDirectory.get().asFile
        // Gradle doesn't remove previous outputs of non-incremental tasks, so models generated from
        // schemas that were since removed or renamed would otherwise stay and get compiled.
        fileSystemOperations.delete { delete(outputDir.listFiles().orEmpty()) }
        inputFiles.get().forEach { config ->
            val reader = JsonSchemaReader(logger)
            val generator = FileGenerator(
                outputDir = outputDir,
                packageName = targetPackageName.get(),
                logger = logger,
                internalModels = config.internalVisibility,
                generateConstructorDefaults = config.generateConstructorDefaults
            )
            generator.generate(reader.readSchema(config.file, config.nameOverride))
        }
    }
}
