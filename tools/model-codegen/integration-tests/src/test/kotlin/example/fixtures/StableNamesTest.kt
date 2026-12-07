/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package example.fixtures

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

internal class StableNamesTest {
    @Test
    fun `M preserve explicit generated names throughout the model graph W build()`() {
        // Given
        val child: StableChild = StableChild.Builder().setValue("child").build()
        val details: StableEvent.Details = StableEvent.Details.Builder().setId(42L).build()
        val choice: StableEvent.Choice = StableEvent.Choice.Nested.Builder().setDetails(details).build()
        val children: Map<String, List<StableChild>> = mapOf("items" to listOf(child))

        // When
        val result: StableEvent = StableEvent.Builder()
            .setChild(child)
            .setChildren(children)
            .setDetails(details)
            .setChoice(choice)
            .build()

        // Then
        assertThat(result.child).isSameAs(child)
        assertThat(result.children.getValue("items").single()).isSameAs(child)
        assertThat(result.details).isSameAs(details)
        assertThat((result.choice as StableEvent.Choice.Nested).details).isSameAs(details)
    }

    @Test
    fun `M preserve explicit generated names in codecs W toJson() and fromJsonElement()`() {
        // Given
        val child = StableChild.Builder().setValue("child").build()
        val source = StableEvent.Builder()
            .setChild(child)
            .setChildren(mapOf("items" to listOf(child)))
            .setDetails(StableEvent.Details.Builder().setId(42L).build())
            .setChoice(StableEvent.Choice.Text.Builder().setItem("text").build())
            .build()

        // When
        val json = StableEvent.JsonAdapter.toJson(source)
        val restored: StableEvent = StableEvent.JsonAdapter.fromJsonElement(json)

        // Then
        assertThat(restored.child.value).isEqualTo("child")
        assertThat(restored.children.getValue("items").single().value).isEqualTo("child")
        assertThat(restored.details.id).isEqualTo(42L)
        assertThat(restored.choice).isInstanceOf(StableEvent.Choice.Text::class.java)
        assertThat((restored.choice as StableEvent.Choice.Text).item).isEqualTo("text")
    }
}
