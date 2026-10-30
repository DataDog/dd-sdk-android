/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.gradle.plugin.aarmetadata

import com.datadog.gradle.plugin.UpdateGeneratedFileTask
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.register

/**
 * Extracts the AAR metadata properties (`META-INF/com/android/build/gradle/aar-metadata.properties`)
 * from the produced AAR into a file checked into the repository, so that any change of the
 * consumer constraints (min compile SDK, min AGP version, ...) is visible in the diff.
 *
 * The metadata is read straight from AGP's `writeReleaseAarMetadata` task output instead of a
 * bundled AAR, so checking it no longer builds a whole AAR (nor the NDK external build).
 */
class AarMetadataPlugin : Plugin<Project> {

    override fun apply(target: Project) {
        target.pluginManager.withPlugin(ANDROID_LIBRARY_PLUGIN) {
            registerTasks(target)
        }
    }

    private fun registerTasks(target: Project) {
        val aarMetadataFile = target.layout.projectDirectory
            .dir("api")
            .file(FILE_NAME)

        val generateAarMetadataContentTask = target.tasks
            .register<GenerateAarMetadataInfoTask>(TASK_GEN_AAR_METADATA_CONTENT) {
                this.aarMetadataFile.set(target.layout.buildDirectory.file(GENERATED_AAR_METADATA_FILE))
            }

        target.tasks
            .register<UpdateGeneratedFileTask>(TASK_GEN_AAR_METADATA) {
                generatedFile.set(generateAarMetadataContentTask.flatMap { it.aarMetadataFile })
                checkedInFile.set(aarMetadataFile)
            }

        target.tasks
            .register<CheckAarMetadataInfoTask>(TASK_CHECK_AAR_METADATA) {
                this.generatedFile.set(generateAarMetadataContentTask.flatMap { it.aarMetadataFile })
                this.checkedInFile.set(aarMetadataFile)
                this.checkMarker.set(
                    target.layout.buildDirectory.file("datadogGenerated/check/$TASK_CHECK_AAR_METADATA.ok")
                )
            }

        // AGP registers `writeReleaseAarMetadata` in its own `afterEvaluate`, which runs before ours
        target.afterEvaluate {
            val writeAarMetadata = target.tasks.named(TASK_WRITE_RELEASE_AAR_METADATA)
            generateAarMetadataContentTask.configure {
                aarMetadataPropertiesFile.fileProvider(
                    writeAarMetadata.map { it.outputs.files.singleFile }
                )
                dependsOn(writeAarMetadata)
            }
        }
    }

    companion object {
        const val TASK_GEN_AAR_METADATA = "generateAarMetadataInfo"
        const val TASK_GEN_AAR_METADATA_CONTENT = "generateAarMetadataInfoContent"
        const val TASK_CHECK_AAR_METADATA = "checkAarMetadataInfoChanges"
        const val TASK_WRITE_RELEASE_AAR_METADATA = "writeReleaseAarMetadata"
        const val FILE_NAME = "aar-metadata.txt"
        const val GENERATED_AAR_METADATA_FILE = "datadogGenerated/aar-metadata.txt"
        const val ANDROID_LIBRARY_PLUGIN = "com.android.library"
    }
}
