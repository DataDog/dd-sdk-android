/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.integration

import android.graphics.Bitmap
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.context.DatadogContext
import com.datadog.android.api.feature.EventWriteScope
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureScope
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.api.storage.EventBatchWriter
import com.datadog.android.api.storage.EventType
import com.datadog.android.api.storage.RawBatchEvent
import com.datadog.android.api.storage.datastore.DataStoreHandler
import com.datadog.android.api.storage.datastore.DataStoreReadCallback
import com.datadog.android.api.storage.datastore.DataStoreWriteCallback
import com.datadog.android.core.internal.persistence.Deserializer
import com.datadog.android.core.persistence.Serializer
import com.datadog.android.internal.time.TimeProvider
import com.datadog.android.sessionreplay.internal.async.RecordedDataQueueHandler
import com.datadog.android.sessionreplay.internal.async.ResourceRecordedDataQueueItem
import com.datadog.android.sessionreplay.internal.composition.CaptureTimeProvider
import com.datadog.android.sessionreplay.internal.processor.RecordedDataProcessor
import com.datadog.android.sessionreplay.internal.processor.RumContextDataHandler
import com.datadog.android.sessionreplay.internal.recorder.resources.ImageCompression
import com.datadog.android.sessionreplay.internal.recorder.resources.ImageWorkExecutor
import com.datadog.android.sessionreplay.internal.resources.ResourceDataStoreManager
import com.datadog.android.sessionreplay.internal.storage.SessionReplayResourcesWriter
import com.datadog.android.sessionreplay.internal.utils.RumContextProvider
import com.datadog.android.sessionreplay.internal.utils.SessionReplayRumContext
import com.datadog.android.sessionreplay.model.ResourceHashesEntry
import org.assertj.core.api.Assertions.assertThat
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import java.nio.ByteBuffer
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.ExecutorService

