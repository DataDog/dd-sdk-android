/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import androidx.annotation.WorkerThread
import com.datadog.android.internal.sessionreplay.composition.CapturedBounds
import com.datadog.android.internal.sessionreplay.composition.CapturedIdentity
import com.datadog.android.internal.sessionreplay.composition.CapturedLayerKind
import com.datadog.android.internal.sessionreplay.composition.CapturedWireframe
import com.datadog.android.internal.sessionreplay.composition.RumViewIdentityScope
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedViewData
import com.datadog.android.sessionreplay.utils.GlobalBounds

/** Owned values; optional Task metadata retains only weak Activity references, never live Views. */
internal sealed interface CapturedSnapshotInput

internal data class CapturedNativeSnapshot(
    val timestamp: Long,
    val scope: RumViewIdentityScope,
    val windows: List<CapturedNativeWindow>,
    val viewportSize: CapturedViewportSize,
    val pendingPixelCaptures: List<PendingPixelCapture> = emptyList(),
    val identityFactory: CapturedIdentityFactory? = null,
    val dimBounds: CapturedBounds? = null,
    val prepareDimming: ((CapturedNativeSnapshot, CaptureGenerationContext) -> CapturedNativeSnapshot?)? = null
) : CapturedSnapshotInput {
    @WorkerThread
    fun prepareForConstruction(context: CaptureGenerationContext): CapturedNativeSnapshot? =
        if (!context.shouldContinue()) {
            null
        } else {
            prepareDimming?.invoke(this, context)
                ?: takeIf { prepareDimming == null }
        }
}

/** Preorder copy; each parent index refers to an earlier entry, or -1 for the window root. */
internal data class CapturedNativeWindow(
    val screenDensity: Float,
    val views: List<CapturedNativeView>,
    val isDrawingOrderReliable: Boolean = true,
    val pendingPixelCaptures: List<PendingPixelCapture> = emptyList(),
    val dimAmount: Double = 0.0,
    val dimBounds: CapturedBounds? = null
)

internal data class CapturedNativeView(
    val identity: CapturedIdentity,
    val parentIndex: Int,
    val bounds: CapturedBounds,
    val alpha: Double,
    val viewData: CapturedViewData,
    val clipToBounds: Boolean,
    val explicitClip: CapturedBounds?,
    val childPaddingClip: CapturedBounds?,
    // Unrounded geometry from the existing bounds read; never inferred from density-normalized values.
    val pixelBounds: GlobalBounds? = null,
    val pixelClip: GlobalBounds? = null,
    val pixelChildPaddingClip: GlobalBounds? = null,
    val isGeometryReliable: Boolean = false,
    val kind: CapturedLayerKind = if (parentIndex < 0) CapturedLayerKind.WINDOW_ROOT else CapturedLayerKind.NATIVE_VIEW,
    val composition: CapturedComposition? = null,
    val foreground: CapturedForeground? = null,
    val viewScale: Float = 1f
)

/** Owned foreground values, with a distinct identity from the view background. */
internal data class CapturedForeground(
    val identity: CapturedIdentity,
    val wireframe: CapturedWireframe
)

/**
 * Deferred input owned by the processing executor; no live Views are retained.
 *
 * @param result Composition-owned layer and wireframe definitions. Native handoff roots appear
 * only as child references; their definitions must not be included in these result collections.
 * @param nativeSubtrees Copied native handoffs, whose definitions the worker constructs and adds once.
 * @param contentIdentity Stable SDK-owned group identity minted during UI capture. Its clip encloses
 * composition effects while keeping the host background outside content-only padding clips.
 */
internal class CapturedComposition(
    val result: CompositionHostDecomposeResult,
    val nativeSubtrees: List<CapturedNativeWindow>,
    val contentIdentity: CapturedIdentity
)
