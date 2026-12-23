/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.gradle.utils

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.gradle.api.GradleException
import org.junit.jupiter.api.Test

internal class FeatureFlagsFixturesTest {

    @Test
    fun `M return the destination of each source in order W fixtureDestinations()`() {
        // When
        val result = fixtureDestinations(FAKE_MANIFEST, listOf("source-b", "source-a"))

        // Then
        assertThat(result).isEqualTo(listOf("module/b", "module/a"))
    }

    @Test
    fun `M throw W fixtureDestinations() {unknown source}`() {
        // When / Then
        assertThatThrownBy { fixtureDestinations(FAKE_MANIFEST, listOf("source-a", "unknown")) }
            .isInstanceOf(GradleException::class.java)
            .hasMessageContaining("unknown")
    }

    companion object {
        private val FAKE_MANIFEST = """
            {
              "sources": [
                { "name": "source-a", "destination": "module/a", "commit": "0000" },
                { "name": "source-b", "destination": "module/b", "commit": "1111" }
              ]
            }
        """.trimIndent()
    }
}