/** Real replay registration and retention; only core context/persistence scheduling and storage are controlled. */
internal class ResourceWriteFixture(
    private val loop: ReplayTestScheduler,
    logger: InternalLogger,
    private val imageWorkExecutor: ImageWorkExecutor,
    private val contextDelayNs: Long = 0,
    private val persistenceDelayNs: Long = 0,
    private var failedWrites: Int = 0,
    private val withoutView: Boolean = false,
    private val onRegistered: (Int, String) -> Unit
) {
    private val persisted = mutableSetOf<Int>()
    private var writeCount = 0
    private var pending = 0
    private var peak = 0
    private var bytes = 0L
    private var peakBytes = 0L
    private var queued = 0
    private var peakQueued = 0
    private var peakWork = 0
    private var peakEncodedBytes = 0L
    private var prematureAcknowledgements = 0
    private var epochOffsetMs = 1_000_000L
    private val context = mock<DatadogContext> { on { featuresContext } doReturn emptyMap() }
    private val clock = mock<TimeProvider> {
        on { getDeviceTimestampMillis() } doAnswer { epochOffsetMs + loop.nowNs / MS }
        on { getDeviceElapsedTimeNanos() } doAnswer { loop.nowNs }
    }
    private val dataStore = replayResourceDataStore()
    private val batchWriter = object : EventBatchWriter {
        override fun write(event: RawBatchEvent, batchMetadata: ByteArray?, eventType: EventType): Boolean {
            writeCount++
            return if (failedWrites > 0) {
                failedWrites--
                false
            } else {
                val prefix = String(event.data, 0, minOf(128, event.data.size))
                val id = if (prefix.startsWith("<svg")) {
                    prefix.substringAfter("data-resource-id=\"").substringBefore('"').toInt() + CUSTOM_ID_OFFSET
                } else {
                    prefix.trim().toInt()
                }
                persisted.add(id)
                true
            }
        }
    }
    private val scope = object : FeatureScope {
        override val dataStore: DataStoreHandler get() = this@ResourceWriteFixture.dataStore
        override fun withWriteContext(
            withFeatureContexts: Set<String>,
            callback: (DatadogContext, EventWriteScope) -> Unit
        ) {
            observeBudget()
            queued++
            peakQueued = maxOf(peakQueued, queued)
            loop.schedule(contextDelayNs) {
                callback(context) { write ->
                    loop.schedule(persistenceDelayNs) {
                        queued--
                        write(batchWriter)
                    }
                }
            }
        }
        override fun withContext(
            withFeatureContexts: Set<String>,
            callback: (DatadogContext) -> Unit
        ) = callback(context)
        override fun withWriteContextSync(
            withFeatureContexts: Set<String>,
            callback: (DatadogContext, EventWriteScope) -> Unit
        ): Boolean = error("The replay writer must remain asynchronous")
        override fun sendEvent(event: Any) = Unit
        override fun <T : Feature> unwrap(): T = error("Unused test port")
    }
    private val core = replayResourceCore(logger, clock, scope)
    private val hashes = ResourceDataStoreManager(
        core,
        mock<Serializer<ResourceHashesEntry>>(),
        mock<Deserializer<String, ResourceHashesEntry>>()
    )
    private val processor = RecordedDataProcessor(
        hashes,
        SessionReplayResourcesWriter(core, imageWorkExecutor),
        mock(),
        mock(),
        clock,
        mock(),
        nodeFlattener = mock()
    )
    private val processingExecutor = mock<ExecutorService> {
        on { execute(any()) } doAnswer { call ->
            val task = call.getArgument<Runnable>(0)
            loop.schedule(0) { task.run() }
            null
        }
    }
    private val queue = RecordedDataQueueHandler(
        processor,
        RumContextDataHandler(
            object : RumContextProvider {
                override fun getRumContext(): SessionReplayRumContext = SessionReplayRumContext(
                    "00000000-0000-4000-8000-000000000001",
                    "00000000-0000-4000-8000-000000000002",
                    if (withoutView) "00000000-0000-0000-0000-000000000000" else "00000000-0000-4000-8000-000000000003"
                )
            },
            clock,
            logger
        ),
        logger,
        processingExecutor,
        ConcurrentLinkedQueue(),
        clock,
        telemetrySampleRate = 0f
    )

    fun processResource(item: ResourceRecordedDataQueueItem) {
        processor.processResources(item)
        observeBudget()
    }

    private fun observeBudget() {
        peakWork = maxOf(peakWork, imageWorkExecutor.admittedWorkCount)
        peakEncodedBytes = maxOf(peakEncodedBytes, imageWorkExecutor.retainedEncodedBytes)
    }

    fun enqueueCustomOn(target: RecordedDataQueueHandler, count: Int) {
        repeat(count) { id ->
            val svg = "<svg data-resource-id=\"$id\" xmlns=\"http://www.w3.org/2000/svg\" width=\"1\" height=\"1\"/>"
            target.addResourceItem("custom-$id", svg.toByteArray(), "image/svg+xml")
            observeBudget()
        }
    }

    fun isCurrent(identifier: String): Boolean = hashes.isPreviouslySentResource(identifier)

    fun register(identifier: String, data: ByteArray, onResult: (Boolean) -> Unit) {
        val id = String(data, 0, minOf(16, data.size)).trim().toInt()
        val size = data.size
        pending++
        peak = maxOf(peak, pending)
        bytes += size
        peakBytes = maxOf(peakBytes, bytes)
        queue.addResourceItemFromImageWorker(identifier, data) { success ->
            pending--
            bytes -= size
            if (success) {
                if (id !in persisted) prematureAcknowledgements++
                onRegistered(id, identifier)
            }
            onResult(success)
        }
    }

    fun registerCustomBatch(count: Int, embedded: Boolean = false, payloadBytes: Int = 0) {
        repeat(count) { id ->
            val svg = "<svg data-resource-id=\"$id\" xmlns=\"http://www.w3.org/2000/svg\" width=\"1\" height=\"1\"/>"
            val data = svg.padEnd(maxOf(svg.length, payloadBytes)).toByteArray()
            if (embedded) {
                queue.addResourceItemFromEmbeddedContent("custom-$id", data, "image/svg+xml")
            } else {
                queue.addResourceItem("custom-$id", data, "image/svg+xml")
            }
            observeBudget()
        }
        queue.tryToConsumeItems()
    }

    fun assertCustomPersisted(expectedCount: Int, maxPending: Int = 64) {
        println("custom expected=$expectedCount persisted=${persisted.size} corePeak=$peakQueued queued=$queued")
        assertThat(queued).isZero()
        assertThat(peakWork).isLessThanOrEqualTo(64)
        assertThat(peakEncodedBytes).isLessThanOrEqualTo(imageWorkExecutor.maxEncodedBytes)
        assertThat(imageWorkExecutor.admittedWorkCount).isZero()
        assertThat(imageWorkExecutor.bufferedResourceCount).isZero()
        assertThat(imageWorkExecutor.retainedEncodedBytes).isZero()
        assertThat(persisted).hasSize(expectedCount)
        assertThat(peakQueued).isLessThanOrEqualTo(maxPending)
        assertThat(writeCount).isEqualTo(expectedCount)
        assertThat(queue.recordedDataQueue).isEmpty()
        assertThat(loop.pending).isZero()
        val completedTasks = loop.executed
        loop.drain()
        assertThat(loop.executed).isEqualTo(completedTasks)
    }

    fun expireWindow() { epochOffsetMs += ResourceDataStoreManager.DATASTORE_EXPIRATION_MS }

    fun assertBoundedAndIdle(expectedCount: Int) {
        println(
            "resource writes=$expectedCount peak=$peak peakBytes=$peakBytes " +
                "corePeak=$peakQueued coreQueued=$queued pending=$pending bytes=$bytes"
        )
        assertThat(peakWork).isLessThanOrEqualTo(64)
        assertThat(peakEncodedBytes).isLessThanOrEqualTo(imageWorkExecutor.maxEncodedBytes)
        assertThat(imageWorkExecutor.admittedWorkCount).isZero()
        assertThat(imageWorkExecutor.bufferedResourceCount).isZero()
        assertThat(imageWorkExecutor.retainedEncodedBytes).isZero()
        assertThat(peak).isLessThanOrEqualTo(64)
        assertThat(peakBytes).isLessThanOrEqualTo(imageWorkExecutor.maxEncodedBytes)
        assertThat(pending).isZero()
        assertThat(bytes).isZero()
        assertThat(peakQueued).isLessThanOrEqualTo(64)
        assertThat(queued).isZero()
        assertThat(prematureAcknowledgements).isZero()
        assertThat(persisted).hasSize(expectedCount)
    }

    companion object {
        const val ENCODED_BYTES = 64 * 1024
        private const val CUSTOM_ID_OFFSET = 1_000_000
        private const val MS = 1_000_000L
    }
}

