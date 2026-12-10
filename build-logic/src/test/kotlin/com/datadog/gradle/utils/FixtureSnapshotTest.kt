/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.gradle.utils

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class FixtureSnapshotTest {

    @TempDir
    lateinit var tempDir: File

    private lateinit var folder: File

    @BeforeEach
    fun setUp() {
        folder = tempDir.resolve("fixtures")
        folder.resolve("cases").mkdirs()
        folder.resolve("README.md").writeText("readme\n")
        folder.resolve("cases/a.json").writeText("{}\n")
        folder.resolve("SOURCE.json").writeText(
            """
            {
              "repository": "https://example.com/repo.git",
              "commit": "0000000000000000000000000000000000000000",
              "files": {
                "README.md": "$README_SHA256",
                "cases/a.json": "$CASE_SHA256"
              }
            }
            """.trimIndent()
        )
    }

    @Test
    fun matchesRecordedSnapshot() {
        assertThat(fixtureSnapshotMatches(folder)).isTrue()
    }

    @Test
    fun ignoresDsStore() {
        // Given
        folder.resolve("cases/.DS_Store").writeText("x")

        // Then
        assertThat(fixtureSnapshotMatches(folder)).isTrue()
    }

    @Test
    fun rejectsAddedFile() {
        // Given
        folder.resolve("cases/b.json").writeText("{}\n")

        // Then
        assertThat(fixtureSnapshotMatches(folder)).isFalse()
    }

    @Test
    fun rejectsChangedFile() {
        // Given
        folder.resolve("README.md").appendText("\n")

        // Then
        assertThat(fixtureSnapshotMatches(folder)).isFalse()
    }

    @Test
    fun rejectsDeletedFile() {
        // Given
        folder.resolve("cases/a.json").delete()

        // Then
        assertThat(fixtureSnapshotMatches(folder)).isFalse()
    }

    @Test
    fun rejectsMissingOrInvalidRecord() {
        // Given
        val missing = tempDir.resolve("missing")
        folder.resolve("SOURCE.json").writeText("not json")

        // Then
        assertThat(fixtureSnapshotMatches(missing)).isFalse()
        assertThat(fixtureSnapshotMatches(folder)).isFalse()
    }

    companion object {
        // SHA-256 of "readme\n" and of "{}\n".
        private const val README_SHA256 = "00d75b5176b48ccc71d91bcc1d7b90fc2820429b1629b77fd1d5f4c5dcee4f6d"
        private const val CASE_SHA256 = "ca3d163bab055381827226140568f3bef7eaac187cebd76878e0b63e9e442356"
    }
}
