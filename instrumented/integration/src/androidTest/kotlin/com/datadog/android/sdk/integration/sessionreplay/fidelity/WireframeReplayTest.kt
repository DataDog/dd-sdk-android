/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sdk.integration.sessionreplay.fidelity

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

internal class WireframeReplayTest {

    @Test
    fun insertsAddedWireframeAfterItsPreviousId() {
        // Given
        val tested = WireframeReplay(listOf(shape(1), shape(2)))

        // When
        tested.applyMutation(mutation("""{"adds":[{"previousId":1,"wireframe":${shape(3)}}]}"""))

        // Then
        assertThat(ids(tested)).containsExactly(1L, 3L, 2L)
    }

    @Test
    fun insertsAddedWireframeFirstWhenItHasNoPreviousId() {
        // Given
        val tested = WireframeReplay(listOf(shape(1)))

        // When
        tested.applyMutation(mutation("""{"adds":[{"wireframe":${shape(2)}}]}"""))

        // Then
        assertThat(ids(tested)).containsExactly(2L, 1L)
    }

    @Test
    fun appliesAddsInOrderSoThatAnAddCanFollowAnEarlierAdd() {
        // Given
        val tested = WireframeReplay(listOf(shape(1)))

        // When
        tested.applyMutation(
            mutation("""{"adds":[{"previousId":1,"wireframe":${shape(2)}},{"previousId":2,"wireframe":${shape(3)}}]}""")
        )

        // Then
        assertThat(ids(tested)).containsExactly(1L, 2L, 3L)
        assertThat(tested.problems).isEmpty()
    }

    @Test
    fun appliesRemovesBeforeAddsSoThatAMoveIsARemovePlusAnAdd() {
        // Given
        val tested = WireframeReplay(listOf(shape(1), shape(2), shape(3)))

        // When
        tested.applyMutation(
            mutation("""{"removes":[{"id":1}],"adds":[{"previousId":3,"wireframe":${shape(1)}}]}""")
        )

        // Then
        assertThat(ids(tested)).containsExactly(2L, 3L, 1L)
        assertThat(tested.problems).isEmpty()
    }

    @Test
    fun mergesUpdateFieldsAndReplacesNestedObjectsWhole() {
        // Given
        val original = """{"id":1,"type":"text","text":"old","textStyle":{"size":14,"color":"#000000ff"}}"""
        val tested = WireframeReplay(listOf(JsonParser.parseString(original).asJsonObject))

        // When
        tested.applyMutation(mutation("""{"updates":[{"id":1,"text":"new","textStyle":{"size":18}}]}"""))

        // Then
        val updated = tested.current.single()
        assertThat(updated.get("text").asString).isEqualTo("new")
        assertThat(updated.get("type").asString).isEqualTo("text")
        assertThat(updated.getAsJsonObject("textStyle").toString()).isEqualTo("""{"size":18}""")
    }

    @Test
    fun reportsMutationsThatDoNotApplyCleanly() {
        // Given
        val tested = WireframeReplay(listOf(shape(1)))

        // When
        tested.applyMutation(
            mutation(
                """{"removes":[{"id":9}],"adds":[{"previousId":8,"wireframe":${shape(
                    2
                )}}],"updates":[{"id":7,"x":1}]}"""
            )
        )

        // Then
        assertThat(tested.problems).hasSize(3)
        assertThat(tested.mutationCount).isEqualTo(1)
    }

    // region Internal

    private fun shape(id: Long): JsonObject {
        return JsonParser.parseString("""{"id":$id,"type":"shape","x":0,"y":0,"width":10,"height":10}""").asJsonObject
    }

    private fun mutation(json: String): JsonObject {
        val data = JsonParser.parseString(json).asJsonObject
        listOf("adds", "removes", "updates").forEach { key ->
            if (!data.has(key)) {
                data.add(key, JsonArray())
            }
        }
        return data
    }

    private fun ids(replay: WireframeReplay): List<Long> = replay.current.map { it.get("id").asLong }

    // endregion
}
