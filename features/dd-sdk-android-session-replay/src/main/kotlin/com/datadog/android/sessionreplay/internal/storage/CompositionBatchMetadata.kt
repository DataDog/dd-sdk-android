/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.storage

import com.datadog.android.sessionreplay.model.MobileSegment
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser

/** Stored as event metadata so that the checkpoint and the frame it replaces share one write. */
internal data class CompositionBatchMetadata(
    val stream: String,
    val token: String,
    val predecessor: String?,
    val openingRecords: JsonArray,
    val resizeRecord: JsonObject,
    val fullSnapshot: JsonObject?
) {
    companion object {
        private const val STREAM = "composition_stream"
        private const val TOKEN = "batch_token"
        private const val PREDECESSOR = "predecessor"
        private const val OPENING = "view_opening"
        private const val RESIZE = "resize"
        private const val SNAPSHOT = "snapshot"
        private val opaqueId = Regex("[0-9a-f-]{36}")

        fun encode(
            stream: String,
            token: String,
            predecessor: String?,
            checkpoint: CompositionCheckpoint,
            snapshot: MobileSegment.MobileRecord.MobileFullSnapshotRecord?
        ): ByteArray = JsonObject().apply {
            addProperty(STREAM, stream)
            addProperty(TOKEN, token)
            predecessor?.let { addProperty(PREDECESSOR, it) }
            add(
                OPENING,
                JsonArray().apply {
                    checkpoint.openingRecords().forEach { add(it.toJson()) }
                }
            )
            add(RESIZE, checkpoint.resizeRecord().toJson())
            snapshot?.let { add(SNAPSHOT, it.toJson()) }
        }.toString().toByteArray(Charsets.UTF_8)

        @Suppress("ReturnCount", "SwallowedException")
        fun decode(bytes: ByteArray): CompositionBatchMetadata? {
            if (bytes.isEmpty()) return null
            return try {
                val json = JsonParser.parseString(bytes.toString(Charsets.UTF_8)) as? JsonObject ?: return null
                val stream = json.id(STREAM) ?: return null
                val token = json.id(TOKEN) ?: return null
                val predecessor = if (json.has(PREDECESSOR)) json.id(PREDECESSOR) ?: return null else null
                CompositionBatchMetadata(
                    stream,
                    token,
                    predecessor,
                    json.get(OPENING) as? JsonArray ?: return null,
                    json.get(RESIZE) as? JsonObject ?: return null,
                    json.get(SNAPSHOT) as? JsonObject
                )
            } catch (_: JsonParseException) {
                null
            }
        }

        @Suppress("UnsafeThirdPartyFunctionCall") // Regex matching an existing string is safe.
        private fun JsonObject.id(key: String): String? =
            get(key)?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { opaqueId.matches(it) }
    }
}
