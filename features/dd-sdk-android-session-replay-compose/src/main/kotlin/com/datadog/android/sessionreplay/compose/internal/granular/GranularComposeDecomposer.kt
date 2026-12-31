/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

@file:Suppress("INVISIBLE_REFERENCE")

package com.datadog.android.sessionreplay.compose.internal.granular

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.view.View
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.DrawModifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.layout.ModifierInfo
import androidx.compose.ui.node.MeasureAndLayoutDelegate
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.platform.InspectableValue
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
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
import com.datadog.android.sessionreplay.compose.internal.reflection.ComposeReflection
import com.datadog.android.sessionreplay.compose.internal.reflection.getDeclaredFieldSafe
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
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.ceil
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
 * [CapturedModifier.Opacity], and hands embedded interop `View`s back to native traversal.
 * Custom drawing and unresolved leaves can use a single host raster with bounded, disjoint crops.
 * Structural content remains available until pixel processing succeeds. Hosts containing protected
 * content are never rasterized: drawing can overflow semantics bounds, so rectangle intersection
 * alone cannot establish that a neighboring crop is safe.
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
        return disableOnLinkageError { DecomposeSession(composeRootOf(view), request).run() }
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
                    composeRootOf(view).resolveComposeWindowOffset(1f),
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

    @Suppress("UnsafeThirdPartyFunctionCall") // AbstractComposeView owns its single Compose child.
    private fun composeRootOf(view: View): View =
        if (view is AbstractComposeView) view.getChildAt(0) ?: view else view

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
        val imageScope: ImagePrivacyScope,
        val placeholderLabel: String?,
        val hasRetainedOpacity: Boolean,
        val needsFallback: Boolean,
        var fallbackChildren: List<CapturedChild> = emptyList(),
        var fallbackModifiers: List<CapturedModifier> = emptyList()
    ) {
        // The nearest override on this path remains authoritative. Other stricter scopes can paint
        // outside semantics bounds, so spatial separation cannot prove this host crop safe.
        fun wouldExpose(node: ImagePrivacyNode): Boolean =
            node.imagePrivacy.isStricterThan(imageScope.imagePrivacy) && node !in imageScope.path
    }

    /** A node's effective image policy, whose paint extent may be unknown. */
    private class ImagePrivacyNode(val imagePrivacy: ImagePrivacy)

    /** The image privacy in effect for a node, and the nodes on its path with a masking policy. */
    private class ImagePrivacyScope(
        val imagePrivacy: ImagePrivacy,
        val path: List<ImagePrivacyNode> = emptyList()
    ) {
        fun enter(node: ImagePrivacyNode) = ImagePrivacyScope(node.imagePrivacy, path + node)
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
        private var hasRetainedOpacity = false
        private val pendingCaptures = mutableListOf<PendingCapture>()

        // The host is drawn once and cropped, so a crop also holds whatever overlaps it: hidden, input and
        // interop nodes, which the walk masks or hands off, would be uploaded as drawn.
        private var hasProtectedContent = false
        private var fallbackOwner: CapturedIdentity? = null
        private val structuralRegions = mutableListOf<Pair<ComposeRect, CapturedIdentity?>>()
        private val imageNodes = mutableListOf<ImagePrivacyNode>()

        @Suppress("ReturnCount")
        fun run(): CompositionHostDecomposeResult? {
            val root = findRoot(hostView) ?: return null
            if (!root.hasAvailablePosition()) return null
            hasProtectedContent =
                semanticsUtils.isNodeHidden(root) || root.isInput() || root.config.isClearingSemantics
            touchPrivacy.captureNode(root)
            val textPrivacy = semanticsUtils.getTextAndInputPrivacyOverride(root) ?: request.textAndInputPrivacy
            val imageScope = resolveImageScope(root, ImagePrivacyScope(request.imagePrivacy))
            protectUnrepresentedPaint(root, imageScope.imagePrivacy)
            val rootChildren = mutableListOf<CapturedChild>()
            if (!walkChildren(root.children, rootChildren, textPrivacy, imageScope)) return null
            if (rootChildren.isEmpty() && !hasCulledLeaf) return null
            // Skip filtering expired work; the batch checks again before and after drawing.
            if (pendingCaptures.isNotEmpty() && !request.shouldContinue()) return null
            if (!resolvePendingCaptures()) return null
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

            if (node.isInput() || node.config.isClearingSemantics) hasProtectedContent = true
            if (semanticsUtils.isNodeHidden(node)) {
                hasProtectedContent = true
                if (!touchPrivacy.captureSubtree(node)) return null
                return captureHiddenNode(nodeIdentity, bounds)
            }

            val interopView = reflectionUtils.getInteropView(node)
            if (interopView != null) {
                hasProtectedContent = true
                if (!request.nativeViewHandoff(interopView, nodeIdentity, imageScope.imagePrivacy, textPrivacy)) {
                    return null
                }
                return CapturedChild.Layer(nodeIdentity)
            }

            protectUnrepresentedPaint(node, imageScope.imagePrivacy)
            if (isCulledLeaf(node, bounds, allowCulling, imageScope.imagePrivacy)) return null

            val children = mutableListOf<CapturedChild>()
            val queued = captureOwnContent(node, nodeIdentity, bounds, textPrivacy, imageScope, children)
            val modifiers = resolveModifiers(node)
            if (queued != null) {
                queued.fallbackModifiers = modifiers
                return captureFallback(node, queued, textPrivacy, imageScope)
            }
            protectUnclassifiedPaint(node, imageScope.imagePrivacy)
            if (!walkChildren(
                    node.children,
                    children,
                    textPrivacy,
                    imageScope,
                    retainOpacity = modifiers.isNotEmpty()
                )
            ) {
                return null
            }

            return registerLayer(nodeIdentity, bounds, children, modifiers = modifiers)
        }

        private fun protectUnclassifiedPaint(node: SemanticsNode, privacy: ImagePrivacy) {
            if (hasProtectedContent || privacy == ImagePrivacy.MASK_NONE) return
            if (!StructuralContent.hasOnlyStructuralModifiers(node.layoutInfo.getModifierInfo(), reflectionUtils) &&
                pixelPlaceholderLabel(node, privacy) != null
            ) {
                hasProtectedContent = true
            }
        }

        private fun protectUnrepresentedPaint(node: SemanticsNode, privacy: ImagePrivacy) {
            if (!hasProtectedContent && privacy != ImagePrivacy.MASK_NONE &&
                StructuralContent.hasUnrepresentedPaint(node, reflectionUtils, request.shouldContinue)
            ) {
                hasProtectedContent = true
            }
        }

        private fun isCulledLeaf(
            node: SemanticsNode,
            bounds: CapturedBounds,
            allowCulling: Boolean,
            imagePrivacy: ImagePrivacy
        ): Boolean {
            // Containers can have overflowing descendants. Privacy is checked even for culled leaves.
            if (allowCulling && hostClip != null && isFullyOutsideHostClip(bounds, hostClip)) {
                if (node.children.isEmpty()) {
                    if (pixelPlaceholderLabel(node, imagePrivacy) != null &&
                        !StructuralContent.isOnlyContent(node, reflectionUtils) &&
                        !StructuralContent.isPaintFree(node)
                    ) {
                        hasProtectedContent = true
                    }
                    hasCulledLeaf = true
                    return true
                }
            }
            return false
        }

        private fun captureFallback(
            node: SemanticsNode,
            pending: PendingCapture,
            textPrivacy: TextAndInputPrivacy,
            imageScope: ImagePrivacyScope
        ): CapturedChild? {
            if (pending.needsFallback) {
                // These children are alternatives, selected by pixel processing before wire mapping.
                val children = mutableListOf<CapturedChild>()
                val previousOwner = fallbackOwner
                val firstNode = nodes.size
                val firstWireframe = wireframes.size
                fallbackOwner = pending.nodeIdentity
                try {
                    captureOwnContent(node, pending.nodeIdentity, pending.bounds, textPrivacy, imageScope, children)
                    if (!walkChildren(node.children, children, textPrivacy, imageScope)) return null
                } finally {
                    fallbackOwner = previousOwner
                }
                if (wireframes.size == firstWireframe) {
                    while (nodes.size > firstNode) nodes.removeAt(nodes.lastIndex)
                    children.clear()
                }
                pending.fallbackChildren = children
            }
            return CapturedChild.Layer(pending.nodeIdentity)
        }

        private fun walkChildren(
            source: List<SemanticsNode>,
            destination: MutableList<CapturedChild>,
            textPrivacy: TextAndInputPrivacy,
            imageScope: ImagePrivacyScope,
            retainOpacity: Boolean = false
        ): Boolean {
            val allowCulling = hostClip != null && source.size >= MIN_CULLING_SIBLINGS
            val previousOpacity = hasRetainedOpacity
            hasRetainedOpacity = previousOpacity || retainOpacity
            try {
                for (child in source) {
                    if (!request.shouldContinue()) return false
                    walkNode(child, textPrivacy, imageScope, allowCulling)?.let { destination += it }
                }
                return request.shouldContinue()
            } finally {
                hasRetainedOpacity = previousOpacity
            }
        }

        // Inherited like the legacy Compose mappers do: the nearest override wins.
        private fun resolveImageScope(node: SemanticsNode, parent: ImagePrivacyScope): ImagePrivacyScope {
            val privacy = semanticsUtils.getImagePrivacyOverride(node) ?: parent.imagePrivacy
            if (privacy == ImagePrivacy.MASK_NONE) {
                return if (parent.imagePrivacy == privacy) parent else ImagePrivacyScope(privacy, parent.path)
            }
            val imageNode = ImagePrivacyNode(privacy)
            imageNodes += imageNode
            return parent.enter(imageNode)
        }

        /**
         * Tries atomic drawing first, then structural background/text, then unresolved leaves.
         * Returns a pending crop when queued; drawing nodes are also walked for structural fallback.
         */
        private fun captureOwnContent(
            node: SemanticsNode,
            nodeIdentity: CapturedIdentity,
            bounds: CapturedBounds,
            textPrivacy: TextAndInputPrivacy,
            imageScope: ImagePrivacyScope,
            children: MutableList<CapturedChild>
        ): PendingCapture? {
            if (node.isInput() || node.config.isClearingSemantics) hasProtectedContent = true
            val drawingEffect = fallbackOwner == null && hasDrawingEffect(node)
            val drawingQueued = if (drawingEffect) {
                tryQueuePixelCapture(
                    node,
                    nodeIdentity,
                    bounds,
                    null,
                    textPrivacy,
                    imageScope,
                    hasDrawingEffect = true
                )
            } else {
                null
            }
            if (drawingQueued != null) return drawingQueued
            val shapeWireframe = resolveBackgroundWireframe(node, nodeIdentity, bounds)
            val textLayoutInfo = semanticsUtils.resolveTextLayoutInfo(node, request.internalLogger)
            val leafQueued = if (textLayoutInfo == null && !drawingEffect && fallbackOwner == null) {
                tryQueuePixelCapture(
                    node,
                    nodeIdentity,
                    bounds,
                    shapeWireframe,
                    textPrivacy,
                    imageScope
                )
            } else {
                null
            }
            if (leafQueued == null) {
                shapeWireframe?.let { shape ->
                    wireframes += shape
                    children += CapturedChild.Wireframe(shape.identity)
                    structuralRegions += node.boundsInRoot to fallbackOwner
                }
                textLayoutInfo?.let { info ->
                    val textIdentity = request.identityFactory.textWireframe(nodeIdentity)
                    wireframes += textMapper.map(textIdentity, bounds, info, textPrivacy, node.isInput())
                    children += CapturedChild.Wireframe(textIdentity)
                    structuralRegions += node.boundsInRoot to fallbackOwner
                }
            }
            return leafQueued
        }

        private fun captureHiddenNode(identity: CapturedIdentity, bounds: CapturedBounds): CapturedChild {
            val placeholderIdentity = request.identityFactory.placeholderWireframe(identity)
            wireframes += CapturedWireframe.PrivacyPlaceholder(placeholderIdentity, bounds, label = HIDDEN_LABEL)
            return registerLayer(identity, bounds, listOf(CapturedChild.Wireframe(placeholderIdentity)))
        }

        /** Queues a crop while keeping structural children available as a fallback. */
        @Suppress("ReturnCount")
        private fun tryQueuePixelCapture(
            node: SemanticsNode,
            nodeIdentity: CapturedIdentity,
            bounds: CapturedBounds,
            shapeWireframe: CapturedWireframe.Shape?,
            textPrivacy: TextAndInputPrivacy,
            imageScope: ImagePrivacyScope,
            hasDrawingEffect: Boolean = false
        ): PendingCapture? {
            if (!hasDrawingEffect && node.children.isNotEmpty()) return null
            if (!hasDrawingEffect && shapeWireframe == null && StructuralContent.isPaintFree(node)) return null
            val isOnlyStructuralBackground = shapeWireframe != null &&
                StructuralContent.isOnlyContent(node, reflectionUtils)
            val placeholderLabel = pixelPlaceholderLabel(node, imageScope.imagePrivacy)
            if (placeholderLabel != null && !isOnlyStructuralBackground) {
                hasProtectedContent = true
            }
            if (isOnlyStructuralBackground || pendingCaptures.size >= MAX_PIXEL_CAPTURES_PER_HOST) return null
            if (hasRestrictedContent(node, imageScope.imagePrivacy, textPrivacy)) return null
            val hostBoundsPx = hostRelativeBoundsPx(node) ?: return null
            val pending = PendingCapture(
                nodeIdentity,
                bounds,
                hostBoundsPx,
                node.boundsInRoot,
                imageScope,
                placeholderLabel,
                hasRetainedOpacity,
                needsFallback = hasDrawingEffect || shapeWireframe != null
            )
            pendingCaptures += pending
            return pending
        }

        // Atomic crops cannot omit overflowing descendants or reconstruct differing privacy/native handoffs.
        private fun hasRestrictedContent(
            node: SemanticsNode,
            imagePrivacy: ImagePrivacy,
            textPrivacy: TextAndInputPrivacy
        ): Boolean {
            if (node.isRestricted(textPrivacy)) return true
            val bounds = node.boundsInRoot
            val pending = mutableListOf<Pair<SemanticsNode, TextAndInputPrivacy>>()
            node.children.forEach { child -> pending += child to textPrivacy }
            var isRestricted = false
            while (!isRestricted && pending.isNotEmpty()) {
                val (current, parentTextPrivacy) = pending.removeAt(pending.lastIndex)
                val currentTextPrivacy = semanticsUtils.getTextAndInputPrivacyOverride(current) ?: parentTextPrivacy
                // An unfinished check counts as restricted; the walk then stops at its own deadline check.
                isRestricted = isRestrictedDescendant(current, bounds, imagePrivacy, currentTextPrivacy)
                current.children.forEach { child -> pending += child to currentTextPrivacy }
            }
            return isRestricted
        }

        private fun isRestrictedDescendant(
            current: SemanticsNode,
            parentBounds: ComposeRect,
            imagePrivacy: ImagePrivacy,
            textPrivacy: TextAndInputPrivacy
        ): Boolean = !request.shouldContinue() ||
            current.isRestricted(textPrivacy) ||
            current.hasImageOverrideOtherThan(imagePrivacy) ||
            current.boundsInRoot.extendsBeyond(parentBounds) ||
            (
                imagePrivacy == ImagePrivacy.MASK_LARGE_ONLY &&
                    pixelPlaceholderLabel(current, imagePrivacy) != null
                )

        private fun SemanticsNode.hasMaskedText(textPrivacy: TextAndInputPrivacy): Boolean =
            textPrivacy == TextAndInputPrivacy.MASK_ALL &&
                (
                    config.contains(SemanticsProperties.Text) ||
                        config.contains(SemanticsProperties.EditableText) ||
                        config.contains(SemanticsActions.GetTextLayoutResult)
                    )

        private fun ComposeRect.extendsBeyond(parent: ComposeRect): Boolean {
            val outsideX = left < parent.left || right > parent.right
            val outsideY = top < parent.top || bottom > parent.bottom
            return !isEmpty && (outsideX || outsideY)
        }

        private fun SemanticsNode.isRestricted(textPrivacy: TextAndInputPrivacy): Boolean =
            isInput() || config.isClearingSemantics || hasMaskedText(textPrivacy) ||
                semanticsUtils.isNodeHidden(this) || reflectionUtils.getInteropView(this) != null

        private fun SemanticsNode.hasImageOverrideOtherThan(imagePrivacy: ImagePrivacy): Boolean {
            val override = semanticsUtils.getImagePrivacyOverride(this)
            return override != null && override != imagePrivacy
        }

        @Suppress("UnsafeThirdPartyFunctionCall") // Owned lists; predicates compare rectangles and identities.
        private fun eligibleCaptures(): List<PendingCapture> = pendingCaptures.filter { pending ->
            // A host crop already contains ancestor opacity; applying the retained layer again is incorrect.
            !hasProtectedContent && pending.placeholderLabel == null && !pending.hasRetainedOpacity &&
                imageNodes.none { pending.wouldExpose(it) } &&
                pendingCaptures.all { it === pending || !it.boundsInRoot.overlaps(pending.boundsInRoot) } &&
                structuralRegions.all { (bounds, owner) ->
                    owner == pending.nodeIdentity || !bounds.overlaps(pending.boundsInRoot)
                }
        }

        /**
         * Privacy is checked *before* asking [hostRasterizer] to draw anything, same as the native
         * pixel-fallback path - an ineligible region is never even included in the batched draw
         * request. [hostRasterizer] still draws [hostView] at most once regardless of how many
         * [pendingCaptures] end up eligible, since it's the sole implementation of the "one draw, N
         * crops" contract - see [ComposeHostCaptureRasterizer]'s own doc for why that's a
         * correctness requirement here, not just a performance optimization. Overlapping pixels or
         * structural content must not be composited twice, so those crops use their fallback instead.
         */
        @Suppress("ReturnCount") // Empty or expired batches do not produce partial captures.
        private fun resolvePendingCaptures(): Boolean {
            if (pendingCaptures.isEmpty()) return true
            val eligible = eligibleCaptures()
            if (!request.shouldContinue()) return false
            val crops = if (eligible.isEmpty()) {
                emptyMap()
            } else {
                val bitmaps = hostRasterizer.captureRegions(
                    hostView,
                    eligible.map { it.hostBoundsPx },
                    request.internalLogger,
                    request.shouldContinue
                )

                // zip pairs elements positionally and never throws; hostRasterizer.captureRegions
                // returns exactly one bitmap per requested region, in the same order, so the two
                // lists are always the same size.
                @Suppress("UnsafeThirdPartyFunctionCall")
                val paired = eligible.map { it.nodeIdentity }.zip(bitmaps)
                paired.toMap()
            }
            if (!request.shouldContinue()) return false
            pendingCaptures.forEach { pending ->
                val cropped = crops[pending.nodeIdentity]
                val children = if (cropped == null && pending.fallbackChildren.isNotEmpty()) {
                    pending.fallbackChildren
                } else {
                    val wireframe = resolveOneCapture(pending, cropped)
                    wireframes += wireframe
                    listOf(CapturedChild.Wireframe(wireframe.identity)) + pending.fallbackChildren
                }
                registerLayer(
                    pending.nodeIdentity,
                    pending.bounds,
                    children,
                    if (pending.fallbackChildren.isEmpty()) emptyList() else pending.fallbackModifiers
                )
            }
            return true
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
                    bounds = CapturedBounds(
                        x =
                            windowOffset.xDp +
                                (pending.hostBoundsPx.left.coerceAtLeast(0) / request.screenDensity).toLong(),
                        y =
                            windowOffset.yDp +
                                (pending.hostBoundsPx.top.coerceAtLeast(0) / request.screenDensity).toLong(),
                        width = (cropped.width / request.screenDensity).toLong(),
                        height = (cropped.height / request.screenDensity).toLong()
                    ),
                    resource = PixelResource.Unresolved
                )
            }
            return CapturedWireframe.PrivacyPlaceholder(
                identity = request.identityFactory.placeholderWireframe(pending.nodeIdentity),
                bounds = pending.bounds,
                label = pending.placeholderLabel ?: CAPTURE_UNAVAILABLE_LABEL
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

        private fun pixelPlaceholderLabel(node: SemanticsNode, privacy: ImagePrivacy): String? {
            val measured = innerBoundsOf(node)
            if (privacy != ImagePrivacy.MASK_LARGE_ONLY) {
                return request.pixelCapturePlaceholderLabelFor(measured, privacy)
            }
            val coordinates = node.layoutInfo.coordinates
            var root = coordinates
            while (root.parentLayoutCoordinates != null) {
                root = root.parentLayoutCoordinates ?: break
            }
            // Layout can detach during a capture; the host boundary contains this failure and drops it.
            @Suppress("UnsafeThirdPartyFunctionCall")
            val transformed = root.localBoundingBoxOf(coordinates, clipBounds = false)
            val crop = hostRelativeBoundsPx(node)
            val displayedBounds = measured.copy(
                width = measured.width
                    .coerceAtLeast(ceil(transformed.width.toDouble() / request.screenDensity).toLong())
                    .coerceAtLeast(ceil((crop?.width() ?: 0).toDouble() / request.screenDensity).toLong()),
                height = measured.height
                    .coerceAtLeast(ceil(transformed.height.toDouble() / request.screenDensity).toLong())
                    .coerceAtLeast(ceil((crop?.height() ?: 0).toDouble() / request.screenDensity).toLong())
            )
            return request.pixelCapturePlaceholderLabelFor(displayedBounds, privacy)
                ?: semanticsUtils.resolveSourceImageSizePx(node)?.let { (sourceWidthPx, sourceHeightPx) ->
                    val sourceDensity = sourceImageDensity(node)
                    request.pixelCapturePlaceholderLabelFor(
                        measured.copy(
                            width = (sourceWidthPx / sourceDensity).toLong(),
                            height = (sourceHeightPx / sourceDensity).toLong()
                        ),
                        privacy
                    )
                }
        }

        private fun sourceImageDensity(node: SemanticsNode): Float {
            val nodeDensity = node.layoutInfo.density.density
            return if (nodeDensity.isFinite() && nodeDensity > 0f) nodeDensity else request.screenDensity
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

        /** Defensive cap on pending pixel captures per Compose host per cycle. */
        const val MAX_PIXEL_CAPTURES_PER_HOST = 100
    }
}

