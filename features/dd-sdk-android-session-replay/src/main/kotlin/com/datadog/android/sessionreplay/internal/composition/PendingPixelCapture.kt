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
 * A raster capture taken synchronously during the main-thread traversal, still awaiting async
 * text-region masking and resource registration (see `PixelFallbackSnapshotProcessor`).
 * [wireframeIdentity] is the already-minted, already-referenced identity of the
 * `CapturedWireframe.Pixel` this capture will resolve; [ownerIdentity] is that wireframe's owning
 * layer, needed only if resolution instead has to downgrade to a fresh
 * `CapturedWireframe.PrivacyPlaceholder` identity and fix up the owner's child reference.
 * [skipsTextDetection] skips text-region detection and resolves the raster as an image, as the legacy
 * recorder does for a drawable. It is only for captures that no text detector is there to check;
 * any other capture could have readable text baked into it, so it fails closed when a detector cannot
 * verify it. [failure] says what stands in for a capture that fails closed, and [placeholderBounds] where a
 * placeholder goes when that is not over the wireframe's own bounds, as when the raster covers more than the view.
 * [isSourceImage] marks a source image, which image privacy alone governs, so it is resolved without detection too.
 * [isTextOnly] marks the glyphs of text that text privacy shows, which are resolved without detection as well.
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
 * @param bitmap the raster content captured synchronously during traversal
 * @param skipsTextDetection true for captures that no text detector is there to check, resolved as
 * an image without text-region detection
 * @param failure what stands in for the capture when it fails closed
 * @param placeholderBounds where a placeholder goes when it is not over the wireframe's own bounds
 * @param isSourceImage true only for a source image allowed by image privacy, never mixed UI pixels
 * @param isTextOnly true only for glyphs drawn from an unmasked, noneditable text layout after
 * checking text privacy. Never use this for a screenshot or a crop of a UI hierarchy.
 */
@InternalApi
data class PendingPixelCapture(
    val wireframeIdentity: CapturedIdentity,
    val ownerIdentity: CapturedIdentity,
    val bitmap: Bitmap,
    val skipsTextDetection: Boolean = false,
    val failure: PixelFailure = PixelFailure.PLACEHOLDER,
    val placeholderBounds: CapturedBounds? = null,
    val isSourceImage: Boolean = false,
    val isTextOnly: Boolean = false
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
