/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.compose.trace.internal

import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.compose.ComposeTag
import com.datadog.android.internal.time.DefaultTimeProvider
import com.datadog.android.internal.time.TimeProvider
import com.datadog.android.rum.ExperimentalRumApi
import com.datadog.android.rum.RumAttributes
import com.datadog.android.rum.RumMonitor
import com.datadog.android.rum.RumResourceKind
import com.datadog.android.rum.RumResourceMethod
import com.datadog.android.rum.operations.FailureReason
import com.datadog.android.trace.api.span.DatadogSpan
import com.datadog.android.trace.api.tracer.DatadogTracer
import java.util.Locale
import java.util.UUID

/**
 * Owns the span lifecycle for a single screen's initial display.
 * Created once (remembered) by `DatadogFirstRenderRoot`.
 *
 * Collects composition and render intervals while the first frame is being produced, then emits
 * the span tree and linked `firstRendered` RUM resource from [onFirstRenderComplete]. Once
 * completed, nothing further is recorded or emitted.
 *
 * Also manages the `firstRendered` RUM operation lifecycle: starts it once in [onCommit]
 * (after composition commits), succeeds it in [onFirstRenderComplete], or fails it as
 * [FailureReason.ABANDONED] in [onDispose] if disposed before the first draw completes.
 */
