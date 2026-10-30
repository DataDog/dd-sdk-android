/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.gradle.plugin.apisurface

import com.datadog.gradle.config.taskConfig
import com.datadog.gradle.plugin.UpdateGeneratedFileTask
import com.datadog.gradle.plugin.jsonschema.GenerateJsonSchemaTask
import org.gradle.api.NamedDomainObjectProvider
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.ResolvableConfiguration
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.register
import org.gradle.kotlin.dsl.withType
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmCompilerOptions
import org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask
import org.jetbrains.kotlin.gradle.tasks.KotlinCompileTool
import java.nio.file.Paths

class ApiSurfacePlugin : Plugin<Project> {

    override fun apply(target: Project) {
        val srcDir = target.layout.projectDirectory
            .dir(Paths.get("src", "main").toString())
        val apiDir = target.layout.projectDirectory
            .dir("api")
        val kotlinSurfaceFile = apiDir.file(FILE_NAME)
        val compilerMetaFile = apiDir.file("compiler-meta.txt")

        val jsonToModelGenerations = target.tasks.withType<GenerateJsonSchemaTask>()
        val parserClasspath = target.createParserConfiguration()
        val generateApiSurfaceContentTask = target.tasks
            .register<GenerateApiSurfaceTask>(TASK_GEN_API_SURFACE_CONTENT) {
                this.srcDir.set(srcDir)
                this.genDir.from(jsonToModelGenerations.map { it.destinationGenDirectory })
                this.parserClasspath.from(parserClasspath)
                this.surfaceFile.set(target.layout.buildDirectory.file(GENERATED_API_SURFACE_FILE))
            }
        target.tasks
            .register<UpdateGeneratedFileTask>(TASK_GEN_KOTLIN_API_SURFACE) {
                generatedFile.set(generateApiSurfaceContentTask.flatMap { it.surfaceFile })
                checkedInFile.set(kotlinSurfaceFile)
            }

        target.tasks
            .register<CheckApiSurfaceTask>(TASK_CHECK_API_SURFACE) {
                this.generatedFile.set(generateApiSurfaceContentTask.flatMap { it.surfaceFile })
                this.checkedInFile.set(kotlinSurfaceFile)
                this.checkMarker.set(checkMarkerFile(target, TASK_CHECK_API_SURFACE))
                if (target.plugins.hasPlugin(GEN_JAVA_API_LAYOUT_PLUGIN)) {
                    // the Java API dump is owned by BCV: its `apiCheck` compares the
                    // checked-in `.api` file with freshly generated output in-process
                    dependsOn(TASK_CHECK_JAVA_API_SURFACE)
                }
            }

        val kotlinCompilations = target.tasks.withType<KotlinCompilationTask<KotlinJvmCompilerOptions>>()
        val generateCompilerMetaContentTask = target.tasks
            .register<GenerateCompilerMetaTask>(TASK_GEN_COMPILER_METADATA_CONTENT) {
                compiledClassesDirectory.set(
                    kotlinCompilations.named("compileReleaseKotlin")
                        .flatMap { (it as KotlinCompileTool).destinationDirectory }
                )
                metadataInfoFile.set(target.layout.buildDirectory.file(GENERATED_COMPILER_META_FILE))
            }

        target.tasks
            .register<UpdateGeneratedFileTask>(TASK_GEN_COMPILER_METADATA) {
                generatedFile.set(generateCompilerMetaContentTask.flatMap { it.metadataInfoFile })
                checkedInFile.set(compilerMetaFile)
            }

        target.tasks
            .register<CheckCompilerMetaTask>(TASK_CHECK_COMPILER_METADATA) {
                this.generatedFile.set(generateCompilerMetaContentTask.flatMap { it.metadataInfoFile })
                this.checkedInFile.set(compilerMetaFile)
                this.checkMarker.set(checkMarkerFile(target, TASK_CHECK_COMPILER_METADATA))
            }

        val isGeneratedFilesCheckBuild = target.isGeneratedFilesCheckBuild()
        target.taskConfig<KotlinCompilationTask<KotlinJvmCompilerOptions>> {
            if (name == "compileReleaseKotlin") {
                finalizedBy(generateCompilerMetaContentTask)
            }
            // writes under build/ only, so it cannot mask a stale checked-in file
            finalizedBy(generateApiSurfaceContentTask)
            // Java API generation task does a cleanup of all files in the output
            // folder, so let it run first
            if (target.plugins.hasPlugin(GEN_JAVA_API_LAYOUT_PLUGIN)) {
                val isCi = target.providers.environmentVariable("CI")
                    .map { it.toBoolean() }
                    .orElse(false)
                // regenerating the checked-in `.api` file during a check build would
                // hide the drift the check is supposed to report (BCV's `apiDump`
                // writes directly into `api/`), so only regenerate when no check task
                // is requested
                if (!isGeneratedFilesCheckBuild) {
                    if (isCi.get()) {
                        // Java API generation wires to the release build type, so we can afford triggering compilation
                        // of release type locally when we run debug compilation, but we would like to avoid it on CI
                        if (name == "compileReleaseKotlin") {
                            finalizedBy(TASK_GEN_JAVA_API_SURFACE)
                        }
                    } else {
                        finalizedBy(TASK_GEN_JAVA_API_SURFACE)
                    }
                }
            }
        }
    }

