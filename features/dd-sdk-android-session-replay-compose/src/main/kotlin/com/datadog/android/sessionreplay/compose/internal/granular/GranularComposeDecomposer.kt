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
import androidx.compose.ui.draw.DrawModifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asAndroidColorFilter
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.layout.ModifierInfo
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.platform.InspectableValue
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.GenericFontFamily
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.sessionreplay.composition.CapturedBounds
import com.datadog.android.internal.sessionreplay.composition.CapturedChild
import com.datadog.android.internal.sessionreplay.composition.CapturedClip
import com.datadog.android.internal.sessionreplay.composition.CapturedIdentity
import com.datadog.android.internal.sessionreplay.composition.CapturedLayer
import com.datadog.android.internal.sessionreplay.composition.CapturedLayerKind
import com.datadog.android.internal.sessionreplay.composition.CapturedModifier
import com.datadog.android.internal.sessionreplay.composition.CapturedShapeBorder
import com.datadog.android.internal.sessionreplay.composition.CapturedShapeStyle
import com.datadog.android.internal.sessionreplay.composition.CapturedWireframe
import com.datadog.android.internal.sessionreplay.composition.PixelResource
import com.datadog.android.internal.system.BuildSdkVersionProvider
import com.datadog.android.sessionreplay.ImagePrivacy
import com.datadog.android.sessionreplay.TextAndInputPrivacy
import com.datadog.android.sessionreplay.TouchPrivacy
import com.datadog.android.sessionreplay.compose.internal.data.BitmapInfo
import com.datadog.android.sessionreplay.compose.internal.mappers.semantics.ImageSemanticsNodeMapper
import com.datadog.android.sessionreplay.compose.internal.mappers.semantics.TextLayoutInfo
import com.datadog.android.sessionreplay.compose.internal.utils.ComposeTextCaptureCache
import com.datadog.android.sessionreplay.compose.internal.utils.ComposeWindowOffset
import com.datadog.android.sessionreplay.compose.internal.utils.ReflectionUtils
import com.datadog.android.sessionreplay.compose.internal.utils.SemanticsUtils
import com.datadog.android.sessionreplay.compose.internal.utils.editableTextCoordinates
import com.datadog.android.sessionreplay.compose.internal.utils.resolveComposeWindowOffset
import com.datadog.android.sessionreplay.internal.composition.CompositionHostDecomposeRequest
import com.datadog.android.sessionreplay.internal.composition.CompositionHostDecomposeResult
import com.datadog.android.sessionreplay.internal.composition.CompositionHostDecomposer
import com.datadog.android.sessionreplay.internal.composition.PendingPixelCapture
import com.datadog.android.sessionreplay.internal.composition.PixelCaptureKind
import com.datadog.android.sessionreplay.utils.ColorStringFormatter
import com.datadog.android.sessionreplay.utils.DefaultColorStringFormatter
import com.datadog.android.sessionreplay.utils.GlobalBounds
import com.datadog.android.sessionreplay.utils.OPAQUE_ALPHA_VALUE
import java.lang.ref.WeakReference
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import android.graphics.Color as AndroidColor
import android.graphics.ColorMatrix as AndroidColorMatrix
import android.graphics.ColorMatrixColorFilter as AndroidColorMatrixColorFilter
import androidx.compose.ui.geometry.Rect as ComposeRect

/**
 * Walks a Compose host's unmerged semantics boundaries together with layout-only drawing nodes
 * in paint order. Optional runtime reflection recovers those visual nodes and already-applied
 * placement clips; unsupported runtimes retain the semantics traversal. Real semantics
 * boundaries remain authoritative for privacy, text, source images and native interop.
 *
 * Preserves text content and resolvable background/shape styling, extracts `graphicsLayer` alpha as
 * [CapturedModifier.Opacity], and hands embedded interop `View`s back to native traversal. A node
 * with a recognized custom drawing modifier and no resolved text/background, or a childless leaf
 * with nothing else resolved for it, is pixel-captured (see [NodeInspection.isPixelCaptureCandidate] and
 * [resolvePendingCaptures]): redrawn via [View.draw] into a bitmap-backed software canvas, exactly
 * like the native View pixel-fallback path, rather than reconstructed property-by-property via
 * reflection into Compose's internal drawing/painter state. Whatever a pixel capture bakes in -
 * gradients, alpha compositing, shadows, custom paint - is therefore already correct in the image
 * with no separate extraction needed. Raster capture is allowed only after checking inherited
 * privacy and restricted descendants; mixed pixels still require downstream text masking.
 * Supported source images use their existing image-privacy rules and need no text detection.
 *
 * In sibling groups with at least 32 nodes, leaves outside the caller's copied host bounds are
 * omitted before style extraction. The native snapshot builder always clips composition output
 * to those bounds, so these leaves would contribute no replay pixels. Parents, privacy placeholders,
 * and native interop retain their existing paths; every capture resolves current geometry.
 */
