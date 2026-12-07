/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.model.codegen.schema

import com.datadog.android.model.codegen.ModelSpec
import com.squareup.kotlinpoet.ClassName
import java.io.File

/** Reads JSON Schema roots into the shared generator model, without intermediate Kotlin sources. */
class SchemaModelReader(
    private val packageName: String,
    private val log: (String) -> Unit = {},
    private val inputDir: File? = null
) {
    fun readSchema(file: File, config: ModelCodegenConfig): Map<ClassName, ModelSpec> =
        readSchemas(listOf(file to config))

    /** Each root owns its referenced types; input files are read in filename order. */
    fun readSchemas(files: Iterable<Pair<File, ModelCodegenConfig>>): Map<ClassName, ModelSpec> {
        require(packageName.isNotBlank()) { "A packageName is required." }
        val reader = JsonSchemaReader(log, inputDir)
        val models = linkedMapOf<ClassName, ModelSpec>()
        files.sortedBy { it.first.name }.forEach { (file, config) ->
            require(config.name.isEmpty() || config.name.isSimpleName()) {
                "A generated model name must be a simple Kotlin class name: ${config.name}"
            }
            val mapper = SchemaModelMapper(packageName, config)
            mapper.map(reader.readSchema(file, config.name)).forEach { (name, model) ->
                require(name !in models) { "Duplicate generated model name: $name" }
                models[name] = model
            }
        }
        return models
    }

    private fun String.isSimpleName(): Boolean =
        any { it != '_' } && '$' !in this && Character.isJavaIdentifierStart(first()) &&
            drop(1).all { Character.isJavaIdentifierPart(it) }
}
