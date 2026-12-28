/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.async

import androidx.annotation.AnyThread
import androidx.annotation.MainThread
import androidx.annotation.VisibleForTesting
import androidx.annotation.WorkerThread
import com.datadog.android.api.InternalLogger
import com.datadog.android.core.internal.utils.executeSafe
import com.datadog.android.core.sampling.RateBasedSampler
import com.datadog.android.internal.time.TimeProvider
import com.datadog.android.sessionreplay.internal.processor.RecordedDataProcessor
import com.datadog.android.sessionreplay.internal.processor.RumContextDataHandler
import com.datadog.android.sessionreplay.model.MobileSegment
import com.datadog.android.sessionreplay.recorder.SystemInformation
import java.util.Locale
import java.util.Queue
import java.util.concurrent.ExecutorService

/**
 * Responsible for storing the Snapshot and Interaction events in a queue.
 * Allows for asynchronous enrichment, which still preserving the event order.
 * The items are added to the queue from the main thread and processed on a background thread.
 */
internal class RecordedDataQueueHandler(
    private val processor: RecordedDataProcessor,
    private val rumContextDataHandler: RumContextDataHandler,
    private val internalLogger: InternalLogger,
    private val executorService: ExecutorService,
    internal val recordedDataQueue: Queue<RecordedDataQueueItem>,
    private val timeProvider: TimeProvider,
    telemetrySampleRate: Float = TELEMETRY_SAMPLE_RATE_PERCENT,
    private val sampler: RateBasedSampler<Unit> = RateBasedSampler(telemetrySampleRate)
) : DataQueueHandler {
    private val resourceAdmissionLock = Any()
    private var isStopped = false
    private var processing = false
    private var processingRequested = false
    private val onResourceCapacity: () -> Unit = { tryToConsumeItems() }

    internal val isResourceAdmissionOpen: Boolean get() = synchronized(resourceAdmissionLock) { !isStopped }

    @Synchronized
    override fun clearAndStopProcessingQueue() {
        synchronized(resourceAdmissionLock) {
            isStopped = true
            recordedDataQueue.clear()
        }
        executorService.shutdown()
    }

    @AnyThread
    override fun addResourceItem(
        identifier: String,
        resourceData: ByteArray,
        mimeType: String?
    ): ResourceRecordedDataQueueItem? {
        return registerResourceItem(identifier, resourceData, mimeType, processSynchronously = false)
    }

    override fun addResourceItemFromEmbeddedContent(identifier: String, resourceData: ByteArray, mimeType: String?) {
        registerResourceItem(identifier, resourceData, mimeType, processSynchronously = false, requiresView = false)
    }

    @MainThread
    override fun addTouchEventItem(
        pointerInteractions: List<MobileSegment.MobileRecord>
    ): TouchEventRecordedDataQueueItem? {
        val rumContextData = rumContextDataHandler.createRumContextData()
            ?: return null

        val item = TouchEventRecordedDataQueueItem(
            recordedQueuedItemContext = rumContextData,
            creationTimestampInNs = timeProvider.getDeviceElapsedTimeNanos(),
            touchData = pointerInteractions
        )

        insertIntoRecordedDataQueue(item)

        return item
    }

    @MainThread
    override fun addSnapshotItem(systemInformation: SystemInformation): SnapshotRecordedDataQueueItem? {
        val rumContextData = rumContextDataHandler.createRumContextData()
            ?: return null

        val item = SnapshotRecordedDataQueueItem(
            recordedQueuedItemContext = rumContextData,
            systemInformation = systemInformation,
            creationTimestampInNs = timeProvider.getDeviceElapsedTimeNanos()
        )

        insertIntoRecordedDataQueue(item)

        return item
    }

    /**
     * Goes through the queue one item at a time for as long as there are items in the queue.
     * If an item is ready to be consumed, it is processed.
     * If an invalid item is encountered, it is removed (invalid items are possible
     * for example if a snapshot failed to traverse the tree).
     * If neither of the previous conditions occurs, the loop breaks.
     */
    override fun tryToConsumeItems() {
        if (!isResourceAdmissionOpen) return
        // no need to create a thread if the queue is empty
        if (recordedDataQueue.isEmpty()) {
            return
        }

        executorService.executeSafe("Recorded Data queue processing", internalLogger) {
            triggerProcessingLoop()
        }
    }

    @WorkerThread
    internal fun addResourceItemFromImageWorker(
        identifier: String,
        resourceData: ByteArray,
        onResult: (Boolean) -> Unit = {}
    ): ResourceRecordedDataQueueItem? =
        registerResourceItem(identifier, resourceData, mimeType = null, processSynchronously = true, onResult)

    private fun registerResourceItem(
        identifier: String,
        resourceData: ByteArray,
        mimeType: String?,
        processSynchronously: Boolean,
        onResult: ((Boolean) -> Unit)? = null,
        requiresView: Boolean = true
    ): ResourceRecordedDataQueueItem? {
        val rumContextData = (
            if (requiresView) {
                rumContextDataHandler.createRumContextData()
            } else {
                rumContextDataHandler.createResourceContextData()
            }
            ) ?: run {
            onResult?.invoke(false)
            return null
        }

        val item = ResourceRecordedDataQueueItem(
            recordedQueuedItemContext = rumContextData,
            identifier = identifier,
            resourceData = resourceData,
            creationTimestampInNs = timeProvider.getDeviceElapsedTimeNanos(),
            mimeType = mimeType
        )

        val isAdmitted = synchronized(resourceAdmissionLock) {
            if (isStopped) {
                false
            } else {
                if (!processSynchronously) insertIntoRecordedDataQueue(item)
                true
            }
        }
        if (isAdmitted && processSynchronously) {
            // An admitted image can finish during stop; never hold up main-thread custom submissions.
            @Suppress("ThreadSafety") // Enabled only by addResourceItemFromImageWorker().
            processor.processResources(item) { onResult?.invoke(it) }
        }
        if (!isAdmitted) onResult?.invoke(false)
        return item.takeIf { isAdmitted }
    }

    /**
     * The threadpool that triggers this method has a size/maxsize of 1.
     * This makes it implicitly synchronised so we should never have any multithreading issues
     * where one thread peeks while another removes the element.
     */
    @Suppress("NestedBlockDepth")
    @WorkerThread
    @Synchronized
    private fun triggerProcessingLoop() {
        if (processing) { processingRequested = true; return }
        processing = true
        try {
            do {
                processingRequested = false
                processPendingItems()
            } while (processingRequested)
        } finally {
            processing = false
        }
    }

    @WorkerThread
    private fun processPendingItems() {
        @Suppress("UnsafeThirdPartyFunctionCall") // ConcurrentLinkedQueue supports removable iterators.
        val items = recordedDataQueue.iterator()
        var resourcesDeferred = false
        while (!isStopped && items.hasNext()) {
            @Suppress("UnsafeThirdPartyFunctionCall") // hasNext() retains the next concurrent-queue element.
            val item = items.next()
            // Resource availability survives an event deadline; only records need an age check.
            val ageNs = if (item is ResourceRecordedDataQueueItem) {
                0L
            } else {
                timeProvider.getDeviceElapsedTimeNanos() - item.creationTimestampInNs
            }
            val consumed = when {
                !item.isValid() -> {
                    if (sampler.sample(Unit)) logInvalidQueueItemException(item)
                    true
                }
                item !is ResourceRecordedDataQueueItem && ageNs > MAX_DELAY_NS -> {
                    if (sampler.sample(Unit)) logExpiredItemException(ageNs)
                    true
                }
                item is ResourceRecordedDataQueueItem -> {
                    // Keep resource FIFO without holding ready records behind storage admission.
                    if (resourcesDeferred) false else processItem(item).also { resourcesDeferred = !it }
                }
                !item.isReady() -> return
                else -> processItem(item)
            }
            if (consumed) {
                @Suppress("UnsafeThirdPartyFunctionCall") // One remove per next(); supported by ConcurrentLinkedQueue.
                items.remove()
            }
        }
    }

    @WorkerThread
    private fun processItem(nextItem: RecordedDataQueueItem): Boolean {
        when (nextItem) {
            is SnapshotRecordedDataQueueItem -> processSnapshotEvent(nextItem)
            is TouchEventRecordedDataQueueItem -> processTouchEvent(nextItem)
            is ResourceRecordedDataQueueItem -> return processor.tryProcessResources(nextItem, onResourceCapacity)
        }
        return true
    }

    @WorkerThread
    private fun processSnapshotEvent(item: SnapshotRecordedDataQueueItem) {
        processor.processScreenSnapshots(item)
    }

    @WorkerThread
    private fun processTouchEvent(item: TouchEventRecordedDataQueueItem) {
        processor.processTouchEventsRecords(item)
    }

    private fun insertIntoRecordedDataQueue(recordedDataQueueItem: RecordedDataQueueItem) {
        @Suppress("TooGenericExceptionCaught")
        try {
            recordedDataQueue.offer(recordedDataQueueItem)
        } catch (e: IllegalArgumentException) {
            logAddToQueueException(e)
        } catch (e: ClassCastException) {
            logAddToQueueException(e)
        } catch (e: NullPointerException) {
            logAddToQueueException(e)
        }
    }

    private fun logInvalidQueueItemException(item: RecordedDataQueueItem) {
        internalLogger.log(
            InternalLogger.Level.WARN,
            listOf(
                InternalLogger.Target.MAINTAINER,
                InternalLogger.Target.TELEMETRY
            ),
            { ITEM_DROPPED_INVALID_MESSAGE.format(Locale.US, item.javaClass.simpleName) }
        )
    }

    private fun logAddToQueueException(e: Exception) {
        internalLogger.log(
            InternalLogger.Level.ERROR,
            InternalLogger.Target.MAINTAINER,
            { FAILED_TO_ADD_RECORDS_TO_QUEUE_ERROR_MESSAGE },
            e
        )
    }

    private fun logExpiredItemException(nextItemAgeInNs: Long) {
        internalLogger.log(
            InternalLogger.Level.WARN,
            listOf(
                InternalLogger.Target.MAINTAINER,
                InternalLogger.Target.TELEMETRY
            ),
            { ITEM_DROPPED_EXPIRED_MESSAGE.format(Locale.US, nextItemAgeInNs) }
        )
    }

    // end region

    internal companion object {
        @VisibleForTesting
        internal const val MAX_DELAY_NS = 1_000_000_000L // 1 second in ns

        internal const val FAILED_TO_ADD_RECORDS_TO_QUEUE_ERROR_MESSAGE =
            "SR RecordedDataQueueHandler: failed to add records into the queue"

        @VisibleForTesting
        internal const val ITEM_DROPPED_INVALID_MESSAGE =
            "SR RecordedDataQueueHandler: dropped item from the queue. isValid=false, type=%s"

        @VisibleForTesting
        internal const val ITEM_DROPPED_EXPIRED_MESSAGE =
            "SR RecordedDataQueueHandler: dropped item from the queue. age=%d ns"

        private const val TELEMETRY_SAMPLE_RATE_PERCENT =
            1f // 1% of the items will be logged
    }
}
