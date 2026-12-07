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
    private val inputNameMapping: Map<String, String> = emptyMap(),
    private val generateBuilder: Boolean = true,
    private val generateJson: Boolean = true,
    private val log: (String) -> Unit = {}
) {
    fun readSchema(file: File): Map<ClassName, ModelSpec> = readSchemas(listOf(file))

    /** Each root owns its referenced types; input files are read in filename order. */
    fun readSchemas(files: Iterable<File>): Map<ClassName, ModelSpec> {
        require(packageName.isNotBlank()) { "A packageName is required." }
        val reader = JsonSchemaReader(inputNameMapping, log)
        val mapper = SchemaModelMapper(packageName, generateBuilder, generateJson)
        val models = linkedMapOf<ClassName, ModelSpec>()
        files.sortedBy { it.name }.forEach { file ->
            mapper.map(reader.readSchema(file)).forEach { (name, model) ->
                require(name !in models) { "Duplicate generated model name: $name" }
                models[name] = model
            }
        }
        return models
    }
}
