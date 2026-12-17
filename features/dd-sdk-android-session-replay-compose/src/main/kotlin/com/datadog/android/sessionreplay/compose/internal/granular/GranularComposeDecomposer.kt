/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.internal.granular

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.view.View
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.platform.InspectableValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.sessionreplay.composition.CapturedBounds
import com.datadog.android.internal.sessionreplay.composition.CapturedChild
import com.datadog.android.internal.sessionreplay.composition.CapturedIdentity
import com.datadog.android.internal.sessionreplay.composition.CapturedLayer
import com.datadog.android.internal.sessionreplay.composition.CapturedLayerKind
import com.datadog.android.internal.sessionreplay.composition.CapturedModifier
import com.datadog.android.internal.sessionreplay.composition.CapturedShapeStyle
import com.datadog.android.internal.sessionreplay.composition.CapturedWireframe
import com.datadog.android.internal.sessionreplay.composition.PixelResource
import com.datadog.android.sessionreplay.ImagePrivacy
import com.datadog.android.sessionreplay.TextAndInputPrivacy
import com.datadog.android.sessionreplay.TouchPrivacy
import com.datadog.android.sessionreplay.compose.internal.utils.ReflectionUtils
import com.datadog.android.sessionreplay.compose.internal.utils.SemanticsUtils
import com.datadog.android.sessionreplay.compose.internal.utils.resolveComposeWindowOffset
import com.datadog.android.sessionreplay.internal.composition.CompositionHostDecomposeRequest
import com.datadog.android.sessionreplay.internal.composition.CompositionHostDecomposeResult
import com.datadog.android.sessionreplay.internal.composition.CompositionHostDecomposer
import com.datadog.android.sessionreplay.internal.composition.PendingPixelCapture
import com.datadog.android.sessionreplay.utils.ColorStringFormatter
import com.datadog.android.sessionreplay.utils.DefaultColorStringFormatter
import com.datadog.android.sessionreplay.utils.GlobalBounds
import com.datadog.android.sessionreplay.utils.OPAQUE_ALPHA_VALUE
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt
import androidx.compose.ui.geometry.Rect as ComposeRect

/**
 * Real implementation of [CompositionHostDecomposer], walking a Compose host's *unmerged* semantics
 * tree - the same structural basis the legacy mapper-based pipeline
 * ([com.datadog.android.sessionreplay.compose.internal.mappers.semantics.RootSemanticsNodeMapper])
 * already relies on to capture backgrounds/shapes for ordinary composables that carry no explicit
 * semantics of their own, which is the empirical evidence this mirrors the real `LayoutNode`
 * structure closely enough to use here too - reusing already-proven reflection utilities
 * ([SemanticsUtils], [ReflectionUtils]) end to end, rather than a fresh, riskier direct
 * `LayoutNode`/`Owner` walk requiring `@OptIn(InternalComposeUiApi::class)`.
 *
 * Preserves text content and resolvable background/shape styling, extracts `graphicsLayer` alpha as
 * [CapturedModifier.Opacity], and hands embedded interop `View`s back to native traversal. A node
 * with a real drawing effect of its own that can't be flattened to a plain shape (a custom
 * `drawBehind`/`drawWithContent`/`Canvas`, an `Image`/`Icon`, a shadow) - or a childless leaf with
 * nothing else resolved for it - is pixel-captured instead (see [isPixelCaptureCandidate] and
 * [resolvePendingCaptures]): redrawn via [View.draw] into a bitmap-backed software canvas, exactly
 * like the native View pixel-fallback path, rather than reconstructed property-by-property via
 * reflection into Compose's internal drawing/painter state. Whatever a pixel capture bakes in -
 * gradients, alpha compositing, shadows, custom paint - is therefore already correct in the image
 * with no separate extraction needed; the only privacy-relevant step left is the same
 * image-privacy-eligibility check the native path applies, plus the same downstream text-masking
 * every pixel capture (native or Compose) already goes through.
 *
 * In sibling groups with at least 32 nodes, leaves outside the caller's copied host bounds are
 * omitted before style extraction. The native snapshot builder always clips composition output
 * to those bounds, so these leaves would contribute no replay pixels. Parents, privacy placeholders,
 * and native interop retain their existing paths; every capture resolves current geometry.
 */
