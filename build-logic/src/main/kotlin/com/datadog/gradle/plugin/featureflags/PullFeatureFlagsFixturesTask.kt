/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.gradle.plugin.featureflags

import com.datadog.gradle.utils.fixtureSnapshotMatches
import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputDirectories
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import java.time.Duration
import javax.inject.Inject

/**
 * Fetches the git-ignored feature flags fixtures of [sources] at the commits pinned in [manifest], with [script].
 * The pin file and the script decide the files, so Gradle skips the task or restores it from the build cache.
 */
@CacheableTask
abstract class PullFeatureFlagsFixturesTask @Inject constructor(
    private val execOperations: ExecOperations
) : DefaultTask() {

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val manifest: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val script: RegularFileProperty

    /** The names of the manifest sources to fetch. */
    @get:Input
    abstract val sources: ListProperty<String>

    /** The `destination` folder of each source in [sources]. */
    @get:OutputDirectories
    abstract val fixtureDirectories: ConfigurableFileCollection

    init {
        group = "verification"
        description = "Fetches the shared feature flags fixtures at the pinned commits."
        // The script also bounds each fetch attempt; this bounds the whole task, including retries.
        timeout.convention(Duration.ofMinutes(TIMEOUT_MINUTES))
        // Gradle does not see an added file, so the task also runs when a folder differs from its SOURCE.json.
        outputs.upToDateWhen { task ->
            (task as PullFeatureFlagsFixturesTask).fixtureDirectories.all { fixtureSnapshotMatches(it) }
        }
    }

    @TaskAction
    fun pull() {
        val command = listOf("python3", script.get().asFile.absolutePath) +
            sources.get().flatMap { listOf("--only", it) }
        execOperations.exec { commandLine(command) }
    }

    private companion object {
        private const val TIMEOUT_MINUTES = 10L
    }
}
