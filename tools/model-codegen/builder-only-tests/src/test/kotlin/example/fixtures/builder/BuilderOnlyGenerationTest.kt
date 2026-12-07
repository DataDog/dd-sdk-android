/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package example.fixtures.builder

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

internal class BuilderOnlyGenerationTest {
    @Test
    fun `M generate usable nested types without JSON W build()`() {
        // Given
        val details = BuilderOnlyTemplateImpl.Details.Builder()
            .setTags(listOf("mobile", "test"))
            .setCount(0)
            .build()
        val testedBuilder = BuilderOnlyTemplateImpl.Builder()

        // When
        val displayNameResult = testedBuilder.setDisplayName("Example")
        val enabledResult = testedBuilder.setEnabled(false)
        val detailsResult = testedBuilder.setDetails(details)
        val result = testedBuilder.build()

        // Then
        assertThat(displayNameResult).isSameAs(testedBuilder)
        assertThat(enabledResult).isSameAs(testedBuilder)
        assertThat(detailsResult).isSameAs(testedBuilder)
        assertThat(result.displayName).isEqualTo("Example")
        assertThat(result.enabled).isFalse()
        assertThat(result.note).isNull()
        assertThat(result.details).isSameAs(details)
        assertThat(result.details.tags).containsExactly("mobile", "test")
        assertThat(result.details.count).isZero()
    }

    @Test
    fun `M reject missing required primitives W build()`() {
        // Given
        val testedBuilder = BuilderOnlyTemplateImpl.Details.Builder().setTags(emptyList())

        // When
        val failure = assertThrows(IllegalStateException::class.java) { testedBuilder.build() }

        // Then
        assertThat(failure).hasMessageContaining("count")
    }

    @Test
    fun `M retain previous instances W build() {reused builder}`() {
        // Given
        val testedBuilder = BuilderOnlyTemplateImpl.Builder()
            .setDisplayName("Example")
            .setEnabled(true)
            .setDetails(
                BuilderOnlyTemplateImpl.Details.Builder()
                    .setTags(emptyList())
                    .setCount(1)
                    .build()
            )
            .setNote("First")

        // When
        val first = testedBuilder.build()
        val second = testedBuilder.setNote(null).build()

        // Then
        assertThat(second).isNotSameAs(first)
        assertThat(first.note).isEqualTo("First")
        assertThat(second.note).isNull()
    }
}