internal class ReplayImageCodec(encodedResourceBytes: Int, var failures: Int) {
    val contentIds = IdentityHashMap<Bitmap, Int>()
    val attempts = mutableMapOf<Int, Int>()
    var compressions = 0
        private set
    val compression: ImageCompression = mock {
        on { compressBitmap(any()) } doAnswer {
            compressions++
            val id = checkNotNull(contentIds[it.getArgument<Bitmap>(0)])
            attempts[id] = (attempts[id] ?: 0) + 1
            if (failures > 0) {
                failures--
                byteArrayOf()
            } else {
                id.toString().padEnd(encodedResourceBytes, ' ').toByteArray()
            }
        }
    }

    fun bitmap(id: Int, width: Int, height: Int): Bitmap = mock<Bitmap> {
        on { this.width } doReturn width
        on { this.height } doReturn height
        on { config } doReturn Bitmap.Config.ARGB_8888
        on { hasAlpha() } doReturn true
        on { byteCount } doReturn width * height * 4
        on { allocationByteCount } doReturn width * height * 4
        on { copyPixelsToBuffer(any()) } doAnswer { call ->
            val pixels = call.getArgument<ByteBuffer>(0)
            repeat(width * height) { pixels.putInt(id) }
        }
    }.also { contentIds[it] = id }
}

internal fun replayResourceDataStore(
    read: (() -> Unit) -> Unit = {
        it()
    }
): DataStoreHandler = object : DataStoreHandler {
    override fun <T : Any> setValue(
        key: String,
        data: T,
        version: Int,
        callback: DataStoreWriteCallback?,
        serializer: Serializer<T>
    ) { callback?.onSuccess() }
    override fun <T : Any> value(
        key: String,
        version: Int?,
        callback: DataStoreReadCallback<T>,
        deserializer: Deserializer<String, T>
    ) { read { callback.onSuccess(null) } }
    override fun removeValue(key: String, callback: DataStoreWriteCallback?) { callback?.onSuccess() }
    override fun clearAllData() = Unit
}

internal fun replayResourceCore(
    logger: InternalLogger,
    clock: TimeProvider,
    scope: FeatureScope
): FeatureSdkCore = mock {
    on { timeProvider } doReturn clock
    on { internalLogger } doReturn logger
    on { getFeature(any()) } doReturn scope
}
