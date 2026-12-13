/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import android.graphics.Rect
import android.view.View
import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.sessionreplay.composition.CapturedBounds
import com.datadog.android.internal.sessionreplay.composition.CapturedChild
import com.datadog.android.internal.sessionreplay.composition.CapturedIdentity
import com.datadog.android.internal.sessionreplay.composition.CapturedLayer
import com.datadog.android.internal.sessionreplay.composition.CapturedWireframe
import com.datadog.android.internal.sessionreplay.composition.CompositionIdentityFactory
import com.datadog.android.lint.InternalApi
import com.datadog.android.sessionreplay.ImagePrivacy
import com.datadog.android.sessionreplay.TextAndInputPrivacy
import com.datadog.android.sessionreplay.TouchPrivacy

/**
 * SDK-internal extension point: decomposes a Compose host view (`ComposeView`/`AndroidComposeView`)
 * into a [CapturedLayer]/[CapturedWireframe] subtree for the experimental composition-tree pipeline
 * (`com.datadog.android.sessionreplay.internal.composition.AndroidWindowTraversal`), instead of the
 * host falling through to the generic native-View fallback mapper.
 *
 * Deliberately framework-agnostic despite Compose being its only current consumer - it doesn't
 * reference any Compose type. Not meant for direct third-party implementation - the only real
 * implementation lives in the optional `dd-sdk-android-session-replay-compose` artifact, wired in
 * via `com.datadog.android.sessionreplay.compose.ComposeExtensionSupport`. This has to be a public
 * type only because Kotlin's `internal` visibility doesn't cross Gradle module boundaries, and this
 * module deliberately has no compile-time dependency on Jetpack Compose. Every member is marked
 * [InternalApi] rather than the interface itself, since that annotation's own contract warns
 * against applying it to interfaces (implementers would be flagged as internal as a whole).
 */
@Suppress("PackageNameVisibility")
interface CompositionHostDecomposer {

    /**
     * True if [view] is a host this decomposer owns. The caller never walks an owned host's native
     * implementation children, so the view that holds embedded native Views must stay owned, and
     * recognizing it must not throw, even when it can no longer be decomposed.
     */
    @InternalApi
    fun canDecompose(view: View): Boolean

    /**
     * Refreshes screen-pixel touch overrides without producing visual output. Return an empty map
     * for unsupported Views, or null when current privacy cannot be established within the budget.
     * A null result denies touches until a later successful refresh or capture.
     */
    @InternalApi
    fun readTouchOverrideAreas(view: View, shouldContinue: () -> Boolean): Map<Rect, TouchPrivacy>?

    /**
     * Decomposes [view]'s content per [request]. Returns null when the host cannot be decomposed.
     * The SDK caller contains thrown failures, reports them through its SDK-bound logger, and then
     * captures the host without its content. An implementation may disable itself after an
     * incompatible-runtime failure; it must let that first failure reach the caller for reporting.
     */
    @InternalApi
    fun decompose(view: View, request: CompositionHostDecomposeRequest): CompositionHostDecomposeResult?
}

