/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import com.datadog.android.api.InternalLogger
import com.datadog.android.core.internal.utils.executeSafe
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The sole downstream handoff for composition snapshots. It accepts only completed generations,
 * preserves their serial order, and uses the generation deadline instead of creating a second
 * queue-specific expiry lifecycle.
 *
 * A new generation can start as soon as the previous one is handed off, so the backlog is bounded
 * to [maxQueuedCaptures] retained snapshots: when a slow write path cannot keep up, the oldest
 * queued snapshot is expired and dropped in favour of the newest visual state.
 */
internal class SnapshotCompletionQueue(
    private val executorService: ExecutorService,
    private val processor: SnapshotCompletionProcessor,
    private val internalLogger: InternalLogger,
    maxQueuedCaptures: Int = DEFAULT_MAX_QUEUED_CAPTURES
) : CompletedSnapshotConsumer {
    private val maxQueuedCaptures = maxQueuedCaptures.coerceAtLeast(1)
    private val lifecycleLock = Any()
    private val stopped = AtomicBoolean(false)
    private val drainScheduled = AtomicBoolean(false)
    private val captures = ConcurrentLinkedQueue<QueuedCapture>()
    private var processingCapture: QueuedCapture? = null
    private var droppedCaptureCount = 0L

    // ConcurrentLinkedQueue.offer throws NPE only for a null element; `entry` is a non-null Kotlin type.
    @Suppress("UnsafeThirdPartyFunctionCall")
    override fun consume(
        capture: CompletedSnapshotCapture,
        onExpired: (CaptureGenerationContext) -> Unit
    ) {
        val entry = QueuedCapture(capture, onExpired)
        var droppedCapture: QueuedCapture? = null
        val accepted = synchronized(lifecycleLock) {
            if (stopped.get() || !capture.generation.isActive()) return@synchronized false
            if (captures.size >= maxQueuedCaptures) {
                droppedCapture = captures.poll()
                droppedCaptureCount++
            }
            captures.offer(entry)
        }
        droppedCapture?.let {
            it.capture.generation.expire()
            // Saturation persists for as long as the write path is slow, so this is reported once
            // per process; the running total is reported when the queue stops.
            internalLogger.log(
                InternalLogger.Level.WARN,
                InternalLogger.Target.TELEMETRY,
                { QUEUE_SATURATED_MESSAGE },
                onlyOnce = true,
                additionalProperties = mapOf(MAX_QUEUED_CAPTURES_PROPERTY to maxQueuedCaptures)
            )
        }
        if (!accepted) {
            // This queue is the last stage of a generation, so a refused capture has to be expired
            // here or it would stay active - and keep its snapshot reachable - indefinitely.
            capture.generation.expire()
            retryExpiredCapture(entry)
            return
        }
        scheduleDrain()
    }

    fun stop() {
        var totalDropped = 0L
        val didStop = synchronized(lifecycleLock) {
            if (!stopped.compareAndSet(false, true)) return@synchronized false
            processingCapture?.capture?.generation?.expire()
            while (true) {
                val entry = captures.poll() ?: break
                entry.capture.generation.expire()
            }
            totalDropped = droppedCaptureCount
            true
        }
        if (!didStop) return
        if (totalDropped > 0L) {
            internalLogger.log(
                InternalLogger.Level.WARN,
                InternalLogger.Target.TELEMETRY,
                { DROPPED_CAPTURES_ON_STOP_MESSAGE },
                additionalProperties = mapOf(DROPPED_CAPTURE_COUNT_PROPERTY to totalDropped)
            )
        }
        executorService.shutdownNow()
    }

    private fun scheduleDrain() {
        if (!stopped.get() && drainScheduled.compareAndSet(false, true)) {
            if (stopped.get()) {
                drainScheduled.set(false)
            } else {
                executorService.executeSafe(EXECUTION_CONTEXT, internalLogger) { drain() }
            }
        }
    }

    private fun drain() {
        try {
            while (true) {
                val entry = nextCapture() ?: break
                processCapture(entry)
            }
        } finally {
            drainScheduled.set(false)
            if (!stopped.get() && captures.isNotEmpty()) scheduleDrain()
        }
    }

    private fun nextCapture(): QueuedCapture? = synchronized(lifecycleLock) {
        if (stopped.get()) return@synchronized null
        captures.poll()?.also { processingCapture = it }
    }

    // Deliberately broad rather than targeted: this runs on an SDK-owned executor thread, so an
    // escaping throwable crashes the host app. The processor covers wire mapping, RUM context
    // lookup and a RecordWriter disk write, whose failure types are not enumerable from here, and
    // the queue must keep draining regardless of which one surfaces.
    @Suppress("TooGenericExceptionCaught")
    private fun processCapture(entry: QueuedCapture) {
        try {
            if (entry.capture.generation.isActive()) processor.process(entry.capture)
        } catch (e: Exception) {
            internalLogger.log(
                InternalLogger.Level.ERROR,
                InternalLogger.Target.TELEMETRY,
                { COMPLETION_PROCESSING_FAILED_MESSAGE },
                e
            )
        } finally {
            clearProcessingCapture(entry)
            retryExpiredCapture(entry)
        }
    }

    private fun retryExpiredCapture(entry: QueuedCapture) {
        // Accepted snapshots remain accepted even if persistence finishes after their deadline.
        // Invalid snapshots rejected before the deadline are not retryable timeouts either.
        val generation = entry.capture.generation
        if (!stopped.get() && generation.hasExpired && generation.remainingBudgetNs() == 0L) {
            entry.onExpired(generation)
        }
    }

    private fun clearProcessingCapture(entry: QueuedCapture) {
        synchronized(lifecycleLock) {
            if (processingCapture === entry) processingCapture = null
        }
    }

    private class QueuedCapture(
        val capture: CompletedSnapshotCapture,
        val onExpired: (CaptureGenerationContext) -> Unit
    )

    internal companion object {
        internal const val DEFAULT_MAX_QUEUED_CAPTURES = 4
        internal const val QUEUE_SATURATED_MESSAGE = "Composition snapshot completion queue is saturated, " +
            "dropping the oldest queued snapshot to keep the newest visual state"
        internal const val DROPPED_CAPTURES_ON_STOP_MESSAGE =
            "Dropped saturated composition snapshots before the completion queue stopped"
        internal const val MAX_QUEUED_CAPTURES_PROPERTY = "max_queued_captures"
        internal const val DROPPED_CAPTURE_COUNT_PROPERTY = "dropped_capture_count"
        private const val COMPLETION_PROCESSING_FAILED_MESSAGE =
            "Composition snapshot completion processing threw an exception"
        private const val EXECUTION_CONTEXT = "Session Replay composition snapshot completion"
    }
}
