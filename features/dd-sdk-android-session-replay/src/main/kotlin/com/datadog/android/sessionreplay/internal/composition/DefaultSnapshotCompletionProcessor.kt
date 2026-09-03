/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.sessionreplay.composition.CapturedWireframe
import com.datadog.android.internal.time.TimeProvider
import com.datadog.android.sessionreplay.internal.async.DataQueueHandler
import com.datadog.android.sessionreplay.internal.embedded.EmbeddedContentSlotRegistry
import com.datadog.android.sessionreplay.internal.processor.EnrichedRecord
import com.datadog.android.sessionreplay.internal.storage.RecordWriter
import com.datadog.android.sessionreplay.internal.utils.RumContextProvider
import com.datadog.android.sessionreplay.internal.utils.SessionReplayRumContext
import com.datadog.android.sessionreplay.model.MobileSegment
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** The latest submitted snapshot; it becomes a diff base once its write is acknowledged. */
private data class RetainedSnapshotState(
    val snapshot: CapturedFullSnapshot,
    val orientation: Int,
    val lastFullSnapshotAtNs: Long,
    val persisted: AtomicBoolean
)

/**
 * Bundles composition wire-mapping with the view-lifecycle records the player needs around it -
 * mirrors legacy `RecordedDataProcessor`'s new-view handling: every genuinely new RUM view opens
 * with a [MobileSegment.MobileRecord.MetaRecord] (viewport size) and
 * [MobileSegment.MobileRecord.FocusRecord] before its first wireframe content, and the previous
 * view (if any) is closed with a [MobileSegment.MobileRecord.ViewEndRecord]. Without a Meta
 * record, a player following this rrweb-derived protocol has no viewport to render into at all -
 * this is not an optional enrichment, every view's very first record set depends on it. When the
 * window size changes within the same view (e.g. a rotation), a
 * [MobileSegment.MobileIncrementalData.ViewportResizeData] record precedes the snapshot, as legacy
 * does for orientation changes.
 *
 * Also drains [resourceDataQueueHandler] once per processed capture, like the legacy pipeline's
 * per-draw-cycle call to [DataQueueHandler.tryToConsumeItems]: resources registered for this
 * generation's pixel captures are only written once the queue is drained.
 *
 * Diffs each generation against the last accepted snapshot. New RUM views, orientation changes,
 * periodic checkpoints, and unrepresentable or invalid mutations fall back to full snapshots.
 * An unconfirmed write requires a new full snapshot and opening records. Each acknowledgement
 * belongs to its own capture, so late callbacks cannot confirm newer writes.
 */