internal class GranularComposeDecomposer(
    private val semanticsUtils: SemanticsUtils = SemanticsUtils(),
    private val reflectionUtils: ReflectionUtils = ReflectionUtils(),
    private val colorStringFormatter: ColorStringFormatter = DefaultColorStringFormatter,
    private val isIncompatible: AtomicBoolean = AtomicBoolean(false),
    private val hostRasterizer: ComposeHostCaptureRasterizer = DefaultComposeHostCaptureRasterizer()
) : CompositionHostDecomposer {

    // The composition owner stays owned without a root or after disabling, so the embedded native
    // views it hosts are never walked; a ComposeView without a root defers to that child.
    override fun canDecompose(view: View): Boolean = when {
        reflectionUtils.isAndroidComposeViewByName(view) -> true
        isIncompatible.get() -> false
        else -> disableOnLinkageError { findRoot(view) != null }
    }

    override fun decompose(view: View, request: CompositionHostDecomposeRequest): CompositionHostDecomposeResult? {
        if (isIncompatible.get() || !request.shouldContinue()) return null
        return disableOnLinkageError { DecomposeSession(view, request).run() }
    }

    @Suppress("ReturnCount")
    override fun readTouchOverrideAreas(view: View, shouldContinue: () -> Boolean): Map<Rect, TouchPrivacy>? {
        if (!shouldContinue()) return null
        if (view !is AbstractComposeView && !reflectionUtils.isAndroidComposeView(view)) return emptyMap()
        if (isIncompatible.get()) return null
        return disableOnLinkageError {
            val root = findRoot(view)
            if (root == null || !root.hasAvailablePosition()) {
                null
            } else {
                val touchPrivacy = GranularComposeTouchPrivacy(
                    semanticsUtils,
                    view.resolveComposeWindowOffset(1f),
                    shouldContinue
                )
                if (touchPrivacy.captureSubtree(root)) touchPrivacy.areas else null
            }
        }
    }

    // Disable permanently on incompatible runtime failures, then let the SDK caller report the
    // original throwable through its SDK-bound logger and capture the host without its content.
    // Other failures propagate without disabling, since they are specific to one capture. Each SDK
    // core configures its own ComposeExtensionSupport, and so its own decomposer and flag.
    private inline fun <T> disableOnLinkageError(block: () -> T): T {
        return try {
            block()
        } catch (error: LinkageError) {
            isIncompatible.set(true)
            @Suppress("ThrowingInternalException") // The SDK caller reports and contains this original failure.
            throw error
        }
    }

    // Native Views must not reach composition reflection, which fails on them and reports telemetry.
    private fun findRoot(view: View): SemanticsNode? = when {
        reflectionUtils.isAndroidComposeView(view) -> reflectionUtils.getSemanticsOwner(view)?.unmergedRootSemanticsNode
        view is AbstractComposeView -> semanticsUtils.findRootSemanticsNode(view)
        else -> null
    }

    /**
     * Both [SemanticsUtils.resolveBackgroundColor] and the `color` carried by [TextLayoutInfo] are
     * the raw internal `Color.value` bit pattern (as a `Long`), not a plain packed 0xAARRGGBB value
     * - the same shift-then-reconstruct approach the legacy mapper pipeline's
     * `AbstractSemanticsNodeMapper.convertColor` already uses in production for both, reused here
     * verbatim rather than re-derived.
     */
    private fun convertColor(rawColorValue: Long): String? {
        if (rawColorValue == SemanticsUtils.COLOR_UNSPECIFIED) return null
        val color = Color(rawColorValue shr COMPOSE_COLOR_SHIFT)
        return colorStringFormatter.formatColorAndAlphaAsHexString(
            color.toArgb(),
            (color.alpha * OPAQUE_ALPHA_VALUE).roundToInt()
        )
    }

    /** One leaf awaiting the single per-host batched capture in [DecomposeSession.resolvePendingCaptures]. */
    private class PendingCapture(
        val nodeIdentity: CapturedIdentity,
        val bounds: CapturedBounds,
        val hostBoundsPx: Rect,
        val boundsInRoot: ComposeRect,
        val imageScope: ImagePrivacyScope
    ) {
        // An override on the capture's own path already decided its privacy; another one it overlaps must not
        // be stricter, or the crop would hold that node's pixels under the looser privacy.
        fun wouldExpose(region: ImageOverrideRegion): Boolean =
            region !in imageScope.overrides &&
                region.imagePrivacy.isStricterThan(imageScope.imagePrivacy) &&
                region.boundsInRoot.overlaps(boundsInRoot)
    }

    /** A node's `sessionReplayImagePrivacy` override and the bounds it applies to. */
    private class ImageOverrideRegion(val boundsInRoot: ComposeRect, val imagePrivacy: ImagePrivacy)

    /** The image privacy in effect for a node, and the overrides on its path from the root that decided it. */
    private class ImagePrivacyScope(
        val imagePrivacy: ImagePrivacy,
        val overrides: List<ImageOverrideRegion> = emptyList()
    ) {
        fun enter(region: ImageOverrideRegion) = ImagePrivacyScope(region.imagePrivacy, overrides + region)
    }

    /** One [decompose] call's state - a fresh instance per call, so this class itself stays stateless. */
    @Suppress("TooManyFunctions") // Keep the decomposition phases and pixel-capture batching in one capture session.
    private inner class DecomposeSession(
        private val hostView: View,
        private val request: CompositionHostDecomposeRequest
    ) {
        private val windowOffset = hostView.resolveComposeWindowOffset(request.screenDensity)
        private val hostClip = request.hostBounds
        private val nodes = mutableListOf<CapturedLayer>()
        private val wireframes = mutableListOf<CapturedWireframe>()
        private val touchPrivacy = GranularComposeTouchPrivacy(semanticsUtils, windowOffset, request.shouldContinue)
        private val textMapper = GranularComposeTextMapper { convertColor(it) }
        private var hasCulledLeaf = false
        private val pendingCaptures = mutableListOf<PendingCapture>()

        // The host is drawn once and cropped, so a crop also holds whatever overlaps it: hidden, input and
        // interop nodes, which the walk masks or hands off, would be uploaded as drawn.
        private val restrictedRegions = mutableListOf<ComposeRect>()
        private val imageOverrideRegions = mutableListOf<ImageOverrideRegion>()

        @Suppress("ReturnCount")
        fun run(): CompositionHostDecomposeResult? {
            val root = findRoot(hostView) ?: return null
            if (!root.hasAvailablePosition()) return null
            touchPrivacy.captureNode(root)
            val textPrivacy = semanticsUtils.getTextAndInputPrivacyOverride(root) ?: request.textAndInputPrivacy
            val imageScope = resolveImageScope(root, ImagePrivacyScope(request.imagePrivacy))
            val rootChildren = mutableListOf<CapturedChild>()
            if (!walkChildren(root.children, rootChildren, textPrivacy, imageScope)) return null
            if (rootChildren.isEmpty() && !hasCulledLeaf) return null
            // The batched draw itself is one potentially-expensive operation outside the per-node
            // checkpoint loop above, and (like any draw) can't be interrupted once started - so the
            // deadline is checked once more immediately before it, mirroring the native pixel-fallback
            // path's own "these checks must occur first because a started draw cannot be interrupted"
            // rule. Skipping it here degrades this generation the same way an aborted node walk
            // already does: no partial tree, the caller's own post-call re-check discards the window.
            if (pendingCaptures.isNotEmpty() && !request.shouldContinue()) return null
            resolvePendingCaptures()
            return CompositionHostDecomposeResult(rootChildren, nodes, wireframes, touchPrivacy.areas)
        }

        @Suppress("ReturnCount")
        private fun walkNode(
            node: SemanticsNode,
            parentTextPrivacy: TextAndInputPrivacy,
            parentImageScope: ImagePrivacyScope,
            allowCulling: Boolean
        ): CapturedChild? {
            if (!node.hasAvailablePosition()) return null
            val textPrivacy = semanticsUtils.getTextAndInputPrivacyOverride(node) ?: parentTextPrivacy
            val imageScope = resolveImageScope(node, parentImageScope)
            touchPrivacy.captureNode(node)
            val nodeIdentity = request.identityFactory.composeNode(request.hostIdentity, node.id.toString())
            val bounds = innerBoundsOf(node)

            if (semanticsUtils.isNodeHidden(node)) {
                restrictedRegions += node.boundsInRoot
                if (!touchPrivacy.captureSubtree(node)) return null
                return captureHiddenNode(nodeIdentity, bounds)
            }

            val interopView = reflectionUtils.getInteropView(node)
            if (interopView != null) {
                restrictedRegions += node.boundsInRoot
                if (!request.nativeViewHandoff(interopView, nodeIdentity, imageScope.imagePrivacy, textPrivacy)) {
                    return null
                }
                return CapturedChild.Layer(nodeIdentity)
            }

            // Retain parents for overflowing descendants; privacy and native interop take priority.
            var resolvedChildren: List<SemanticsNode>? = null
            if (allowCulling && hostClip != null && isFullyOutsideHostClip(bounds, hostClip)) {
                resolvedChildren = node.children
                if (resolvedChildren.isEmpty()) {
                    hasCulledLeaf = true
                    return null
                }
            }

            val children = mutableListOf<CapturedChild>()
            val queued = captureOwnContent(node, nodeIdentity, bounds, textPrivacy, imageScope, children)
            // The capture bakes in the whole subtree, so its descendants are never walked.
            if (queued != null) return queued.takeIf { touchPrivacy.captureSubtree(node) }
            if (!walkChildren(resolvedChildren ?: node.children, children, textPrivacy, imageScope)) return null

            return registerLayer(nodeIdentity, bounds, children, modifiers = resolveModifiers(node))
        }

        private fun walkChildren(
            source: List<SemanticsNode>,
            destination: MutableList<CapturedChild>,
            textPrivacy: TextAndInputPrivacy,
            imageScope: ImagePrivacyScope
        ): Boolean {
            val allowCulling = hostClip != null && source.size >= MIN_CULLING_SIBLINGS
            for (child in source) {
                if (!request.shouldContinue()) return false
                walkNode(child, textPrivacy, imageScope, allowCulling)?.let { destination += it }
            }
            return request.shouldContinue()
        }

        // Inherited like the legacy Compose mappers do: the nearest override wins.
        private fun resolveImageScope(node: SemanticsNode, parent: ImagePrivacyScope): ImagePrivacyScope {
            val override = semanticsUtils.getImagePrivacyOverride(node) ?: return parent
            val region = ImageOverrideRegion(node.boundsInRoot, override)
            imageOverrideRegions += region
            return parent.enter(region)
        }

        /**
         * Adds the node's own background and text to [children], or queues a pixel capture when it
         * resolves neither (see [tryQueuePixelCapture]) and returns the child standing in for it.
         */
        private fun captureOwnContent(
            node: SemanticsNode,
            nodeIdentity: CapturedIdentity,
            bounds: CapturedBounds,
            textPrivacy: TextAndInputPrivacy,
            imageScope: ImagePrivacyScope,
            children: MutableList<CapturedChild>
        ): CapturedChild? {
            if (node.isInput()) restrictedRegions += node.boundsInRoot
            val shapeWireframe = resolveBackgroundWireframe(node, nodeIdentity, bounds)
            shapeWireframe?.let { shape ->
                wireframes += shape
                children += CapturedChild.Wireframe(shape.identity)
            }
            if (captureText(node, nodeIdentity, bounds, textPrivacy, children)) return null
            return tryQueuePixelCapture(node, nodeIdentity, bounds, shapeWireframe, imageScope)
        }

        private fun captureText(
            node: SemanticsNode,
            nodeIdentity: CapturedIdentity,
            bounds: CapturedBounds,
            textPrivacy: TextAndInputPrivacy,
            children: MutableList<CapturedChild>
        ): Boolean {
            val textLayoutInfo = semanticsUtils.resolveTextLayoutInfo(node, request.internalLogger) ?: return false
            val textIdentity = request.identityFactory.textWireframe(nodeIdentity)
            wireframes += textMapper.map(textIdentity, bounds, textLayoutInfo, textPrivacy, node.isInput())
            children += CapturedChild.Wireframe(textIdentity)
            return true
        }

        private fun captureHiddenNode(identity: CapturedIdentity, bounds: CapturedBounds): CapturedChild {
            val placeholderIdentity = request.identityFactory.placeholderWireframe(identity)
            wireframes += CapturedWireframe.PrivacyPlaceholder(placeholderIdentity, bounds, label = HIDDEN_LABEL)
            return registerLayer(identity, bounds, listOf(CapturedChild.Wireframe(placeholderIdentity)))
        }

        /**
         * Queues [node] for the single per-host batched capture in [resolvePendingCaptures] when it
         * has no [shapeWireframe] of its own and is a capture candidate (see
         * [isPixelCaptureCandidate]) - a node with a real drawing effect of its own (a
         * `DrawModifierNode` - `drawBehind`/`drawWithContent`/`Canvas`/shadow) can't be split into
         * its children without losing that effect, so it's captured atomically instead, background
         * and all descendants (including any text) baked into the same image; that's also why a
         * queued node never recurses into its own children (see the call site in [walkNode]).
         * Returns the layer child standing in for the queued node, or null when [node] isn't
         * queued (it already has a shape wireframe, the per-host cap is reached, it isn't a capture
         * candidate, a descendant is restricted, or its bounds can't be resolved) - [walkNode] then
         * falls through to its normal child-recursion path.
         */
        @Suppress("ReturnCount")
        private fun tryQueuePixelCapture(
            node: SemanticsNode,
            nodeIdentity: CapturedIdentity,
            bounds: CapturedBounds,
            shapeWireframe: CapturedWireframe.Shape?,
            imageScope: ImagePrivacyScope
        ): CapturedChild? {
            if (shapeWireframe != null ||
                pendingCaptures.size >= MAX_PIXEL_CAPTURES_PER_HOST ||
                !isPixelCaptureCandidate(node)
            ) {
                return null
            }
            if (hasRestrictedContent(node, imageScope.imagePrivacy)) return null
            val hostBoundsPx = hostRelativeBoundsPx(node) ?: return null
            pendingCaptures += PendingCapture(nodeIdentity, bounds, hostBoundsPx, node.boundsInRoot, imageScope)
            return CapturedChild.Layer(nodeIdentity)
        }

        // A queued node's descendants are never walked, so the walk could not mask or hand off the restricted
        // ones, nor apply an image privacy that differs from the node's own.
        private fun hasRestrictedContent(node: SemanticsNode, imagePrivacy: ImagePrivacy): Boolean {
            if (node.isInput()) return true
            val pending = node.children.toMutableList()
            var isRestricted = false
            while (!isRestricted && pending.isNotEmpty()) {
                val current = pending.removeAt(pending.lastIndex)
                // An unfinished check counts as restricted; the walk then stops at its own deadline check.
                isRestricted = !request.shouldContinue() || current.isRestricted() ||
                    current.hasImageOverrideOtherThan(imagePrivacy)
                pending.addAll(current.children)
            }
            return isRestricted
        }

        private fun SemanticsNode.isRestricted(): Boolean =
            isInput() || semanticsUtils.isNodeHidden(this) || reflectionUtils.getInteropView(this) != null

        private fun SemanticsNode.hasImageOverrideOtherThan(imagePrivacy: ImagePrivacy): Boolean {
            val override = semanticsUtils.getImagePrivacyOverride(this)
            return override != null && override != imagePrivacy
        }

        /**
         * Privacy is checked *before* asking [hostRasterizer] to draw anything, same as the native
         * pixel-fallback path - an ineligible region is never even included in the batched draw
         * request. [hostRasterizer] still draws [hostView] at most once regardless of how many
         * [pendingCaptures] end up eligible, since it's the sole implementation of the "one draw, N
         * crops" contract - see [ComposeHostCaptureRasterizer]'s own doc for why that's a
         * correctness requirement here, not just a performance optimization.
         */
        private fun resolvePendingCaptures() {
            if (pendingCaptures.isEmpty()) return
            val eligible = pendingCaptures.filter { pending ->
                request.pixelCapturePlaceholderLabelFor(pending.bounds, pending.imageScope.imagePrivacy) == null &&
                    restrictedRegions.none { it.overlaps(pending.boundsInRoot) } &&
                    imageOverrideRegions.none { pending.wouldExpose(it) }
            }
            val crops = if (eligible.isEmpty()) {
                emptyMap()
            } else {
                val bitmaps = hostRasterizer.captureRegions(
                    hostView,
                    eligible.map { it.hostBoundsPx },
                    request.internalLogger
                )

                // zip pairs elements positionally and never throws; hostRasterizer.captureRegions
                // returns exactly one bitmap per requested region, in the same order, so the two
                // lists are always the same size.
                @Suppress("UnsafeThirdPartyFunctionCall")
                val paired = eligible.map { it.nodeIdentity }.zip(bitmaps)
                paired.toMap()
            }
            pendingCaptures.forEach { pending ->
                val wireframe = resolveOneCapture(pending, crops[pending.nodeIdentity])
                wireframes += wireframe
                nodes += CapturedLayer(
                    identity = pending.nodeIdentity,
                    kind = CapturedLayerKind.COMPOSE_NODE,
                    bounds = pending.bounds,
                    children = listOf(CapturedChild.Wireframe(wireframe.identity))
                )
            }
        }

        private fun resolveOneCapture(pending: PendingCapture, cropped: Bitmap?): CapturedWireframe {
            if (cropped != null) {
                val pixelIdentity = request.identityFactory.imageWireframe(pending.nodeIdentity)
                request.pendingPixelCaptureSink.register(
                    PendingPixelCapture(
                        wireframeIdentity = pixelIdentity,
                        ownerIdentity = pending.nodeIdentity,
                        bitmap = cropped
                    )
                )
                return CapturedWireframe.Pixel(
                    identity = pixelIdentity,
                    bounds = pending.bounds,
                    resource = PixelResource.Unresolved
                )
            }
            val placeholderLabel =
                request.pixelCapturePlaceholderLabelFor(pending.bounds, pending.imageScope.imagePrivacy)
                    ?: CAPTURE_UNAVAILABLE_LABEL
            return CapturedWireframe.PrivacyPlaceholder(
                identity = request.identityFactory.placeholderWireframe(pending.nodeIdentity),
                bounds = pending.bounds,
                label = placeholderLabel
            )
        }

        private fun registerLayer(
            identity: CapturedIdentity,
            bounds: CapturedBounds,
            children: List<CapturedChild>,
            modifiers: List<CapturedModifier> = emptyList()
        ): CapturedChild {
            val layer = CapturedLayer(
                identity = identity,
                kind = CapturedLayerKind.COMPOSE_NODE,
                bounds = bounds,
                children = children,
                modifiers = modifiers
            )
            nodes += layer
            return CapturedChild.Layer(identity)
        }

        private fun innerBoundsOf(node: SemanticsNode): CapturedBounds {
            val globalBounds = semanticsUtils.resolveInnerBounds(node, windowOffset)
            return CapturedBounds(globalBounds.x, globalBounds.y, globalBounds.width, globalBounds.height)
        }

        private fun resolveBackgroundWireframe(
            node: SemanticsNode,
            nodeIdentity: CapturedIdentity,
            bounds: CapturedBounds
        ): CapturedWireframe.Shape? {
            val rawColor = semanticsUtils.resolveBackgroundColor(node) ?: return null
            val cornerRadius = semanticsUtils.resolveBackgroundShape(node)?.let { shape ->
                semanticsUtils.resolveCornerRadius(
                    shape,
                    GlobalBounds(bounds.x, bounds.y, bounds.width, bounds.height),
                    node.layoutInfo.density
                )
            }
            return CapturedWireframe.Shape(
                identity = request.identityFactory.shapeWireframe(nodeIdentity),
                bounds = bounds,
                style = CapturedShapeStyle(
                    backgroundColor = convertColor(rawColor),
                    cornerRadius = cornerRadius?.toDouble()
                )
            )
        }

        /**
         * Only `graphicsLayer`'s fixed-value `alpha` is extracted, read via [InspectableValue] the
         * same way [com.datadog.android.sessionreplay.compose.internal.utils.BackgroundResolver]
         * already reads `graphicsLayer`'s `clip`/`shape` properties. Does not cover the animated
         * lambda overload (`Modifier.graphicsLayer { alpha = ... }`), which exposes no public
         * readable current value.
         */
        private fun resolveModifiers(node: SemanticsNode): List<CapturedModifier> {
            val modifiers = mutableListOf<CapturedModifier>()
            for (info in node.layoutInfo.getModifierInfo()) {
                val modifier = info.modifier
                if (modifier is InspectableValue && modifier.nameFallback == GRAPHICS_LAYER_NAME_FALLBACK) {
                    val alpha = modifier.inspectableElements
                        .firstOrNull { it.name == ALPHA_PROPERTY_NAME }
                        ?.value as? Float
                    if (alpha != null && alpha < 1f) {
                        modifiers += CapturedModifier.Opacity(alpha.toDouble())
                    }
                }
            }
            return modifiers
        }
    }

    private companion object {
        const val HIDDEN_LABEL = "Hidden"
        const val CAPTURE_UNAVAILABLE_LABEL = "Content"
        const val GRAPHICS_LAYER_NAME_FALLBACK = "graphicsLayer"
        const val ALPHA_PROPERTY_NAME = "alpha"
        const val COMPOSE_COLOR_SHIFT = 32
        const val MIN_CULLING_SIBLINGS = 32

        /** Defensive cap on pixel captures per Compose host per cycle - see [isPixelCaptureCandidate]. */
        const val MAX_PIXEL_CAPTURES_PER_HOST = 100
    }
}

