/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package example.fixtures.builder

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

internal class BuilderOnlyGenerationTest {
    @Test
    fun `M generate usable nested types without JSON W build()`() {
        // Given
        val details = BuilderOnlyTemplateImpl.Details.Builder(count = 0, tags = listOf("mobile", "test"))
            .build()
        val testedBuilder = BuilderOnlyTemplateImpl.Builder(details, "Initial", true)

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
    fun `M use public builder properties W build()`() {
        // Given
        val testedBuilder = BuilderOnlyTemplateImpl.Details.Builder(count = 1, tags = emptyList())
        testedBuilder.count = 0
        testedBuilder.tags = listOf("updated")

        // When
        val result = testedBuilder.build()

        // Then
        assertThat(result.count).isZero()
        assertThat(result.tags).containsExactly("updated")
        assertThat(testedBuilder.count).isZero()
    }

    @Test
    fun `M retain previous instances W build() {reused builder}`() {
        // Given
        val details = BuilderOnlyTemplateImpl.Details.Builder(count = 1, tags = emptyList()).build()
        val testedBuilder = BuilderOnlyTemplateImpl.Builder(details, "Example", true)
            .setNote("First")

        // When
        val first = testedBuilder.build()
        val second = testedBuilder.setNote(null).build()

        // Then
        assertThat(second).isNotSameAs(first)
        assertThat(first.note).isEqualTo("First")
        assertThat(second.note).isNull()
    }

    @Test
    fun `M support Java fluent setters W create()`() {
        // When
        val result = BuilderJavaInterop.create()

        // Then
        assertThat(result.displayName).isEqualTo("Java")
        assertThat(result.enabled).isFalse()
        assertThat(result.note).isEqualTo("From Java")
        assertThat(result.details.count).isEqualTo(2)
        assertThat(result.details.tags).containsExactly("java")
    }

    @Test
    fun `M build nested models with Kotlin factories W Details() and BuilderOnlyTemplateImpl()`() {
        // When
        val details = BuilderOnlyTemplateImpl.Details(count = 0, tags = emptyList()) {
            count = 2
            tags = listOf("kotlin")
        }
        val result = BuilderOnlyTemplateImpl(details, "Initial", false) {
            displayName = "Kotlin"
            enabled = true
            note = "From Kotlin"
        }

        // Then
        assertThat(result.displayName).isEqualTo("Kotlin")
        assertThat(result.enabled).isTrue()
        assertThat(result.note).isEqualTo("From Kotlin")
        assertThat(result.details).isSameAs(details)
        assertThat(details.count).isEqualTo(2)
        assertThat(details.tags).containsExactly("kotlin")
    }

    @Test
    fun `M build without required arguments W OptionalBuilderTemplateImpl()`() {
        // When
        val empty = OptionalBuilderTemplateImpl {}
        val configured = OptionalBuilderTemplateImpl { note = "Optional" }

        // Then
        assertThat(empty.note).isNull()
        assertThat(configured.note).isEqualTo("Optional")
    }
}
