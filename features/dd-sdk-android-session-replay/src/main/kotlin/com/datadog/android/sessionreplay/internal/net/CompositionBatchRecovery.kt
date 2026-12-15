/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.net

import com.datadog.android.api.InternalLogger
import com.datadog.android.api.storage.RawBatchEvent
import com.datadog.android.sessionreplay.RECORD_TYPE_FULL_SNAPSHOT
import com.datadog.android.sessionreplay.internal.processor.EnrichedRecord
import com.datadog.android.sessionreplay.internal.storage.CompositionBatchMetadata
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

internal class CompositionBatchRecovery(
    private val receiptsDirectory: () -> File?,
    private val internalLogger: InternalLogger,
    private val epochTimeMs: () -> Long
) {
    private var lastCleanupAtMs = 0L

    fun recordsForUpload(batch: List<RawBatchEvent>): List<ByteArray> {
        val metadata = batch.map { CompositionBatchMetadata.decode(it.metadata) }
        val lastInBatch = metadata.mapNotNull { it }.associateBy { it.stream }
        val latestInBatch = mutableMapOf<String, String>()
        return batch.mapIndexed { index, event ->
            val checkpoint = metadata[index] ?: return@mapIndexed event.data
            val predecessor = latestInBatch[checkpoint.stream] ?: readReceipt(checkpoint.stream)
                ?.beforeBatch(lastInBatch[checkpoint.stream]?.token)
            latestInBatch[checkpoint.stream] = checkpoint.token
            if (checkpoint.predecessor == null || checkpoint.predecessor == predecessor) {
                event.data
            } else {
                promote(event.data, checkpoint, needsOpeningRecords = predecessor == null)
            }
        }
    }

    fun onBatchAccepted(eventMetadata: List<ByteArray>) {
        val checkpoints = eventMetadata.mapNotNull { CompositionBatchMetadata.decode(it) }
        if (checkpoints.isEmpty()) return
        withReceiptFiles {
            val directory = receiptsDirectory() ?: return@withReceiptFiles

            @Suppress("UnsafeThirdPartyFunctionCall") // withReceiptFiles handles SecurityException.
            val directoryExists = directory.mkdirs() || directory.isDirectory
            if (!directoryExists) {
                logReceiptError(null)
                return@withReceiptFiles
            }
            checkpoints.associateBy { it.stream }.values.forEach { checkpoint ->
                val predecessor = readReceipt(checkpoint.stream)?.beforeBatch(checkpoint.token)
                saveReceipt(directory, checkpoint, predecessor)
            }
            deleteExpiredReceipts(directory)
        }
    }

    @Suppress("SwallowedException", "ReturnCount")
    private fun promote(
        data: ByteArray,
        checkpoint: CompositionBatchMetadata,
        needsOpeningRecords: Boolean
    ): ByteArray {
        return try {
            val event = JsonParser.parseString(data.toString(Charsets.UTF_8)) as? JsonObject ?: return data
            val original = event.get(EnrichedRecord.RECORDS_KEY) as? JsonArray ?: return data
            val full = checkpoint.fullSnapshot ?: original.firstOrNull { record ->
                (record as? JsonObject)?.get("type")?.takeIf { it.isJsonPrimitive }?.asString ==
                    RECORD_TYPE_FULL_SNAPSHOT.toString()
            } ?: return data

            // This event contains one completed composition capture. Replace its visual mutation group together.
            val records = JsonArray().apply {
                if (needsOpeningRecords) addAll(checkpoint.openingRecords) else add(checkpoint.resizeRecord)
                add(full)
            }
            event.add(EnrichedRecord.RECORDS_KEY, records)
            event.toString().toByteArray(Charsets.UTF_8)
        } catch (_: JsonParseException) {
            data
        }
    }

    private fun readReceipt(stream: String): Receipt? = withReceiptFiles {
        val directory = receiptsDirectory() ?: return@withReceiptFiles null
        val receipt = File(directory, stream)
        if (!receipt.isFile) return@withReceiptFiles null
        @Suppress("UnsafeThirdPartyFunctionCall") // withReceiptFiles handles I/O and permissions.
        val entries = receipt.readText(Charsets.UTF_8).split('\n', limit = 2)
        Receipt(entries[0], entries.getOrNull(1)?.ifEmpty { null })
    }

    @Suppress("UnsafeThirdPartyFunctionCall") // The enclosing withReceiptFiles handles I/O and permissions.
    private fun saveReceipt(directory: File, checkpoint: CompositionBatchMetadata, predecessor: String?) {
        val temporary = File.createTempFile("receipt-", ".tmp", directory)
        try {
            FileOutputStream(temporary).use { output ->
                val receipt = checkpoint.token + '\n' + predecessor.orEmpty()
                output.write(receipt.toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            if (!temporary.renameTo(File(directory, checkpoint.stream))) {
                logReceiptError(null)
            }
        } finally {
            temporary.delete()
        }
    }

    @Suppress("UnsafeThirdPartyFunctionCall") // The enclosing withReceiptFiles handles permissions.
    private fun deleteExpiredReceipts(directory: File) {
        val nowMs = epochTimeMs()
        if (nowMs - lastCleanupAtMs < CLEANUP_INTERVAL_MS) return
        lastCleanupAtMs = nowMs
        directory.listFiles()?.forEach { file ->
            if (nowMs - file.lastModified() >= RECEIPT_LIFETIME_MS) file.delete()
        }
    }

    private inline fun <T> withReceiptFiles(block: () -> T): T? = try {
        block()
    } catch (e: IOException) {
        logReceiptError(e)
        null
    } catch (e: SecurityException) {
        logReceiptError(e)
        null
    }

    private fun logReceiptError(error: Exception?) {
        internalLogger.log(
            InternalLogger.Level.WARN,
            InternalLogger.Target.MAINTAINER,
            { "Could not access composition batch receipts" },
            throwable = error,
            onlyOnce = true
        )
    }

    private data class Receipt(val token: String, val predecessor: String?) {
        // A process may die after saving a receipt but before deleting its batch. Retry the same payload.
        fun beforeBatch(lastToken: String?): String? = if (lastToken == token) predecessor else token
    }

    private companion object {
        val CLEANUP_INTERVAL_MS = TimeUnit.HOURS.toMillis(1)
        val RECEIPT_LIFETIME_MS = TimeUnit.HOURS.toMillis(12)
    }
}
