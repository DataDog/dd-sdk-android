/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.model.codegen

import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.FileSpec

/** Generates Kotlin sources from a resolved model graph, independently of its input format. */
class KotlinModelGenerator {
    fun generate(models: Map<ClassName, ModelSpec>): List<FileSpec> {
        val firstTarget = models.values.minByOrNull { it.targetName.canonicalName }?.targetName ?: return emptyList()
        val supportPackage = if (firstTarget.packageName.isEmpty()) {
            "internal"
        } else {
            "${firstTarget.packageName}.internal"
        }
        val supportName = ClassName(supportPackage, firstTarget.simpleNames.first() + "JsonValues")
        val jsonGenerator = JsonCodecGenerator(supportName)
        val builderGenerator = BuilderGenerator(jsonGenerator)
        val files = mutableListOf<FileSpec>()
        val roots = models.values.filter { it.generateClass && !hasGeneratedOwner(it, models) }
        val externalAdapters = models.values.filter { !it.generateClass && it.json }
        val outputNames = roots.map { it.targetName } + externalAdapters.map { adapterName(it) }
        require(
            outputNames.distinct().size == outputNames.size &&
                (models.values.none { it.json } || supportName !in outputNames)
        ) {
            "Generated model and JSON adapter output names collide. Rename the conflicting source types."
        }

        roots.forEach { model ->
            files += FileSpec.builder(model.targetName)
                .addType(builderGenerator.generate(model, models))
                .build()
        }
        externalAdapters.forEach { model ->
            files += FileSpec.builder(adapterName(model))
                .addType(jsonGenerator.generate(model, models))
                .build()
        }
        if (models.values.any { it.json }) files += JsonSupportGenerator().generate(supportName)
        return files
    }

    private fun hasGeneratedOwner(model: ModelSpec, models: Map<ClassName, ModelSpec>): Boolean =
        model.targetName.enclosingClassName()?.let { models[it]?.generateClass } == true
}