internal class GranularComposeDecomposer(
    private val semanticsUtils: SemanticsUtils = SemanticsUtils(textCaptureCache = ComposeTextCaptureCache()),
    private val reflectionUtils: ReflectionUtils = ReflectionUtils(),
    private val colorStringFormatter: ColorStringFormatter = DefaultColorStringFormatter,
    private val isIncompatible: AtomicBoolean = AtomicBoolean(false),
    private val hostRasterizer: ComposeHostCaptureRasterizer = DefaultComposeHostCaptureRasterizer(),
    private val textRasterizer: ComposeTextRasterizer = DefaultComposeTextRasterizer(semanticsUtils),
    private val sourceImageClipper: ComposeSourceImageClipper = DefaultComposeSourceImageClipper(),
    private val drawingResolver: ComposeDrawingResolver = DefaultComposeDrawingResolver(),
    private val editableCoordinatesResolver: (List<ModifierInfo>, InternalLogger) -> LayoutCoordinates? =
        { modifiers, logger -> editableTextCoordinates(modifiers, logger) },
    private val visualChildrenResolver: ComposeVisualChildrenResolver = ComposeVisualChildrenResolver(),
    private val placementClipResolver: ComposePlacementClipResolver = ComposePlacementClipResolver(),
    private val buildSdkVersionProvider: BuildSdkVersionProvider = BuildSdkVersionProvider.DEFAULT
) : CompositionHostDecomposer {
    private val imageMapper = ImageSemanticsNodeMapper(colorStringFormatter, semanticsUtils)
    private val clipPaths = ComposeClipPathCache()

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
        if (view !is AbstractComposeView && view !is RootForTest) return emptyMap()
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

    // Native view groups are never searched for a nested Compose root; the traversal reaches it itself.
    private fun findRoot(view: View): SemanticsNode? =
        if (view is RootForTest || view is AbstractComposeView) semanticsUtils.findRootSemanticsNode(view) else null

    // Semantics bounds are relative to the Compose root view, which a host can lay out with an offset.
    private fun composeRootOf(view: View): View =
        if (view is AbstractComposeView) semanticsUtils.findComposeRootView(view) ?: view else view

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
        val privacy: NodePrivacy
    )

    private class RestrictionScan(val node: SemanticsNode, val inherited: NodePrivacy, val expanded: Boolean)

    /**
     * A node's effective policies, plus the nearest resolved background as a text color fallback.
     * [masksInputState] and [inEditable] are inherited, so text drawn inside an input (such as a
     * decorated TextField's inner layout) keeps the input's masking and is never rasterized.
     */
    private data class NodePrivacy(
        val image: ImagePrivacy,
        val text: TextAndInputPrivacy,
        val contentColor: String? = null,
        val masksInputState: Boolean = false,
        val inEditable: Boolean = false
    )

    /** A decorated editable's text, deferred until its inner text layout node is reached. */
    private class EditableContent(val source: SemanticsNode, val layout: TextLayoutInfo)

    private fun privacyOf(node: SemanticsNode, parent: NodePrivacy): NodePrivacy {
        val text = semanticsUtils.getTextAndInputPrivacyOverride(node) ?: parent.text
        val masksInputState = semanticsUtils.isPassword(node) ||
            (semanticsUtils.hasInputState(node) && text != TextAndInputPrivacy.MASK_SENSITIVE_INPUTS)
        return NodePrivacy(
            semanticsUtils.getImagePrivacyOverride(node) ?: parent.image,
            text,
            parent.contentColor,
            parent.masksInputState || masksInputState,
            parent.inEditable || semanticsUtils.isEditable(node)
        )
    }

    private fun imageClip(
        bounds: GlobalBounds,
        visible: GlobalBounds,
        viewport: GlobalBounds = bounds
    ): CapturedClip? {
        val top = (maxOf(visible.y, viewport.y) - bounds.y).coerceIn(0L, bounds.height)
        val bottom = (bounds.y + bounds.height - minOf(visible.y + visible.height, viewport.y + viewport.height))
            .coerceIn(0L, bounds.height)
        val left = (maxOf(visible.x, viewport.x) - bounds.x).coerceIn(0L, bounds.width)
        val right = (bounds.x + bounds.width - minOf(visible.x + visible.width, viewport.x + viewport.width))
            .coerceIn(0L, bounds.width)
        if (maxOf(top, bottom) == 0L && maxOf(left, right) == 0L) return null
        return CapturedClip(
            top.takeIf { it > 0 },
            bottom.takeIf { it > 0 },
            left.takeIf { it > 0 },
            right.takeIf { it > 0 }
        )
    }

    /** Copies only the graphics properties the capture understands, without an intermediate map. */
    private class GraphicsLayerProperties(modifier: InspectableValue) {
        var clip = false
        var shape: Shape? = null
        var colorFilter: ColorFilter? = null
        var shadowElevation: Float? = null
        var spotShadowColor: Color? = null
        var renderEffect: RenderEffect? = null
        var alpha: Float? = null

        init {
            for (property in modifier.inspectableElements) {
                when (property.name) {
                    CLIP_PROPERTY_NAME -> clip = property.value as? Boolean == true
                    SHAPE_PROPERTY_NAME -> shape = property.value as? Shape
                    COLOR_FILTER_PROPERTY_NAME -> colorFilter = property.value as? ColorFilter
                    SHADOW_ELEVATION_PROPERTY_NAME -> shadowElevation = property.value as? Float
                    SPOT_SHADOW_COLOR_PROPERTY_NAME -> spotShadowColor = property.value as? Color
                    RENDER_EFFECT_PROPERTY_NAME -> renderEffect = property.value as? RenderEffect
                    ALPHA_PROPERTY_NAME -> alpha = property.value as? Float
                }
            }
        }
    }

    /** Preserve an equivalent rounded rectangle for players rendering the flat wireframe list. */
    // Skip unrelated or non-equivalent clips in the owned modifier list.
    @Suppress("LoopWithTooManyJumpStatements", "UnsafeThirdPartyFunctionCall")
    private fun resolveSimpleClipRadius(
        node: SemanticsNode,
        bounds: CapturedBounds,
        modifiers: List<ModifierInfo>,
        windowOffset: ComposeWindowOffset,
        image: Boolean = false
    ): Float? {
        val background = drawingModifierIndex(modifiers, image)
        var radius: Float? = null
        for (index in 0 until background) {
            val info = modifiers[index]
            val modifier = info.modifier
            if (modifier !is InspectableValue || modifier.nameFallback != GRAPHICS_LAYER_NAME_FALLBACK) continue
            val properties = GraphicsLayerProperties(modifier)
            val shape = properties.shape ?: continue
            if (!properties.clip) continue
            val clipBounds = semanticsUtils.resolveModifierBounds(node, info, windowOffset) ?: continue
            // A differently positioned or sized clip requires the composition tree.
            if (clipBounds != GlobalBounds(bounds.x, bounds.y, bounds.width, bounds.height)) continue
            val resolved = semanticsUtils.resolveCornerRadius(shape, clipBounds, node.layoutInfo.density)
            radius = maxOf(radius ?: 0f, resolved.coerceAtMost(minOf(bounds.width, bounds.height) / 2f))
        }
        return radius
    }

    @Suppress("UnsafeThirdPartyFunctionCall") // Scan an owned modifier list for its drawing element.
    private fun drawingModifierIndex(modifiers: List<ModifierInfo>, image: Boolean): Int = modifiers.indexOfLast {
        if (image) {
            reflectionUtils.isImagePainterModifier(
                it.modifier
            )
        } else {
            reflectionUtils.isBackgroundElement(it.modifier)
        }
    }

    /** One [decompose] call's state - a fresh instance per call, so this class itself stays stateless. */
    @Suppress("TooManyFunctions", "LargeClass") // One capture session owns the phases and pixel-capture batching.
    private inner class DecomposeSession(
        private val hostView: View,
        private val request: CompositionHostDecomposeRequest
    ) {
        private val windowOffset = hostView.resolveComposeWindowOffset(request.screenDensity)
        private val hostClip = request.hostBounds
        private var semanticsByLayout: Map<LayoutInfo, SemanticsNode>? = null
        private val nodes = mutableListOf<CapturedLayer>()
        private val wireframes = mutableListOf<CapturedWireframe>()
        private val touchPrivacy = GranularComposeTouchPrivacy(semanticsUtils, windowOffset, request.shouldContinue)

        // Classified once per capture; each classification reads inspector properties or reflects.
        private val modifierRoles = IdentityHashMap<ModifierInfo, ModifierRole>()
        private val graphicsLayers = IdentityHashMap<InspectableValue, GraphicsLayerProperties>()
        private val restrictedSubtrees = IdentityHashMap<LayoutInfo, Boolean>()

        // These immutable values can be shared within this capture without retaining any UI nodes or text.
        private val resolvedColors = mutableMapOf<Long, String>()
        private val textMapper = GranularComposeTextMapper(request.screenDensity) { resolveColor(it) }
        private var hasCulledLeaf = false
        private val pendingCaptures = mutableListOf<PendingCapture>()
        private var textPixelCaptures = 0
        private val protectedRasterBounds = mutableListOf<CapturedBounds>()

        // Compose rebuilds these lists on each read; one capture reads each layout node's lists once.
        private val visualOnlyNodes = mutableSetOf<LayoutInfo>()
        private val visualLayerIdentities = mutableSetOf<CapturedIdentity>()
        private val modifierLists = IdentityHashMap<LayoutInfo, List<ModifierInfo>>()
        private val childLists = IdentityHashMap<LayoutInfo, List<SemanticsNode>>()
        private val editableLayouts = IdentityHashMap<LayoutCoordinates, EditableContent>()
        private var isolatedDrawing = false
        private val resolvedDrawings = IdentityHashMap<ModifierInfo, ResolvedComposeDrawing?>()
        private val maskedDrawingNodes = mutableSetOf<CapturedIdentity>()

        private fun resolveColor(rawColor: Long): String? {
            resolvedColors[rawColor]?.let { return it }
            return convertColor(rawColor)?.also { color ->
                if (resolvedColors.size < MAX_CACHED_COLORS) resolvedColors[rawColor] = color
            }
        }

        @Suppress("ReturnCount")
        fun run(): CompositionHostDecomposeResult? {
            val root = findRoot(hostView) ?: return null
            if (!root.hasAvailablePosition()) return null
            if (visualChildrenResolver.canIndex(root)) {
                semanticsByLayout = buildSemanticIndex(root, request.shouldContinue) ?: return null
            }
            touchPrivacy.captureNode(root)
            val privacy = privacyOf(root, NodePrivacy(request.imagePrivacy, request.textAndInputPrivacy)).copy(
                contentColor = semanticsUtils.resolveBackgroundColor(root)?.let { resolveColor(it) }
            )
            val rootChildren = mutableListOf<CapturedChild>()
            if (semanticsUtils.isNodeHidden(root)) {
                if (!touchPrivacy.captureSubtree(root)) return null
                val rootIdentity = request.identityFactory.composeNode(request.hostIdentity, root.id.toString())
                rootChildren += captureHiddenNode(rootIdentity, innerBoundsOf(root))
            } else if (!walkChildren(childrenOf(root), rootChildren, privacy)) {
                return null
            }
            if (rootChildren.isEmpty() && !hasCulledLeaf) return null
            // The batched draw itself is one potentially-expensive operation outside the per-node
            // checkpoint loop above, and (like any draw) can't be interrupted once started - so the
            // deadline is checked once more immediately before it, mirroring the native pixel-fallback
            // path's own "these checks must occur first because a started draw cannot be interrupted"
            // rule. Skipping it here degrades this generation the same way an aborted node walk
            // already does: no partial tree, the caller's own post-call re-check discards the window.
            if (pendingCaptures.isNotEmpty() && !request.shouldContinue()) return null
            if (!resolvePendingCaptures()) return null
            return CompositionHostDecomposeResult(
                rootChildren,
                nodes,
                orderedWireframes(rootChildren),
                touchPrivacy.areas
            )
        }

        /** Keep flat players in the same paint order as the composition tree, including isolated draws. */
        @Suppress("UnsafeThirdPartyFunctionCall") // Owned immutable identity maps and ordered children.
        private fun orderedWireframes(roots: List<CapturedChild>): List<CapturedWireframe> {
            if (!isolatedDrawing) return wireframes
            val layersById = nodes.associateBy { it.identity }
            val wiresById = wireframes.associateBy { it.identity }
            val ordered = linkedSetOf<CapturedIdentity>()
            fun visit(child: CapturedChild) {
                when (child) {
                    is CapturedChild.Wireframe -> ordered += child.identity
                    is CapturedChild.Layer -> layersById[child.identity]?.children?.forEach { visit(it) }
                }
            }
            roots.forEach { visit(it) }
            return ordered.mapNotNull { wiresById[it] } + wireframes.filter { it.identity !in ordered }
        }

        private fun rememberDrawingPrivacy(identity: CapturedIdentity, privacy: NodePrivacy) {
            if (privacy.masksInputState || request.hasOptionSelectorParent) maskedDrawingNodes += identity
        }

        private fun rememberVisualIdentity(node: SemanticsNode, identity: CapturedIdentity) {
            if (node.layoutInfo in visualOnlyNodes) visualLayerIdentities += identity
        }

        private fun inheritedPrivacyOf(node: SemanticsNode, inherited: NodePrivacy): NodePrivacy =
            if (node.layoutInfo in visualOnlyNodes) inherited else privacyOf(node, inherited)

        @Suppress("ReturnCount")
        private fun walkNode(
            node: SemanticsNode,
            inherited: NodePrivacy,
            allowCulling: Boolean
        ): CapturedChild? {
            if (!node.hasAvailablePosition()) return null
            // Synthetic layout wrappers have an empty configuration by construction. Their
            // inherited privacy is authoritative; real semantics boundaries still resolve overrides.
            val privacy = inheritedPrivacyOf(node, inherited)
            touchPrivacy.captureNode(node)
            val nodeIdentity = request.identityFactory.composeNode(request.hostIdentity, node.id.toString())
            rememberVisualIdentity(node, nodeIdentity)
            val bounds = innerBoundsOf(node)
            val hidden = semanticsUtils.isNodeHidden(node)
            val interopView = if (hidden) null else reflectionUtils.getInteropView(node)
            protectSemanticContent(node, privacy, bounds, hidden, interop = interopView != null)
            rememberDrawingPrivacy(nodeIdentity, privacy)

            if (hidden) {
                if (!touchPrivacy.captureSubtree(node)) return null
                return captureHiddenNode(nodeIdentity, bounds)
            }

            if (interopView != null) {
                if (!request.nativeViewHandoff(interopView, nodeIdentity, privacy.image, privacy.text)) return null
                return CapturedChild.Layer(nodeIdentity)
            }

            val resolvedChildren = if (allowCulling) childrenOutsideHostClip(node, bounds) else null
            if (resolvedChildren?.isEmpty() == true) return null

            // ModifierInfo and children getters rebuild Compose-owned lists; read each once in this UI turn.
            val inspection = NodeInspection(node, resolvedChildren, { childrenOf(it) }, modifiersOf(node))
            val modifiers = inspection.modifiers
            // A background is drawn by captureDrawingModifiers; here it only decides pixel capture and text color.
            val backgroundColor = semanticsUtils.resolveBackgroundColor(modifiers)
            if (isEmptyVisualLayout(node, inspection, hasDrawingModifiers(modifiers))) return null
            val contentStart = wireframes.size
            val children = mutableListOf<CapturedChild>()
            val terminal = captureOwnContent(
                node,
                nodeIdentity,
                bounds,
                privacy,
                inspection,
                backgroundColor != null,
                children,
                contentStart
            )
            // A terminal capture stands in for the whole subtree, so its descendants are never walked.
            if (terminal != null) return terminal.takeIf { touchPrivacy.captureSubtree(node) }
            val childPrivacy = privacy.copy(
                contentColor =
                    backgroundColor?.let { resolveColor(it) } ?: privacy.contentColor
            )
            if (!walkChildren(inspection.children, children, childPrivacy)) return null

            return captureDecoratedLayer(node, nodeIdentity, bounds, modifiers, children, contentStart)
        }

        /**
         * The native builder applies this same copied rectangle to all composition wireframes. A
         * node fully outside it keeps its children, which may overflow, but an empty list culls a leaf.
         * Privacy and interop were already resolved by the caller.
         */
        private fun childrenOutsideHostClip(node: SemanticsNode, bounds: CapturedBounds): List<SemanticsNode>? {
            if (hostClip == null || !isFullyOutsideHostClip(bounds, hostClip)) return null
            return childrenOf(node).also { if (it.isEmpty()) hasCulledLeaf = true }
        }

        private fun walkChildren(
            source: List<SemanticsNode>,
            destination: MutableList<CapturedChild>,
            privacy: NodePrivacy
        ): Boolean {
            val allowCulling = hostClip != null && source.size >= MIN_CULLING_SIBLINGS
            for (child in source) {
                if (!request.shouldContinue()) return false
                walkNode(child, privacy, allowCulling)?.let { destination += withPlacementClip(child, it) }
            }
            return request.shouldContinue()
        }

        @Suppress("ReturnCount", "UnsafeThirdPartyFunctionCall") // Owned immutable layer children and clip.
        private fun withPlacementClip(node: SemanticsNode, content: CapturedChild): CapturedChild {
            val current = placementClipResolver.resolve(node, windowOffset, modifiersOf(node), request.internalLogger)
                ?: return content
            val clip = resolveClipModifier(
                current.shape,
                current.bounds,
                node.layoutInfo.density,
                node.layoutInfo.layoutDirection,
                offsetX = 0.0,
                offsetY = 0.0
            ) ?: return content
            // Modifier.clip and graphicsLayer also set the layer's clip; those are already emitted by the
            // node's own modifiers, so only a clip or shadow applied during placement is added here.
            val layers = modifiersOf(node).mapNotNull { info ->
                (info.modifier as? InspectableValue)?.takeIf { it.nameFallback == GRAPHICS_LAYER_NAME_FALLBACK }
                    ?.let { graphicsLayerOf(it) }
            }
            val modifiers = mutableListOf<CapturedModifier>()
            if (layers.none { it.clip }) modifiers += clip
            if (layers.none { (it.shadowElevation ?: 0f) > 0f }) {
                resolveShadowModifier(current.shadowElevation, current.spotShadowColor, node.layoutInfo.density)
                    ?.let { modifiers += it }
            }
            if (modifiers.isEmpty()) return content
            val identity = request.identityFactory.composeNode(content.identity, "placement-clip")
            return registerLayer(identity, current.bounds, listOf(content), modifiers)
        }

        /**
         * Adds the node's own text to [children] after its background, or returns a terminal child
         * standing in for the node: a source image or progress indicator, or a queued pixel capture
         * when nothing else resolves (see [tryQueuePixelCapture]).
         */
        @Suppress("LongParameterList")
        private fun captureOwnContent(
            node: SemanticsNode,
            nodeIdentity: CapturedIdentity,
            bounds: CapturedBounds,
            privacy: NodePrivacy,
            inspection: NodeInspection,
            hasBackground: Boolean,
            children: MutableList<CapturedChild>,
            contentStart: Int
        ): CapturedChild? {
            val modifiers = inspection.modifiers
            // Layout-only nodes can own a painter, but have no editable, text or progress semantics
            // to resolve. Drawing, interop, clipping and descendants keep their paths.
            val semantic = node.layoutInfo !in visualOnlyNodes
            if (semantic) {
                captureEditableLayout(node, nodeIdentity, bounds, privacy, modifiers, children, contentStart)
                    ?.let { return it }
            }
            val progress = if (semantic) semanticsUtils.getProgressBarRangeInfo(node) else null
            val sourceImage = if (semantic) isSourceImage(node, modifiers) else isPainterImage(node, modifiers)
            return when {
                sourceImage -> captureSourceImage(node, nodeIdentity, privacy, modifiers)
                progress != null ->
                    captureProgress(node, nodeIdentity, bounds, privacy, progress, modifiers, children, contentStart)
                semantic && captureText(node, nodeIdentity, bounds, privacy, modifiers, children) -> null
                else -> tryQueuePixelCapture(node, nodeIdentity, bounds, hasBackground, inspection, privacy)
            }
        }

        @Suppress("LongParameterList", "ReturnCount") // Missing and deferred text both leave the node to the caller.
        private fun captureText(
            node: SemanticsNode,
            nodeIdentity: CapturedIdentity,
            bounds: CapturedBounds,
            privacy: NodePrivacy,
            modifiers: List<ModifierInfo>,
            children: MutableList<CapturedChild>
        ): Boolean {
            val isEditable = semanticsUtils.isEditable(node)
            val textState = semanticsUtils.resolveTextCaptureState(node, modifiers)
            val layout = semanticsUtils.resolveTextLayoutInfo(node, request.internalLogger, modifiers, textState)
            if (layout == null && !isEditable) return false
            val editableText = semanticsUtils.editableText(node)
            val info = (layout ?: TextLayoutInfo(editableText.orEmpty(), Color.Black.value, DEFAULT_FONT_SIZE, null))
                .let { if (editableText != null) it.copy(text = editableText) else it }
            if (layout != null && deferEditableText(node, info, modifiers)) return false
            val textIdentity = request.identityFactory.textWireframe(nodeIdentity)
            val isInput = isEditable || isInputText(node, privacy)
            val isPassword = semanticsUtils.isPassword(node)
            val textIsUnmasked = privacy.text != TextAndInputPrivacy.MASK_ALL && !isInput && !isPassword &&
                !privacy.masksInputState
            val textPixels = if (textIsUnmasked) {
                captureTextPixels(node, nodeIdentity, info, modifiers, textState)
            } else {
                null
            }
            val textBounds = textBoundsOf(node, bounds, isEditable)
            val textWireframe = textPixels ?: textMapper.map(
                textIdentity,
                textBounds,
                info,
                privacy.text,
                GranularComposeTextMapper.Input(
                    isInput = isInput,
                    isEditable = isEditable,
                    isPassword = isPassword,
                    isInnerTextLayout = false
                ),
                privacy.contentColor
            ).clippedToVisible(node)
            wireframes += textWireframe
            children += CapturedChild.Wireframe(textWireframe.identity)
            return true
        }

        private fun isInputText(node: SemanticsNode, privacy: NodePrivacy): Boolean =
            privacy.inEditable || node.config.contains(SemanticsProperties.EditableText) ||
                request.hasOptionSelectorParent

        /**
         * A decorated TextField draws its text in an inner layout, between decoration children such
         * as icons. That text is deferred to the inner layout node instead of the decorated box.
         */
        @Suppress("ReturnCount") // Missing children or coordinates retain the semantic fallback.
        private fun deferEditableText(
            node: SemanticsNode,
            info: TextLayoutInfo,
            modifiers: List<ModifierInfo>
        ): Boolean {
            if (!semanticsUtils.isEditable(node) || childrenOf(node).isEmpty()) return false
            val coordinates = editableCoordinatesResolver(modifiers, request.internalLogger) ?: return false
            editableLayouts[coordinates] = EditableContent(node, info)
            return true
        }

        // Owned map; input stays semantic, and most nodes have no deferred text.
        @Suppress("LongParameterList", "ReturnCount", "UnsafeThirdPartyFunctionCall")
        private fun captureEditableLayout(
            node: SemanticsNode,
            identity: CapturedIdentity,
            bounds: CapturedBounds,
            privacy: NodePrivacy,
            modifiers: List<ModifierInfo>,
            children: MutableList<CapturedChild>,
            contentStart: Int
        ): CapturedChild? {
            if (editableLayouts.isEmpty()) return null
            val content = editableLayouts.remove(node.layoutInfo.coordinates) ?: return null
            val source = content.source
            val layout = content.layout
            val text = textMapper.map(
                request.identityFactory.textWireframe(identity),
                bounds,
                // The editable's measured text size excludes the font scale.
                layout.copy(fontSize = (layout.fontSize * source.layoutInfo.density.fontScale).roundToLong()),
                privacy.text,
                GranularComposeTextMapper.Input(
                    isInput = true,
                    isEditable = true,
                    isPassword = semanticsUtils.isPassword(source),
                    isInnerTextLayout = true
                ),
                privacy.contentColor
            ).clippedToVisible(source)
            wireframes += text
            children += CapturedChild.Wireframe(text.identity)
            return captureDecoratedLayer(node, identity, bounds, modifiers, children, contentStart)
        }

        // Static text is drawn inside every layout modifier; semantics may describe the padded outer box.
        private fun textBoundsOf(node: SemanticsNode, bounds: CapturedBounds, isEditable: Boolean): CapturedBounds {
            val content = if (isEditable) null else semanticsUtils.resolveTextBounds(node, windowOffset)
            return content?.let { CapturedBounds(it.x, it.y, it.width, it.height) } ?: bounds
        }

        @Suppress("ReturnCount") // The font and the capture budget are checked before allocating glyph pixels.
        private fun captureTextPixels(
            node: SemanticsNode,
            nodeIdentity: CapturedIdentity,
            info: TextLayoutInfo,
            modifiers: List<ModifierInfo>,
            textState: ComposeTextCaptureCache.State?
        ): CapturedWireframe.Pixel? {
            val standardFont = info.fontFamily == null || info.fontFamily == FontFamily.Default ||
                info.fontFamily is GenericFontFamily
            // Glyphs have their own budget so text-heavy screens cannot starve image and drawing captures.
            val hasBudget = textPixelCaptures < MAX_TEXT_PIXEL_CAPTURES_PER_HOST && request.shouldContinue()
            if ((standardFont && !info.requiresPixelCapture) || !hasBudget) return null
            val captured = textRasterizer.rasterize(
                node,
                info,
                modifiers,
                windowOffset,
                textState,
                request.textResources,
                request.internalLogger
            ) ?: return null
            val pixelIdentity = request.identityFactory.imageWireframe(nodeIdentity)
            val resource = captured.resourceId?.let { PixelResource.Resolved(it, "image/webp") } ?: run {
                val pixels = captured.bitmap ?: return null
                request.pendingPixelCaptureSink.register(
                    PendingPixelCapture(pixelIdentity, nodeIdentity, pixels, kind = PixelCaptureKind.TEXT_ONLY)
                )
                PixelResource.Unresolved
            }
            textPixelCaptures++
            return CapturedWireframe.Pixel(
                identity = pixelIdentity,
                bounds = CapturedBounds(
                    captured.bounds.x,
                    captured.bounds.y,
                    captured.bounds.width,
                    captured.bounds.height
                ),
                resource = resource,
                clip = clipToVisible(node, captured.bounds)
            )
        }

        private fun clipToVisible(node: SemanticsNode, bounds: GlobalBounds): CapturedClip? =
            imageClip(bounds, semanticsUtils.resolveVisibleBounds(node, windowOffset))

        private fun clipToVisible(node: SemanticsNode, bounds: CapturedBounds): CapturedClip? =
            clipToVisible(node, GlobalBounds(bounds.x, bounds.y, bounds.width, bounds.height))

        private fun CapturedWireframe.Text.clippedToVisible(node: SemanticsNode): CapturedWireframe.Text =
            clipToVisible(node, bounds)?.let { copy(clip = it) } ?: this

        private fun captureSourceImage(
            node: SemanticsNode,
            identity: CapturedIdentity,
            privacy: NodePrivacy,
            modifiers: List<ModifierInfo>
        ): CapturedChild {
            val layoutBounds = visualLayoutBounds(node) ?: semanticsUtils.resolveUnclippedBounds(node, windowOffset)
            val painterBounds = semanticsUtils.resolvePainterBounds(node, modifiers, windowOffset)
            val painter = modifiers.firstOrNull { reflectionUtils.isImagePainterModifier(it.modifier) }
            val visibleBounds = painter?.let { semanticsUtils.resolveModifierVisibleBounds(node, it, windowOffset) }
                ?: semanticsUtils.resolveVisibleBounds(node, windowOffset)
            val bounds = CapturedBounds(layoutBounds.x, layoutBounds.y, layoutBounds.width, layoutBounds.height)
            val clipRadius = resolveSimpleClipRadius(
                node,
                CapturedBounds(painterBounds.x, painterBounds.y, painterBounds.width, painterBounds.height),
                modifiers,
                windowOffset,
                image = true
            )
            // Resolve the same painter and scaling metadata as the existing Compose image mapper.
            // This is a source bitmap, never a screenshot of this node or its descendants.
            val image = resolveSourceImage(node, privacy, modifiers, painterBounds, clipRadius)

            val bitmap = image?.bitmap
            val wireframe = if (image != null && bitmap != null) {
                val scaled = imageMapper.calculateScaledImageBounds(painterBounds, image, request.screenDensity)
                val clipped = if (image.sourceResourceId == null) {
                    clipSourceImage(image, scaled.bounds, painterBounds, clipRadius)
                } else {
                    null
                }
                // The clip is also retained in the composition tree. Baking it into this permitted
                // source image preserves the same pixels in players consuming only flat wireframes.
                val pixelBounds = if (clipped != null) painterBounds else scaled.bounds
                if (clipped != null && clipped !== bitmap) image.recycleIfOwned()
                val pixelId = request.identityFactory.imageWireframe(identity)
                val resource = sourceImageResource(image, clipped ?: bitmap, pixelId, identity)
                CapturedWireframe.Pixel(
                    pixelId,
                    CapturedBounds(pixelBounds.x, pixelBounds.y, pixelBounds.width, pixelBounds.height),
                    imageClip(pixelBounds, visibleBounds, painterBounds),
                    resource = resource
                )
            } else {
                image?.recycleIfOwned()
                CapturedWireframe.PrivacyPlaceholder(
                    request.identityFactory.placeholderWireframe(identity),
                    CapturedBounds(painterBounds.x, painterBounds.y, painterBounds.width, painterBounds.height),
                    clip = imageClip(painterBounds, visibleBounds),
                    label = if (privacy.image == ImagePrivacy.MASK_LARGE_ONLY) CONTENT_IMAGE_LABEL else IMAGE_LABEL
                )
            }
            val contentStart = wireframes.size
            wireframes += wireframe
            return captureDrawingModifiers(
                node,
                identity,
                bounds,
                modifiers,
                listOf(CapturedChild.Wireframe(wireframe.identity)),
                contentStart,
                visibleBounds
            )
        }

        private fun sourceImageResource(
            image: BitmapInfo,
            pixels: Bitmap,
            pixelIdentity: CapturedIdentity,
            ownerIdentity: CapturedIdentity
        ): PixelResource {
            val resourceId = image.sourceResourceId
            if (resourceId != null) return PixelResource.Resolved(resourceId, "image/webp")
            request.pendingPixelCaptureSink.register(
                PendingPixelCapture(pixelIdentity, ownerIdentity, pixels, kind = PixelCaptureKind.SOURCE_IMAGE)
            )
            return PixelResource.Unresolved
        }

        /** Contextual images under MASK_LARGE_ONLY are rejected before any source pixels are copied. */
        @Suppress("UnsafeThirdPartyFunctionCall") // isFinite only examines the copied radius value.
        private fun resolveSourceImage(
            node: SemanticsNode,
            privacy: NodePrivacy,
            modifiers: List<ModifierInfo>,
            painterBounds: GlobalBounds,
            clipRadius: Float?
        ): BitmapInfo? {
            if (privacy.image == ImagePrivacy.MASK_ALL) return null
            val density = request.screenDensity
            val displaySizePx = IntSize(
                (painterBounds.width * density).roundToInt(),
                (painterBounds.height * density).roundToInt()
            )
            val unclipped = clipRadius == null || !clipRadius.isFinite() || clipRadius <= 0f
            return semanticsUtils.resolveCompositionPainter(
                node,
                modifiers,
                displaySizePx,
                request.internalLogger,
                request.sourceImageResources,
                canCapture = { contextual -> !(privacy.image == ImagePrivacy.MASK_LARGE_ONLY && contextual) },
                canReuseSource = { unclipped }
            )
        }

        private fun clipSourceImage(
            image: BitmapInfo,
            scaledBounds: GlobalBounds,
            painterBounds: GlobalBounds,
            clipRadius: Float?
        ): Bitmap? {
            var completed = false
            return try {
                clipRadius?.let {
                    sourceImageClipper.clip(image.bitmap, scaledBounds, painterBounds, it, request.screenDensity)
                }.also { completed = true }
            } finally {
                // This source copy has not reached the pending-capture owner if clipping failed.
                if (!completed) image.recycleIfOwned()
            }
        }

        private fun captureDecoratedLayer(
            node: SemanticsNode,
            identity: CapturedIdentity,
            bounds: CapturedBounds,
            modifiers: List<ModifierInfo>,
            children: List<CapturedChild>,
            contentStart: Int
        ): CapturedChild = if (hasDrawingModifiers(modifiers)) {
            captureDrawingModifiers(node, identity, bounds, modifiers, children, contentStart)
        } else {
            registerLayer(identity, bounds, children, resolveModifiers(node, bounds, modifiers))
        }

        private fun hasDrawingModifiers(modifiers: List<ModifierInfo>): Boolean = modifiers.any { roleOf(it).isDrawing }

        @Suppress("UnsafeThirdPartyFunctionCall") // Owned map, used only during this capture.
        private fun roleOf(info: ModifierInfo): ModifierRole = modifierRoles.getOrPut(info) {
            val modifier = info.modifier
            val inspectable = modifier as? InspectableValue
            ModifierRole(
                isGraphicsLayer = inspectable?.nameFallback == GRAPHICS_LAYER_NAME_FALLBACK,
                isBorder = inspectable != null && isBorderModifier(inspectable),
                isBackground = reflectionUtils.isBackgroundElement(modifier),
                isDrawBehind = reflectionUtils.isDrawBehindElementClass(modifier),
                isResolvableDrawing = drawingResolver.canResolve(modifier)
            )
        }

        @Suppress("UnsafeThirdPartyFunctionCall") // Owned map, used only during this capture.
        private fun graphicsLayerOf(modifier: InspectableValue): GraphicsLayerProperties =
            graphicsLayers.getOrPut(modifier) { GraphicsLayerProperties(modifier) }

        @Suppress("UnsafeThirdPartyFunctionCall") // Bounded Compose-owned inspector properties.
        private fun isBorderModifier(modifier: InspectableValue): Boolean =
            modifier.nameFallback == BORDER_NAME_FALLBACK &&
                modifier.inspectableElements.any { it.name == "color" || it.value is SolidColor }

        /** Rebuild drawing modifiers from the content outwards using each modifier's coordinates. */
        @Suppress("UnsafeThirdPartyFunctionCall", "LongParameterList") // Owned lists; bounded modifier traversal.
        private fun captureDrawingModifiers(
            node: SemanticsNode,
            identity: CapturedIdentity,
            bounds: CapturedBounds,
            modifiers: List<ModifierInfo>,
            content: List<CapturedChild>,
            contentStart: Int,
            visibleBounds: GlobalBounds? = null
        ): CapturedChild {
            val backgrounds = linkedMapOf<CapturedIdentity, CapturedWireframe.Shape>()
            val borders = mutableListOf<CapturedWireframe.Shape>()
            val drawings = mutableListOf<CapturedWireframe.Shape>()
            var children = content
            for (index in modifiers.indices.reversed()) {
                val info = modifiers[index]
                val modifier = info.modifier
                val role = roleOf(info)
                if (!role.isGraphicsLayer && !role.isDrawing) continue
                val globalBounds = semanticsUtils.resolveModifierBounds(node, info, windowOffset)
                    ?: GlobalBounds(bounds.x, bounds.y, bounds.width, bounds.height)
                val modifierBounds = CapturedBounds(
                    globalBounds.x,
                    globalBounds.y,
                    globalBounds.width,
                    globalBounds.height
                )
                if (role.isGraphicsLayer) {
                    children = wrapImageModifier(
                        node,
                        identity,
                        index,
                        modifier as InspectableValue,
                        modifierBounds,
                        children,
                        backgrounds
                    )
                } else if (role.isBorder) {
                    resolveBorderWireframe(node, identity, index, info, modifierBounds)?.let { stroke ->
                        borders += stroke
                        children = children + CapturedChild.Wireframe(stroke.identity)
                    }
                } else {
                    val background =
                        resolveDrawingBackground(node, identity, index, info, modifierBounds, role.isDrawBehind)
                    if (background != null) {
                        val visible = semanticsUtils.resolveModifierVisibleBounds(node, info, windowOffset)
                            ?: visibleBounds ?: semanticsUtils.resolveVisibleBounds(node, windowOffset)
                        backgrounds[background.identity] = background.copy(clip = imageClip(globalBounds, visible))
                        children = listOf(CapturedChild.Wireframe(background.identity)) + children
                    } else {
                        children = addDrawing(node, identity, index, info, modifierBounds, drawings, children)
                    }
                }
            }
            wireframes.addAll(contentStart, backgrounds.values.reversed())
            wireframes += borders
            wireframes += drawings
            return registerLayer(identity, bounds, children)
        }

        // Owned shape lists; failed draws retain content.
        @Suppress("ReturnCount", "UnsafeThirdPartyFunctionCall", "LongParameterList")
        private fun addDrawing(
            node: SemanticsNode,
            identity: CapturedIdentity,
            index: Int,
            info: ModifierInfo,
            bounds: CapturedBounds,
            drawings: MutableList<CapturedWireframe.Shape>,
            children: List<CapturedChild>
        ): List<CapturedChild> {
            if (identity in maskedDrawingNodes) return children
            val drawing = drawingOf(node, info) ?: return children
            isolatedDrawing = true
            fun shapes(rectangles: List<ComposeDrawingRect>, suffix: String): List<CapturedChild> =
                rectangles.mapIndexed { order, rect ->
                    val owner = request.identityFactory.composeNode(identity, "drawing:$index:$suffix:$order")
                    val wireId = request.identityFactory.shapeWireframe(owner)
                    val density = request.screenDensity
                    drawings += CapturedWireframe.Shape(
                        wireId,
                        CapturedBounds(
                            bounds.x + (rect.position.x / density).roundToLong(),
                            bounds.y + (rect.position.y / density).roundToLong(),
                            (rect.size.width / density).roundToLong(),
                            (rect.size.height / density).roundToLong()
                        ),
                        style = rect.style.copy(cornerRadius = rect.style.cornerRadius?.toDouble()?.div(density)),
                        border = rect.border?.let {
                            it.copy(width = (it.width / density).roundToLong().coerceAtLeast(1))
                        }
                    )
                    CapturedChild.Wireframe(wireId)
                }
            return shapes(drawing.before, "before") + children + shapes(drawing.after, "after")
        }

        @Suppress("UnsafeThirdPartyFunctionCall") // Cache null results as well as resolved drawings for this capture.
        private fun drawingOf(node: SemanticsNode, info: ModifierInfo): ResolvedComposeDrawing? {
            if (!drawingResolver.canResolve(info.modifier) || !request.shouldContinue()) return null
            if (!resolvedDrawings.containsKey(info)) {
                resolvedDrawings[info] = drawingResolver.resolve(node, info, request.internalLogger)
            }
            return resolvedDrawings[info]
        }

        @Suppress("DEPRECATION") // Older runtimes expose drawing elements through DrawModifier.
        private fun canRecordDrawings(
            node: SemanticsNode,
            inspection: NodeInspection,
            privacy: NodePrivacy
        ): Boolean {
            if (privacy.masksInputState || request.hasOptionSelectorParent) return false
            val drawingModifiers = inspection.modifiers.filter {
                drawingResolver.canResolve(it.modifier) || reflectionUtils.isDrawModifierElement(it.modifier) ||
                    (it.modifier is DrawModifier && !reflectionUtils.isInactiveOverscrollModifier(it.modifier))
            }
            return drawingModifiers.isNotEmpty() && drawingModifiers.all { drawingOf(node, it) != null }
        }

        @Suppress("UnsafeThirdPartyFunctionCall", "LongParameterList", "ReturnCount") // Owned singleton modifier list.
        private fun resolveDrawingBackground(
            node: SemanticsNode,
            identity: CapturedIdentity,
            index: Int,
            info: ModifierInfo,
            bounds: CapturedBounds,
            drawBehind: Boolean
        ): CapturedWireframe.Shape? {
            fun owner() = request.identityFactory.composeNode(identity, "image-background:$index")
            if (!drawBehind) return resolveBackgroundWireframe(node, owner(), bounds, listOf(info))
            // Unmasked drawings are emitted structurally by addDrawing. A masked node may only keep a
            // single full-size solid fill, which reveals no text, image or input state.
            if (identity !in maskedDrawingNodes) return null
            val fill = drawingOf(node, info)?.uniformFill(info.coordinates.size) ?: return null
            return CapturedWireframe.Shape(request.identityFactory.shapeWireframe(owner()), bounds, style = fill)
        }

        // Guard unsupported strokes; read finite dp and Compose-owned inspector values.
        @Suppress("ReturnCount", "UnsafeThirdPartyFunctionCall")
        private fun resolveBorderWireframe(
            node: SemanticsNode,
            identity: CapturedIdentity,
            index: Int,
            info: ModifierInfo,
            bounds: CapturedBounds
        ): CapturedWireframe.Shape? {
            val properties = (info.modifier as InspectableValue).inspectableElements.associate { it.name to it.value }
            val width = (properties["width"] as? Dp)?.value ?: return null
            val color = properties["color"] as? Color ?: (properties["brush"] as? SolidColor)?.value ?: return null
            if (!width.isFinite() || width < 0f || color == Color.Unspecified) return null
            val strokeColor = resolveColor(color.value.toLong()) ?: return null
            val radius = (properties["shape"] as? Shape)?.let {
                semanticsUtils.resolveCornerRadius(
                    it,
                    GlobalBounds(bounds.x, bounds.y, bounds.width, bounds.height),
                    node.layoutInfo.density
                )
            }
            val owner = request.identityFactory.composeNode(identity, "border:$index")
            return CapturedWireframe.Shape(
                request.identityFactory.shapeWireframe(owner),
                bounds,
                style = CapturedShapeStyle(cornerRadius = radius?.toDouble()),
                clip = imageClip(
                    GlobalBounds(bounds.x, bounds.y, bounds.width, bounds.height),
                    semanticsUtils.resolveModifierVisibleBounds(node, info, windowOffset)
                        ?: semanticsUtils.resolveVisibleBounds(node, windowOffset)
                ),
                border = CapturedShapeBorder(strokeColor, width.roundToLong().coerceAtLeast(1))
            )
        }

        @Suppress("UnsafeThirdPartyFunctionCall", "LongParameterList") // Owned immutable child list.
        private fun wrapImageModifier(
            node: SemanticsNode,
            owner: CapturedIdentity,
            index: Int,
            modifier: InspectableValue,
            bounds: CapturedBounds,
            children: List<CapturedChild>,
            backgrounds: MutableMap<CapturedIdentity, CapturedWireframe.Shape>
        ): List<CapturedChild> {
            val properties = graphicsLayerOf(modifier)
            val captured = resolveGraphicsLayerModifiers(modifier, node, bounds, properties)
            if (captured.isEmpty()) return children
            val identity = request.identityFactory.composeNode(owner, "image-modifier:$index")
            val background = children.firstOrNull()?.identity?.let { backgrounds[it] }
            // Preserve rounding in the flat shape representation as well as the composition clip.
            if (properties.clip && background?.bounds == bounds) {
                val radius = properties.shape?.let {
                    semanticsUtils.resolveCornerRadius(
                        it,
                        GlobalBounds(bounds.x, bounds.y, bounds.width, bounds.height),
                        node.layoutInfo.density
                    )
                }
                backgrounds[background.identity] = background.copy(
                    style = background.style?.copy(cornerRadius = radius?.toDouble())
                )
            }
            return listOf(registerLayer(identity, bounds, children, captured))
        }

        @Suppress("LongParameterList", "UnsafeThirdPartyFunctionCall") // isFinite operates on primitive floats.
        private fun captureProgress(
            node: SemanticsNode,
            identity: CapturedIdentity,
            bounds: CapturedBounds,
            privacy: NodePrivacy,
            progress: ProgressBarRangeInfo,
            modifiers: List<ModifierInfo>,
            children: MutableList<CapturedChild>,
            contentStart: Int
        ): CapturedChild {
            val trackId = request.identityFactory.shapeWireframe(identity)
            wireframes += CapturedWireframe.Shape(
                trackId,
                CapturedBounds(bounds.x, bounds.y + (bounds.height - TRACK_HEIGHT) / 2, bounds.width, TRACK_HEIGHT),
                style = CapturedShapeStyle(backgroundColor = PROGRESS_COLOR, cornerRadius = TRACK_CORNER_RADIUS)
            )
            children += CapturedChild.Wireframe(trackId)
            val range = progress.range.endInclusive - progress.range.start
            val canShowValue = !semanticsUtils.isAdjustable(node) ||
                (privacy.text == TextAndInputPrivacy.MASK_SENSITIVE_INPUTS && !request.hasOptionSelectorParent)
            val validRange = range > 0 && range.isFinite()
            if (canShowValue && validRange && progress.current.isFinite()) {
                val fraction = ((progress.current - progress.range.start) / range).coerceIn(0f, 1f)
                val thumbOwner = request.identityFactory.composeNode(request.hostIdentity, "${node.id}:thumb")
                val thumbId = request.identityFactory.shapeWireframe(thumbOwner)
                wireframes += CapturedWireframe.Shape(
                    thumbId,
                    CapturedBounds(
                        bounds.x + (fraction * bounds.width).toLong(),
                        bounds.y + (bounds.height - THUMB_SIZE) / 2,
                        THUMB_SIZE,
                        THUMB_SIZE
                    ),
                    style = CapturedShapeStyle(backgroundColor = PROGRESS_COLOR, cornerRadius = THUMB_SIZE / 2)
                )
                children += registerLayer(thumbOwner, bounds, listOf(CapturedChild.Wireframe(thumbId)))
            }
            return captureDecoratedLayer(node, identity, bounds, modifiers, children, contentStart)
        }

        private fun captureHiddenNode(identity: CapturedIdentity, bounds: CapturedBounds): CapturedChild {
            val placeholderIdentity = request.identityFactory.placeholderWireframe(identity)
            wireframes += CapturedWireframe.PrivacyPlaceholder(placeholderIdentity, bounds, label = HIDDEN_LABEL)
            return registerLayer(identity, bounds, listOf(CapturedChild.Wireframe(placeholderIdentity)))
        }

        /**
         * Queues [node] for the single per-host batched capture in [resolvePendingCaptures] when it
         * has no background of its own and is a capture candidate (see
         * [NodeInspection.isPixelCaptureCandidate]) - a node with a recognized drawing element
         * (`drawBehind`/`drawWithContent`/`drawWithCache` or a legacy [DrawModifier]) can't be split into
         * its children without losing that effect, so it's captured atomically instead, background
         * and all descendants (including any text) baked into the same image; that's also why a
         * queued node never recurses into its own children (see the call site in [walkNode]).
         * Supported rectangle drawings are recorded separately and indication-only leaves are
         * traversed without a shared-host crop, which would include protected sibling icons.
         * Returns the layer child standing in for the queued node, or null when [node] isn't
         * queued (it has a background, the per-host cap is reached, it isn't a capture
         * candidate, or its bounds can't be resolved) - [walkNode] then falls through to its normal
         * child-recursion path.
         */
        @Suppress("ReturnCount", "LongParameterList")
        private fun tryQueuePixelCapture(
            node: SemanticsNode,
            nodeIdentity: CapturedIdentity,
            bounds: CapturedBounds,
            hasBackground: Boolean,
            inspection: NodeInspection,
            privacy: NodePrivacy
        ): CapturedChild? {
            // Cheapest checks first: the later ones allocate, reflect or run application draw callbacks.
            if (hasBackground || pendingCaptures.size >= MAX_PIXEL_CAPTURES_PER_HOST ||
                !inspection.isPixelCaptureCandidate(reflectionUtils)
            ) {
                return null
            }
            if (inspection.modifiers.any { roleOf(it).isBorder } || inspection.isIndicationOnly() ||
                canRecordDrawings(node, inspection, privacy)
            ) {
                return null
            }
            if (captureLabel(privacy, bounds) != null) {
                protectedRasterBounds += bounds
                pendingCaptures += PendingCapture(nodeIdentity, bounds, Rect(), privacy)
                return CapturedChild.Layer(nodeIdentity)
            }
            // Keep restricted descendants semantic: text detection masks only text, so it cannot hide images,
            // control state or native interop.
            if (containsRestrictedDescendant(node, privacy)) return null
            // Compiler instrumentation can attach real semantics to a zero-height Canvas.
            // Use measured geometry for that drawing, while empty instrumented spacers stay uncaptured.
            val degenerateDrawing = (bounds.width <= 0 || bounds.height <= 0) &&
                inspection.hasDrawModifier(reflectionUtils)
            val useMeasuredBounds = node.layoutInfo in visualOnlyNodes || degenerateDrawing
            val hostBoundsPx = hostRelativeBoundsPx(node, useMeasuredBounds) ?: return null
            // Use the same visible rectangle for the crop and replay, rather than combining
            // an outer semantics position with an inner measured size.
            pendingCaptures += PendingCapture(nodeIdentity, captureBoundsOf(hostBoundsPx), hostBoundsPx, privacy)
            return CapturedChild.Layer(nodeIdentity)
        }

        private fun captureLabel(privacy: NodePrivacy, bounds: CapturedBounds): String? =
            request.pixelCapturePlaceholderLabelFor(privacy.image, bounds)

        /**
         * Post-order scan memoized per node for this capture, so nested capture candidates reuse
         * the results for subtrees an outer candidate already proved unrestricted. Privacy is
         * inherited exactly as [walkNode] does. Expiry is treated as a restriction, and the
         * caller's walk then aborts.
         */
        @Suppress("UnsafeThirdPartyFunctionCall", "ReturnCount") // Owned deque and map.
        private fun containsRestrictedDescendant(node: SemanticsNode, privacy: NodePrivacy): Boolean {
            restrictedSubtrees[node.layoutInfo]?.let { return it }
            val pending = ArrayDeque<RestrictionScan>()
            pending.addLast(RestrictionScan(node, privacy, expanded = false))
            while (pending.isNotEmpty()) {
                val scan = pending.removeLast()
                if (!scan.expanded && !request.shouldContinue()) return true
                val key = scan.node.layoutInfo
                if (restrictedSubtrees.containsKey(key)) continue
                val effective = inheritedPrivacyOf(scan.node, scan.inherited)
                val children = childrenOf(scan.node)
                if (scan.expanded) {
                    restrictedSubtrees[key] = children.any { restrictedSubtrees[it.layoutInfo] == true }
                } else if (isRasterRestricted(scan.node, effective)) {
                    // Ancestors still on the stack stay unmemoized; this answer is final for the scan.
                    restrictedSubtrees[key] = true
                    return true
                } else {
                    pending.addLast(RestrictionScan(scan.node, scan.inherited, expanded = true))
                    children.forEach { pending.addLast(RestrictionScan(it, effective, expanded = false)) }
                }
            }
            return restrictedSubtrees[node.layoutInfo] == true
        }

        private fun isRasterRestricted(node: SemanticsNode, privacy: NodePrivacy): Boolean {
            val hidden = semanticsUtils.isNodeHidden(node)
            val interop = !hidden && reflectionUtils.getInteropView(node) != null
            return requiresSemanticCapture(node, privacy, hidden, interop) ||
                captureLabel(privacy, innerBoundsOf(node)) != null
        }

        // The shared host draw also paints siblings. Never crop protected sibling pixels into a resource.
        // This session owns the bounds list; each comparison checks the deadline.
        @Suppress("UnsafeThirdPartyFunctionCall")
        private fun canRasterize(capture: PendingCapture): Boolean =
            captureLabel(capture.privacy, capture.bounds) == null &&
                protectedRasterBounds.all { request.shouldContinue() && isFullyOutsideHostClip(capture.bounds, it) }

        // The size of the crop of the host draw, as cropSafely clamps it, padded in height as the capture is
        // resolved. A region outside the host has no crop that the detector could refuse.
        private fun canDetectCrop(capture: PendingCapture): Boolean {
            val region = capture.hostBoundsPx
            val width = region.right.coerceIn(0, hostView.width) - region.left.coerceIn(0, hostView.width)
            val height = region.bottom.coerceIn(0, hostView.height) - region.top.coerceIn(0, hostView.height)
            if (width <= 0 || height <= 0) return true
            val paddedHeight = height * pixelCaptureGeometry(capture.bounds).heightFactor
            return request.canDetectPixelCaptureSize(width, paddedHeight)
        }

        /** Semantic content keeps its own capture, so no raster crop may include its pixels. */
        private fun protectSemanticContent(
            node: SemanticsNode,
            privacy: NodePrivacy,
            bounds: CapturedBounds,
            hidden: Boolean,
            interop: Boolean
        ) {
            if (requiresSemanticCapture(node, privacy, hidden, interop)) {
                protectedRasterBounds += protectedBoundsOf(node, bounds)
            }
        }

        private fun protectedBoundsOf(node: SemanticsNode, bounds: CapturedBounds): CapturedBounds {
            if (bounds.width > 0 && bounds.height > 0) return bounds
            // A hidden zero-height sibling can still paint a hairline into a shared host crop.
            return hostRelativeBoundsPx(node, useLayoutCoordinates = true)?.let { captureBoundsOf(it) } ?: bounds
        }

        // Round dimensions so a 5 px divider at density 2.625 remains 2 dp instead of being truncated to 1 dp.
        private fun captureBoundsOf(pixels: Rect): CapturedBounds = CapturedBounds(
            ((pixels.left + windowOffset.xPx) / request.screenDensity).roundToLong(),
            ((pixels.top + windowOffset.yPx) / request.screenDensity).roundToLong(),
            (pixels.width() / request.screenDensity).roundToLong().coerceAtLeast(1),
            (pixels.height() / request.screenDensity).roundToLong().coerceAtLeast(1)
        )

        /** [hidden] and [interop] are read once by the caller, which also needs them. */
        private fun requiresSemanticCapture(
            node: SemanticsNode,
            privacy: NodePrivacy,
            hidden: Boolean,
            interop: Boolean
        ): Boolean {
            val semanticContent = hidden || interop || isSourceImage(node, modifiersOf(node))
            val maskedState =
                semanticsUtils.hasInputState(node) && privacy.text != TextAndInputPrivacy.MASK_SENSITIVE_INPUTS
            return semanticContent || privacy.masksInputState || maskedState || semanticsUtils.isPassword(node)
        }

        /**
         * Privacy is checked *before* asking [hostRasterizer] to draw anything, same as the native
         * pixel-fallback path - an ineligible region is never even included in the batched draw
         * request. [hostRasterizer] still draws [hostView] at most once regardless of how many
         * [pendingCaptures] end up eligible, since it's the sole implementation of the "one draw, N
         * crops" contract - see [ComposeHostCaptureRasterizer]'s own doc for why that's a
         * correctness requirement here, not just a performance optimization.
         *
         * A region whose crop the text detector cannot take at its size is left out of that draw as well, and
         * gets the placeholder that its refusal would give it.
         */
        @Suppress("ReturnCount") // Empty batches and expired draws leave no partial capture.
        private fun resolvePendingCaptures(): Boolean {
            if (pendingCaptures.isEmpty()) return true
            val eligible = pendingCaptures.filter { canRasterize(it) }
            if (!request.shouldContinue()) return false
            val unavailableLabel = request.unclassifiedPixelCaptureUnavailableLabel
            val drawn = if (unavailableLabel != null) emptyList() else eligible.filter { canDetectCrop(it) }
            val bitmaps = if (drawn.isEmpty()) {
                emptyList()
            } else {
                hostRasterizer.captureRegions(
                    hostView,
                    drawn.map { it.hostBoundsPx },
                    request.internalLogger,
                    request.shouldContinue
                )
            }
            if (eligible.isNotEmpty() && !request.shouldContinue()) return false
            var eligibleIndex = 0
            var drawnIndex = 0
            pendingCaptures.forEach { pending ->
                // Eligible and drawn captures retain their original order and object identity.
                val isEligible = eligible.getOrNull(eligibleIndex) === pending
                if (isEligible) eligibleIndex++
                val isDrawn = drawn.getOrNull(drawnIndex) === pending
                val crop = if (isDrawn) bitmaps.getOrNull(drawnIndex++) else null
                val earlyLabel = when {
                    !isEligible || !intersectsHost(pending.hostBoundsPx, hostView.width, hostView.height) -> null
                    unavailableLabel != null -> unavailableLabel
                    !isDrawn -> IMAGE_LABEL
                    else -> null
                }
                val wireframe = resolveOneCapture(pending, crop, earlyLabel)
                wireframes += wireframe
                nodes += CapturedLayer(
                    identity = pending.nodeIdentity,
                    kind = CapturedLayerKind.COMPOSE_NODE,
                    bounds = pending.bounds,
                    children = listOf(CapturedChild.Wireframe(wireframe.identity))
                )
            }
            return true
        }

        private fun resolveOneCapture(
            pending: PendingCapture,
            cropped: Bitmap?,
            unavailableLabel: String?
        ): CapturedWireframe {
            if (cropped != null) {
                val padded = padPixelCapture(cropped, pending.bounds)
                if (padded.bitmap !== cropped) cropped.recycle()
                val pixelIdentity = request.identityFactory.imageWireframe(pending.nodeIdentity)
                request.pendingPixelCaptureSink.register(
                    PendingPixelCapture(
                        wireframeIdentity = pixelIdentity,
                        ownerIdentity = pending.nodeIdentity,
                        bitmap = padded.bitmap
                    )
                )
                return CapturedWireframe.Pixel(
                    identity = pixelIdentity,
                    bounds = padded.geometry.bounds,
                    clip = padded.geometry.clip,
                    resource = PixelResource.Unresolved
                )
            }
            val geometry = unavailableLabel?.let { pixelCaptureGeometry(pending.bounds) }
            val placeholderLabel = unavailableLabel ?: captureLabel(pending.privacy, pending.bounds)
                ?: CAPTURE_UNAVAILABLE_LABEL
            return CapturedWireframe.PrivacyPlaceholder(
                identity = request.identityFactory.placeholderWireframe(pending.nodeIdentity),
                bounds = geometry?.bounds ?: pending.bounds,
                clip = geometry?.clip,
                label = placeholderLabel
            )
        }

        private fun registerLayer(
            identity: CapturedIdentity,
            bounds: CapturedBounds,
            children: List<CapturedChild>,
            modifiers: List<CapturedModifier> = emptyList()
        ): CapturedChild {
            // Bounds do not clip children. A synthetic wrapper with one child and no modifiers
            // contributes no paint or semantics, so keep its child directly instead of emitting
            // another layer for validation, diffing and player traversal.
            if (identity in visualLayerIdentities && modifiers.isEmpty() && children.size == 1) {
                children.firstOrNull()?.let { return it }
            }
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
            val globalBounds = visualLayoutBounds(node) ?: semanticsUtils.resolveInnerBounds(node, windowOffset)
            return CapturedBounds(globalBounds.x, globalBounds.y, globalBounds.width, globalBounds.height)
        }

        private fun visualLayoutBounds(node: SemanticsNode): GlobalBounds? =
            if (node.layoutInfo in visualOnlyNodes) semanticsUtils.resolveLayoutBounds(node, windowOffset) else null

        /** A layout-only node with no drawing of its own and no children contributes no pixels. */
        private fun isEmptyVisualLayout(
            node: SemanticsNode,
            inspection: NodeInspection,
            drawingModifiers: Boolean
        ): Boolean {
            if (drawingModifiers || inspection.hasDrawModifier(reflectionUtils)) return false
            val emptyLayout = node.layoutInfo in visualOnlyNodes && inspection.children.isEmpty()
            return emptyLayout && !isPainterImage(node, inspection.modifiers)
        }

        @Suppress("UnsafeThirdPartyFunctionCall") // Owned map, used only during this capture.
        private fun modifiersOf(node: SemanticsNode): List<ModifierInfo> =
            modifierLists.getOrPut(node.layoutInfo) { node.layoutInfo.getModifierInfo() }

        @Suppress("UnsafeThirdPartyFunctionCall") // Owned map, used only during this capture.
        private fun childrenOf(node: SemanticsNode): List<SemanticsNode> = childLists.getOrPut(node.layoutInfo) {
            semanticsByLayout?.let { index ->
                visualChildrenResolver.children(node, index, request.internalLogger) {
                    visualOnlyNodes += it.layoutInfo
                }
            } ?: node.children
        }

        private fun isSourceImage(node: SemanticsNode, modifiers: List<ModifierInfo>): Boolean =
            semanticsUtils.isImage(node) || isPainterImage(node, modifiers)

        // Decorative images have a painter but no semantics; text, input state and children stay structural.
        private fun isPainterImage(node: SemanticsNode, modifiers: List<ModifierInfo>): Boolean {
            if (!modifiers.any { reflectionUtils.isImagePainterModifier(it.modifier) }) return false
            val hasText = node.config.getOrNull(SemanticsProperties.Text) != null
            val hasTextOrInput = hasText || semanticsUtils.hasInputState(node)
            return !hasTextOrInput && childrenOf(node).isEmpty()
        }

        private fun resolveBackgroundWireframe(
            node: SemanticsNode,
            nodeIdentity: CapturedIdentity,
            bounds: CapturedBounds,
            modifiers: List<ModifierInfo>
        ): CapturedWireframe.Shape? {
            val rawColor = semanticsUtils.resolveBackgroundColor(modifiers) ?: return null
            val backgroundRadius = semanticsUtils.resolveBackgroundShape(modifiers)?.let { shape ->
                semanticsUtils.resolveCornerRadius(
                    shape,
                    GlobalBounds(bounds.x, bounds.y, bounds.width, bounds.height),
                    node.layoutInfo.density
                )
            }
            val clipRadius = resolveSimpleClipRadius(node, bounds, modifiers, windowOffset)
            val cornerRadius = listOfNotNull(backgroundRadius, clipRadius).maxOrNull()
            return CapturedWireframe.Shape(
                identity = request.identityFactory.shapeWireframe(nodeIdentity),
                bounds = bounds,
                clip = clipToVisible(node, bounds),
                style = CapturedShapeStyle(
                    backgroundColor = resolveColor(rawColor),
                    cornerRadius = cornerRadius?.toDouble()
                )
            )
        }

        /**
         * `graphicsLayer` exposes every constructor parameter it has - `alpha`, `shape`, `clip`,
         * `shadowElevation`, `spotShadowColor` included - by name through [InspectableValue.inspectableElements],
         * the same public, tooling-sanctioned mechanism Android Studio's Layout Inspector uses (see
         * `GraphicsLayerElement.inspectableProperties()` in the Compose UI source). Deliberately
         * reading everything through this one public API instead of the reflection this pipeline is
         * meant to move away from - see [com.datadog.android.sessionreplay.compose.internal.utils.BackgroundResolver]
         * for the (pre-existing, unrelated) case where a comparable direct-field read still exists.
         * Does not cover `graphicsLayer`'s animated-lambda overload (`Modifier.graphicsLayer { alpha = ... }`),
         * which exposes no public readable current value at all, reflection or otherwise. Ordered
         * clip/shadow before opacity to match the iOS composition pipeline's own documented
         * modifier ordering (clip, filters, shadow, opacity, mask).
         */
        private fun resolveModifiers(
            node: SemanticsNode,
            bounds: CapturedBounds,
            modifierInfo: List<ModifierInfo>
        ): List<CapturedModifier> {
            val modifiers = mutableListOf<CapturedModifier>()
            for (info in modifierInfo) {
                val modifier = info.modifier
                if (modifier is InspectableValue && modifier.nameFallback == GRAPHICS_LAYER_NAME_FALLBACK) {
                    val global = semanticsUtils.resolveModifierBounds(node, info, windowOffset)
                    val actual = global?.let { CapturedBounds(it.x, it.y, it.width, it.height) } ?: bounds
                    modifiers += resolveGraphicsLayerModifiers(modifier, node, actual, clipOrigin = bounds)
                }
            }
            return modifiers
        }

        private fun resolveGraphicsLayerModifiers(
            modifier: InspectableValue,
            node: SemanticsNode,
            bounds: CapturedBounds,
            properties: GraphicsLayerProperties = graphicsLayerOf(modifier),
            clipOrigin: CapturedBounds = bounds
        ): List<CapturedModifier> {
            val density = node.layoutInfo.density
            val modifiers = mutableListOf<CapturedModifier>()
            if (properties.clip) {
                resolveClipModifier(
                    properties.shape,
                    bounds,
                    density,
                    node.layoutInfo.layoutDirection,
                    (bounds.x - clipOrigin.x).toDouble(),
                    (bounds.y - clipOrigin.y).toDouble()
                )?.let { modifiers += it }
            }
            resolveColorMatrixModifier(
                platformColorMatrixValues(properties.colorFilter, buildSdkVersionProvider)
            )
                ?.let { modifiers += it }
            resolveShadowModifier(
                properties.shadowElevation,
                properties.spotShadowColor,
                density
            )?.let { modifiers += it }
            resolveBlurModifier(
                properties.renderEffect,
                density
            )?.let { modifiers += it }
            val alpha = properties.alpha
            if (alpha != null && alpha < 1f) {
                modifiers += CapturedModifier.Opacity(alpha.toDouble())
            }
            return modifiers
        }

        /**
         * Rectangular Compose clips must be explicit: layer bounds do not clip their children. Only
         * [androidx.compose.foundation.shape.RoundedCornerShape] (which `CircleShape` is itself an
         * instance of) resolves to a rounded path; other shapes clip only when their outline is a
         * plain rectangle. [offsetX] and [offsetY] place the clip inside the owning layer.
         */
        @Suppress("ReturnCount", "UnsafeThirdPartyFunctionCall", "LongParameterList") // Shape outline is pure.
        private fun resolveClipModifier(
            shape: Shape?,
            bounds: CapturedBounds,
            density: Density,
            layoutDirection: LayoutDirection,
            offsetX: Double,
            offsetY: Double
        ): CapturedModifier.Clip? {
            if (shape == null) return null
            val radius = semanticsUtils.resolveCornerRadius(
                shape,
                GlobalBounds(bounds.x, bounds.y, bounds.width, bounds.height),
                density
            )
            if (radius > 0f) {
                val clamped = radius.toDouble().coerceAtMost(minOf(bounds.width, bounds.height) / 2.0)
                return CapturedModifier.Clip(
                    path = clipPaths.rounded(bounds.width, bounds.height, clamped, offsetX, offsetY)
                )
            }
            val outline = shape.createOutline(
                Size(bounds.width * density.density, bounds.height * density.density),
                layoutDirection,
                density
            ) as? Outline.Rectangle ?: return null
            val rect = outline.rect
            val left = rect.left / density.density + offsetX
            val top = rect.top / density.density + offsetY
            val right = rect.right / density.density + offsetX
            val bottom = rect.bottom / density.density + offsetY
            return CapturedModifier.Clip(clipPaths.rectangle(left, top, right, bottom))
        }

        /**
         * Android's elevation shadow is a geometric light-source simulation (see hwui/Skia's
         * ambient+spot shadow renderer), not a simple offset/blur formula - there is no principled
         * way to derive [CapturedModifier.Shadow]'s offset/radius from elevation directly. This
         * instead looks up Google's own published Material Design elevation table (the same one
         * Material Components Web/MUI use to replicate Android shadows in CSS), using only its
         * dominant "key" (umbra) layer - the table's penumbra/ambient layers and its spread
         * parameter have no equivalent in [CapturedModifier.Shadow]'s single-shadow model, so this
         * is a visual approximation, not an exact reconstruction. Skipped entirely for
         * zero/negative elevation - a flat node casts no shadow. [elevationPx] is raw pixels, same
         * as `graphicsLayer`'s other size-shaped parameters.
         */
        @Suppress("ReturnCount") // Each guard bails out at the point it's no longer worth a Shadow modifier.
        private fun resolveShadowModifier(
            elevationPx: Float?,
            spotColor: Color?,
            density: Density
        ): CapturedModifier.Shadow? {
            if (elevationPx == null || elevationPx <= 0f) return null
            val elevationDp = elevationPx / density.density
            val level = elevationDp.roundToInt().coerceIn(1, MAX_ELEVATION_DP)
            val (offsetYDp, blurDp) = MATERIAL_KEY_SHADOW_DP[level]
            return CapturedModifier.Shadow(
                color = formatShadowColor(spotColor ?: Color.Black),
                offsetX = 0.0,
                offsetY = offsetYDp,
                radius = blurDp
            )
        }

        private fun formatShadowColor(color: Color): String {
            val alpha = (color.alpha * SHADOW_KEY_OPACITY.toFloat() * OPAQUE_ALPHA_VALUE).roundToInt()
            return colorStringFormatter.formatColorAndAlphaAsHexString(color.toArgb(), alpha)
        }

        /**
         * Only a [BlurEffect] has a [CapturedModifier.GaussianBlur] equivalent - any other
         * [RenderEffect] (offset, chained, or a raw platform effect) has none and resolves to null.
         * [CapturedModifier.GaussianBlur] has a single [radius][CapturedModifier.GaussianBlur.radius],
         * so an elliptical blur (`radiusX != radiusY`) - not producible by [Modifier.blur]'s own
         * single-radius overload, but possible via its two-radius one - is left unrecognized rather
         * than guessed at. [radiusX]/[radiusY] are raw pixels, same as `graphicsLayer`'s other
         * size-shaped parameters.
         */
        @Suppress("ReturnCount") // Each guard bails out at the point it's no longer worth a GaussianBlur modifier.
        private fun resolveBlurModifier(renderEffect: RenderEffect?, density: Density): CapturedModifier.GaussianBlur? {
            val blurEffect = renderEffect as? BlurEffect ?: return null
            val (radiusXPx, radiusYPx) = reflectionUtils.getBlurRadii(blurEffect) ?: return null
            if (radiusXPx != radiusYPx) return null
            return CapturedModifier.GaussianBlur(radius = (radiusXPx / density.density).toDouble())
        }
    }

    private companion object {
        const val HIDDEN_LABEL = "Hidden"
        const val CAPTURE_UNAVAILABLE_LABEL = "Content"
        const val IMAGE_LABEL = "Image"
        const val CONTENT_IMAGE_LABEL = "Content Image"
        const val DEFAULT_FONT_SIZE = 12L
        const val PROGRESS_COLOR = "#000000FF"
        const val TRACK_HEIGHT = 4L
        const val TRACK_CORNER_RADIUS = 2L
        const val THUMB_SIZE = 8L
        const val GRAPHICS_LAYER_NAME_FALLBACK = "graphicsLayer"
        const val BORDER_NAME_FALLBACK = "border"
        const val ALPHA_PROPERTY_NAME = "alpha"
        const val CLIP_PROPERTY_NAME = "clip"
        const val SHAPE_PROPERTY_NAME = "shape"
        const val SHADOW_ELEVATION_PROPERTY_NAME = "shadowElevation"
        const val SPOT_SHADOW_COLOR_PROPERTY_NAME = "spotShadowColor"
        const val RENDER_EFFECT_PROPERTY_NAME = "renderEffect"
        const val COLOR_FILTER_PROPERTY_NAME = "colorFilter"
        const val COMPOSE_COLOR_SHIFT = 32
        const val MIN_CULLING_SIBLINGS = 32
        const val MAX_CACHED_COLORS = 64

        /** Defensive cap on pixel captures per Compose host per cycle - see [NodeInspection.isPixelCaptureCandidate]. */
        const val MAX_PIXEL_CAPTURES_PER_HOST = 100
        const val MAX_TEXT_PIXEL_CAPTURES_PER_HOST = 100

        /** The Material Design elevation table's shared "key" shadow opacity - see [resolveShadowModifier]. */
        const val SHADOW_KEY_OPACITY = 0.2
        const val MAX_ELEVATION_DP = 24

        /**
         * (offsetY, blurRadius) in dp per elevation level, 0-24 - the "key"/umbra layer only, from
         * Google's own Material Design elevation table (values from
         * https://github.com/material-components/material-components-web/blob/master/packages/mdc-elevation/_variables.scss,
         * also used by Material Components Web/MUI to replicate these shadows in CSS). offsetX is
         * always 0 at every level; the table's spread parameter has no equivalent in
         * [CapturedModifier.Shadow] and is dropped. Index 0 is unused - [resolveShadowModifier]
         * never looks up a non-positive elevation.
         */
        val MATERIAL_KEY_SHADOW_DP = listOf(
            0.0 to 0.0,
            2.0 to 1.0,
            3.0 to 1.0,
            3.0 to 3.0,
            2.0 to 4.0,
            3.0 to 5.0,
            3.0 to 5.0,
            4.0 to 5.0,
            5.0 to 5.0,
            5.0 to 6.0,
            6.0 to 6.0,
            6.0 to 7.0,
            7.0 to 8.0,
            7.0 to 8.0,
            7.0 to 9.0,
            8.0 to 9.0,
            8.0 to 10.0,
            8.0 to 11.0,
            9.0 to 11.0,
            9.0 to 12.0,
            10.0 to 13.0,
            10.0 to 13.0,
            10.0 to 14.0,
            11.0 to 14.0,
            11.0 to 15.0
        )
    }
}

