/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.recorder.privacy

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.Rect
import androidx.annotation.AnyThread
import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.time.TimeProvider
import com.datadog.android.lint.InternalApi
import java.util.concurrent.ScheduledExecutorService

/**
 * SDK-internal extension point: finds the bounding boxes of visible text in a rasterized pixel
 * capture, for the experimental composition-tree pipeline's pixel-fallback/privacy workstream
 * (`com.datadog.android.sessionreplay.internal.composition.PixelFallbackSnapshotProcessor`) to mask
 * before the bitmap can be hashed, encoded, and uploaded.
 *
 * Deliberately returns bounding boxes only - never recognized text, never the bitmap itself -
 * so masking policy and the "never persist recognized text" guarantee live entirely in core and are
 * enforced structurally: nothing on this boundary can carry a string through it. Not meant for
 * direct third-party implementation - the only real implementation lives in the optional
 * `dd-sdk-android-session-replay-text-detection` artifact, wired in via
 * `com.datadog.android.sessionreplay.textdetection.TextDetectionExtensionSupport`. This has to be a
 * public type only because Kotlin's `internal` visibility doesn't cross Gradle module boundaries,
 * and this module deliberately has no compile-time dependency on any on-device text-recognition
 * library. Every member is marked [InternalApi] rather than the interface itself, since that
 * annotation's own contract warns against applying it to interfaces (implementers would be flagged
 * as internal as a whole).
 */
fun interface TextDetector {

    /**
     * Finds every visible text region in [bitmap]. [onComplete] must be invoked exactly once, on
     * any thread, and must not block. Detector exceptions, timeouts, and cancellation must resolve
     * to [TextDetectionOutcome.Unavailable] rather than leaving [onComplete] uninvoked - the caller
     * fails closed (placeholder, never uploaded) whenever text presence can't be verified. The caller
     * does not depend on that: it also gives up on a detection that throws before reporting or takes
     * too long, and ignores any result that arrives after the first or after it gave up.
     *
     * The caller never recycles [bitmap], whatever [onComplete] reports: after a timeout a detector
     * may still be reading it, which the caller cannot tell.
     */
    @InternalApi
    @AnyThread
    fun detectTextRegions(bitmap: Bitmap, onComplete: (TextDetectionOutcome) -> Unit)

    /**
     * Whether a capture of [widthPx] by [heightPx] pixels can be detected at all. The caller asks before it
     * draws a capture that needs detection, on the main thread, and gives a capture that this refuses its
     * placeholder without drawing or detecting it. A detector must refuse only a size that it would always
     * report as [TextDetectionOutcome.Unavailable]. Must not block and must not throw.
     */
    @InternalApi
    @AnyThread
    fun canDetect(widthPx: Int, heightPx: Int): Boolean = true

    /**
     * The detector that one pipeline uses, which runs its work on [executor] and reports its failures to
     * [internalLogger], using [timeProvider] for its deadlines. [assetManager] supplies the host application's model.
     * The executor, logger and clock belong to that pipeline's SDK core, and the
     * executor is shut down after [release] when Session Replay stops, so the detector creates no thread of its own.
     * A configuration is built before any core exists and can be used by several, so each pipeline calls this once
     * and keeps the detector that it gets back, with state of its own. A detector that needs none of these returns
     * itself, as this default does.
     */
    @InternalApi
    fun withExecutor(
        executor: ScheduledExecutorService,
        internalLogger: InternalLogger,
        timeProvider: TimeProvider,
        assetManager: AssetManager
    ): TextDetector = this

    /**
     * Releases what the detector holds, such as an on-device model's memory. Called when Session
     * Replay stops, never while it may still record, on the detector that [withExecutor] returned. A
     * detector that returns itself can outlive that stop, so it must stay usable: a later
     * [detectTextRegions] call loads again what it needs. A detector that [withExecutor] made for one
     * pipeline is not used again, but a capture that was still being built when Session Replay stopped
     * can still ask it for a detection, which it may resolve to [TextDetectionOutcome.Unavailable]
     * instead of loading again what it released. May be called more than once, must not block, and
     * must not throw.
     */
    @InternalApi
    @AnyThread
    fun release() = Unit
}

/** The result of one [TextDetector.detectTextRegions] call. */
sealed interface TextDetectionOutcome {

    /**
     * Text was searched for successfully. [regions] may be empty - that means no text was found,
     * not that detection was skipped.
     */
    @InternalApi
    class Detected(val regions: List<Rect>) : TextDetectionOutcome

    /**
     * Text presence could not be verified (no detector configured, an exception, a timeout, or
     * cancellation). The caller must treat this exactly like "text may be present anywhere".
     */
    @InternalApi
    object Unavailable : TextDetectionOutcome

    /**
     * The capture was searched, but whether it shows text could not be told, for example on a capture too
     * small to recognize reliably. Unlike [Unavailable], this holds for the pixels themselves: detecting the
     * same pixels again gives the same answer, so the caller may give a later capture of them its placeholder
     * without detecting it. The caller must treat the capture itself exactly like [Unavailable].
     */
    @InternalApi
    class Unverifiable : TextDetectionOutcome
}