/** Proves which layout content cannot hide image paint outside the semantics tree. */
private object StructuralContent {
    @Suppress("UnsafeThirdPartyFunctionCall") // Owned method array; non-null Class arguments; optional lookup below.
    private val layoutChildren = try {
        ComposeReflection.LayoutNodeClass?.declaredMethods?.singleOrNull {
            (it.name == "getChildren" || it.name.startsWith("getChildren\$")) &&
                it.parameterTypes.isEmpty() && List::class.java.isAssignableFrom(it.returnType)
        }
    } catch (_: SecurityException) {
        null
    } catch (_: LinkageError) {
        null
    }

    @Suppress("UnsafeThirdPartyFunctionCall") // Zero padding/size and the default valid fill fraction cannot fail.
    private val layoutModifierClasses = setOf(
        Modifier.size(0.dp).javaClass,
        Modifier.padding(0.dp).javaClass,
        Modifier.fillMaxSize().javaClass,
        Modifier.defaultMinSize(0.dp).javaClass,
        Modifier.wrapContentSize().javaClass,
        Modifier.semantics {}.javaClass,
        Modifier.clearAndSetSemantics {}.javaClass,
        Modifier.testTag("").javaClass
    )

    fun isPaintFree(node: SemanticsNode): Boolean {
        if (readLayoutChildren(node.layoutInfo)?.isEmpty() != true) return false
        val modifiers = node.layoutInfo.getModifierInfo()
        return modifiers.isNotEmpty() && modifiers.all { it.modifier.javaClass in layoutModifierClasses }
    }