@OptIn(ExperimentalRumApi::class)
internal class FirstRenderController(
    private val rum: RumMonitor,
    private val tracer: DatadogTracer,
    private val internalLogger: InternalLogger,
    private val screenName: String,
    private val timeProvider: TimeProvider = DefaultTimeProvider(),
    private val operationKey: String = UUID.randomUUID().toString()
) {

    // Anchor pair mapping the monotonic clock onto wall-clock microseconds. Captured once at
    // controller creation, i.e. as the screen starts composing.
    private val anchorNs: Long = timeProvider.getDeviceElapsedTimeNanos()
    private val anchorEpochMs: Long = timeProvider.getDeviceTimestampMillis()
    private val anchorMicros: Long = anchorEpochMs * MICROS_PER_MILLI

    private val compositions = mutableListOf<RecordedInterval>()
    private val renders = mutableListOf<RecordedInterval>()
    private var operationStarted = false
    private var completed = false

    fun nowNs(): Long = timeProvider.getDeviceElapsedTimeNanos()

    fun onCommit() {
        if (operationStarted || completed) return
        operationStarted = true
        // Known gap: RumMonitor.startOperation does not expose a timestamp parameter, so we pass
        // RumAttributes.INTERNAL_TIMESTAMP (honored by DatadogRumMonitor.getEventTime) to preserve
        // the initial composition start timestamp captured when this controller was created.
        rum.startOperation(
            name = OPERATION_NAME,
            operationKey = operationKey,
            attributes = mapOf(RumAttributes.INTERNAL_TIMESTAMP to anchorEpochMs)
        )
    }

    fun onDispose() {
        if (!operationStarted || completed) return
        completed = true
        rum.failOperation(
            name = OPERATION_NAME,
            operationKey = operationKey,
            failureReason = FailureReason.ABANDONED
        )
    }

    fun recordComposition(tag: String, startNs: Long, endNs: Long) {
        if (!completed) {
            compositions.add(RecordedInterval(tag = tag, startNs = startNs, endNs = endNs))
        }
    }

    fun recordRender(tag: String, startNs: Long, endNs: Long) {
        if (!completed) {
            renders.add(RecordedInterval(tag = tag, startNs = startNs, endNs = endNs))
        }
    }

    /**
     * Called from the root's draw callback right after the first full draw. Builds the span tree
     * from everything buffered so far and links it to a `firstRendered` RUM resource.
     *
     * @param endNs monotonic timestamp (in nanoseconds) when the first draw finished.
     */
    fun onFirstRenderComplete(endNs: Long) {
        if (completed) return
        completed = true
        if (operationStarted) {
            rum.succeedOperation(OPERATION_NAME, operationKey)
        }

        if (compositions.isEmpty() && renders.isEmpty()) {
            internalLogger.log(
                level = InternalLogger.Level.WARN,
                target = InternalLogger.Target.USER,
                messageBuilder = { EMPTY_SCREEN_WARNING_MESSAGE.format(Locale.US, screenName) }
            )
            return
        }

        val startNs = minOf(minStartNs(compositions), minStartNs(renders))

        // Root span that the "firstRendered" resource points at. Finished last so it encloses
        // the whole tree.
        val root = tracer.buildSpan(OP_LOAD)
            .withResourceName(RESOURCE_NAME)
            .withStartTimestamp(toMicros(startNs))
            .start()

        emitPhase(root, OP_COMPOSITION, COMPOSITION_RESOURCE, OP_COMPOSE, compositions)
        emitPhase(root, OP_RENDERING, RENDERING_RESOURCE, OP_RENDER, renders)

        root.finish(toMicros(endNs))

        emitResource(root, startNs)

        val durationMs = (endNs - startNs) / NANOS_PER_MILLI
        internalLogger.log(
            level = InternalLogger.Level.DEBUG,
            target = InternalLogger.Target.MAINTAINER,
            messageBuilder = {
                FIRST_RENDER_COMPLETE_LOG_MESSAGE.format(
                    Locale.US,
                    screenName,
                    durationMs,
                    compositions.size,
                    renders.size
                )
            }
        )
    }

    private fun emitPhase(
        root: DatadogSpan,
        phaseOperation: String,
        phaseResource: String,
        childOperation: String,
        intervals: List<RecordedInterval>
    ) {
        if (intervals.isEmpty()) return

        val parent = tracer.buildSpan(phaseOperation)
            .withResourceName(phaseResource)
            .withParentSpan(root)
            .withStartTimestamp(toMicros(minStartNs(intervals)))
            .start()

        intervals.forEach { interval ->
            tracer.buildSpan(childOperation)
                .withResourceName(interval.tag)
                .withParentSpan(parent)
                .withStartTimestamp(toMicros(interval.startNs))
                .withTag(TAG_PERMANENT_ID, ComposeTag.permanentId(interval.tag))
                .start()
                .finish(toMicros(interval.endNs))
        }

        parent.finish(toMicros(maxEndNs(intervals)))
    }

    /**
     * Emits the `firstRendered` RUM resource carrying the root span's IDs.
     *
     * Known gap: [RumMonitor.startResource] does not currently expose a supported timestamp
     * parameter (nor does `_RumInternalProxy`), so [RumAttributes.INTERNAL_TIMESTAMP]
     * (`"_dd.timestamp"`) is used to back-date the resource start time to [startNs].
     */
    private fun emitResource(root: DatadogSpan, startNs: Long) {
        val traceId = root.context().traceId.toHexString()
        val spanId = root.context().spanId.toString()

        rum.startResource(
            key = RESOURCE_NAME,
            method = RumResourceMethod.GET,
            url = RESOURCE_NAME,
            attributes = mapOf(
                RumAttributes.INTERNAL_TIMESTAMP to toMicros(startNs) / MICROS_PER_MILLI
            )
        )
        rum.stopResource(
            key = RESOURCE_NAME,
            statusCode = RESOURCE_STATUS_CODE_OK,
            size = null,
            kind = RumResourceKind.NATIVE,
            attributes = mapOf(
                RumAttributes.TRACE_ID to traceId,
                RumAttributes.SPAN_ID to spanId,
                RumAttributes.RULE_PSR to RESOURCE_TRACE_SAMPLE_RATE
            )
        )

        internalLogger.log(
            level = InternalLogger.Level.DEBUG,
            target = InternalLogger.Target.MAINTAINER,
            messageBuilder = {
                RESOURCE_EMITTED_LOG_MESSAGE.format(Locale.US, RESOURCE_NAME, traceId, spanId)
            }
        )
    }

    private fun minStartNs(intervals: List<RecordedInterval>): Long {
        var result = Long.MAX_VALUE
        for (interval in intervals) {
            result = minOf(result, interval.startNs)
        }
        return result
    }

    private fun maxEndNs(intervals: List<RecordedInterval>): Long {
        var result = Long.MIN_VALUE
        for (interval in intervals) {
            result = maxOf(result, interval.endNs)
        }
        return result
    }

    private fun toMicros(nanoTimeNs: Long): Long =
        anchorMicros + (nanoTimeNs - anchorNs) / NANOS_PER_MICRO

    private data class RecordedInterval(
        val tag: String,
        val startNs: Long,
        val endNs: Long
    )

    internal companion object {
        internal const val RESOURCE_NAME = "firstRendered"

        // Shared with the resource on purpose: the profile's vital.label must match the
        // resource name so the frontend can find the profile from the resource.
        internal const val OPERATION_NAME = RESOURCE_NAME

        internal const val OP_LOAD = "ui.load"
        internal const val OP_COMPOSITION = "ui.compose.composition"
        internal const val OP_RENDERING = "ui.compose.rendering"
        internal const val OP_COMPOSE = "ui.compose"
        internal const val OP_RENDER = "ui.render"
        internal const val COMPOSITION_RESOURCE = "Jetpack Compose Initial Composition"
        internal const val RENDERING_RESOURCE = "Jetpack Compose Initial Render"
        internal const val TAG_PERMANENT_ID = "ui.compose.permanent_id"

        internal const val RESOURCE_STATUS_CODE_OK = 200
        internal const val RESOURCE_TRACE_SAMPLE_RATE = 1.0

        internal const val EMPTY_SCREEN_WARNING_MESSAGE =
            "First render complete for screen '%s' with no tagged composables"
        internal const val FIRST_RENDER_COMPLETE_LOG_MESSAGE =
            "First render complete for screen '%s' in %dms — %d composition / %d render spans"
        internal const val RESOURCE_EMITTED_LOG_MESSAGE =
            "Emitted '%s' resource linked to trace_id=%s span_id=%s"

        private const val MICROS_PER_MILLI = 1_000L
        private const val NANOS_PER_MICRO = 1_000L
        private const val NANOS_PER_MILLI = 1_000_000L
    }
}