/** How one modifier contributes to a node's drawing, classified once per capture. */
private class ModifierRole(
    val isGraphicsLayer: Boolean,
    val isBorder: Boolean,
    val isBackground: Boolean,
    val isDrawBehind: Boolean,
    val isResolvableDrawing: Boolean
) {
    val isDrawing: Boolean get() = isBackground || isBorder || isDrawBehind || isResolvableDrawing
}

/**
 * Reuses Compose-owned modifier and child lists within one capture; the next capture reads them afresh.
 * Once text and background resolution have failed, recognized drawing elements make the node a pixel
 * candidate so its drawing and descendants are preserved together. A recognized platform overscroll
 * modifier with every edge effect finished only forwards content, so its children can be traversed.
 * Otherwise a childless node is the fallback for content without a structural mapping, such as
 * Image/Icon; empty leaves may also qualify.
 */
private class NodeInspection(
    private val node: SemanticsNode,
    initialChildren: List<SemanticsNode>?,
    private val childrenOf: (SemanticsNode) -> List<SemanticsNode>,
    val modifiers: List<ModifierInfo>
) {
    private var resolvedChildren = initialChildren

    val children: List<SemanticsNode>
        get() = resolvedChildren ?: childrenOf(node).also { resolvedChildren = it }

    @Suppress("DEPRECATION") // Older Compose runtimes can still expose legacy DrawModifier elements.
    fun hasDrawModifier(reflectionUtils: ReflectionUtils): Boolean = modifiers.any {
        (it.modifier is DrawModifier && !reflectionUtils.isInactiveOverscrollModifier(it.modifier)) ||
            reflectionUtils.isDrawModifierElement(it.modifier)
    }

    // Modern Material uses a separate indication leaf layered over its semantic icon. Its
    // modifier element carries interaction effects, not independent static content to crop.
    fun isIndicationOnly(): Boolean = isIndicationOnlyModifierList(modifiers.map { it.modifier.javaClass.name })

    fun isPixelCaptureCandidate(reflectionUtils: ReflectionUtils): Boolean =
        hasDrawModifier(reflectionUtils) || children.isEmpty()
}

