/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import android.graphics.Bitmap
import com.datadog.android.internal.sessionreplay.composition.CapturedBounds
import com.datadog.android.internal.sessionreplay.composition.CapturedIdentity
import com.datadog.android.lint.InternalApi

/**
 * A copied raster, or an owned renderer deferred to the construction worker, awaiting async
 * text-region masking and resource registration (see `PixelFallbackSnapshotProcessor`).
 * [wireframeIdentity] is the already-minted, already-referenced identity of the
 * `CapturedWireframe.Pixel` this capture will resolve; [ownerIdentity] is that wireframe's owning
 * layer, needed only if resolution instead has to downgrade to a fresh
 * `CapturedWireframe.PrivacyPlaceholder` identity and fix up the owner's child reference.
 * [skipsTextDetection] skips text-region detection and resolves the raster as an image, as the legacy
 * recorder does for a drawable, or for glyphs rendered only from already privacy-filtered text.
 * Other captures fail closed when a detector cannot verify them. [failure] says what stands in for a capture that fails closed, and [placeholderBounds] where a
 * placeholder goes when that is not over the wireframe's own bounds, as when the raster covers more than the view.
 *
 * Public (rather than `internal`) so it can cross the Gradle module boundary into the optional
 * `dd-sdk-android-session-replay-compose` module, the same reason
 * `com.datadog.android.sessionreplay.recorder.composition.CompositionHostDecomposeRequest` is
 * public - Kotlin `internal` visibility doesn't cross module boundaries. Not meant for direct
 * third-party construction.
 *
 * @param wireframeIdentity the already-minted, already-referenced identity of the
 * `CapturedWireframe.Pixel` this capture will resolve
 * @param ownerIdentity that wireframe's owning layer, needed only if resolution instead has to
 * downgrade to a fresh `CapturedWireframe.PrivacyPlaceholder` identity and fix up the owner's
 * child reference
 * @param bitmap the copied raster, or null when [renderBitmap] creates it on the processing worker
 * @param skipsTextDetection true for captures that can resolve safely without text-region detection
 * @param failure what stands in for a capture that cannot be resolved safely
 * @param placeholderBounds placeholder bounds when the raster extends beyond the view
 * @param renderBitmap optional renderer of copied data that checks its work token between expensive steps
 */
@InternalApi
data class PendingPixelCapture(
    val wireframeIdentity: CapturedIdentity,
    val ownerIdentity: CapturedIdentity,
    val bitmap: Bitmap?,
    val skipsTextDetection: Boolean = false,
    val failure: PixelFailure = PixelFailure.PLACEHOLDER,
    val placeholderBounds: CapturedBounds? = null,
    // Owns copied data only, never a View. Checks the generation between expensive rendering steps.
    val renderBitmap: ((CaptureWorkToken) -> Bitmap?)? = null
)

/** What stands in for a [PendingPixelCapture] that cannot be resolved safely. */
@InternalApi
enum class PixelFailure {
    /** A `CapturedWireframe.PrivacyPlaceholder` over the capture's bounds. */
    PLACEHOLDER,

    /** Nothing, for a decoration that is painted over other content, which a placeholder would hide. */
    OMIT
}

/**
 * Where a mapper deposits a [PendingPixelCapture] it can't resolve synchronously. Not annotated
 * [InternalApi] itself - that annotation's own contract warns against applying it to interfaces,
 * since implementers would be flagged as internal as a whole (see
 * `CompositionHostDecomposer`'s own doc for the same precedent) - so each member is annotated
 * instead.
 */
@Suppress("PackageNameVisibility") // Can't mark it as @InternalApi as it would apply to implementations as well
fun interface PendingPixelCaptureSink {

    /** Registers [capture] to be resolved asynchronously. */
    @InternalApi
    fun register(capture: PendingPixelCapture)

    companion object {
        /** A [PendingPixelCaptureSink] that discards every registration. */
        @InternalApi
        val NoOp: PendingPixelCaptureSink = PendingPixelCaptureSink { }
    }
}
