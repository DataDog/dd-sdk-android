/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.core.internal.persistence

import androidx.annotation.WorkerThread
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.storage.EventType
import com.datadog.android.api.storage.RawBatchEvent
import com.datadog.android.core.internal.persistence.file.FileOrchestrator
import com.datadog.android.core.internal.persistence.file.FilePersistenceConfig
import com.datadog.android.core.internal.persistence.file.FileReaderWriter
import com.datadog.android.core.internal.persistence.file.batch.BatchFileOrchestrator
import com.datadog.android.core.internal.persistence.file.batch.BatchFileReaderWriter
import com.datadog.android.core.internal.storage.TelemetryAwareEventBatchWriter
import com.datadog.android.internal.data.BatchScopedEventWriter
import com.datadog.android.internal.telemetry.TelemetryContext
import java.io.File
import java.util.Locale

internal class FileEventBatchWriter(
    private val featureName: String,
    private val fileOrchestrator: FileOrchestrator,
    private val eventsWriter: BatchFileReaderWriter,
    private val metadataReaderWriter: FileReaderWriter,
    private val filePersistenceConfig: FilePersistenceConfig,
    private val batchWriteEventListener: BatchWriteEventListener,
    private val internalLogger: InternalLogger
) : TelemetryAwareEventBatchWriter, BatchScopedEventWriter {

    @WorkerThread
    override fun write(
        event: RawBatchEvent,
        batchMetadata: ByteArray?,
        eventType: EventType
    ) = write(
        event,
        batchMetadata,
        eventType,
        TelemetryContext(featureName = featureName)
    )

    @WorkerThread
    @Suppress("ReturnCount")
    override fun write(
        event: RawBatchEvent,
        batchMetadata: ByteArray?,
        eventType: EventType,
        telemetryContext: TelemetryContext
    ): Boolean {
        // prevent useless operation for empty event
        if (event.data.isEmpty()) {
            return true
        }
        if (!checkEventSize(event.data.size, telemetryContext)) {
            return false
        }

        // Serialize once (TLV-wrapped, encrypted if configured) so the exact on-disk size is known
        // before asking the orchestrator for a file with enough room to hold it.
        val serializedEvent = eventsWriter.serializeToBytes(event, telemetryContext) ?: return false

        val batchFile = fileOrchestrator.getWritableFile(serializedEvent.size.toLong())
        if (batchFile == null) {
            internalLogger.log(
                InternalLogger.Level.ERROR,
                targets = listOf(InternalLogger.Target.USER, InternalLogger.Target.TELEMETRY),
                { NO_BATCH_FILE_AVAILABLE },
                additionalProperties = telemetryContext.asAttributesMap(bytesLost = event.data.size)
            )
            return false
        }

        val metadataFile = fileOrchestrator.getMetadataFile(batchFile)

        return if (eventsWriter.writeBinaryData(batchFile, serializedEvent, true, telemetryContext)) {
            batchWriteEventListener.onWriteEvent(event.data.size.toLong())
            if (batchMetadata?.isNotEmpty() == true && metadataFile != null) {
                writeBatchMetadata(metadataFile, batchMetadata, telemetryContext)
            }
            true
        } else {
            false
        }
    }

    @WorkerThread
    @Suppress("ReturnCount")
    override fun writeBatchScoped(data: ByteArray, metadataForBatch: (String) -> ByteArray?): Boolean {
        val context = TelemetryContext(featureName = featureName)
        if (!checkEventSize(data.size, context)) return false
        val orchestrator = fileOrchestrator as? BatchFileOrchestrator ?: return false
        var serializedEvent: ByteArray? = null
        val file = orchestrator.getWritableFileForEvent { candidate ->
            val metadata = metadataForBatch(candidate.absolutePath)
            serializedEvent = metadata?.let { eventsWriter.serializeToBytes(RawBatchEvent(data, it), context) }
            serializedEvent?.size?.toLong()
        } ?: return false
        val encoded = serializedEvent ?: return false
        if (!eventsWriter.writeBinaryData(file, encoded, true, context)) return false
        batchWriteEventListener.onWriteEvent(data.size.toLong())
        return true
    }

    private fun checkEventSize(eventSize: Int, telemetryContext: TelemetryContext): Boolean {
        if (eventSize > filePersistenceConfig.maxItemSize) {
            internalLogger.log(
                InternalLogger.Level.ERROR,
                targets = listOf(InternalLogger.Target.USER, InternalLogger.Target.TELEMETRY),
                messageBuilder = { ERROR_LARGE_DATA },
                additionalProperties = telemetryContext.asAttributesMap(
                    bytesLost = eventSize,
                    TelemetryContext.TELEMETRY_DATA_LIMIT to filePersistenceConfig.maxItemSize
                )
            )
            return false
        }
        return true
    }

    @WorkerThread
    private fun writeBatchMetadata(
        metadataFile: File,
        metadata: ByteArray,
        telemetryContext: TelemetryContext
    ) {
        val result = metadataReaderWriter.writeData(
            metadataFile,
            metadata,
            false,
            telemetryContext
        )
        if (!result) {
            internalLogger.log(
                InternalLogger.Level.WARN,
                InternalLogger.Target.USER,
                { WARNING_METADATA_WRITE_FAILED.format(Locale.US, metadataFile.path) }
            )
        }
    }

    companion object {
        internal const val WARNING_METADATA_WRITE_FAILED = "Unable to write metadata file: %s"
        internal const val ERROR_LARGE_DATA = "Can't write data - too big."
        internal const val NO_BATCH_FILE_AVAILABLE = "No batch file available"
    }
}