internal fun isIndicationOnlyModifierList(classNames: List<String>): Boolean =
    "androidx.compose.foundation.IndicationModifierElement" in classNames && classNames.all {
        it == "androidx.compose.foundation.IndicationModifierElement" ||
            it == "androidx.compose.ui.layout.LayoutIdElement" ||
            it == "androidx.compose.ui.graphics.GraphicsLayerElement" ||
            it == "androidx.compose.ui.graphics.BlockGraphicsLayerElement"
    }

/**
 * [node]'s bounds in raw pixels relative to its Compose host's own origin - the same coordinate
 * space [ComposeHostCaptureRasterizer] draws the host into - for cropping, as opposed to the
 * screen-absolute dp bounds used for the wireframe itself. Null if the node's bounds can't be read
 * or are degenerate, in which case the node is left with no visual content of its own rather than
 * risk cropping a meaningless region.
 */
@Suppress("ReturnCount") // Unattached and degenerate geometry both leave the node without a crop.
private fun hostRelativeBoundsPx(node: SemanticsNode, useLayoutCoordinates: Boolean = false): Rect? {
    val boundsInRoot = if (useLayoutCoordinates) layoutBoundsInRoot(node) ?: return null else node.boundsInRoot
    if (boundsInRoot.width <= 0f || boundsInRoot.height <= 0f) return null
    return Rect(
        boundsInRoot.left.roundToInt(),
        boundsInRoot.top.roundToInt(),
        boundsInRoot.right.roundToInt(),
        boundsInRoot.bottom.roundToInt()
    )
}

