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

internal class FixtureSnapshotTest {

    @TempDir
    lateinit var tempDir: File

    private lateinit var fakeFolder: File

    @BeforeEach
    fun `set up`() {
        fakeFolder = tempDir.resolve("fixtures")
        fakeFolder.resolve("cases").mkdirs()
        fakeFolder.resolve("README.md").writeText("readme\n")
        fakeFolder.resolve("cases/a.json").writeText("{}\n")
        fakeFolder.resolve("SOURCE.json").writeText(
            """
            {
              "repository": "https://example.com/repo.git",
              "commit": "0000000000000000000000000000000000000000",
              "source": { "format": "tree", "path": "cases/" },
              "files": {
                "README.md": "$README_SHA256",
                "cases/a.json": "$CASE_SHA256"
              }
            }
            """.trimIndent()
        )
    }

    @Test
    fun `M return true W fixtureSnapshotMatches() {recorded snapshot}`() {
        // When / Then
        assertThat(fixtureSnapshotMatches(fakeFolder)).isTrue()
    }

    @Test
    fun `M return true W fixtureSnapshotMatches() {snapshot of the pinned commit}`() {
        // Given
        val manifest = manifest(commit = "0000000000000000000000000000000000000000")

        // When
        val result = fixtureSnapshotMatches(fakeFolder, manifest, "fixtures")

        // Then
        assertThat(result).isTrue()
    }

    @Test
    fun `M return false W fixtureSnapshotMatches() {snapshot of another pin}`() {
        // Given
        val manifest = manifest(commit = "1111111111111111111111111111111111111111")

        // When
        val result = fixtureSnapshotMatches(fakeFolder, manifest, "fixtures")

        // Then
        assertThat(result).isFalse()
    }

    @Test
    fun `M return false W fixtureSnapshotMatches() {snapshot of another path}`() {
        // Given
        val manifest = manifest(commit = "0000000000000000000000000000000000000000", path = "other/")

        // When
        val result = fixtureSnapshotMatches(fakeFolder, manifest, "fixtures")

        // Then
        assertThat(result).isFalse()
    }

    @Test
    fun `M return true W fixtureSnapshotMatches() {ignored files}`() {
        // Given
        fakeFolder.resolve("cases/.DS_Store").writeText("x")
        fakeFolder.resolve("cases/a.json.meta").writeText("x")

        // When
        val result = fixtureSnapshotMatches(fakeFolder)

        // Then
        assertThat(result).isTrue()
    }

    @Test
    fun `M return false W fixtureSnapshotMatches() {file named only by the ignored suffix}`() {
        // Given
        fakeFolder.resolve(".meta").writeText("x")

        // When
        val result = fixtureSnapshotMatches(fakeFolder)

        // Then
        assertThat(result).isFalse()
    }

    @Test
    fun `M return false W fixtureSnapshotMatches() {added file}`() {
        // Given
        fakeFolder.resolve("cases/b.json").writeText("{}\n")

        // When
        val result = fixtureSnapshotMatches(fakeFolder)

        // Then
        assertThat(result).isFalse()
    }

    @Test
    fun `M return false W fixtureSnapshotMatches() {changed file}`() {
        // Given
        fakeFolder.resolve("README.md").appendText("\n")

        // When
        val result = fixtureSnapshotMatches(fakeFolder)

        // Then
        assertThat(result).isFalse()
    }

    @Test
    fun `M return false W fixtureSnapshotMatches() {deleted file}`() {
        // Given
        fakeFolder.resolve("cases/a.json").delete()

        // When
        val result = fixtureSnapshotMatches(fakeFolder)

        // Then
        assertThat(result).isFalse()
    }

    @Test
    fun `M return false W fixtureSnapshotMatches() {invalid record}`() {
        // Given
        fakeFolder.resolve("SOURCE.json").writeText("not json")

        // When
        val result = fixtureSnapshotMatches(fakeFolder)

        // Then
        assertThat(result).isFalse()
    }

    @Test
    fun `M return false W fixtureSnapshotMatches() {no record, populated folder}`() {
        // Given
        fakeFolder.resolve("SOURCE.json").delete()

        // When
        val result = fixtureSnapshotMatches(fakeFolder)

        // Then
        assertThat(result).isFalse()
    }

    @Test
    fun `M return true W fixtureSnapshotMatches() {no record, empty folder}`() {
        // Given
        fakeFolder.deleteRecursively()
        fakeFolder.resolve("cases").mkdirs()

        // When
        val result = fixtureSnapshotMatches(fakeFolder)

        // Then
        assertThat(result).isTrue()
    }

    @Test
    fun `M return true W fixtureSnapshotMatches() {absent folder}`() {
        // When / Then
        assertThat(fixtureSnapshotMatches(tempDir.resolve("absent"))).isTrue()
    }

    companion object {
        // SHA-256 of "readme\n" and of "{}\n".
        private const val README_SHA256 = "00d75b5176b48ccc71d91bcc1d7b90fc2820429b1629b77fd1d5f4c5dcee4f6d"
        private const val CASE_SHA256 = "ca3d163bab055381827226140568f3bef7eaac187cebd76878e0b63e9e442356"
    }
    private fun manifest(commit: String, path: String = "cases/"): File = tempDir.resolve("manifest.json").apply {
        writeText(
            """
            { "sources": [ { "name": "fixtures", "format": "tree", "path": "$path", "commit": "$commit" } ] }
            """.trimIndent()
        )
    }

}
