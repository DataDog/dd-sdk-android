/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import androidx.annotation.MainThread
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.feature.measureMethodCallPerf
import com.datadog.android.core.metrics.MethodCallSamplingRate
import com.datadog.android.sessionreplay.internal.recorder.withinSRBenchmarkSpan
import java.util.concurrent.TimeUnit

private const val SNAPSHOT_PRODUCER_FAILED_MESSAGE = "Composition snapshot producer threw an exception"
private const val SNAPSHOT_LINKAGE_FAILED_MESSAGE = "Composition snapshot producer encountered a linkage error"

/**
 * Serializes snapshot generations and owns their complete lifetime: traversal, asynchronous
 * processing, expiry, and handoff. A draw signal only calls [requestCapture]; it owns no capture
 * state. At most one generation is active, while additional signals coalesce into one follow-up.
 */
@Suppress("TooManyFunctions") // Capture scheduling, completion and bounded expiry retries share one lifetime lock.
internal class SnapshotCaptureOrchestrator(
    private val producer: CapturedSnapshotProducer,
    private val processor: CapturedSnapshotProcessor,
    private val consumer: CompletedSnapshotConsumer,
    private val timeProvider: CaptureTimeProvider,
    private val captureScheduler: CaptureTaskScheduler,
    private val mainThreadExecutor: CaptureMainThreadExecutor,
    private val expiryScheduler: CaptureTaskScheduler,
    private val timeBudget: CaptureTimeBudget = CaptureTimeBudget.UNLIMITED,
    private val captureDelayNs: Long = DEFAULT_CAPTURE_DELAY_NS,
    private val generationBudgetNs: Long = DEFAULT_GENERATION_BUDGET_NS,
    private val onFrameSkipped: () -> Unit = {},
    private val internalLogger: InternalLogger = InternalLogger.UNBOUND,
    private val methodCallSamplingRate: Float = MethodCallSamplingRate.LOW.rate
) {
    private val lock = Any()
    private var isRunning = false
    private var captureRequested = false
    private var captureScheduled = false
    private var captureScheduleId = 0L
    private var nextGenerationId = 1L
    private var activeGeneration: ActiveGeneration? = null
    private var retriesRemaining = 0
    private var imageRetryScope: Any = Any()

    // Set on explicit capture/progress requests, rather than the automatic expiry retry this
    // class schedules on its own - and consumed the next time createActiveGeneration() sees it,
    // whether that attempt is denied (reported once via onFrameSkipped) or admitted. A denial with
    // this already false means a pure timer-driven retry with nothing new since the last attempt,
    // and stays silent - see createActiveGeneration().
    private var hasUnreportedDrawSignal = false

    fun start() {
        synchronized(lock) { isRunning = true }
    }

    fun stop() {
        val workToCancel = synchronized(lock) {
            isRunning = false
            captureRequested = false
            captureScheduled = false
            captureScheduleId++
            activeGeneration?.also { activeGeneration = null }
        }
        workToCancel?.cancel()
    }

    fun shutdown() {
        stop()
        captureScheduler.shutdown()
        if (expiryScheduler !== captureScheduler) expiryScheduler.shutdown()
    }

    fun requestCapture() = requestCapture(isRetry = false)

    internal fun requestRecapture() = requestCapture(isRetry = true)

    private fun requestCapture(isRetry: Boolean) {
        val shouldSchedule = synchronized(lock) {
            if (!isRunning) return
            if (!isRetry) imageRetryScope = Any()
            hasUnreportedDrawSignal = true
            retriesRemaining = MAX_EXPIRY_RETRIES
            captureRequested = true
            activeGeneration == null && !captureScheduled
        }
        if (shouldSchedule) scheduleCapture()
    }

    private fun scheduleCapture() {
        val scheduleId = synchronized(lock) {
            if (!canScheduleCapture) return
            captureScheduled = true
            ++captureScheduleId
        }
        captureScheduler.schedule(captureDelayNs) {
            @Suppress("ThreadSafety") // mainThreadExecutor posts this block onto the main thread.
            mainThreadExecutor.execute { beginCapture(scheduleId) }
        }
    }

    @MainThread
    private fun beginCapture(scheduleId: Long) {
        val active = createActiveGeneration(scheduleId) ?: return scheduleCaptureIfRequested()

        val expiry = expiryScheduler.schedule(active.generation.remainingBudgetNs()) {
            expire(active.generation)
        }
        val isStillActive = synchronized(lock) {
            if (activeGeneration === active) {
                active.expiry = expiry
                true
            } else {
                false
            }
        }
        if (!isStillActive) {
            expiry.cancel()
            return
        }

        val captureResult = active.generation.runMainThreadCaptureUnit(admissionAlreadyGranted = true) {
            // Same metric and benchmark span as the legacy recorder, so the two pipelines compare directly.
            internalLogger.measureMethodCallPerf(
                METHOD_CALL_CALLER_CLASS,
                METHOD_CALL_CAPTURE_RECORD,
                methodCallSamplingRate
            ) {
                withinSRBenchmarkSpan(BENCHMARK_SPAN_SNAPSHOT_PRODUCER, isContainer = true) {
                    safeCapture(producer, internalLogger, active.generation)
                }
            }
        }
        val snapshot = when (captureResult) {
            is MainThreadCaptureResult.Completed -> captureResult.value
            MainThreadCaptureResult.Interrupted -> null
        }
        if (snapshot != null && active.generation.isActive()) {
            val processing = processor.process(
                SnapshotProcessingRequest(
                    active.generation,
                    snapshot,
                    (snapshot as? CapturedNativeSnapshot)?.pendingPixelCaptures.orEmpty(),
                    (snapshot as? CapturedNativeSnapshot)?.identityFactory
                ),
                SnapshotProcessingCallback { result -> onProcessed(result) }
            )
            val shouldCancel = synchronized(lock) {
                val current = activeGeneration
                if (current?.generation?.id == active.generation.id) {
                    current.processing = processing
                    active.generation.track(processing)
                    false
                } else {
                    true
                }
            }
            if (shouldCancel) processing.cancel()
        } else {
            expire(active.generation)
        }
    }

    private fun createActiveGeneration(scheduleId: Long): ActiveGeneration? = synchronized(lock) {
        if (captureScheduleId != scheduleId) return@synchronized null
        captureScheduled = false
        if (!canScheduleCapture) return@synchronized null

        val eligibilityTimestampNs = timeProvider.elapsedRealtimeNanos()
        // A denial here must leave captureRequested set - otherwise nothing retries this request
        // once the time bank replenishes, since no ActiveGeneration exists yet to later trigger
        // scheduleCaptureIfRequested() via expire()/onProcessed(). beginCapture() calls that itself
        // when this returns null.
        if (!timeBudget.canStart(eligibilityTimestampNs)) {
            // Notify once per genuinely new draw signal that ends up denied, not once per
            // captureDelayNs retry this class schedules on its own - a pure timer-driven retry with
            // no new signal since the last attempt sees this already false and stays silent. A
            // burst of further draw signals arriving mid-retry each still get counted, since every
            // requestCapture() sets hasUnreportedDrawSignal fresh regardless of captureRequested's
            // own state.
            if (hasUnreportedDrawSignal) {
                hasUnreportedDrawSignal = false
                onFrameSkipped()
            }
            return@synchronized null
        }
        captureRequested = false
        // Nothing that belongs to capture runs before this timestamp. The producer's first action
        // is window/root discovery, so every capture phase shares the deadline created here.
        val startedAtNs = timeProvider.elapsedRealtimeNanos()
        ActiveGeneration(
            CaptureGenerationContext(
                id = nextGenerationId++,
                startedAtNs = startedAtNs,
                deadlineNs = saturatedAdd(startedAtNs, generationBudgetNs),
                timeProvider = timeProvider,
                mainThreadTimeBudget = timeBudget
            ).also { it.imageRetryScope = imageRetryScope }
        ).also { activeGeneration = it }
    }

    /** A completed capture can still expire in the completion queue or during wire mapping. */
    fun onCompletionExpired(generation: CaptureGenerationContext) {
        synchronized(lock) {
            // Newer work already represents a later visual state. Never retry an obsolete handoff.
            if (!isRunning || activeGeneration != null || nextGenerationId != generation.id + 1L) return
            if (!generation.hasExpired) return
            retryExpiredCapture(generation)
        }
        scheduleCaptureIfRequested()
    }

    private fun onProcessed(result: SnapshotProcessingResult) {
        var expired: ActiveGeneration? = null
        val completed = synchronized(lock) {
            val active = activeGeneration
            if (!isRunning || active?.generation?.id != result.generationId) return
            if (!active.generation.isActive()) {
                activeGeneration = null
                retryExpiredCapture(active.generation)
                expired = active
                return@synchronized null
            }

            activeGeneration = null
            active.expiry.cancel()
            active.generation.release(active.processing)
            if (result is SnapshotProcessingResult.Completed) {
                CompletedSnapshotCapture(active.generation, result.snapshot)
            } else {
                active.generation.expire()
                null
            }
        }

        // completed is only non-null when isActive() passed above, while still holding `lock` -
        // and expire() (below) now only ever mutates generation state while holding that same
        // lock too, so nothing can flip it out from under us before consume() runs. This used to
        // be a separate isActive() re-check here, running unsynchronized after the lock above was
        // already released - which could race a concurrent expire() firing from the expiry
        // scheduler's own thread: it could see the generation already expired and drop the
        // snapshot silently, while expire() itself found activeGeneration already cleared. Removed
        // rather than duplicated: with expire() closing the gap on its side, this decision is final.
        expired?.cancel()
        completed?.let { consumer.consume(it) }
        scheduleCaptureIfRequested()
    }

    private fun expire(generation: CaptureGenerationContext) {
        val expired = synchronized(lock) {
            val active = activeGeneration
            if (active?.generation !== generation) return
            generation.expire()
            activeGeneration = null
            retryExpiredCapture(generation)
            active
        }
        expired.cancel()
        scheduleCaptureIfRequested()
    }

    // Called under lock. A null/failed adapter before its deadline is not a retryable expiry.
    private fun retryExpiredCapture(generation: CaptureGenerationContext) {
        if (isRunning && generation.remainingBudgetNs() == 0L && retriesRemaining > 0) {
            retriesRemaining--
            captureRequested = true
        }
    }

    private fun scheduleCaptureIfRequested() {
        val shouldSchedule = synchronized(lock) { canScheduleCapture }
        if (shouldSchedule) scheduleCapture()
    }

    private val canScheduleCapture: Boolean
        get() = when {
            !isRunning -> false
            activeGeneration != null -> false
            captureScheduled -> false
            else -> captureRequested
        }

    private class ActiveGeneration(
        val generation: CaptureGenerationContext,
        var processing: CancellableCaptureWork = CancellableCaptureWork.NONE,
        var expiry: CancellableCaptureWork = CancellableCaptureWork.NONE
    ) {
        fun cancel() {
            expiry.cancel()
            generation.expire()
        }
    }

    private companion object {
        const val METHOD_CALL_CAPTURE_RECORD = "Capture Record"
        const val BENCHMARK_SPAN_SNAPSHOT_PRODUCER = "SnapshotProducer"
        val METHOD_CALL_CALLER_CLASS = SnapshotCaptureOrchestrator::class.java
        const val MAX_EXPIRY_RETRIES = 2
        val DEFAULT_CAPTURE_DELAY_NS: Long = TimeUnit.MILLISECONDS.toNanos(64)
        val DEFAULT_GENERATION_BUDGET_NS: Long = TimeUnit.MILLISECONDS.toNanos(90)

        fun saturatedAdd(value: Long, increment: Long): Long =
            if (increment > 0 && value > Long.MAX_VALUE - increment) Long.MAX_VALUE else value + increment
    }
}

/**
 * The producer walks live application state and invokes extensions on the main thread. An extension
 * can reference an optional UI class that is missing at runtime. A failed traversal drops the snapshot
 * because its privacy classification may be incomplete.
 */
@Suppress("TooGenericExceptionCaught")
private fun safeCapture(
    producer: CapturedSnapshotProducer,
    internalLogger: InternalLogger,
    generation: CaptureGenerationContext
): CapturedSnapshotInput? {
    val failure = try {
        return producer.capture(generation)
    } catch (e: Exception) {
        e
    } catch (e: LinkageError) {
        e
    }
    val message = if (failure is LinkageError) SNAPSHOT_LINKAGE_FAILED_MESSAGE else SNAPSHOT_PRODUCER_FAILED_MESSAGE
    internalLogger.log(
        InternalLogger.Level.ERROR,
        InternalLogger.Target.TELEMETRY,
        { message },
        failure,
        onlyOnce = true
    )
    return null
}