@Suppress("TooManyFunctions") // Completion owns mapping, persistence and embedded placeholder reporting.
internal class DefaultSnapshotCompletionProcessor(
    private val rumContextProvider: RumContextProvider,
    private val recordWriter: RecordWriter,
    private val internalLogger: InternalLogger,
    private val timeProvider: TimeProvider,
    private val orientationProvider: OrientationProvider = DefaultOrientationProvider(),
    private val wireMapper: CapturedTreeWireMapper = DefaultCapturedTreeWireMapper(),
    private val resourceDataQueueHandler: DataQueueHandler? = null,
    private val embeddedContentSlotRegistry: EmbeddedContentSlotRegistry? = null,
    private val diffSnapshots: (CapturedFullSnapshot, CapturedFullSnapshot) -> CapturedMutationSet? =
        { previous, current -> CapturedSnapshotDiffer.diff(previous, current) }
) : SnapshotCompletionProcessor {

    // Only ever read/written from SnapshotCompletionQueue's single draining thread - same
    // single-threaded-processor assumption legacy RecordedDataProcessor's own prevRumContext relies on.
    private var lastViewContext: SessionReplayRumContext? = null
    private var lastViewportSize: CapturedViewportSize? = null
    private var retained: RetainedSnapshotState? = null

    override fun process(capture: CompletedSnapshotCapture) {
        // Whatever resources this generation's pixel captures resolved were already queued
        // upstream, in PixelFallbackSnapshotProcessor, before this callback ever fires -
        // unconditional and first, so it runs regardless of which branch below this capture
        // ends up taking (including the early-return/invalid-context guard).
        resourceDataQueueHandler?.tryToConsumeItems()

        val rumContext = rumContextProvider.getRumContext()
        if (!rumContext.isValid() || rumContext.viewId != capture.snapshot.scope.value) {
            capture.generation.expire()
            return
        }

        val currentOrientation = orientationProvider.currentOrientation()
        when (val mapping = resolveMapping(capture.snapshot, currentOrientation)) {
            is CaptureWireMappingResult.Success -> {
                if (capture.generation.tryAccept()) {
                    writeViewEndRecordIfViewChanged(rumContext, capture.snapshot.timestamp)
                    val persisted = AtomicBoolean(false)
                    recordWriter.write(
                        EnrichedRecord(
                            applicationId = rumContext.applicationId,
                            sessionId = rumContext.sessionId,
                            viewId = rumContext.viewId,
                            records = viewLifecycleRecords(rumContext, capture.snapshot) + mapping.value
                        ),
                        onSuccess = {
                            persisted.set(true)
                            reportPlaceholders(rumContext, capture.snapshot)
                        }
                    )
                    retained = RetainedSnapshotState(
                        snapshot = capture.snapshot,
                        orientation = currentOrientation,
                        lastFullSnapshotAtNs = lastFullSnapshotAtNs(mapping.value),
                        persisted = persisted
                    )
                }
            }

            is CaptureWireMappingResult.Invalid -> {
                capture.generation.expire()
                // Failure identities and details are per-view, so they are deliberately left out:
                // the message stays constant and only the bounded error codes are attached.
                val errorCodes = mapping.failures.map { it.code }.distinct().sorted()
                internalLogger.log(
                    InternalLogger.Level.WARN,
                    InternalLogger.Target.TELEMETRY,
                    { INVALID_SNAPSHOT_MESSAGE },
                    additionalProperties = mapOf(
                        VALIDATION_ERROR_CODES_PROPERTY to errorCodes.map { it.name },
                        VALIDATION_FAILURE_COUNT_PROPERTY to mapping.failures.size
                    )
                )
            }
        }
    }

    private fun writeViewEndRecordIfViewChanged(rumContext: SessionReplayRumContext, timestamp: Long) {
        val previous = lastViewContext ?: return
        if (previous.isSameViewAs(rumContext)) return
        recordWriter.write(
            EnrichedRecord(
                applicationId = previous.applicationId,
                sessionId = previous.sessionId,
                viewId = previous.viewId,
                records = listOf(MobileSegment.MobileRecord.ViewEndRecord(timestamp))
            )
        )
    }

    private fun viewLifecycleRecords(
        rumContext: SessionReplayRumContext,
        snapshot: CapturedFullSnapshot
    ): List<MobileSegment.MobileRecord> {
        val viewportSize = snapshot.viewportSize
        return if (lastViewContext?.isSameViewAs(rumContext) != true || retained?.persisted?.get() != true) {
            lastViewContext = rumContext
            lastViewportSize = viewportSize
            viewOpeningRecords(snapshot.timestamp, viewportSize)
        } else if (viewportSize != lastViewportSize) {
            lastViewportSize = viewportSize
            listOf(viewportResizeRecord(snapshot.timestamp, viewportSize))
        } else {
            emptyList()
        }
    }

    /**
     * Reported only once this generation's records have actually been persisted, mirroring legacy
     * `RecordedDataProcessor.reportPlaceholders` exactly (including why: a rejected write must not
     * leave the registry claiming a placeholder for this view). Scans [snapshot]'s own flat
     * [CapturedFullSnapshot.wireframes] - the complete current set, always fully resolved regardless
     * of whether this particular cycle actually wrote a full snapshot or only an incremental
     * mutation - rather than whatever this cycle's own [MobileSegment.MobileRecord]s happened to
     * carry, since an incremental wireframe-content mutation may omit an unchanged
     * [CapturedWireframe.EmbeddedContent]'s `isVisible` entirely and so can't answer "is this slot
     * visible right now" on its own.
     */
    private fun reportPlaceholders(rumContext: SessionReplayRumContext, snapshot: CapturedFullSnapshot) {
        val registry = embeddedContentSlotRegistry ?: return
        val visibleSlotIds = snapshot.wireframes
            .filterIsInstance<CapturedWireframe.EmbeddedContent>()
            .filter { it.isVisible == true }
            .mapTo(mutableSetOf()) { it.slotId }
        registry.onPlaceholdersWritten(rumContext.viewId, snapshot.timestamp, visibleSlotIds)
    }

    private fun viewOpeningRecords(
        timestamp: Long,
        viewportSize: CapturedViewportSize
    ): List<MobileSegment.MobileRecord> {
        return listOf(
            MobileSegment.MobileRecord.MetaRecord(
                timestamp = timestamp,
                data = MobileSegment.Data1(width = viewportSize.width, height = viewportSize.height)
            ),
            MobileSegment.MobileRecord.FocusRecord(
                timestamp = timestamp,
                data = MobileSegment.Data2(hasFocus = true)
            )
        )
    }

    private fun viewportResizeRecord(
        timestamp: Long,
        viewportSize: CapturedViewportSize
    ): MobileSegment.MobileRecord.MobileIncrementalSnapshotRecord {
        return MobileSegment.MobileRecord.MobileIncrementalSnapshotRecord(
            timestamp = timestamp,
            data = MobileSegment.MobileIncrementalData.ViewportResizeData(
                width = viewportSize.width,
                height = viewportSize.height
            )
        )
    }

    // Same identity check as legacy RecordedDataProcessor.isNewView.
    private fun SessionReplayRumContext.isSameViewAs(other: SessionReplayRumContext): Boolean =
        applicationId == other.applicationId && sessionId == other.sessionId && viewId == other.viewId

    /** Only a full snapshot resets the periodic-checkpoint clock; a mutation cycle leaves it running. */
    private fun lastFullSnapshotAtNs(records: List<MobileSegment.MobileRecord>): Long =
        if (records.any { it is MobileSegment.MobileRecord.MobileFullSnapshotRecord }) {
            timeProvider.getDeviceElapsedTimeNanos()
        } else {
            retained?.lastFullSnapshotAtNs ?: timeProvider.getDeviceElapsedTimeNanos()
        }

    @Suppress("ReturnCount")
    private fun resolveMapping(
        snapshot: CapturedFullSnapshot,
        currentOrientation: Int
    ): CaptureWireMappingResult<List<MobileSegment.MobileRecord>> {
        val retainedState = retained?.takeIf { it.persisted.get() }
            ?: return wireMapper.mapFullSnapshot(snapshot).asRecordList()
        val fullSnapshotRequired = retainedState.snapshot.scope != snapshot.scope ||
            currentOrientation != retainedState.orientation ||
            isTimeForFullSnapshot(retainedState)
        if (fullSnapshotRequired) return wireMapper.mapFullSnapshot(snapshot).asRecordList()

        val mutation = diffSnapshots(retainedState.snapshot, snapshot)
            ?: return wireMapper.mapFullSnapshot(snapshot).asRecordList()

        val tree = when (val mapping = wireMapper.mapMutation(mutation, retainedState.snapshot)) {
            is CaptureWireMappingResult.Success -> mapping.value
            is CaptureWireMappingResult.Invalid -> return mapFullAfterInvalidMutation(snapshot, mapping)
        }
        return when (val wireframes = wireMapper.mapWireframeMutation(retainedState.snapshot, snapshot)) {
            is CaptureWireMappingResult.Success -> CaptureWireMappingResult.Success(
                orderedMutationRecords(tree, wireframes.value, snapshot)
            )
            is CaptureWireMappingResult.Invalid -> mapFullAfterInvalidMutation(snapshot, wireframes)
        }
    }

    private fun mapFullAfterInvalidMutation(
        snapshot: CapturedFullSnapshot,
        mutation: CaptureWireMappingResult.Invalid
    ): CaptureWireMappingResult<List<MobileSegment.MobileRecord>> {
        val errorCodes = mutation.failures.map { it.code }.distinct().sorted()
        internalLogger.log(
            InternalLogger.Level.WARN,
            InternalLogger.Target.TELEMETRY,
            { INVALID_MUTATION_MESSAGE },
            onlyOnce = true,
            additionalProperties = mapOf(
                VALIDATION_ERROR_CODES_PROPERTY to errorCodes.map { it.name },
                VALIDATION_FAILURE_COUNT_PROPERTY to mutation.failures.size
            )
        )
        return wireMapper.mapFullSnapshot(snapshot).asRecordList()
    }

    @Suppress("UnsafeThirdPartyFunctionCall") // Collections contain only this pipeline's immutable wire records.
    private fun orderedMutationRecords(
        treeMutation: MobileSegment.MobileRecord.MobileIncrementalSnapshotRecord,
        wireframeMutation: MobileSegment.MobileRecord.MobileIncrementalSnapshotRecord?,
        snapshot: CapturedFullSnapshot
    ): List<MobileSegment.MobileRecord> {
        val data = wireframeMutation?.data as? MobileSegment.MobileIncrementalData.MobileMutationData
        if (wireframeMutation == null || data == null) return listOfNotNull(treeMutation, wireframeMutation)
        val currentIds = if (data.removes.isEmpty()) {
            emptySet()
        } else {
            snapshot.wireframes.mapTo(mutableSetOf()) { it.identity.wireId }
        }
        // Legacy mutations also represent moves/replacements by removing and adding the same id.
        // Keep those operations together so a deferred removal cannot delete the replacement.
        val (replacements, removals) = data.removes.partition { it.id in currentIds }

        // Players can apply these records separately even though their timestamps match. Add new
        // wireframes before the tree references them, and remove old ones after it drops them.
        return buildList {
            if (data.adds.isNotEmpty() || data.updates.isNotEmpty()) {
                add(wireframeMutation.copy(data = data.copy(removes = replacements)))
            }
            add(treeMutation)
            if (removals.isNotEmpty()) {
                add(
                    wireframeMutation.copy(
                        data = data.copy(adds = emptyList(), removes = removals, updates = emptyList())
                    )
                )
            }
        }
    }

    @Suppress("UnsafeThirdPartyFunctionCall") // The successfully mapped record is non-null.
    private fun <T : MobileSegment.MobileRecord> CaptureWireMappingResult<T>.asRecordList():
        CaptureWireMappingResult<List<MobileSegment.MobileRecord>> = when (this) {
        is CaptureWireMappingResult.Success -> CaptureWireMappingResult.Success(listOf(value))
        is CaptureWireMappingResult.Invalid -> this
    }

    private fun isTimeForFullSnapshot(retainedState: RetainedSnapshotState): Boolean =
        timeProvider.getDeviceElapsedTimeNanos() - retainedState.lastFullSnapshotAtNs >= FULL_SNAPSHOT_INTERVAL_NS

    internal companion object {
        private val FULL_SNAPSHOT_INTERVAL_NS = TimeUnit.MILLISECONDS.toNanos(3000)
        internal const val INVALID_MUTATION_MESSAGE = "Computed mutation failed validation, retrying as a full snapshot"
        internal const val INVALID_SNAPSHOT_MESSAGE = "Dropping invalid completed composition snapshot"
        internal const val VALIDATION_ERROR_CODES_PROPERTY = "validation_error_codes"
        internal const val VALIDATION_FAILURE_COUNT_PROPERTY = "validation_failure_count"
    }
}
