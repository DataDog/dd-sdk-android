/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.gradle.utils.detekt

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class SafeCallsPrunerTest {

    private val yaml = """
        datadog:
          UnsafeThirdPartyFunctionCall:
            knownThrowingCalls:
            # region Android
            - "android.graphics.Color.parseColor(kotlin.String?):java.lang.IllegalArgumentException"
            - "android.util.Base64.decode(kotlin.String?, kotlin.Int):java.lang.IllegalArgumentException"
            # endregion
            # region AndroidX
            - "androidx.collection.LruCache.get(kotlin.String):java.lang.NullPointerException"
            # endregion
    """.trimIndent()

    @Test
    fun `M keep matched entries W matchedKeys contain their key`() {
        // Given
        val matched = setOf(
            "android.graphics.Color.parseColor(kotlin.String?)",
            "android.util.Base64.decode(kotlin.String?, kotlin.Int)",
            "androidx.collection.LruCache.get(kotlin.String)"
        )

        // When
        val result = SafeCallsPruner.pruneYamlContent(yaml, matched)

        // Then
        assertThat(result.removedEntries).isEmpty()
        assertThat(result.updatedContent).isEqualTo(yaml + "\n")
    }

    @Test
    fun `M remove unmatched entries W matchedKeys do not contain their key`() {
        // Given
        val matched = setOf("android.graphics.Color.parseColor(kotlin.String?)")

        // When
        val result = SafeCallsPruner.pruneYamlContent(yaml, matched)

        // Then
        assertThat(result.removedEntries).containsExactly(
            "android.util.Base64.decode(kotlin.String?, kotlin.Int):java.lang.IllegalArgumentException",
            "androidx.collection.LruCache.get(kotlin.String):java.lang.NullPointerException"
        )
        assertThat(result.updatedContent).isEqualTo(
            """
                datadog:
                  UnsafeThirdPartyFunctionCall:
                    knownThrowingCalls:
                    # region Android
                    - "android.graphics.Color.parseColor(kotlin.String?):java.lang.IllegalArgumentException"
                    # endregion
            """.trimIndent() + "\n"
        )
    }

    @Test
    fun `M remove emptied region W all its entries were pruned`() {
        // Given
        val matched = setOf("android.graphics.Color.parseColor(kotlin.String?)")

        // When
        val result = SafeCallsPruner.pruneYamlContent(yaml, matched)

        // Then
        assertThat(result.updatedContent).doesNotContain("# region AndroidX")
        assertThat(result.updatedContent).doesNotContain("LruCache")
    }

    @Test
    fun `M preserve header and unmatched key lines W no entry matched`() {
        // Given
        val matched = emptySet<String>()

        // When
        val result = SafeCallsPruner.pruneYamlContent(yaml, matched)

        // Then
        assertThat(result.updatedContent).startsWith("datadog:")
        assertThat(result.updatedContent).contains("knownThrowingCalls:")
    }

    @Test
    fun `M treat entry without colon as safe-list key W entry has no exceptions suffix`() {
        // Given
        val safeYaml = """
            datadog:
              UnsafeThirdPartyFunctionCall:
                knownSafeAndroidCalls:
                - "android.content.Context.getSharedPreferences(kotlin.String?, kotlin.Int)"
        """.trimIndent()

        // When
        val kept = SafeCallsPruner.pruneYamlContent(
            safeYaml,
            setOf("android.content.Context.getSharedPreferences(kotlin.String?, kotlin.Int)")
        )
        val removed = SafeCallsPruner.pruneYamlContent(safeYaml, emptySet())

        // Then
        assertThat(kept.removedEntries).isEmpty()
        assertThat(removed.removedEntries).containsExactly(
            "android.content.Context.getSharedPreferences(kotlin.String?, kotlin.Int)"
        )
    }

    @Test
    fun `M match entry with trailing comment W line has comment after the quoted entry`() {
        // Given
        val commentedYaml = """
            datadog:
              UnsafeThirdPartyFunctionCall:
                knownSafeThirdPartyCalls:
                - "kotlin.collections.Map.forEach(kotlin.Function1)" # one of our usage is with <*, *> which doesn't get captured
        """.trimIndent()

        // When
        val kept = SafeCallsPruner.pruneYamlContent(
            commentedYaml,
            setOf("kotlin.collections.Map.forEach(kotlin.Function1)")
        )
        val removed = SafeCallsPruner.pruneYamlContent(commentedYaml, emptySet())

        // Then
        assertThat(kept.removedEntries).isEmpty()
        assertThat(kept.updatedContent).isEqualTo(commentedYaml + "\n")
        assertThat(removed.removedEntries).containsExactly(
            "kotlin.collections.Map.forEach(kotlin.Function1)"
        )
        assertThat(removed.updatedContent).doesNotContain("forEach")
    }

    @Test
    fun `M be idempotent W prune run twice`() {
        // Given
        val matched = setOf("android.graphics.Color.parseColor(kotlin.String?)")
        val first = SafeCallsPruner.pruneYamlContent(yaml, matched)

        // When
        val second = SafeCallsPruner.pruneYamlContent(first.updatedContent, matched)

        // Then
        assertThat(second.updatedContent).isEqualTo(first.updatedContent)
        assertThat(second.removedEntries).isEmpty()
    }
}