    fun isOnlyContent(node: SemanticsNode, reflectionUtils: ReflectionUtils): Boolean {
        if (readLayoutChildren(node.layoutInfo)?.isEmpty() != true) return false
        val modifiers = node.layoutInfo.getModifierInfo()
        @Suppress("UnsafeThirdPartyFunctionCall") // Owned modifier list; predicates only inspect known elements.
        return modifiers.any { reflectionUtils.isBackgroundElement(it.modifier) } &&
            hasOnlyStructuralModifiers(modifiers, reflectionUtils)
    }

    fun hasOnlyStructuralModifiers(modifiers: List<ModifierInfo>, reflectionUtils: ReflectionUtils): Boolean =
        modifiers.all {
            val modifier = it.modifier
            modifier.javaClass in layoutModifierClasses ||
                (
                    reflectionUtils.isBackgroundElement(modifier) && reflectionUtils.getBrush(modifier) == null &&
                        reflectionUtils.getShape(modifier).let { shape ->
                            shape === RectangleShape || shape is RoundedCornerShape
                        } && reflectionUtils.getColor(modifier)?.let { color ->
                            color != SemanticsUtils.COLOR_UNSPECIFIED
                        } ==
                        true
                    )
        }

    @Suppress("ReturnCount")
    fun hasUnrepresentedPaint(
        node: SemanticsNode,
        reflectionUtils: ReflectionUtils,
        shouldContinue: () -> Boolean
    ): Boolean {
        val children = readLayoutChildren(node.layoutInfo) ?: return true
        if (children.isEmpty()) return false
        val represented = mutableSetOf<LayoutInfo>()
        for (child in node.children) {
            if (!shouldContinue()) return true
            represented += child.layoutInfo
        }
        val pending = children.toMutableList()
        while (pending.isNotEmpty()) {
            if (!shouldContinue()) return true
            val layout = pending.removeAt(pending.lastIndex) as? LayoutInfo ?: return true
            if (layout !in represented) {
                if (!hasOnlyStructuralModifiers(layout.getModifierInfo(), reflectionUtils)) return true
                pending.addAll(readLayoutChildren(layout) ?: return true)
            }
        }
        return false
    }

