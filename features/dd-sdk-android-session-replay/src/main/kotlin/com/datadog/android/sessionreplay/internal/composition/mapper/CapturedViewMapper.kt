/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition.mapper

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import androidx.annotation.UiThread
import com.datadog.android.internal.sessionreplay.composition.CapturedBounds
import com.datadog.android.internal.sessionreplay.composition.CapturedIdentity
import com.datadog.android.internal.sessionreplay.composition.CapturedWireframe
import com.datadog.android.sessionreplay.ImagePrivacy
import com.datadog.android.sessionreplay.TextAndInputPrivacy
import com.datadog.android.sessionreplay.TouchPrivacy
import com.datadog.android.sessionreplay.internal.composition.CapturedIdentityFactory
import com.datadog.android.sessionreplay.internal.composition.PendingPixelCaptureSink
import com.datadog.android.sessionreplay.internal.composition.PixelRasterBudget

/**
 * Deliberately narrower than the legacy `MappingContext`: instead of image helpers, mappers deposit
 * pixel captures into [pendingPixelCaptureSink], which are resolved after construction. During the
 * UI-thread copy, [imagePrivacy] and [textAndInputPrivacy] carry the view's effective privacy
 * (after per-view overrides) for mappers that mask while capturing. Contexts rebuilt for
 * worker-side mapping keep the privacy defaults, so masking cannot be deferred to that step.
 * [isCompositionHost] marks a view whose content is described by its own decomposition, so mappers
 * must not capture or mask it as a whole. [hasOptionSelectorParent] marks a view inside an option
 * selector, such as a drop-down list or a spinner, whose text is masked as an input.
 */
internal data class CapturedMappingContext(
    val identityFactory: CapturedIdentityFactory,
    val ownerIdentity: CapturedIdentity,
    val screenDensity: Float,
    // The native copier supplies geometry once for both the layer and its mapper.
    val bounds: CapturedBounds? = null,
    val imagePrivacy: ImagePrivacy = ImagePrivacy.MASK_ALL,
    val textAndInputPrivacy: TextAndInputPrivacy = TextAndInputPrivacy.MASK_ALL,
    val pendingPixelCaptureSink: PendingPixelCaptureSink = PendingPixelCaptureSink.NoOp,
    val isCompositionHost: Boolean = false,
    // Shared by every view of a snapshot, so that the rasters they register fit in memory together.
    val rasterBudget: PixelRasterBudget = PixelRasterBudget(),
    val viewScale: Float = 1f,
    val hasOptionSelectorParent: Boolean = false,
    val shouldContinue: () -> Boolean = { true },
    val pendingMappingSink: (PendingViewMapping) -> Unit = {},
    val isOptionSelector: (ViewGroup) -> Boolean = { false },
    // A null result means the extension failed before its touch policy could be established.
    val customTouchPrivacySink: (Map<Rect, TouchPrivacy>?) -> Unit = {},
    val hasCustomMapper: (View) -> Boolean = { false }
)

internal sealed interface CapturedViewMapperResult {
    /**
     * @property wireframes this view's own wireframes.
     * @property isTerminal whether these wireframes already fully account for every
     * pixel this view (and, for a whole-view rasterization, its subtree) paints, so
     * [com.datadog.android.sessionreplay.internal.composition.AndroidWindowTraversal] must not
     * also visit this view's children independently - true by default whenever a
     * [CapturedWireframe.Pixel] or [CapturedWireframe.PrivacyPlaceholder] is present, matching
     * every mapper except one. The one exception: [CapturedPixelFallbackMapper] sets this to
     * `false` when its `Pixel` only rasterizes this view's own background (a themed Toolbar/
     * CardView/etc. whose background alone can't reduce to a solid color) - its children were
     * never drawn into that bitmap, so they still need to be captured by their own proper mapper
     * instead of being swept into one opaque, blanket-masked screenshot.
     */
    data class Wireframes(
        val wireframes: List<CapturedWireframe>,
        val isTerminal: Boolean = wireframes.any {
            it is CapturedWireframe.Pixel || it is CapturedWireframe.PrivacyPlaceholder
        }
    ) : CapturedViewMapperResult {
        @Suppress("UnsafeThirdPartyFunctionCall") // listOf wraps a non-null captured wireframe.
        constructor(
            wireframe: CapturedWireframe,
            isTerminal: Boolean = wireframe is CapturedWireframe.Pixel ||
                wireframe is CapturedWireframe.PrivacyPlaceholder
        ) : this(listOf(wireframe), isTerminal)
    }

    object None : CapturedViewMapperResult
}

internal fun interface CapturedViewMapper<T : View> {
    fun map(view: T, mappingContext: CapturedMappingContext): CapturedViewMapperResult

    /** Runs on the UI thread. Returned values must not retain Views, Layouts or Drawables. */
    @UiThread
    fun capture(view: T, mappingContext: CapturedMappingContext): CapturedViewData =
        CapturedViewData.Mapped(map(view, mappingContext))
}

/** Builds wireframes exclusively from copied values; safe to invoke on the processing executor. */
internal sealed interface CapturedViewData {
    val isTerminal: Boolean get() = false
    val isPixelFallbackTerminal: Boolean get() = false

    /** Only built-in mappings with visual output confined to the copied view rectangle opt in. */
    val isOcclusionBounded: Boolean get() = false
    val hasOpaqueBackground: Boolean get() = false

    fun map(mappingContext: CapturedMappingContext): CapturedViewMapperResult

    data class Mapped(val result: CapturedViewMapperResult) : CapturedViewData {
        override val isPixelFallbackTerminal: Boolean
            get() = (result as? CapturedViewMapperResult.Wireframes)?.isTerminal == true &&
                result.wireframes.any { it is CapturedWireframe.Pixel || it is CapturedWireframe.PrivacyPlaceholder }
        override val isTerminal: Boolean
            get() = (result as? CapturedViewMapperResult.Wireframes)?.isTerminal == true || isPixelFallbackTerminal
        override fun map(mappingContext: CapturedMappingContext): CapturedViewMapperResult = result
    }
}
