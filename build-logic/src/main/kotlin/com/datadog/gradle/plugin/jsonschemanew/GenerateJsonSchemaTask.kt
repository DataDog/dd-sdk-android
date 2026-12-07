/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.gradle.plugin.jsonschemanew

import com.datadog.android.model.codegen.KotlinModelGenerator
import com.datadog.android.model.codegen.schema.ModelCodegenConfig
import com.datadog.android.model.codegen.schema.SchemaModelReader
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.FileSystemOperations
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File
import javax.inject.Inject

/** Generates final Kotlin models through the shared, input-independent code generator. */
@CacheableTask
abstract class GenerateJsonSchemaTask @Inject constructor(
    private val fileSystemOperations: FileSystemOperations
) : DefaultTask() {
    /** Schema directory. Watching its entire contents includes local referenced schemas in cache inputs. */
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val inputDir: DirectoryProperty

    /** Root paths relative to [inputDir], each with its generation options. Unlisted files may be referenced. */
    @get:Input
    abstract val inputFiles: ListProperty<Pair<String, ModelCodegenConfig>>

    @get:Input
    abstract val targetPackageName: Property<String>

    /** Dedicated generated source directory; successful generation replaces its entire contents. */
    @get:OutputDirectory
    abstract val destinationGenDirectory: DirectoryProperty

    init {
        group = "datadog"
        description = "Generate Kotlin models, builders and JSON adapters from JSON schemas"
        inputFiles.convention(emptyList())
    }

    @TaskAction
    fun performTask() {
        require(targetPackageName.get().isNotBlank()) { "A targetPackageName is required." }
        val input = inputDir.get().asFile.canonicalFile
        val roots = inputFiles.get().map { (path, config) ->
            require(!File(path).isAbsolute) { "Schema paths must be relative to inputDir: $path" }
            val file = input.resolve(path).canonicalFile
            require(file.toPath().startsWith(input.toPath())) { "Schema is outside inputDir: $path" }
            require(file.isFile && file.extension == "json") { "Root JSON schema does not exist: $path" }
            file to config
        }

        // Parse and emit before replacing outputs, so an invalid schema leaves existing outputs intact.
        val staging = temporaryDir.resolve("sources")
        fileSystemOperations.delete { delete(staging) }
        staging.mkdirs()
        val reader = SchemaModelReader(
            packageName = targetPackageName.get(),
            log = { logger.info(it) },
            inputDir = input
        )
        val models = reader.readSchemas(roots)
        KotlinModelGenerator().generate(models).forEach { it.writeTo(staging) }
        fileSystemOperations.sync {
            from(staging)
            into(destinationGenDirectory.get().asFile)
        }
    }
}
