/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sdk.integration.sessionreplay.fidelity

import com.google.gson.JsonObject

/**
 * Rebuilds the wireframes of a screen the way a player does: it starts from a full snapshot and
 * applies the mutation records that follow. Within one mutation, removes come first, then adds,
 * then updates, which is what lets a moved wireframe be expressed as a remove plus an add.
 * Anything that cannot be applied cleanly is kept in [problems] instead of being hidden.
 */
internal class WireframeReplay(snapshot: List<JsonObject>) {

    private val wireframes = snapshot.mapTo(mutableListOf()) { it.deepCopy() }
    private val mutableProblems = mutableListOf<String>()

    var mutationCount = 0
        private set

    val current: List<JsonObject>
        get() = wireframes.toList()

    val problems: List<String>
        get() = mutableProblems.toList()

    /**
     * Applies the `data` of a mutation record (the one with `source` 0).
     */
    fun applyMutation(data: JsonObject) {
        data.getAsJsonArray("removes")?.forEach { removeWireframe(it.asJsonObject.get("id").asLong) }
        data.getAsJsonArray("adds")?.forEach { addWireframe(it.asJsonObject) }
        data.getAsJsonArray("updates")?.forEach { updateWireframe(it.asJsonObject) }
        mutationCount++
    }

    // region Internal

    private fun removeWireframe(id: Long) {
        val index = wireframes.indexOfFirst { it.idOrNull() == id }
        if (index < 0) {
            mutableProblems.add("remove of unknown wireframe $id")
        } else {
            wireframes.removeAt(index)
        }
    }

    private fun addWireframe(add: JsonObject) {
        val wireframe = add.getAsJsonObject("wireframe").deepCopy()
        val id = wireframe.idOrNull()
        if (wireframes.any { it.idOrNull() == id }) {
            mutableProblems.add("add of wireframe $id that already exists")
        }
        val previousId = add.get("previousId")?.takeUnless { it.isJsonNull }?.asLong
        if (previousId == null) {
            wireframes.add(0, wireframe)
            return
        }
        val previousIndex = wireframes.indexOfFirst { it.idOrNull() == previousId }
        if (previousIndex < 0) {
            mutableProblems.add("add of wireframe $id after unknown wireframe $previousId")
            wireframes.add(wireframe)
        } else {
            wireframes.add(previousIndex + 1, wireframe)
        }
    }

    // An update carries the fields that changed; nested objects such as `textStyle` are replaced whole.
    private fun updateWireframe(update: JsonObject) {
        val id = update.get("id").asLong
        val wireframe = wireframes.firstOrNull { it.idOrNull() == id }
        if (wireframe == null) {
            mutableProblems.add("update of unknown wireframe $id")
            return
        }
        update.entrySet().filter { it.key != "id" }.forEach { (key, value) -> wireframe.add(key, value.deepCopy()) }
    }

    private fun JsonObject.idOrNull(): Long? = get("id")?.takeUnless { it.isJsonNull }?.asLong

    // endregion
}