/**
 * Inputs [CompositionHostDecomposer.decompose] needs from the calling native traversal.
 *
 * @param identityFactory Mints every identity the decomposer's output must use - narrowed to only
 * the identity kinds a Compose decomposer may legitimately produce.
 * @param hostIdentity The host view's own identity (already minted via
 * [CompositionIdentityFactory.composeHost] by the caller), the owner every `composeNode`/wireframe
 * identity in this decomposition must be minted against.
 * @param screenDensity The screen density, for pixel-to-dp conversion.
 * @param hostBounds Copied host bounds in screen dp. The native snapshot builder always clips
 * composition output to this rectangle after subtree effects, even when the host does not clip
 * native children.
 * Null means that guarantee is unavailable and the decomposer must not cull against host bounds.
 * @param imagePrivacy Effective host image policy, inherited by Compose nodes unless overridden.
 * @param textAndInputPrivacy Effective host policy, inherited by Compose nodes unless overridden.
 * @param hasOptionSelectorParent Whether the host is inside a selectable input container.
 * @param internalLogger Logger bound to the SDK core performing this capture.
 * @param shouldContinue Cooperative deadline/cancellation check. Stop between nodes and return null
 * when it returns false; partial output must not be returned or treated as a compatibility failure.
 * @param pixelCapturePlaceholderLabelFor For a decomposer that pixel-captures content it can't
 * otherwise describe (a real custom draw effect, an image, a shadow): given that content's
 * effective image privacy and own bounds, returns null if pixel capture is permitted, or a
 * placeholder label if the policy disqualifies it (`MASK_ALL`, or `MASK_LARGE_ONLY` for a
 * large-enough region) - the same decision the native View pixel-fallback path applies before
 * drawing anything, so the label text and size threshold stay single-sourced with the native path
 * rather than duplicated across the module boundary.
 * @param unclassifiedPixelCaptureUnavailableLabel A label for generic mixed pixels that cannot be
 * resolved, for example without a text detector: such content gets this placeholder before the host
 * is drawn. Source images, glyph-only pixels and proved text-free drawing keep their own capture
 * paths. Null preserves ordinary capture.
 * @param canDetectPixelCaptureSize Whether the text detector can take generic mixed pixels of the given size in
 * pixels, asked before the host is drawn for them: a capture that it cannot take gets a placeholder instead,
 * as one would after the detector refused it. The default takes every size.
 * @param sourceImageResources The current pipeline's lookup of already-resolved, unmodified source-image
 * resources. Null preserves ordinary source capture.
 * @param textResources The current pipeline's lookup of already-resolved glyph resources. Null
 * preserves ordinary glyph capture.
 * @param pendingPixelCaptureSink Where a decomposer deposits a raster capture of content it can't
 * describe structurally, once [pixelCapturePlaceholderLabelFor] has permitted it - mirrors the
 * native path's own `CapturedMappingContext.pendingPixelCaptureSink`. Captures are kept only if the
 * enclosing decomposition succeeds.
 * @param nativeViewHandoff Copies an embedded native View, under the composable's effective image and
 * text privacy, for construction on the processing executor. Returns true when the copy succeeds; the decomposer then references `childIdentity`
 * as a child layer in its result. Returns false when the View is filtered out or capture expires.
 * Native subtree construction is deferred. Copies are discarded if the enclosing decomposition
 * returns null; the host's embedded native Views are then left out of the replay.
 */
@InternalApi
@Suppress("LongParameterList") // One request carries every host-level input the extension needs.
class CompositionHostDecomposeRequest(
    val identityFactory: CompositionIdentityFactory,
    val hostIdentity: CapturedIdentity,
    val screenDensity: Float,
    val hostBounds: CapturedBounds?,
    val imagePrivacy: ImagePrivacy,
    val textAndInputPrivacy: TextAndInputPrivacy,
    val hasOptionSelectorParent: Boolean,
    val internalLogger: InternalLogger,
    val shouldContinue: () -> Boolean,
    val pixelCapturePlaceholderLabelFor: (imagePrivacy: ImagePrivacy, bounds: CapturedBounds) -> String?,
    val unclassifiedPixelCaptureUnavailableLabel: String?,
    val canDetectPixelCaptureSize: (widthPx: Int, heightPx: Int) -> Boolean = { _, _ -> true },
    val sourceImageResources: CompositionSourceImageResources?,
    val textResources: CompositionTextResources?,
    val pendingPixelCaptureSink: PendingPixelCaptureSink,
    val nativeViewHandoff: (
        view: View,
        childIdentity: CapturedIdentity,
        imagePrivacy: ImagePrivacy,
        textAndInputPrivacy: TextAndInputPrivacy
    ) -> Boolean
)

/**
 * Output of [CompositionHostDecomposer.decompose] - spliced by the caller into its own flat
 * layers/wireframes lists and the host view's own [CapturedLayer.children].
 *
 * @param rootChildren Direct children of the host view's own layer.
 * @param nodes Every further-nested [CapturedLayer] (kind `COMPOSE_NODE`) the decomposer built,
 * referenced from [rootChildren] or from each other's `children` - never embedded inline. Includes
 * only Compose-owned layers; native handoff layers are constructed separately by the caller.
 * @param wireframes Every Compose-owned leaf [CapturedWireframe] the decomposer produced,
 * referenced from [rootChildren]/[nodes] by identity. Native handoff output is added by the caller.
 * @param touchOverrideAreas Owned screen-pixel rectangles carrying Compose touch overrides.
 * Only published after the enclosing decomposition succeeds.
 */
@InternalApi
class CompositionHostDecomposeResult(
    val rootChildren: List<CapturedChild>,
    val nodes: List<CapturedLayer>,
    val wireframes: List<CapturedWireframe>,
    val touchOverrideAreas: Map<Rect, TouchPrivacy>
)
