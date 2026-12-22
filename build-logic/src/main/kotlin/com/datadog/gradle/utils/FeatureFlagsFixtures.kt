/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.gradle.utils

import com.datadog.gradle.plugin.featureflags.PullFeatureFlagsFixturesTask
import com.google.gson.JsonParser
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.kotlin.dsl.register

private const val PULL_FEATURE_FLAGS_FIXTURES_TASK_NAME = "pullFeatureFlagsFixtures"
private const val FEATURE_FLAGS_FIXTURES_MANIFEST = "ci/feature-flags-precomputed-fixtures.json"
private const val FEATURE_FLAGS_FIXTURES_SCRIPT = "ci/sync-feature-flags-precomputed-fixtures.py"

/**
 * Registers the task that fetches the feature flags fixtures of [sources] before unit test resources are processed.
 * Each source is fetched into its `destination` from the pin file.
 */
fun Project.registerFeatureFlagsFixturesTask(vararg sources: String) {
    val rootDirectory = isolated.rootProject.projectDirectory
    val manifestFile = rootDirectory.file(FEATURE_FLAGS_FIXTURES_MANIFEST)
    val task = tasks.register<PullFeatureFlagsFixturesTask>(PULL_FEATURE_FLAGS_FIXTURES_TASK_NAME) {
        manifest.set(manifestFile)
        script.set(rootDirectory.file(FEATURE_FLAGS_FIXTURES_SCRIPT))
        this.sources.set(sources.toList())
        fixtureDirectories.from(
            providers.fileContents(manifestFile).asText.map { text ->
                fixtureDestinations(text, sources.toList()).map { rootDirectory.dir(it) }
            }
        )
    }

    tasks.named { it.startsWith("process") && it.endsWith("UnitTestJavaRes") }.configureEach {
        dependsOn(task)
    }
}

/** The `destination` of each source in [sources], read from the pin file content [manifest]. */
internal fun fixtureDestinations(manifest: String, sources: List<String>): List<String> {
    val destinations = JsonParser.parseString(manifest).asJsonObject.getAsJsonArray("sources")
        .map { it.asJsonObject }
        .associate { it.get("name").asString to it.get("destination").asString }
    return sources.map {
        destinations[it] ?: throw GradleException("$FEATURE_FLAGS_FIXTURES_MANIFEST has no source named $it")
    }
}
