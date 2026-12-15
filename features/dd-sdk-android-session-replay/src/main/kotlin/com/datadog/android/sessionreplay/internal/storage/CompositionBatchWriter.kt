/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.storage

import androidx.annotation.WorkerThread
import com.datadog.android.api.storage.EventBatchWriter
import com.datadog.android.api.storage.EventType
import com.datadog.android.api.storage.RawBatchEvent
import com.datadog.android.internal.data.BatchScopedEventWriter
import com.datadog.android.sessionreplay.internal.processor.EnrichedRecord
import com.datadog.android.sessionreplay.internal.utils.SessionReplayRumContext
import com.datadog.android.sessionreplay.model.MobileSegment
import java.util.UUID

/** Runs on the feature's serialized persistence path. */
internal class CompositionBatchWriter {
    private var previous: WrittenBatch? = null
    private var needsFullSnapshot = false

    @WorkerThread
    @Suppress("ReturnCount")
    fun write(writer: EventBatchWriter, record: EnrichedRecord, checkpoint: CompositionCheckpoint): EnrichedRecord? {
        val view = SessionReplayRumContext(record.applicationId, record.sessionId, record.viewId)
        val previousBatch = previous?.takeIf { it.view == view }
        val token by lazy(LazyThreadSafetyMode.NONE) { UUID.randomUUID().toString() }
        val recoverySnapshot by lazy(LazyThreadSafetyMode.NONE) { checkpoint.fullSnapshot() }
        var full = record.records.filterIsInstance<MobileSegment.MobileRecord.MobileFullSnapshotRecord>().firstOrNull()
        val storedRecord = if (needsFullSnapshot) {
            full = full ?: recoverySnapshot
            val snapshot = full ?: return null

            @Suppress("UnsafeThirdPartyFunctionCall") // The list contains an SDK-owned resize record.
            val metadata = if (previousBatch == null) checkpoint.openingRecords() else listOf(checkpoint.resizeRecord())
            record.copy(records = metadata + snapshot)
        } else {
            record
        }
        val data = storedRecord.toJson().toByteArray(Charsets.UTF_8)

        var batch: WrittenBatch? = null
        val metadataForBatch = { batchKey: String ->
            if (previousBatch?.batchKey == batchKey) {
                batch = previousBatch
                ByteArray(0)
            } else {
                val stream = previousBatch?.stream ?: token
                batch = WrittenBatch(view, stream, token, batchKey)
                val snapshot = if (full == null) recoverySnapshot else null
                if (full == null && snapshot == null) {
                    null
                } else {
                    CompositionBatchMetadata.encode(
                        stream = stream,
                        token = token,
                        predecessor = previousBatch?.token,
                        checkpoint = checkpoint,
                        snapshot = snapshot
                    )
                }
            }
        }
        val persisted = if (writer is BatchScopedEventWriter) {
            writer.writeBatchScoped(data, metadataForBatch)
        } else {
            // Custom persistence does not expose an exact batch boundary.
            val metadata = metadataForBatch(token)
            metadata != null && writer.write(RawBatchEvent(data, metadata), null, EventType.DEFAULT)
        }
        needsFullSnapshot = !persisted
        if (!persisted) return null
        previous = batch
        return storedRecord
    }

    private data class WrittenBatch(
        val view: SessionReplayRumContext,
        val stream: String,
        val token: String,
        val batchKey: String
    )
}