/**
 * A node with a real drawing effect of its own (a `DrawModifierNode` - `drawBehind`/
 * `drawWithContent`/`Canvas`/shadow) can't be split into its children without losing that effect -
 * captured atomically instead, background and all descendants (including any text) baked into the
 * same image, which is why capture-candidate nodes never recurse into their own children (see the
 * call site in [GranularComposeDecomposer]'s `walkNode`). A childless leaf with no text and no
 * resolvable background (an `Image`/`Icon`, or any other composable this decomposer has no
 * structural mapping for) is also a candidate - `Modifier.paint()` (what `Image`/`Icon` use
 * internally) doesn't attach a `DrawModifierNode` and has no other public, reflection-free signal
 * this decomposer can check for, so a childless node with real bounds and nothing else resolved for
 * it is the fallback signal instead. This can occasionally capture a genuinely empty leaf (e.g. a
 * bare `Spacer`) as a small blank image; the existing hash-based resource dedup means every such
 * capture across a whole snapshot collapses to one cheap, already-cached resource rather than N
 * uploads.
 */
private fun isPixelCaptureCandidate(node: SemanticsNode): Boolean {
    val hasDrawingEffect = node.layoutInfo.getModifierInfo().any { it.modifier is DrawModifierNode }
    return hasDrawingEffect || node.children.isEmpty()
}

