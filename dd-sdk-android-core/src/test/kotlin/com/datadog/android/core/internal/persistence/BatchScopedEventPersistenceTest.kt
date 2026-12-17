/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.core.internal.persistence

import com.datadog.android.api.InternalLogger
import com.datadog.android.api.storage.RawBatchEvent
import com.datadog.android.core.internal.metrics.NoOpMetricsDispatcher
import com.datadog.android.core.internal.persistence.file.FilePersistenceConfig
import com.datadog.android.core.internal.persistence.file.FileReaderWriter
import com.datadog.android.core.internal.persistence.file.batch.BatchFileOrchestrator
import com.datadog.android.core.internal.persistence.file.batch.BatchFileReaderWriter
import com.datadog.android.internal.telemetry.TelemetryContext
import com.datadog.android.internal.time.TimeProvider
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.whenever
import java.io.File

@ExtendWith(MockitoExtension::class)
internal class BatchScopedEventPersistenceTest {

    @Mock
    lateinit var mockTimeProvider: TimeProvider

    @Mock
    lateinit var mockWriteListener: BatchWriteEventListener

    @TempDir
    lateinit var fakeDirectory: File

    @Test
    fun `M persist metadata for the selected file W writeBatchScoped() { metadata forces a rollover }`() {
        // Given
        val logger = InternalLogger.UNBOUND
        val config = FilePersistenceConfig(maxBatchSize = 100L)
        whenever(mockTimeProvider.getDeviceTimestampMillis()).thenReturn(1_700_000_000_000L)
        val readerWriter = BatchFileReaderWriter.create(logger, encryption = null)
        val testedWriter = FileEventBatchWriter(
            featureName = "test",
            fileOrchestrator = BatchFileOrchestrator(
                fakeDirectory,
                config,
                logger,
                NoOpMetricsDispatcher(),
                mockTimeProvider
            ),
            eventsWriter = readerWriter,
            metadataReaderWriter = FileReaderWriter.create(logger, encryption = null),
            filePersistenceConfig = config,
            batchWriteEventListener = mockWriteListener,
            internalLogger = logger
        )
        val first = ByteArray(20) { 1 }
        check(testedWriter.writeBatchScoped(first) { ByteArray(30) })
        val firstBatch = checkNotNull(fakeDirectory.listFiles()).single()
        val second = ByteArray(20) { 2 }

        // When
        val result = testedWriter.writeBatchScoped(second) { batch ->
            if (batch == firstBatch.absolutePath) ByteArray(35) else byteArrayOf(7)
        }

        // Then
        assertThat(result).isTrue()
        val batches = checkNotNull(fakeDirectory.listFiles()).sorted()
        assertThat(batches).hasSize(2)
        val restartedReader = BatchFileReaderWriter.create(logger, encryption = null)
        val context = TelemetryContext(featureName = "test")
        assertThat(restartedReader.readData(batches.first(), context))
            .containsExactly(RawBatchEvent(first, ByteArray(30)))
        assertThat(restartedReader.readData(batches.last(), context))
            .containsExactly(RawBatchEvent(second, byteArrayOf(7)))
    }
}
