/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.net

import com.datadog.android.api.InternalLogger
import com.datadog.android.api.storage.EventBatchWriter
import com.datadog.android.api.storage.EventType
import com.datadog.android.api.storage.RawBatchEvent
import com.datadog.android.internal.data.BatchScopedEventWriter
import com.datadog.android.internal.sessionreplay.composition.CapturedWireframe
import com.datadog.android.sessionreplay.forge.ForgeConfigurator
import com.datadog.android.sessionreplay.internal.composition.CaptureWireMappingResult
import com.datadog.android.sessionreplay.internal.composition.CapturedFullSnapshot
import com.datadog.android.sessionreplay.internal.composition.CapturedSnapshotDiffer
import com.datadog.android.sessionreplay.internal.composition.DefaultCapturedTreeWireMapper
import com.datadog.android.sessionreplay.internal.composition.aCompositionTestTree
import com.datadog.android.sessionreplay.internal.processor.EnrichedRecord
import com.datadog.android.sessionreplay.internal.storage.CompositionBatchWriter
import com.datadog.android.sessionreplay.internal.storage.CompositionCheckpoint
import com.datadog.android.sessionreplay.model.MobileSegment
import com.google.gson.JsonParser
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

@ExtendWith(ForgeExtension::class)
@ForgeConfiguration(ForgeConfigurator::class)
internal class CompositionBatchRecoveryTest {

    @TempDir
    lateinit var fakeDirectory: File

    @Test
    fun `M open the surviving view with a complete snapshot W recordsForUpload() { opening batch lost after restart }`(
        forge: Forge
    ) {
        // Given
        val recording = writeCompletedRecording(forge)
        val testedRecovery = newRecovery()
        check(recording.batches[0].delete())

        // When
        val second = readBatch(recording.batches[1])
        val recovered = testedRecovery.recordsForUpload(second)

        // Then
        val expected = recording.checkpoints[1].openingRecords().map { it.toJson() } +
            recording.fullSnapshots[1].toJson()
        assertThat(records(recovered.first())).containsExactlyElementsOf(expected)
        assertThat(recovered.last()).isEqualTo(second.last().data)
    }

    @Test
    fun `M replace the first entire mutation group W recordsForUpload() { middle batch lost after restart }`(
        forge: Forge
    ) {
        // Given
        val recording = writeCompletedRecording(forge)
        val first = readBatch(recording.batches.first())
        newRecovery().onBatchAccepted(first.map { it.metadata })
        check(recording.batches[0].delete())
        val testedRecovery = newRecovery()
        check(recording.batches[1].delete())

        // When
        val third = readBatch(recording.batches[2])
        val recovered = testedRecovery.recordsForUpload(third)

        // Then
        assertThat(records(recovered.first())).containsExactly(
            recording.checkpoints[2].resizeRecord().toJson(),
            recording.fullSnapshots[2].toJson()
        )
        assertThat(recovered.last()).isEqualTo(third.last().data)
    }

    @Test
    fun `M retain only ordinary deltas W recordsForUpload() { all predecessors accepted across restarts }`(
        forge: Forge
    ) {
        // Given
        val recording = writeCompletedRecording(forge)
        val first = readBatch(recording.batches.first())
        newRecovery().onBatchAccepted(first.map { it.metadata })
        val second = readBatch(recording.batches[1])
        val testedRecovery = newRecovery()

        // When
        val regular = testedRecovery.recordsForUpload(second)

        // Then
        assertThat(regular).containsExactlyElementsOf(second.map { it.data })
        assertThat(second.first().metadata).isNotEmpty()
        assertThat(second.last().metadata).isEmpty()
    }

    @Test
    fun `M keep the recovered payload W recordsForUpload() { process stopped before deleting an accepted batch }`(
        forge: Forge
    ) {
        // Given
        val recording = writeCompletedRecording(forge)
        check(recording.batches[0].delete())
        val second = readBatch(recording.batches[1])
        val recovery = newRecovery()
        val originalPayload = recovery.recordsForUpload(second)
        recovery.onBatchAccepted(second.map { it.metadata })
        val testedRecovery = newRecovery()

        // When
        val retriedPayload = testedRecovery.recordsForUpload(second)

        // Then
        assertThat(retriedPayload).containsExactlyElementsOf(originalPayload)
    }