/**
 * Measured layout geometry, for drawings without semantics coordinates. Hairline Canvas nodes have zero
 * layout thickness but paint a physical pixel, so complete dp cells around it are cropped instead and
 * its bitmap is never stretched.
 */
// Attached coordinates and finite rounding, read in the same UI-thread traversal.
@Suppress("UnsafeThirdPartyFunctionCall", "ReturnCount")
private fun layoutBoundsInRoot(node: SemanticsNode): ComposeRect? {
    val coordinates = node.layoutInfo.coordinates
    if (!coordinates.isAttached) return null
    val size = coordinates.size
    if (size.width != 0 && size.height != 0) return coordinates.boundsInRoot()
    val position = coordinates.positionInRoot()
    val density = node.layoutInfo.density.density
    return ComposeRect(
        if (size.width == 0) floor((position.x - 1f) / density) * density else position.x,
        if (size.height == 0) floor((position.y - 1f) / density) * density else position.y,
        if (size.width == 0) ceil((position.x + 1f) / density) * density else position.x + size.width,
        if (size.height == 0) ceil((position.y + 1f) / density) * density else position.y + size.height
    )
}

/**
 * `graphicsLayer`'s `colorFilter` is a public [ColorFilter], but at this module's compiled-against
 * Compose UI version it has no public subtypes or introspection of its own - this bridges to the
 * real platform [android.graphics.ColorFilter] instead. Its
 * [android.graphics.ColorMatrixColorFilter.getColorMatrix] accessor requires API 26; older devices
 * skip color-matrix extraction.
 * A platform `BlendModeColorFilter`/`PorterDuffColorFilter` (tint) or
 * [android.graphics.LightingColorFilter] has no [CapturedModifier] equivalent and resolves to null.
 * Deliberately not unit-testable: `unitTests.isReturnDefaultValues = true` makes every real
 * [android.graphics.ColorMatrix]/[android.graphics.ColorMatrixColorFilter] method silently return
 * its default instead of actually storing/reporting a matrix, so a plain JVM unit test can never
 * observe real values through the genuine platform classes either way - kept as a single small,
 * directly inlined call instead of introducing a seam whose only purpose would be working around
 * that in tests. [resolveColorMatrixModifier], which this feeds, is the actual decision logic and
 * is fully unit-tested on its own, with plain [FloatArray] inputs.
 */