    @Suppress("ReturnCount")
    private fun readLayoutChildren(layout: LayoutInfo): List<*>? {
        val getter = layoutChildren ?: return null
        if (!getter.declaringClass.isInstance(layout)) return null
        @Suppress("UnsafeThirdPartyFunctionCall") // Compatible public getter, no arguments; reflection failures caught.
        return try {
            getter.invoke(layout) as? List<*>
        } catch (_: IllegalAccessException) {
            null
        } catch (@Suppress("SwallowedException") error: InvocationTargetException) {
            val cause = error.cause

            @Suppress("DEPRECATION", "Deprecation") // Android still permits ThreadDeath.
            val fatal = cause as? VirtualMachineError ?: cause as? ThreadDeath
            if (fatal != null) {
                @Suppress("ThrowingInternalException") // Reflection must not hide a fatal VM failure.
                throw fatal
            }
            null
        }
    }
}

/**
 * A node with a recognized drawing effect of its own (`drawBehind`/`drawWithContent`/
 * `drawWithCache`) can't be split into its children without losing that effect -
 * captured atomically instead, with background and contained descendants baked into one image.
 * The walk also retains structural alternatives until pixel processing selects the resolved image
 * or that fallback. A childless leaf with no text and no
 * resolvable background (an `Image`/`Icon`, or any other composable this decomposer has no
 * structural mapping for) is also a candidate - `Modifier.paint()` (what `Image`/`Icon` use
 * internally) doesn't attach a `DrawModifierNode` and has no other public, reflection-free signal
 * this decomposer can check for, so a childless node with real bounds and nothing else resolved for
 * it is the fallback signal instead. Leaves that are provably paint-free (non-empty layout/semantics
 * modifiers only and no layout children, such as a tagged `Spacer`) are skipped before pixel capture
 * or placeholder generation; unknown modifiers stay eligible so custom paint is not missed.
 */
