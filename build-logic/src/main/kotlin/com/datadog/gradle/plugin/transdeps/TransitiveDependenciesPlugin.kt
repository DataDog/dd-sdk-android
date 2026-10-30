/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.gradle.plugin.transdeps

import com.datadog.gradle.config.taskConfig
import com.datadog.gradle.plugin.UpdateGeneratedFileTask
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.kotlin.dsl.register
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmCompilerOptions
import org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask

class TransitiveDependenciesPlugin : Plugin<Project> {

    override fun apply(target: Project) {
        val generateTransitiveDependenciesContentTask = target.tasks
            .register<GenerateTransitiveDependenciesTask>(TASK_GEN_TRANSITIVE_DEPS_CONTENT) {
                dependenciesFile.set(
                    target.layout.buildDirectory.file(GENERATED_TRANSITIVE_DEPS_FILE)
                )
                resolvedArtifacts.from(
                    target.configurations.named("releaseCompileClasspath").map {
                        it.incoming.artifactView {
                            componentFilter { it !is ProjectComponentIdentifier }
                        }.files
                    }
                )
            }

        target.tasks
            .register<UpdateGeneratedFileTask>(TASK_GEN_TRANSITIVE_DEPS) {
                description = "Generate the list of transitive dependencies of the library"
                generatedFile.set(
                    generateTransitiveDependenciesContentTask.flatMap { it.dependenciesFile }
                )
                checkedInFile.set(target.layout.projectDirectory.file(FILE_NAME))
            }

        target.tasks.register<CheckTransitiveDependenciesTask>(TASK_CHECK_TRANSITIVE_DEPS) {
            generatedFile.set(generateTransitiveDependenciesContentTask.flatMap { it.dependenciesFile })
            checkedInFile.set(target.layout.projectDirectory.file(FILE_NAME))
            checkMarker.set(
                target.layout.buildDirectory.file("datadogGenerated/check/$TASK_CHECK_TRANSITIVE_DEPS.ok")
            )
        }

        // writes under build/ only, so it cannot mask a stale checked-in file
        target.taskConfig<KotlinCompilationTask<KotlinJvmCompilerOptions>> {
            finalizedBy(generateTransitiveDependenciesContentTask)
        }
    }

    companion object {

        const val TASK_GEN_TRANSITIVE_DEPS = "generateTransitiveDependenciesList"
        const val TASK_GEN_TRANSITIVE_DEPS_CONTENT = "generateTransitiveDependenciesListContent"
        const val TASK_CHECK_TRANSITIVE_DEPS = "checkTransitiveDependenciesList"
        const val FILE_NAME = "transitiveDependencies"
        const val GENERATED_TRANSITIVE_DEPS_FILE = "datadogGenerated/transitiveDependencies"
    }
}