private fun platformColorMatrixValues(
    colorFilter: ColorFilter?,
    buildSdkVersionProvider: BuildSdkVersionProvider
): FloatArray? {
    if (!buildSdkVersionProvider.isAtLeastO) return null
    return (colorFilter?.asAndroidColorFilter() as? AndroidColorMatrixColorFilter)?.let { platformFilter ->
        val matrix = AndroidColorMatrix()
        platformFilter.getColorMatrix(matrix)
        matrix.getArray()
    }
}

private const val COLOR_MATRIX_SIZE = 20

/** [ColorMatrix.setToSaturation]'s red luminance weight - see [resolveSaturateValue]. */
private const val RED_LUMINANCE_WEIGHT = 0.213f

/** Row 1, column 0 - the off-diagonal "red" term [ColorMatrix.setToSaturation] writes, used to solve for its saturation value. */
private const val SATURATION_PROBE_INDEX = 5
private const val SATURATION_MATCH_EPSILON = 0.001f

/**
 * Turns a raw color matrix into the most specific [CapturedModifier] it matches -
 * [resolveSaturateValue] first, then [resolveBrightnessValue], falling back to the general
 * [CapturedModifier.ColorMatrix] - or null if [values] itself is null (not a color-matrix filter to
 * begin with).
 */