private fun hasDrawingEffect(node: SemanticsNode): Boolean =
    node.layoutInfo.getModifierInfo().any {
        val modifier = it.modifier
        modifier is DrawModifier ||
            (modifier is InspectableValue && modifier.nameFallback in DRAWING_MODIFIER_NAMES)
    }

private val DRAWING_MODIFIER_NAMES = setOf("drawBehind", "drawWithContent", "drawWithCache")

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
    fun captureRegions(
        hostView: View,
        regions: List<Rect>,
        internalLogger: InternalLogger,
        shouldContinue: () -> Boolean
    ): List<Bitmap?>
}

/** The layout proof covers Compose content, not the owner's native background, foreground or overlay. */
private object ComposeHostContent {
    @Suppress("UnsafeThirdPartyFunctionCall") // Optional AndroidX method; lookup/access failures are caught.
    val draw = try {
        ComposeReflection.AndroidComposeViewClass?.getDeclaredMethod("dispatchDraw", Canvas::class.java)?.apply {
            isAccessible = true
        }
    } catch (_: NoSuchMethodException) {
        null
    } catch (_: SecurityException) {
        null
    } catch (_: LinkageError) {
        null
    }

    private val layoutDelegate = try {
        ComposeReflection.AndroidComposeViewClass?.getDeclaredFieldSafe("measureAndLayoutDelegate", isCritical = false)
    } catch (_: LinkageError) {
        null
    }