private fun SemanticsNode.isInput(): Boolean =
    config.contains(SemanticsActions.SetText) || config.contains(SemanticsProperties.EditableText)

private fun ImagePrivacy.isStricterThan(other: ImagePrivacy): Boolean = strictness() > other.strictness()

private fun ImagePrivacy.strictness(): Int = when (this) {
    ImagePrivacy.MASK_NONE -> 0
    ImagePrivacy.MASK_LARGE_ONLY -> 1
    ImagePrivacy.MASK_ALL -> 2
}

/**
 * [node]'s bounds in raw pixels relative to its Compose host's own origin - the same coordinate
 * space [ComposeHostCaptureRasterizer] draws the host into - for cropping, as opposed to the
 * screen-absolute dp bounds used for the wireframe itself. Null if the node's bounds can't be read
 * or are degenerate, in which case the node is left with no visual content of its own rather than
 * risk cropping a meaningless region.
 */
private fun hostRelativeBoundsPx(node: SemanticsNode): Rect? {
    val boundsInRoot = node.boundsInRoot
    if (boundsInRoot.width <= 0f || boundsInRoot.height <= 0f) return null
    return Rect(
        boundsInRoot.left.roundToInt(),
        boundsInRoot.top.roundToInt(),
        boundsInRoot.right.roundToInt(),
        boundsInRoot.bottom.roundToInt()
    )
}