@Suppress("ReturnCount")
internal fun resolveColorMatrixModifier(values: FloatArray?): CapturedModifier? {
    if (values == null) return null
    resolveSaturateValue(values)?.let { return CapturedModifier.Saturate(it) }
    resolveBrightnessValue(values)?.let { return CapturedModifier.BrightnessBias(it) }
    return CapturedModifier.ColorMatrix(values.map { it.toDouble() })
}

/**
 * Compose has no dedicated saturation parameter - [ColorMatrix.setToSaturation] just builds a
 * well-known matrix shape from a single value. This reverses that: solves for the saturation value
 * implied by the matrix's own (1,0) cell, rebuilds the matrix Compose's own formula would produce
 * for that value, and only reports it as a saturation value if the two genuinely match - a custom
 * tint, a hand-built brightness shift, a YUV conversion, or any other matrix is correctly left to
 * [resolveBrightnessValue] or the general [CapturedModifier.ColorMatrix] instead.
 */
internal fun resolveSaturateValue(values: FloatArray): Double? {
    if (values.size != COLOR_MATRIX_SIZE) return null
    val sat = 1f - values[SATURATION_PROBE_INDEX] / RED_LUMINANCE_WEIGHT
    val candidate = ColorMatrix().apply { setToSaturation(sat) }
    val matches = candidate.values.indices.all { i ->
        abs(candidate.values[i] - values[i]) < SATURATION_MATCH_EPSILON
    }
    return sat.toDouble().takeIf { matches }
}

