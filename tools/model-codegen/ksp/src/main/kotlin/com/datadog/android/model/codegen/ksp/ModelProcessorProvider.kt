/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.model.codegen.ksp

import com.datadog.android.model.codegen.GenerationOptions
import com.datadog.android.model.codegen.KotlinModelGenerator
import com.google.devtools.ksp.getClassDeclarationByName
import com.google.devtools.ksp.processing.CodeGenerator
import com.google.devtools.ksp.processing.Dependencies
import com.google.devtools.ksp.processing.KSPLogger
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.processing.SymbolProcessor
import com.google.devtools.ksp.processing.SymbolProcessorEnvironment
import com.google.devtools.ksp.processing.SymbolProcessorProvider
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.validate
import com.squareup.kotlinpoet.ksp.writeTo

class ModelProcessorProvider : SymbolProcessorProvider {
    override fun create(environment: SymbolProcessorEnvironment): SymbolProcessor =
        ModelProcessor(environment.codeGenerator, environment.logger)
}

private class ModelProcessor(
    private val codeGenerator: CodeGenerator,
    private val logger: KSPLogger
) : SymbolProcessor {
    private val emitted = mutableSetOf<String>()

    override fun process(resolver: Resolver): List<KSAnnotated> {
        val annotated = listOf(
            "com.datadog.android.model.codegen.annotations.GenerateBuilder",
            "com.datadog.android.model.codegen.annotations.GenerateJson"
        ).flatMap { resolver.getSymbolsWithAnnotation(it).toList() }.distinct()
        val roots = annotated.filterIsInstance<KSClassDeclaration>()
        annotated.filterNot { it is KSClassDeclaration }.forEach {
            logger.error("Model generation annotations apply to classes only.", it)
        }
        if (roots.any { !it.validate(enableNewFeatures = true) }) return roots
        if (roots.isEmpty()) return emptyList()
        val graph = ModelGraph(resolver, logger)
        val models = graph.build(roots) ?: return emptyList()
        val dependencies = Dependencies(
            aggregating = true,
            *graph.origins.values.mapNotNull { it.containingFile }.distinct().toTypedArray()
        )
        val options = GenerationOptions(
            supportsOrgJson = resolver.getClassDeclarationByName("org.json.JSONObject") != null &&
                resolver.getClassDeclarationByName("org.json.JSONArray") != null
        )
        KotlinModelGenerator().generate(models, options).forEach { file ->
            if (emitted.add(file.packageName + "." + file.name)) {
                file.writeTo(codeGenerator, dependencies)
            }
        }
        return emptyList()
    }
}