    @Test
    fun `M persist a fresh baseline W write() { a visual record failed to persist }`(forge: Forge) {
        // Given
        val tree = forge.aCompositionTestTree()
        val snapshot = tree.snapshot
        val mapper = DefaultCapturedTreeWireMapper()
        val full = (mapper.mapFullSnapshot(snapshot) as CaptureWireMappingResult.Success).value
        val checkpoint = CompositionCheckpoint(snapshot.timestamp, snapshot.viewportSize) { full }
        val opening = EnrichedRecord(
            forge.getForgery<UUID>().toString(),
            forge.getForgery<UUID>().toString(),
            tree.scope.value,
            checkpoint.openingRecords() + full
        )
        val mutation = opening.copy(records = listOf(checkpoint.resizeRecord()))
        val file = File(fakeDirectory, "batch")
        val testedWriter = CompositionBatchWriter()
        checkNotNull(testedWriter.write(DiskBatchWriter(file), opening, checkpoint))
        check(testedWriter.write(DiskBatchWriter(file, acceptWrites = false), mutation, checkpoint) == null)

        // When
        testedWriter.write(DiskBatchWriter(file), mutation, checkpoint)

        // Then
        val nextFrame = readBatch(file).last()
        assertThat(records(nextFrame.data)).containsExactly(checkpoint.resizeRecord().toJson(), full.toJson())
        assertThat(nextFrame.metadata).isEmpty()
    }

    private fun writeCompletedRecording(forge: Forge): Recording {
        val tree = forge.aCompositionTestTree()
        val writer = CompositionBatchWriter()
        val mapper = DefaultCapturedTreeWireMapper()
        val batches = List(3) { File(fakeDirectory, "batch-$it") }
        val frames = List(6) { index ->
            val bounds = tree.layer.bounds.copy(x = tree.layer.bounds.x + index)
            tree.snapshot.copy(
                timestamp = index * 4_000L,
                layers = listOf(tree.layer.copy(bounds = bounds)),
                wireframes = listOf((tree.wireframe as CapturedWireframe.Shape).copy(bounds = bounds))
            )
        }
        val application = forge.getForgery<UUID>().toString()
        val session = forge.getForgery<UUID>().toString()
        val snapshots = frames.map { snapshot ->
            (mapper.mapFullSnapshot(snapshot) as CaptureWireMappingResult.Success).value
        }
        val checkpoints = frames.mapIndexed { index, snapshot ->
            CompositionCheckpoint(snapshot.timestamp, snapshot.viewportSize) { snapshots[index] }
        }
        frames.forEachIndexed { index, snapshot ->
            val records = if (index == 0) {
                checkpoints[index].openingRecords() + snapshots[index]
            } else {
                mutationRecords(mapper, frames[index - 1], snapshot)
            }
            checkNotNull(
                writer.write(
                    DiskBatchWriter(batches[index / 2]),
                    EnrichedRecord(application, session, tree.scope.value, records),
                    checkpoints[index]
                )
            )
        }
        return Recording(
            batches,
            checkpoints.filterIndexed { index, _ -> index % 2 == 0 },
            snapshots.filterIndexed { index, _ -> index % 2 == 0 }
        )
    }

    private fun mutationRecords(
        mapper: DefaultCapturedTreeWireMapper,
        previous: CapturedFullSnapshot,
        current: CapturedFullSnapshot
    ): List<MobileSegment.MobileRecord> {
        val mutation = checkNotNull(CapturedSnapshotDiffer.diff(previous, current))
        val treeRecord = (mapper.mapMutation(mutation, previous) as CaptureWireMappingResult.Success).value
        val wireframes = mapper.mapWireframeMutation(previous, current) as CaptureWireMappingResult.Success
        return listOf(checkNotNull(wireframes.value), treeRecord)
    }

    private fun newRecovery() = CompositionBatchRecovery(
        receiptsDirectory = { File(fakeDirectory, "receipts") },
        internalLogger = InternalLogger.UNBOUND,
        epochTimeMs = { System.currentTimeMillis() }
    )

    private fun records(data: ByteArray) = JsonParser.parseString(data.toString(Charsets.UTF_8))
        .asJsonObject.getAsJsonArray(EnrichedRecord.RECORDS_KEY)

    private fun readBatch(file: File): List<RawBatchEvent> = DataInputStream(file.inputStream()).use { input ->
        List(2) { _ ->
            val data = ByteArray(input.readInt()).also { input.readFully(it) }
            val metadata = ByteArray(input.readInt()).also { input.readFully(it) }
            RawBatchEvent(data, metadata)
        }
    }

    private class DiskBatchWriter(
        private val file: File,
        private val acceptWrites: Boolean = true
    ) : EventBatchWriter, BatchScopedEventWriter {
        override fun write(event: RawBatchEvent, batchMetadata: ByteArray?, eventType: EventType): Boolean =
            error("Composition events must respect the batch boundary")

        override fun writeBatchScoped(data: ByteArray, metadataForBatch: (String) -> ByteArray?): Boolean {
            val metadata = metadataForBatch(file.absolutePath)
            if (metadata == null || !acceptWrites) return false
            DataOutputStream(FileOutputStream(file, true)).use { output ->
                output.writeInt(data.size)
                output.write(data)
                output.writeInt(metadata.size)
                output.write(metadata)
            }
            return true
        }
    }

    private data class Recording(
        val batches: List<File>,
        val checkpoints: List<CompositionCheckpoint>,
        val fullSnapshots: List<MobileSegment.MobileRecord.MobileFullSnapshotRecord>
    )
}