private const val BRIGHTNESS_OFFSET_INDEX = 4

/** Android's [android.graphics.ColorMatrix] translation terms operate on the 0-255 color range, not 0.0-1.0. */
private const val BRIGHTNESS_OFFSET_SCALE = 255f

/**
 * Compose has no dedicated brightness API either - mirrors [resolveSaturateValue]'s own approach,
 * hand-written rather than calling any Android/Compose API: a brightness-adjusted matrix is conventionally built as an
 * identity matrix with an equal constant added to the R/G/B translation terms (indices 4, 9, 14),
 * leaving alpha (index 19) untouched. This solves for the brightness implied by the matrix's own
 * (row 0, col 4) cell, rebuilds the matrix that value would produce, and only reports it as a
 * brightness value if the two genuinely match and the value stays within
 * [CapturedModifier.BrightnessBias]'s documented `-1.0..1.0` range - any other matrix is correctly
 * left to the general [CapturedModifier.ColorMatrix] instead.
 */
internal fun resolveBrightnessValue(values: FloatArray): Double? {
    if (values.size != COLOR_MATRIX_SIZE) return null
    val brightness = values[BRIGHTNESS_OFFSET_INDEX] / BRIGHTNESS_OFFSET_SCALE
    val candidate = brightnessColorMatrix(brightness)
    val matches = candidate.indices.all { i -> abs(candidate[i] - values[i]) < SATURATION_MATCH_EPSILON }
    return brightness.toDouble().takeIf { matches && brightness in -1f..1f }
}

@Suppress("MagicNumber") // A literal identity-plus-translation color matrix shape, not arbitrary constants.
private fun brightnessColorMatrix(brightness: Float): FloatArray {
    val offset = brightness * BRIGHTNESS_OFFSET_SCALE
    return floatArrayOf(
        1f, 0f, 0f, 0f, offset,
        0f, 1f, 0f, 0f, offset,
        0f, 0f, 1f, 0f, offset,
        0f, 0f, 0f, 1f, 0f
    )
}

/**
 * Isolates the actual host-`View.draw()`-then-crop mechanics so it can be substituted in tests -
 * mirrors `CapturedPixelFallbackMapper`'s own `ViewRasterizer` seam for the native path. [regions]
 * are in raw pixels relative to [hostView]'s own origin; the returned list has exactly one entry
 * per input region, in the same order, null where that specific crop failed. The host is drawn once, and only
 * where a region reads it: the regions cover a small part of the host, which a full draw would pay for.
 */
internal fun interface ComposeHostCaptureRasterizer {
    fun captureRegions(hostView: View, regions: List<Rect>, internalLogger: InternalLogger): List<Bitmap?>

    fun captureRegions(
        hostView: View,
        regions: List<Rect>,
        internalLogger: InternalLogger,
        shouldContinue: () -> Boolean
    ): List<Bitmap?> = captureRegions(hostView, regions, internalLogger)
}

internal class DefaultComposeHostCaptureRasterizer : ComposeHostCaptureRasterizer {
    private var scratch: WeakReference<Bitmap>? = null
    private var scratchInUse = false

    @Synchronized
    @Suppress("UnsafeThirdPartyFunctionCall") // Positive dimensions; failures are caught by rasterize.
    private fun acquire(width: Int, height: Int): Bitmap {
        // The weak, blank buffer is reclaimable under pressure. Nested captures get their own buffer.
        if (!scratchInUse && width.toLong() * height * ARGB_BYTES_PER_PIXEL <= MAX_REUSABLE_BITMAP_BYTES) {
            var current = scratch?.get()
            if (current == null || current.width != width || current.height != height) {
                current?.recycle()
                current = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                scratch = WeakReference(current)
            }
            scratchInUse = true
            return current
        }
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    }

    @Synchronized
    @Suppress("UnsafeThirdPartyFunctionCall") // Only this rasterizer owns and recycles the scratch bitmap.
    private fun release(bitmap: Bitmap) {
        if (bitmap === scratch?.get()) {
            // Do not retain pixels from a previous screen in the reusable buffer.
            bitmap.eraseColor(AndroidColor.TRANSPARENT)
            scratchInUse = false
        } else {
            bitmap.recycle()
        }
    }

    override fun captureRegions(hostView: View, regions: List<Rect>, internalLogger: InternalLogger): List<Bitmap?> =
        captureRegions(hostView, regions, internalLogger) { true }

    @Suppress("ReturnCount", "UnsafeThirdPartyFunctionCall") // Owned regions; skip bitmap work after expiry.
    override fun captureRegions(
        hostView: View,
        regions: List<Rect>,
        internalLogger: InternalLogger,
        shouldContinue: () -> Boolean
    ): List<Bitmap?> {
        if (!shouldContinue() ||
            regions.none { intersectsHost(it, hostView.width, hostView.height) }
        ) {
            return regions.map { null }
        }
        val clip = hostClipRects(regions, hostView.width, hostView.height)
        val hostBitmap = rasterize(hostView, internalLogger, clip) ?: return regions.map { null }
        return try {
            // One crop canvas and two temporary rectangles per batch, never shared with nested captures.
            val canvas = Canvas()
            val source = Rect()
            val destination = Rect()
            regions.map {
                if (shouldContinue()) {
                    cropSafely(hostBitmap, it, canvas, source, destination, internalLogger)
                } else {
                    null
                }
            }
        } finally {
            release(hostBitmap)
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun rasterize(view: View, internalLogger: InternalLogger, clip: List<Rect>): Bitmap? {
        if (view.width <= 0 || view.height <= 0) return null
        var acquired: Bitmap? = null
        var drawn = false
        return try {
            val bitmap = acquire(view.width, view.height)
            acquired = bitmap
            // Canvas failures propagate to the capture entry point; view.draw runs app code.
            @Suppress("UnsafeThirdPartyFunctionCall")
            val canvas = Canvas(bitmap)
            try {
                clipToRects(canvas, clip)
                @Suppress("UnsafeThirdPartyFunctionCall")
                view.draw(canvas)
                drawn = true
                bitmap
            } catch (e: Exception) {
                internalLogger.log(
                    InternalLogger.Level.WARN,
                    InternalLogger.Target.TELEMETRY,
                    { "Failed to rasterize Compose host for pixel-fallback capture" },
                    e,
                    onlyOnce = true
                )
                null
            }
        } finally {
            if (!drawn) acquired?.let { release(it) }
        }
    }

    @Suppress("UnsafeThirdPartyFunctionCall") // Owned rectangle set from dimensions clamped to the source bitmap.
    private fun cropSafely(
        bitmap: Bitmap,
        boundsPx: Rect,
        canvas: Canvas,
        source: Rect,
        destination: Rect,
        internalLogger: InternalLogger
    ): Bitmap? {
        source.set(
            boundsPx.left.coerceIn(0, bitmap.width),
            boundsPx.top.coerceIn(0, bitmap.height),
            boundsPx.right.coerceIn(0, bitmap.width),
            boundsPx.bottom.coerceIn(0, bitmap.height)
        )
        if (source.width() <= 0 || source.height() <= 0) return null
        return try {
            copyCrop(bitmap, canvas, source, destination)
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

    // Source is our own sRGB ARGB_8888 software bitmap; each crop owns independent pixels.
    @Suppress("UnsafeThirdPartyFunctionCall")
    private fun copyCrop(bitmap: Bitmap, canvas: Canvas, source: Rect, destination: Rect): Bitmap {
        val crop = Bitmap.createBitmap(source.width(), source.height(), Bitmap.Config.ARGB_8888)
        var copied = false
        try {
            crop.density = bitmap.density
            crop.setHasAlpha(bitmap.hasAlpha())
            crop.isPremultiplied = bitmap.isPremultiplied
            destination.set(0, 0, crop.width, crop.height)
            canvas.setBitmap(crop)
            canvas.drawBitmap(bitmap, source, destination, null)
            copied = true
            return crop
        } finally {
            // Detach before releasing either bitmap, including when a copy fails.
            canvas.setBitmap(null)
            if (!copied) crop.recycle()
        }
    }

    private companion object {
        const val ARGB_BYTES_PER_PIXEL = 4
        const val MAX_REUSABLE_BITMAP_BYTES = 16_777_216L // 16 MiB per rasterizer, weakly held.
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