    @Suppress("INVISIBLE_MEMBER")
    fun isLayoutSettled(view: View): Boolean = try {
        @Suppress("UnsafeThirdPartyFunctionCall") // Compatible owner field; rasterize contains reflection failures.
        val delegate = layoutDelegate?.get(view) as? MeasureAndLayoutDelegate
        delegate != null && !delegate.hasPendingMeasureOrLayout && !delegate.hasPendingOnPositionedCallbacks
    } catch (_: LinkageError) {
        false
    }
}

internal class DefaultComposeHostCaptureRasterizer : ComposeHostCaptureRasterizer {

    override fun captureRegions(
        hostView: View,
        regions: List<Rect>,
        internalLogger: InternalLogger,
        shouldContinue: () -> Boolean
    ): List<Bitmap?> {
        val hostBitmap = if (shouldContinue()) rasterize(hostView, internalLogger, shouldContinue) else null
        if (hostBitmap == null) return regions.map { null }
        var remainingPixels = MAX_RASTER_PIXELS
        return regions.map { region ->
            if (shouldContinue()) {
                cropSafely(hostBitmap, region, remainingPixels, internalLogger)?.also {
                    remainingPixels -= it.width.toLong() * it.height
                }
            } else {
                null
            }
        }
    }

    @Suppress("TooGenericExceptionCaught", "ReturnCount")
    private fun rasterize(view: View, internalLogger: InternalLogger, shouldContinue: () -> Boolean): Bitmap? {
        if (view.width <= 0 || view.height <= 0 || view.width.toLong() * view.height > MAX_RASTER_PIXELS) return null
        val draw = ComposeHostContent.draw
        if (draw == null || !draw.declaringClass.isInstance(view) || !shouldContinue()) return null
        var bitmap: Bitmap? = null
        return try {
            if (!view.isAttachedToWindow || !ComposeHostContent.isLayoutSettled(view) || !shouldContinue()) return null
            bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            if (shouldContinue()) {
                try {
                    @Suppress("UnsafeThirdPartyFunctionCall") // Only Compose content; draw failures are handled below.
                    draw.invoke(view, Canvas(bitmap))
                } catch (error: InvocationTargetException) {
                    val cause = error.cause
                    @Suppress("ThrowingInternalException") // Preserve drawing failures, including fatal Errors.
                    throw when (cause) {
                        null, is AssertionError, is LinkageError -> error
                        else -> cause
                    }
                }
                bitmap
            } else {
                bitmap.recycle()
                null
            }
        } catch (e: Exception) {
            bitmap?.recycle()
            internalLogger.log(
                InternalLogger.Level.WARN,
                InternalLogger.Target.TELEMETRY,
                { "Failed to rasterize Compose host for pixel-fallback capture" },
                e,
                onlyOnce = true
            )
            null
        }
    }

    private fun cropSafely(
        bitmap: Bitmap,
        boundsPx: Rect,
        remainingPixels: Long,
        internalLogger: InternalLogger
    ): Bitmap? {
        val widthPx = bitmap.width.coerceAtLeast(0)
        val heightPx = bitmap.height.coerceAtLeast(0)

        @Suppress("UnsafeThirdPartyFunctionCall") // Each upper bound is non-negative.
        val clamped = Rect(
            boundsPx.left.coerceIn(0, widthPx),
            boundsPx.top.coerceIn(0, heightPx),
            boundsPx.right.coerceIn(0, widthPx),
            boundsPx.bottom.coerceIn(0, heightPx)
        )
        if (clamped.width() <= 0 || clamped.height() <= 0 ||
            clamped.width().toLong() * clamped.height() > remainingPixels
        ) {
            return null
        }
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

    private companion object {
        // Match the native pixel path's 10 MiB backing-raster limit without expanding its shared API.
        const val MAX_RASTER_PIXELS = 10L * 1024 * 1024 / 4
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
