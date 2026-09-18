/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.gradle.config.detekt

import com.datadog.gradle.utils.detekt.SafeCallsPruner
import io.gitlab.arturbosch.detekt.Detekt
import org.gradle.api.DefaultTask
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputFiles
import org.gradle.api.tasks.TaskAction
import java.io.File

/**
 * Registers the `detektPruneStaleCalls` root task that keeps the detekt
 * `UnsafeThirdPartyFunctionCall` allow-list YAML files free of entries the code no
 * longer resolves to.
 *
 * Call from the root build script, after the submodule aggregation tasks.
 */
fun Project.registerDetektSafeCallsTasks() {
    val matchedCallsFiles = objects.fileCollection().from(
        subprojects.map { subProject ->
            subProject.fileTree(subProject.layout.buildDirectory.dir("detekt-matched")) {
                include("*.txt")
            }
        }
    )
    val safeCallsYamlFiles = objects.fileCollection().from(
        "detekt_custom_safe_calls_android.yml",
        "detekt_custom_safe_calls_third_party.yml",
        "detekt_custom_unsafe_calls.yml"
    )

    val addDetektDependencies: (Task) -> Unit = { task ->
        subprojects.forEach { subProject ->
            task.dependsOn(subProject.tasks.withType(Detekt::class.java))
        }
    }

    tasks.register("detektPruneStaleCalls", PruneStaleDetektCallsTask::class.java) {
        group = "detekt"
        description = "Prunes stale entries from the detekt safe-calls YAML files"
        matchedCalls.setFrom(matchedCallsFiles)
        safeCallsYamls.setFrom(safeCallsYamlFiles)
        prunedSafeCallsYamls.setFrom(safeCallsYamlFiles)
        addDetektDependencies(this)
    }
}

private fun collectMatchedKeys(files: Iterable<File>): Set<String> = files
    .flatMap { it.readLines() }
    .filter { it.isNotBlank() }
    .toSet()

abstract class PruneStaleDetektCallsTask : DefaultTask() {

    @get:InputFiles
    abstract val matchedCalls: ConfigurableFileCollection

    @get:InputFiles
    abstract val safeCallsYamls: ConfigurableFileCollection

    @get:OutputFiles
    abstract val prunedSafeCallsYamls: ConfigurableFileCollection

    @TaskAction
    fun prune() {
        val matchedKeys = collectMatchedKeys(matchedCalls.files)
        var removedCount = 0
        safeCallsYamls.files.forEach { yamlFile ->
            val result = SafeCallsPruner.pruneYamlContent(yamlFile.readText(), matchedKeys)
            if (result.removedEntries.isNotEmpty()) {
                yamlFile.writeText(result.updatedContent)
                removedCount += result.removedEntries.size
                println("✘ ${yamlFile.name}: pruned ${result.removedEntries.size} stale entries:")
                result.removedEntries.forEach { println("    - $it") }
            }
        }
        if (removedCount == 0) {
            println("✔ No stale safe-call entries found.")
        } else {
            println(
                "✘ Pruned $removedCount stale safe-call entries in total. " +
                    "Review the diff and commit the updated YAML files."
            )
        }
    }
}
