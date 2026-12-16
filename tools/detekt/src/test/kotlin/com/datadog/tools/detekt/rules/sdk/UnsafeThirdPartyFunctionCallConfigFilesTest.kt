/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.tools.detekt.rules.sdk

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Checks the config files of the repository, not the rule: a call declared in both a shared file and a
 * module file is ambiguous, and two throwing entries for one call overwrite each other in the rule.
 */
internal class UnsafeThirdPartyFunctionCallConfigFilesTest {

    private val rootDir: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").isFile && File(it, SHARED_FILES.first()).isFile }

    @Test
    fun `M declare each call in one file only W read shared and module call files`() {
        // Given
        val sharedCalls = SHARED_FILES.flatMap { readCalls(File(rootDir, it)) }.toSet()
        val moduleFiles = rootDir.walk()
            .maxDepth(MODULE_FILE_MAX_DEPTH)
            .onEnter { it.name != "build" && !it.name.startsWith(".") }
            .filter { it.name == MODULE_FILE_NAME }
            .toList()

        // When
        val duplicates = moduleFiles.flatMap { file ->
            readCalls(file).filter { it in sharedCalls }.map { "${file.relativeTo(rootDir)}: $it" }
        }

        // Then
        assertThat(moduleFiles).isNotEmpty
        assertThat(duplicates).isEmpty()
    }

    private fun readCalls(file: File): List<String> {
        return file.readLines()
            .mapNotNull { ENTRY_REGEX.matchEntire(it)?.groupValues?.get(1) }
            .map { it.substringBefore(':') }
    }

    companion object {
        private val SHARED_FILES = listOf(
            "detekt_custom_safe_calls_android.yml",
            "detekt_custom_safe_calls_third_party.yml",
            "detekt_custom_unsafe_calls.yml"
        )
        private const val MODULE_FILE_NAME = "detekt_custom_calls.yml"
        private const val MODULE_FILE_MAX_DEPTH = 3
        private val ENTRY_REGEX = Regex("""^\s+- "(.*)"\s*$""")
    }
}