    /**
     * Classpath the API surface generator parses sources with. It is resolved as a project
     * dependency rather than shipped with this plugin, to keep a second copy of
     * `kotlin-compiler-embeddable` off the buildscript classpath, where it would clash with the
     * one bundled with the Kotlin Gradle plugin.
     */
    @Suppress("UnstableApiUsage")
    private fun Project.createParserConfiguration(): NamedDomainObjectProvider<ResolvableConfiguration> {
        val compilerEmbeddable = extensions.getByType<VersionCatalogsExtension>()
            .named("libs")
            .findLibrary("kotlinCompilerEmbeddable")
            .orElseThrow { IllegalStateException("No `kotlinCompilerEmbeddable` library found in the version catalog") }
        val parserDependencies = configurations.dependencyScope(CONFIGURATION_PARSER_DEPENDENCIES) {
            dependencies.addLater(compilerEmbeddable)
        }
        return configurations.resolvable(CONFIGURATION_PARSER) {
            extendsFrom(parserDependencies)
        }
    }

    // region Internal

    /**
     * True when the requested tasks include any generated-files check. In such a build, tasks that
     * rewrite the checked-in generated files must not run (they would mask a stale file), so the
     * BCV `apiDump` finalizer is skipped.
     */
    private fun Project.isGeneratedFilesCheckBuild(): Boolean {
        val requestedTaskNames = gradle.startParameter.taskNames.map { it.substringAfterLast(':') }
        return requestedTaskNames.any { it in GENERATED_FILES_CHECK_TASKS }
    }

    private fun checkMarkerFile(project: Project, checkTaskName: String) = project.layout.buildDirectory
        .file("datadogGenerated/check/$checkTaskName.ok")

    // endregion

    companion object {
        const val CONFIGURATION_PARSER = "apiSurfaceParser"
        const val CONFIGURATION_PARSER_DEPENDENCIES = "apiSurfaceParserDependencies"
        const val TASK_GEN_KOTLIN_API_SURFACE = "generateApiSurface"
        const val TASK_GEN_API_SURFACE_CONTENT = "generateApiSurfaceContent"
        const val TASK_GEN_COMPILER_METADATA = "generateCompilerMetadata"
        const val TASK_GEN_COMPILER_METADATA_CONTENT = "generateCompilerMetadataContent"
        const val TASK_GEN_JAVA_API_SURFACE = "apiDump"
        const val TASK_CHECK_JAVA_API_SURFACE = "apiCheck"
        const val TASK_CHECK_API_SURFACE = "checkApiSurfaceChanges"
        const val TASK_CHECK_COMPILER_METADATA = "checkCompilerMetadataChanges"
        const val FILE_NAME = "apiSurface"
        const val GENERATED_API_SURFACE_FILE = "datadogGenerated/apiSurface"
        const val GENERATED_COMPILER_META_FILE = "datadogGenerated/compiler-meta.txt"
        const val GEN_JAVA_API_LAYOUT_PLUGIN = "binary-compatibility-validator"

        private val GENERATED_FILES_CHECK_TASKS = setOf(
            "checkGeneratedFiles",
            "checkApiSurfaceChanges",
            "checkApiSurfaceChangesAll",
            "checkCompilerMetadataChanges",
            "checkCompilerMetadataChangesAll",
            "checkAarMetadataInfoChanges",
            "checkAarMetadataInfoChangesAll",
            "checkTransitiveDependenciesList",
            "checkTransitiveDependenciesListAll",
            "checkDependencyLicenses",
            "checkDependencyLicensesAll"
        )
    }
}
