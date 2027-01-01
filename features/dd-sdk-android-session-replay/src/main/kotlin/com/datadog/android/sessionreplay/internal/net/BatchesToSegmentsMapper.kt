/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.net

import com.datadog.android.api.InternalLogger
import com.datadog.android.api.context.DatadogContext
import com.datadog.android.sessionreplay.RECORD_TYPE_FULL_SNAPSHOT
import com.datadog.android.sessionreplay.internal.processor.tryFromSource
import com.datadog.android.sessionreplay.internal.utils.SessionReplayRumContext
import com.datadog.android.sessionreplay.model.MobileSegment
import com.google.gson.JsonParseException

/**
 *  Maps a batch to a list of [SerializedSegment] for uploading.
 *  This class is meant for internal usage.
 */
internal class BatchesToSegmentsMapper(private val internalLogger: InternalLogger) {

    fun map(datadogContext: DatadogContext, batchData: List<ByteArray>): List<SerializedSegment> {
        return batchData
            .mapNotNull { scanEnrichedRecord(it) }
            .groupBy { it.rumContext }
            .mapNotNull { (rumContext, enrichedRecords) ->
                mapToSegment(datadogContext, rumContext, enrichedRecords.flatMap { it.records })
            }
    }

    // region Internal

    private fun scanEnrichedRecord(data: ByteArray): SerializedEnrichedRecord? {
        return try {
            EnrichedRecordScanner(data, internalLogger).scan()
        } catch (e: JsonParseException) {
            internalLogger.log(
                InternalLogger.Level.ERROR,
                InternalLogger.Target.TELEMETRY,
                { UNABLE_TO_DESERIALIZE_ENRICHED_RECORD_ERROR_MESSAGE },
                e
            )
            null
        }
    }

    private fun mapToSegment(
        datadogContext: DatadogContext,
        rumContext: SessionReplayRumContext,
        records: List<SerializedRecord>
    ): SerializedSegment? {
        val orderedRecords = records.sortedBy { it.timestamp }
        val firstRecord = orderedRecords.firstOrNull()
        val lastRecord = orderedRecords.lastOrNull()
        if (firstRecord == null || lastRecord == null) {
            return null
        }
        val segment = MobileSegment(
            application = MobileSegment.Application(rumContext.applicationId),
            session = MobileSegment.Session(rumContext.sessionId),
            view = MobileSegment.View(rumContext.viewId),
            start = firstRecord.timestamp,
            end = lastRecord.timestamp,
            recordsCount = orderedRecords.size.toLong(),
            // TODO RUM-861 Find a way or alternative to provide a reliable indexInView
            indexInView = null,
            hasFullSnapshot = hasFullSnapshotRecord(orderedRecords),
            source = MobileSegment.Source.tryFromSource(datadogContext.source, internalLogger),
            records = emptyList()
        )
        return SerializedSegment(segment, orderedRecords)
    }

    private fun hasFullSnapshotRecord(records: List<SerializedRecord>) =
        records.any {
            it.type == FULL_SNAPSHOT_RECORD_TYPE_MOBILE || it.type == FULL_SNAPSHOT_RECORD_TYPE_BROWSER
        }

    // endregion

    companion object {

        private const val FULL_SNAPSHOT_RECORD_TYPE_MOBILE = RECORD_TYPE_FULL_SNAPSHOT
        private const val FULL_SNAPSHOT_RECORD_TYPE_BROWSER = 2L

        internal const val RECORDS_KEY = "records"
        internal const val TIMESTAMP_KEY = "timestamp"
        internal const val UNABLE_TO_DESERIALIZE_ENRICHED_RECORD_ERROR_MESSAGE =
            "SR BatchesToSegmentMapper: unable to deserialize EnrichedRecord"
        internal const val ILLEGAL_STATE_ENRICHED_RECORD_ERROR_MESSAGE =
            "SR BatchesToSegmentMapper: Enriched record was missing the context information"
    }
}