/**
 * Isolates the actual host-`View.draw()`-then-crop mechanics so it can be substituted in tests -
 * mirrors `CapturedPixelFallbackMapper`'s own `ViewRasterizer` seam for the native path. [regions]
 * are in raw pixels relative to [hostView]'s own origin; the returned list has exactly one entry
 * per input region, in the same order, null where that specific crop failed.
 */
internal fun interface ComposeHostCaptureRasterizer {
    fun captureRegions(hostView: View, regions: List<Rect>, internalLogger: InternalLogger): List<Bitmap?>
}

internal class DefaultComposeHostCaptureRasterizer : ComposeHostCaptureRasterizer {

    override fun captureRegions(hostView: View, regions: List<Rect>, internalLogger: InternalLogger): List<Bitmap?> {
        val hostBitmap = rasterize(hostView, internalLogger) ?: return regions.map { null }
        return regions.map { cropSafely(hostBitmap, it, internalLogger) }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun rasterize(view: View, internalLogger: InternalLogger): Bitmap? {
        if (view.width <= 0 || view.height <= 0) return null
        return try {
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            @Suppress("UnsafeThirdPartyFunctionCall") // view.draw runs arbitrary custom draw code; caught below
            view.draw(Canvas(bitmap))
            bitmap
        } catch (e: Exception) {
            internalLogger.log(
                InternalLogger.Level.WARN,
                InternalLogger.Target.TELEMETRY,
                { "Failed to rasterize Compose host for pixel-fallback capture" },
                e
            )
            null
        }
    }

    private fun cropSafely(bitmap: Bitmap, boundsPx: Rect, internalLogger: InternalLogger): Bitmap? {
        val widthPx = bitmap.width.coerceAtLeast(0)
        val heightPx = bitmap.height.coerceAtLeast(0)

        @Suppress("UnsafeThirdPartyFunctionCall") // Each upper bound is non-negative.
        val clamped = Rect(
            boundsPx.left.coerceIn(0, widthPx),
            boundsPx.top.coerceIn(0, heightPx),
            boundsPx.right.coerceIn(0, widthPx),
            boundsPx.bottom.coerceIn(0, heightPx)
        )
        if (clamped.width() <= 0 || clamped.height() <= 0) return null
        return try {
            // out-of-bounds region throws IllegalArgumentException, caught below
            @Suppress("UnsafeThirdPartyFunctionCall")
            Bitmap.createBitmap(bitmap, clamped.left, clamped.top, clamped.width(), clamped.height())
        } catch (e: IllegalArgumentException) {
            internalLogger.log(
                InternalLogger.Level.WARN,
                InternalLogger.Target.TELEMETRY,
                { "Failed to crop Compose host capture region" },
                e,
                onlyOnce = true
            )
            null
        }
    }
}

private fun isFullyOutsideHostClip(bounds: CapturedBounds, clip: CapturedBounds): Boolean =
    bounds.width > 0 && bounds.height > 0 && clip.width > 0 && clip.height > 0 &&
        (
            isOutsideAxis(bounds.x, bounds.width, clip.x, clip.width) ||
                isOutsideAxis(bounds.y, bounds.height, clip.y, clip.height)
            )

private fun isOutsideAxis(start: Long, size: Long, clipStart: Long, clipSize: Long): Boolean {
    val distance = if (start >= clipStart) start - clipStart else clipStart - start
    // Overflow makes the proof uncertain; preserve that node rather than lose content.
    return distance >= 0 && distance >= if (start >= clipStart) clipSize else size
}
