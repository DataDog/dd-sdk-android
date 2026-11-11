/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

@file:Suppress("TooManyFunctions") // Native traversal keeps its capture state and geometry helpers together.

package com.datadog.android.sessionreplay.internal.composition

import android.graphics.Color
import android.graphics.Outline
import android.graphics.Rect
import android.os.Build
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.ViewParent
import android.view.WindowManager
import android.webkit.WebView
import androidx.annotation.UiThread
import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.sessionreplay.composition.CapturedBounds
import com.datadog.android.internal.sessionreplay.composition.CapturedChild
import com.datadog.android.internal.sessionreplay.composition.CapturedIdentity
import com.datadog.android.internal.sessionreplay.composition.CapturedLayer
import com.datadog.android.internal.sessionreplay.composition.CapturedLayerKind
import com.datadog.android.internal.sessionreplay.composition.CapturedModifier
import com.datadog.android.internal.utils.isValidTapTarget
import com.datadog.android.sessionreplay.ImagePrivacy
import com.datadog.android.sessionreplay.R
import com.datadog.android.sessionreplay.TextAndInputPrivacy
import com.datadog.android.sessionreplay.TouchPrivacy
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedEmbeddedContentMapper
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedHiddenViewMapper
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedMappingContext
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedViewData
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedViewMapper
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedViewMapperRegistry
import com.datadog.android.sessionreplay.internal.composition.mapper.LegacyCapturedViewMapper
import com.datadog.android.sessionreplay.internal.composition.mapper.PendingViewMapping
import com.datadog.android.sessionreplay.internal.putTouchOverrideArea
import com.datadog.android.sessionreplay.internal.recorder.DefaultOptionSelectorDetector
import com.datadog.android.sessionreplay.internal.recorder.HeatmapIdentifierResolver
import com.datadog.android.sessionreplay.internal.recorder.ViewUtilsInternal
import com.datadog.android.sessionreplay.recorder.OptionSelectorDetector
import com.datadog.android.sessionreplay.utils.DefaultColorStringFormatter
import com.datadog.android.sessionreplay.utils.DefaultViewBoundsResolver
import com.datadog.android.sessionreplay.utils.DefaultViewIdentifierResolver
import com.datadog.android.sessionreplay.utils.DrawableToColorMapper
import com.datadog.android.sessionreplay.utils.GlobalBounds
import com.datadog.android.sessionreplay.utils.ViewBoundsResolver
import com.datadog.android.sessionreplay.utils.ViewIdentifierResolver
import java.util.IdentityHashMap
import kotlin.math.roundToInt

internal sealed interface WindowCopyResult {
    data class Present(
        val window: CapturedNativeWindow,
        val touchOverrideAreas: Map<Rect, TouchPrivacy>,
        val requiresTouchPrivacyCapture: Boolean = false
    ) : WindowCopyResult
    object Filtered : WindowCopyResult
    object Aborted : WindowCopyResult
}

/**
 * Copies one native window in a single UI-thread turn. Only this phase reads live Views; native
 * text styling and final clipping/layer construction operate on the copy on the construction executor.
 * Compose hosts contribute owned subtrees without traversing their native implementation children.
 * The iterative walk avoids call-stack limits without yielding between inconsistent UI states.
 */
internal class AndroidWindowTraversal(
    private val mapperRegistry: CapturedViewMapperRegistry,
    private val internalLogger: InternalLogger,
    private val textAndInputPrivacy: TextAndInputPrivacy,
    private val hiddenViewMapper: CapturedViewMapper<View> = CapturedHiddenViewMapper(),
    private val viewIdentifierResolver: ViewIdentifierResolver = DefaultViewIdentifierResolver,
    private val viewBoundsResolver: ViewBoundsResolver = DefaultViewBoundsResolver,
    drawableToColorMapper: DrawableToColorMapper = DrawableToColorMapper.getDefault(),
    private val viewUtilsInternal: ViewUtilsInternal = ViewUtilsInternal(),
    compositionHostDecomposer: CompositionHostDecomposer? = null,
    private val drawingOrderResolver: ViewGroupDrawingOrderResolver = ViewGroupDrawingOrderResolver(internalLogger),
    private val rootImagePrivacy: ImagePrivacy = ImagePrivacy.MASK_ALL,
    private val pixelCapture: ViewPixelCapture = ViewPixelCapture(internalLogger),
    private val foregroundCapture: ViewForegroundCapture =
        ViewForegroundCapture(internalLogger, pixelCapture = pixelCapture),
    private val optionSelectorDetector: OptionSelectorDetector = DefaultOptionSelectorDetector(),
    private val heatmapResolver: HeatmapIdentifierResolver? = null,
    private val embeddedContentMapper: CapturedEmbeddedContentMapper? = null,
    unclassifiedPixelCaptureUnavailableLabel: String? = null,
    sourceImageResources: CompositionSourceImageResources? = null,
    textResources: CompositionTextResources? = null
) {
    private val occlusionDetector = ViewOcclusionDetector(drawableToColorMapper, viewUtilsInternal, internalLogger)
    private val compositionHostCapture = compositionHostDecomposer?.let {
        CompositionHostCapture(
            it,
            internalLogger,
            unclassifiedPixelCaptureUnavailableLabel,
            sourceImageResources,
            textResources
        )
    }

    // Mapping contexts share these instead of allocating them per view; mappers call them on the UI thread.
    @Suppress("ThreadSafety")
    private val isOptionSelectorView: (ViewGroup) -> Boolean = {
        optionSelectorDetector.isOptionSelectorSafely(it, internalLogger)
    }

    // Custom mappers apply their own masking, which a raster of the view or an ancestor would bypass.
    @Suppress("ThreadSafety") // Called by the pixel capture during the same UI-thread traversal.
    private val hasCustomMapper: (View) -> Boolean = {
        (mapperRegistry.resolve(it) as? LegacyCapturedViewMapper<*>)?.collectTouchPrivacy == true
    }

    @UiThread
    fun traverseWindow(
        windowRoot: View,
        windowIdentity: CapturedIdentity,
        identityFactory: CapturedIdentityFactory,
        context: CaptureGenerationContext,
        viewUrl: String? = null
    ): WindowCopyResult = copyWindow(
        windowRoot,
        CopyState(
            windowRoot.resources.displayMetrics.density,
            windowIdentity,
            identityFactory,
            EffectivePrivacy(rootImagePrivacy, textAndInputPrivacy),
            context::shouldContinue,
            heatmapContext = viewUrl?.let { heatmapResolver?.beginTraversal(it) }
        ),
        context
    )

    @UiThread
    @Suppress("ReturnCount") // Expiry discards all work.
    private fun copyWindow(windowRoot: View, state: CopyState, context: CaptureGenerationContext): WindowCopyResult {
        @Suppress("UnsafeThirdPartyFunctionCall") // Empty UI-owned deque.
        val stack = ArrayDeque<WorkItem>()
        // A handoff can cross Compose transforms that this native walk cannot verify.
        @Suppress("UnsafeThirdPartyFunctionCall") // Unbounded UI-owned deque.
        stack.addLast(
            WorkItem(
                windowRoot,
                -1,
                clipToBounds = state.rootKind == CapturedLayerKind.WINDOW_ROOT,
                isGeometryReliable = state.rootKind == CapturedLayerKind.WINDOW_ROOT,
                inheritedPrivacy = state.rootPrivacy
            )
        )
        while (stack.size > 0) {
            if (!context.shouldContinue()) return WindowCopyResult.Aborted
            @Suppress("UnsafeThirdPartyFunctionCall") // Non-empty check above; synchronous ownership.
            val item = stack.removeLast()
            if (!tryVisit(item, state)) continue
            // Separate surfaces remain uncertain even inside a subtree omitted by sibling culling.
            state.isDrawingOrderReliable = state.isDrawingOrderReliable && item.view.sharesNativePaintOrder()
            collectTouchOverrideArea(item.view, state.touchOverrideAreas, internalLogger, state.shouldContinue)
            if (item.touchOnly) {
                captureTouchOnlyCustomMapper(item, state)
                (item.view as? ViewGroup)?.let {
                    pushTouchChildren(
                        it,
                        stack,
                        childPrivacy(it, resolveEffectivePrivacy(it, item.inheritedPrivacy, internalLogger))
                    )
                }
            } else {
                copyView(item, stack, state, context)
            }
        }
        if (!context.shouldContinue()) return WindowCopyResult.Aborted
        state.heatmapContext?.publish()
        return if (state.views.isEmpty()) {
            WindowCopyResult.Filtered
        } else {
            // Lists are owned by this copy and are never mutated after this handoff.
            WindowCopyResult.Present(
                CapturedNativeWindow(
                    state.density,
                    state.views,
                    state.isDrawingOrderReliable,
                    state.pendingPixelCaptures,
                    state.pendingMappings
                ).withWindowAttributes(windowRoot),
                state.touchOverrideAreas,
                state.requiresTouchPrivacyCapture
            )
        }
    }

    @UiThread
    private fun tryVisit(item: WorkItem, state: CopyState): Boolean {
        val view = item.view
        if (shouldFilterFromTraversal(view) ||
            !(view.parent isSameInstanceAs item.expectedParent)
        ) {
            return false
        }
        return state.visited.markVisited(view)
    }

    // Queued work belongs to one parent instance, even when distinct parents compare equal.
    private infix fun ViewParent?.isSameInstanceAs(other: ViewParent?): Boolean = this === other

    @UiThread
    @Suppress("LongMethod", "CyclomaticComplexMethod") // One pass reads every per-view value from the live View.
    private fun copyView(
        item: WorkItem,
        stack: ArrayDeque<WorkItem>,
        state: CopyState,
        context: CaptureGenerationContext
    ) {
        val view = item.view
        val hidden = view.getTag(R.id.datadog_hidden) == true
        val kind = resolveLayerKind(item, state, hidden)
        val identity = resolveIdentity(item, kind, state)
        // Read geometry once. Retain the original pixels for coverage and derive the same replay bounds.
        val hasTransform = ViewTransformResolver.hasSpatialTransform(view, item.inheritedScale)
        val transform = if (hasTransform) resolveTransform(view, item.inheritedTransform) else null
        val viewScale = transform?.uniformScale ?: 1f
        val requiresRaster = requiresRasterCapture(hasTransform, transform, kind)
        val pixels = if (hasTransform) transform?.pixelBounds else resolvePixelBounds(view, state.locationOnScreen)
        val bounds = resolveCapturedBounds(view, pixels, hasTransform, state.density)
        val ownPrivacy = resolveEffectivePrivacy(view, item.inheritedPrivacy, internalLogger)
        val heatmapIdentity = resolveHeatmapIdentity(view, item, state.heatmapContext)
        val isHost = isDecomposableHost(view, kind, hidden)
        val mappingContext = mappingContext(state, identity, bounds, ownPrivacy, viewScale, isHost)
        val mapper = mapperRegistry.resolve(view)
        val composition = if (isHost && canTryComposition(view, mapper, hasTransform)) {
            captureComposition(view, kind, mappingContext, state, context)
        } else {
            null
        }
        if (!context.shouldContinue()) return
        val viewData = captureViewData(item, mapper, mappingContext, hidden, requiresRaster, transform)
        val isUndecomposedHost = kind == CapturedLayerKind.COMPOSE_HOST && composition == null
        val nativeChildren = resolveNativeChildren(view, hidden, kind, composition, viewData)
        val clippingViewGroup = if (composition != null) view as? ViewGroup else nativeChildren
        val pixelPaddingClip = clippingViewGroup?.let { pixels?.paddingClip(it, transform) }
        val paddingClip = resolvePaddingClip(clippingViewGroup, pixelPaddingClip, state.density)
        val pixelClip = resolvePixelClip(view, pixels, transform)
        val clip = resolveExplicitClip(view, pixels, pixelClip, state.density, requiresRaster)
        val copied = CapturedNativeView(
            identity = identity,
            parentIndex = item.parentIndex,
            bounds = bounds,
            alpha = view.alpha.toDouble(),
            viewData = viewData,
            clipToBounds = item.clipToBounds,
            explicitClip = clip,
            childPaddingClip = paddingClip,
            pixelBounds = pixels,
            pixelClip = pixelClip,
            pixelChildPaddingClip = pixelPaddingClip,
            isGeometryReliable = view.hasReliableGeometry(kind, item.isGeometryReliable, hasTransform),
            kind = kind,
            composition = composition,
            foreground = captureForeground(view, mappingContext, viewData, hidden),
            viewScale = viewScale,
            permanentId = heatmapIdentity?.identifier?.rawValue,
            modifiers = captureNativeModifiers(view, bounds, state.density, internalLogger)
        )
        val index = state.views.size
        state.views += copied
        val isTouchOnly = hidden || isUndecomposedHost
        val childPath = heatmapIdentity?.viewPath ?: item.nodePath
        pushNativeChildren(
            view,
            nativeChildren,
            isTouchOnly,
            index,
            copied,
            transform,
            ownPrivacy,
            stack,
            state,
            childPath
        )
    }

    // The parent was resolved in this same UI turn, so the child's transform follows from it.
    @UiThread
    private fun resolveTransform(view: View, parentTransform: ViewTransform?): ViewTransform? {
        val parent = view.parent as? View
        return if (parentTransform != null && parent != null) {
            ViewTransformResolver.resolveChild(view, parent, parentTransform)
        } else {
            ViewTransformResolver.resolve(view)
        }
    }

    /**
     * A Compose host is walked through its composition. One without a decomposition also keeps its
     * embedded native views out of the replay: walking them would bypass the Compose privacy modifiers
     * around them.
     */
    private fun resolveNativeChildren(
        view: View,
        hidden: Boolean,
        kind: CapturedLayerKind,
        composition: CapturedComposition?,
        viewData: CapturedViewData
    ): ViewGroup? {
        val isComposeHost = kind == CapturedLayerKind.COMPOSE_HOST || composition != null
        return if (hidden || isComposeHost || viewData.isTerminal) null else view as? ViewGroup
    }

    @UiThread
    @Suppress("LongParameterList")
    private fun mappingContext(
        state: CopyState,
        identity: CapturedIdentity,
        bounds: CapturedBounds,
        privacy: EffectivePrivacy,
        viewScale: Float,
        isCompositionHost: Boolean
    ) = CapturedMappingContext(
        state.identityFactory,
        identity,
        state.density,
        bounds,
        imagePrivacy = privacy.imagePrivacy,
        textAndInputPrivacy = privacy.textAndInputPrivacy,
        pendingPixelCaptureSink = state.pendingPixelCaptureSink,
        isCompositionHost = isCompositionHost,
        viewScale = viewScale,
        hasOptionSelectorParent = privacy.hasOptionSelectorParent,
        shouldContinue = state.shouldContinue,
        pendingMappingSink = state.pendingMappingSink,
        isOptionSelector = isOptionSelectorView,
        customTouchPrivacySink = state.customTouchPrivacySink,
        hasCustomMapper = hasCustomMapper
    )

    /** A window whose root is itself a Compose host, such as a dialog or popup, is decomposed too. */
    @UiThread
    private fun isDecomposableHost(view: View, kind: CapturedLayerKind, hidden: Boolean): Boolean = when (kind) {
        CapturedLayerKind.COMPOSE_HOST -> true
        CapturedLayerKind.WINDOW_ROOT ->
            !hidden && isComposeHostByClassName(view) && compositionHostCapture?.canDecompose(view) == true
        else -> false
    }

    @UiThread
    private fun canTryComposition(view: View, mapper: CapturedViewMapper<View>, hasTransform: Boolean): Boolean =
        !hasTransform && embeddedContentMapper?.hasSlotId(view) != true && mapper !is LegacyCapturedViewMapper<*>

    /**
     * A slot-tagged view is never dropped for invisibility - it still needs an explicit hidden
     * [com.datadog.android.internal.sessionreplay.composition.CapturedWireframe.EmbeddedContent] placeholder (via [resolveMapper]/[CapturedEmbeddedContentMapper]),
     * not silent omission, mirroring legacy `TreeViewTraversal`'s own `embeddedMapper == null &&
     * isNotVisible` gate. System noise/secondary-display views are still dropped unconditionally.
     */
    @UiThread
    private fun shouldFilterFromTraversal(view: View): Boolean {
        val isSlotTagged = embeddedContentMapper?.hasSlotId(view) == true
        return (!isSlotTagged && viewUtilsInternal.isNotVisible(view)) ||
            viewUtilsInternal.isSystemNoise(view) ||
            viewUtilsInternal.isOnSecondaryDisplay(view)
    }

    /**
     * [isHidden] (privacy masking) always wins over slot tagging, matching legacy
     * `TreeViewTraversal`'s own priority - a privacy-hidden view is never exposed via an embedded
     * content placeholder either. Slot tagging otherwise takes priority over the type-based
     * [mapperRegistry]: it's orthogonal to a view's concrete class (any [View] subtype can carry the
     * tag), which [CapturedViewMapperRegistry]'s type-based dispatch can't express.
     */
    @UiThread
    private fun resolveMapper(view: View, isHidden: Boolean): CapturedViewMapper<View> = when {
        isHidden -> hiddenViewMapper
        embeddedContentMapper?.hasSlotId(view) == true -> embeddedContentMapper
        else -> mapperRegistry.resolve(view)
    }

    @UiThread
    private fun resolveHeatmapIdentity(
        view: View,
        item: WorkItem,
        heatmapContext: HeatmapIdentifierResolver.TraversalContext?
    ): HeatmapIdentifierResolver.HeatmapIdentity? = heatmapContext?.let {
        if ((view is ViewGroup && view.childCount > 0) || view.isValidTapTarget()) {
            it.resolveIdentity(view, item.nodePath, item.typeIndex)
        } else {
            null
        }
    }

    @UiThread
    private fun captureForeground(
        view: View,
        context: CapturedMappingContext,
        viewData: CapturedViewData,
        hidden: Boolean
    ): CapturedForeground? =
        if (hidden || viewData.isPixelFallbackTerminal) null else foregroundCapture.capture(view, context)

    private fun requiresRasterCapture(
        transformed: Boolean,
        transform: ViewTransform?,
        kind: CapturedLayerKind
    ): Boolean = transformed && (transform?.uniformScale == null || kind == CapturedLayerKind.COMPOSE_HOST)

    @UiThread
    private fun resolveCapturedBounds(
        view: View,
        pixels: GlobalBounds?,
        transformed: Boolean,
        density: Float
    ): CapturedBounds = when {
        pixels == null -> viewBoundsResolver.resolveViewGlobalBounds(view, density).toCaptured()
        transformed -> pixels.toTransformedReplayBounds(density)
        else -> pixels.toNormalizedBounds(density)
    }

    @UiThread
    private fun captureViewData(
        item: WorkItem,
        mapper: CapturedViewMapper<View>,
        context: CapturedMappingContext,
        hidden: Boolean,
        transformed: Boolean,
        transform: ViewTransform?
    ): CapturedViewData = when {
        hidden -> hiddenViewMapper.capture(item.view, context)
        embeddedContentMapper?.hasSlotId(
            item.view
        ) == true -> resolveMapper(item.view, false).capture(item.view, context)
        transformed -> CapturedViewData.Mapped(
            pixelCapture.captureTransformed(item.view, context, transform, item.clipToBounds)
        )
        else -> mapper.capture(item.view, context)
    }

    @UiThread
    private fun pushNativeChildren(
        view: View,
        children: ViewGroup?,
        isTouchOnly: Boolean,
        parentIndex: Int,
        parent: CapturedNativeView,
        parentTransform: ViewTransform?,
        inheritedPrivacy: EffectivePrivacy,
        stack: ArrayDeque<WorkItem>,
        state: CopyState,
        nodePath: List<String>
    ) {
        if (children != null) {
            pushChildren(children, parentIndex, parent, parentTransform, inheritedPrivacy, stack, state, nodePath)
        } else if ((isTouchOnly || parent.viewData.isTerminal) && view is ViewGroup) {
            // Content left out of the replay or baked into a terminal mapping still allows descendant touch
            // overrides; WebView internals remain opaque.
            pushTouchChildren(view, stack, childPrivacy(view, inheritedPrivacy))
        }
    }

    @UiThread
    private fun resolveLayerKind(item: WorkItem, state: CopyState, hidden: Boolean): CapturedLayerKind = when {
        item.parentIndex < 0 -> state.rootKind
        !hidden && canDecomposeHost(item.view) -> CapturedLayerKind.COMPOSE_HOST
        else -> CapturedLayerKind.NATIVE_VIEW
    }

    @UiThread
    private fun canDecomposeHost(view: View): Boolean = compositionHostCapture?.canDecompose(view) == true

    @UiThread
    private fun resolveIdentity(item: WorkItem, kind: CapturedLayerKind, state: CopyState): CapturedIdentity {
        if (item.parentIndex < 0) return state.rootIdentity
        val localId = viewIdentifierResolver.resolveViewId(item.view).toString()
        return if (kind == CapturedLayerKind.COMPOSE_HOST) {
            state.identityFactory.composeHost(state.windowIdentity, localId)
        } else {
            state.identityFactory.view(state.windowIdentity, localId)
        }
    }

    @UiThread
    private fun captureComposition(
        view: View,
        kind: CapturedLayerKind,
        mappingContext: CapturedMappingContext,
        state: CopyState,
        context: CaptureGenerationContext
    ): CapturedComposition? {
        // A root host has no host layer of its own, so its nodes are owned by a synthetic one.
        val rootHostIdentity = if (kind == CapturedLayerKind.WINDOW_ROOT) {
            state.identityFactory.composeHost(state.windowIdentity, ROOT_HOST_ID)
        } else {
            null
        }
        val capturedHost = compositionHostCapture?.capture(
            view = view,
            mappingContext = rootHostIdentity?.let { mappingContext.copy(ownerIdentity = it) } ?: mappingContext,
            shouldContinue = { context.shouldContinue() },
            copyNativeSubtree = { interopView, childIdentity, privacy ->
                copyNativeSubtree(
                    interopView,
                    childIdentity,
                    state,
                    privacy,
                    context
                )
            }
        ) ?: return null
        capturedHost.decomposition.touchOverrideAreas.forEach { (bounds, privacy) ->
            clipTouchOverrideArea(view, bounds, privacy, internalLogger, shouldContinue = state.shouldContinue)?.let {
                state.touchOverrideAreas.putTouchOverrideArea(it, privacy)
            }
        }
        state.pendingPixelCaptures += capturedHost.pixelCaptures
        for (copy in capturedHost.nativeCopies) {
            copy.touchOverrideAreas.forEach { (bounds, privacy) ->
                state.touchOverrideAreas.putTouchOverrideArea(bounds, privacy)
            }
            state.pendingPixelCaptures += copy.window.pendingPixelCaptures
            state.pendingMappings += copy.window.pendingMappings
            state.requiresTouchPrivacyCapture = state.requiresTouchPrivacyCapture || copy.requiresTouchPrivacyCapture
            state.isDrawingOrderReliable = state.isDrawingOrderReliable && copy.window.isDrawingOrderReliable
        }
        return CapturedComposition(
            result = rootHostIdentity?.let { capturedHost.decomposition.inHostLayer(it, mappingContext.bounds) }
                ?: capturedHost.decomposition,
            nativeSubtrees = capturedHost.nativeCopies.map { copy -> copy.window },
            contentIdentity = mappingContext.identityFactory.layer(mappingContext.ownerIdentity, "composition-content")
        )
    }

    /** Only copies live Views here; native subtree construction remains on the processing executor. */
    // Filtered/expired subtrees contribute nothing.
    @UiThread
    private fun copyNativeSubtree(
        view: View,
        identity: CapturedIdentity,
        outerState: CopyState,
        inheritedPrivacy: EffectivePrivacy,
        context: CaptureGenerationContext
    ): WindowCopyResult.Present? {
        val state = CopyState(
            outerState.density,
            outerState.windowIdentity,
            outerState.identityFactory,
            inheritedPrivacy,
            outerState.shouldContinue,
            rootIdentity = identity,
            rootKind = CapturedLayerKind.NATIVE_VIEW,
            // Inherit ancestor visits to prevent re-entry, but keep tentative handoffs isolated so
            // a null decomposition can still walk the same native children for touch overrides.
            visited = outerState.visited.child()
        )
        return copyWindow(view, state, context) as? WindowCopyResult.Present
    }

    @UiThread
    private fun resolvePixelBounds(view: View, location: IntArray): GlobalBounds? {
        if (viewBoundsResolver !== DefaultViewBoundsResolver) return null
        @Suppress("UnsafeThirdPartyFunctionCall") // Capture-owned coordinate array always has two entries.
        view.getLocationOnScreen(location)
        return GlobalBounds(location[0].toLong(), location[1].toLong(), view.width.toLong(), view.height.toLong())
    }

    @UiThread
    private fun resolvePaddingClip(
        children: ViewGroup?,
        pixels: GlobalBounds?,
        density: Float
    ): CapturedBounds? {
        if (pixels != null) return pixels.toNormalizedBounds(density)
        return if (children != null && children.clipToPadding && children.hasNonZeroPadding()) {
            viewBoundsResolver.resolveViewPaddedBounds(children, density).toCaptured()
        } else {
            null
        }
    }

    // Rounded outwards for a rasterized view, whose bitmap has the clip baked in, so that this never trims it.
    @UiThread
    private fun resolveExplicitClip(
        view: View,
        pixels: GlobalBounds?,
        clip: GlobalBounds?,
        density: Float,
        rasterized: Boolean
    ): CapturedBounds? = when {
        rasterized -> clip?.toTransformedReplayBounds(density)
        pixels != null -> clip?.toNormalizedClip(density)
        else -> view.clipBoundsOnScreen(density)
    }

    // A placeholder has no bitmap to bake the clip into, so every transformed view keeps its clip.
    @UiThread
    private fun resolvePixelClip(
        view: View,
        pixels: GlobalBounds?,
        transform: ViewTransform?
    ): GlobalBounds? = when {
        transform != null -> view.clipBounds?.let { transform.mapBoundingBox(it.toGlobalBounds()) }
        else -> pixels?.explicitClip(view)
    }

    @UiThread
    private fun pushChildren(
        viewGroup: ViewGroup,
        parentIndex: Int,
        parent: CapturedNativeView,
        parentTransform: ViewTransform?,
        inheritedPrivacy: EffectivePrivacy,
        stack: ArrayDeque<WorkItem>,
        state: CopyState,
        nodePath: List<String>
    ) {
        val drawingOrder = drawingOrderResolver.resolve(viewGroup)
        val childTypeIndices = IdentityHashMap<View, Int>()
        state.heatmapContext?.computeChildTypeIndices(viewGroup)?.let { indices ->
            for (i in indices.indices) viewGroup.getChildAt(i)?.let { childTypeIndices[it] = indices[i] }
        }
        state.isDrawingOrderReliable = state.isDrawingOrderReliable && drawingOrder.isReliable
        val childPrivacy = childPrivacy(viewGroup, inheritedPrivacy)
        val clipChildren = viewGroup.clipChildren
        val occluded = if (clipChildren) occlusionDetector.occludedChildIndices(drawingOrder) else emptySet()
        for (i in drawingOrder.children.indices.reversed()) {
            @Suppress("UnsafeThirdPartyFunctionCall") // Unbounded UI-owned deque.
            stack.addLast(
                WorkItem(
                    view = drawingOrder.children[i],
                    parentIndex = parentIndex,
                    clipToBounds = clipChildren,
                    touchOnly = i in occluded,
                    isGeometryReliable = parent.isGeometryReliable,
                    inheritedPrivacy = childPrivacy,
                    inheritedTransform = parentTransform,
                    nodePath = nodePath,
                    typeIndex = childTypeIndices[drawingOrder.children[i]] ?: 0
                )
            )
        }
    }

    // Occlusion affects drawing, not touch delivery: keep collecting tags throughout covered subtrees.
    @UiThread
    private fun pushTouchChildren(
        viewGroup: ViewGroup,
        stack: ArrayDeque<WorkItem>,
        inheritedPrivacy: EffectivePrivacy
    ) {
        if (viewGroup is WebView) return
        val children = drawingOrderResolver.resolve(viewGroup).children
        for (i in children.indices.reversed()) {
            @Suppress("UnsafeThirdPartyFunctionCall") // Unbounded UI-owned deque.
            stack.addLast(
                WorkItem(
                    children[i],
                    parentIndex = -1,
                    clipToBounds = false,
                    touchOnly = true,
                    inheritedPrivacy = inheritedPrivacy
                )
            )
        }
    }

    /** Custom touch rules may exist inside hidden or visually occluded native subtrees too. */
    @UiThread
    private fun captureTouchOnlyCustomMapper(item: WorkItem, state: CopyState) {
        val mapper = mapperRegistry.resolve(item.view)
        if (mapper !is LegacyCapturedViewMapper<*> || !mapper.collectTouchPrivacy) return
        @Suppress("UNCHECKED_CAST") // The registry checked that this mapper supports the view's class.
        val customMapper = mapper as LegacyCapturedViewMapper<View>
        val privacy = resolveEffectivePrivacy(item.view, item.inheritedPrivacy, internalLogger)
        customMapper.captureTouchPrivacy(
            item.view,
            CapturedMappingContext(
                state.identityFactory,
                state.windowIdentity,
                state.density,
                imagePrivacy = privacy.imagePrivacy,
                textAndInputPrivacy = privacy.textAndInputPrivacy,
                hasOptionSelectorParent = privacy.hasOptionSelectorParent,
                shouldContinue = state.shouldContinue,
                customTouchPrivacySink = state.customTouchPrivacySink
            )
        )
    }

    /** Descendants of an option selector keep their text out of pixel capture. */
    @UiThread
    private fun childPrivacy(viewGroup: ViewGroup, privacy: EffectivePrivacy): EffectivePrivacy =
        if (!privacy.hasOptionSelectorParent &&
            optionSelectorDetector.isOptionSelectorSafely(viewGroup, internalLogger)
        ) {
            privacy.copy(hasOptionSelectorParent = true)
        } else {
            privacy
        }

    @Suppress("LongParameterList")
    private class CopyState(
        val density: Float,
        val windowIdentity: CapturedIdentity,
        val identityFactory: CapturedIdentityFactory,
        val rootPrivacy: EffectivePrivacy,
        val shouldContinue: () -> Boolean,
        val rootIdentity: CapturedIdentity = windowIdentity,
        val rootKind: CapturedLayerKind = CapturedLayerKind.WINDOW_ROOT,
        val visited: VisitedViews = VisitedViews(),
        val heatmapContext: HeatmapIdentifierResolver.TraversalContext? = null
    ) {
        var isDrawingOrderReliable = true
        var requiresTouchPrivacyCapture = false
        val locationOnScreen = IntArray(2)
        val views = mutableListOf<CapturedNativeView>()
        val touchOverrideAreas = mutableMapOf<Rect, TouchPrivacy>()
        val pendingPixelCaptures = mutableListOf<PendingPixelCapture>()
        val pendingMappings = mutableListOf<PendingViewMapping>()

        // Shared by every view's mapping context in this copy; each appends to an owned, unbounded list.
        @Suppress("UnsafeThirdPartyFunctionCall")
        val pendingPixelCaptureSink = PendingPixelCaptureSink { pendingPixelCaptures.add(it) }

        @Suppress("UnsafeThirdPartyFunctionCall")
        val pendingMappingSink: (PendingViewMapping) -> Unit = { pendingMappings.add(it) }
        val customTouchPrivacySink: (Map<Rect, TouchPrivacy>?) -> Unit = { collectCustomTouchPrivacy(it) }

        /**
         * Only a failed mapper or one that reported areas makes the live refresh fail closed: the
         * refresh cannot rerun mapper code, and reported areas may move with the view after a redraw.
         * A mapper that reports areas only after a later state change is picked up by the next capture.
         */
        private fun collectCustomTouchPrivacy(areas: Map<Rect, TouchPrivacy>?) {
            if (areas != null && areas.isEmpty()) return
            requiresTouchPrivacyCapture = true
            val overrides = areas ?: mapOf(FULL_SCREEN_AREA to TouchPrivacy.HIDE)
            overrides.forEach { (rect, privacy) -> touchOverrideAreas.putTouchOverrideArea(rect, privacy) }
        }

        private companion object {
            val FULL_SCREEN_AREA = Rect(Int.MIN_VALUE, Int.MIN_VALUE, Int.MAX_VALUE, Int.MAX_VALUE)
        }
    }

    private data class WorkItem(
        val view: View,
        val parentIndex: Int,
        val clipToBounds: Boolean,
        val touchOnly: Boolean = false,
        val isGeometryReliable: Boolean = true,
        val expectedParent: ViewParent? = view.parent,
        val inheritedPrivacy: EffectivePrivacy = EffectivePrivacy(ImagePrivacy.MASK_ALL, TextAndInputPrivacy.MASK_ALL),
        val inheritedTransform: ViewTransform? = null,
        val nodePath: List<String> = emptyList(),
        val typeIndex: Int = 0
    ) {
        val inheritedScale: Float get() = inheritedTransform?.uniformScale ?: 1f
    }

    private companion object {
        const val ROOT_HOST_ID = "root-host"
    }
}

private fun CompositionHostDecomposeResult.inHostLayer(
    hostIdentity: CapturedIdentity,
    bounds: CapturedBounds?
) = CompositionHostDecomposeResult(
    rootChildren = listOf(CapturedChild.Layer(hostIdentity)),
    nodes = nodes + CapturedLayer(
        hostIdentity,
        CapturedLayerKind.COMPOSE_HOST,
        bounds ?: CapturedBounds(0, 0, 0, 0),
        rootChildren
    ),
    wireframes = wireframes,
    touchOverrideAreas = touchOverrideAreas
)

/** An unavailable custom detector must conservatively mask selectable inputs. */
@UiThread
@Suppress("TooGenericExceptionCaught") // Optional extensions must not crash application drawing.
internal fun OptionSelectorDetector.isOptionSelectorSafely(view: ViewGroup, internalLogger: InternalLogger): Boolean =
    try {
        isOptionSelector(view)
    } catch (e: Exception) {
        logSelectorFailure(internalLogger, e)
        true
    } catch (e: LinkageError) {
        logSelectorFailure(internalLogger, e)
        true
    }

private fun logSelectorFailure(internalLogger: InternalLogger, error: Throwable) {
    internalLogger.log(
        InternalLogger.Level.ERROR,
        InternalLogger.Target.TELEMETRY,
        { "Unable to detect an option selector" },
        error,
        onlyOnce = true
    )
}

/** Detects Compose hosts without a compile-time dependency on Compose. */
internal fun isComposeHostByClassName(view: View): Boolean {
    var type: Class<*>? = view.javaClass
    while (type != null) {
        val name = type.name
        if (name == "androidx.compose.ui.platform.ComposeView" ||
            name == "androidx.compose.ui.platform.AndroidComposeView" ||
            name == "androidx.compose.ui.platform.AbstractComposeView"
        ) {
            return true
        }
        type = type.superclass
    }
    return false
}

/**
 * Views visited by one copy. A tentative handoff sees its parents' visits without copying them; its own
 * stay isolated, so a failed decomposition can still traverse those views in its native fallback.
 */
private class VisitedViews(private val parent: VisitedViews? = null) {
    private val own = IdentityHashMap<View, Boolean>()

    @Suppress("UnsafeThirdPartyFunctionCall") // Owned identity map accepts this non-null key/value.
    fun markVisited(view: View): Boolean {
        if (isVisited(view)) return false
        own[view] = true
        return true
    }

    fun child(): VisitedViews = VisitedViews(this)

    @Suppress("UnsafeThirdPartyFunctionCall") // Owned identity map accepts this non-null key.
    private fun isVisited(view: View): Boolean = own.containsKey(view) || parent?.isVisited(view) == true
}

/** Explicit view clips apply to the view and its whole subtree, regardless of clipChildren. */
@UiThread
private fun View.clipBoundsOnScreen(screenDensity: Float): CapturedBounds? {
    val clip = clipBounds ?: return null
    val location = IntArray(2)
    @Suppress("UnsafeThirdPartyFunctionCall") // The coordinate array always has two entries.
    getLocationOnScreen(location)
    val inverseDensity = if (screenDensity == 0f) 1f else 1f / screenDensity
    val left = ((location[0].toLong() + clip.left) * inverseDensity).toLong()
    val top = ((location[1].toLong() + clip.top) * inverseDensity).toLong()
    val right = ((location[0].toLong() + clip.right) * inverseDensity).toLong()
    val bottom = ((location[1].toLong() + clip.bottom) * inverseDensity).toLong()
    return CapturedBounds(left, top, right - left, bottom - top)
}

// Android applies clipToPadding only when at least one padding edge is non-zero.
private fun ViewGroup.hasNonZeroPadding(): Boolean =
    paddingLeft != 0 || paddingTop != 0 || paddingRight != 0 || paddingBottom != 0

// The window-root outline is a common clip for every view in this window. Other outline clips,
// transforms and animations are uncertain coverage and disable culling for their descendants.
private fun View.hasStableGeometry(): Boolean =
    rotation == 0f && rotationX == 0f && rotationY == 0f && scaleX == 1f && scaleY == 1f &&
        translationX % 1f == 0f && translationY % 1f == 0f && animation == null

private fun GlobalBounds.toNormalizedBounds(screenDensity: Float): CapturedBounds {
    val inverseDensity = if (screenDensity == 0f) 1f else 1f / screenDensity
    return CapturedBounds(
        (x * inverseDensity).toLong(),
        (y * inverseDensity).toLong(),
        (width * inverseDensity).toLong(),
        (height * inverseDensity).toLong()
    )
}

private fun GlobalBounds.toNormalizedClip(screenDensity: Float): CapturedBounds {
    val inverseDensity = if (screenDensity == 0f) 1f else 1f / screenDensity
    val left = (x * inverseDensity).toLong()
    val top = (y * inverseDensity).toLong()
    val right = ((x + width) * inverseDensity).toLong()
    val bottom = ((y + height) * inverseDensity).toLong()
    return CapturedBounds(left, top, right - left, bottom - top)
}

private fun GlobalBounds.paddedBounds(view: View): GlobalBounds = GlobalBounds(
    x + view.paddingLeft,
    y + view.paddingTop,
    width - view.paddingLeft - view.paddingRight,
    height - view.paddingTop - view.paddingBottom
)

private fun GlobalBounds.explicitClip(view: View): GlobalBounds? = view.clipBounds?.let {
    GlobalBounds(x + it.left, y + it.top, it.right.toLong() - it.left, it.bottom.toLong() - it.top)
}

private fun Rect.toGlobalBounds() = GlobalBounds(left.toLong(), top.toLong(), width().toLong(), height().toLong())

private fun View.sharesNativePaintOrder(): Boolean = this !is SurfaceView && this !is TextureView

private fun View.hasReliableGeometry(
    kind: CapturedLayerKind,
    parentIsReliable: Boolean,
    transformed: Boolean
): Boolean = !transformed && parentIsReliable &&
    (kind == CapturedLayerKind.WINDOW_ROOT || !clipToOutline) && hasStableGeometry()

private fun GlobalBounds.paddingClip(view: ViewGroup, transform: ViewTransform?): GlobalBounds? {
    if (!view.clipToPadding || !view.hasNonZeroPadding()) return null
    return transform?.mapUniformBounds(
        GlobalBounds(
            view.paddingLeft.toLong(),
            view.paddingTop.toLong(),
            (view.width - view.paddingLeft - view.paddingRight).toLong(),
            (view.height - view.paddingTop - view.paddingBottom).toLong()
        )
    ) ?: paddedBounds(view)
}

private fun CapturedNativeWindow.withWindowAttributes(root: View) = copy(dimAmount = root.resolveDimAmount())

private fun View.resolveDimAmount(): Double {
    val parameters = layoutParams as? WindowManager.LayoutParams ?: return 0.0
    return if (parameters.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND != 0) {
        parameters.dimAmount.toDouble().coerceIn(0.0, 1.0)
    } else {
        0.0
    }
}

@UiThread
private fun captureNativeModifiers(
    view: View,
    bounds: CapturedBounds,
    density: Float,
    internalLogger: InternalLogger
): List<CapturedModifier> = listOfNotNull(
    resolveNativeClipModifier(nativeOutlineRadiusPx(view, internalLogger), bounds, density),
    resolveNativeShadowModifier(view, density)
)

/**
 * The corner radius of [view]'s outline in raw pixels, or null if [view] doesn't actually clip to a
 * rect/rounded-rect outline - either [View.getClipToOutline] is false (the outline, if any, is
 * shadow-only), the outline is an oval/path shape with no rect to read, or reading it isn't
 * supported below API 29, where [Outline.getRect]/[Outline.getRadius] became public - there is no
 * supported way to read an outline's shape back on earlier API levels. Deliberately not
 * unit-testable: `unitTests.isReturnDefaultValues = true` makes every real `Outline`/
 * [android.view.ViewOutlineProvider] method silently return its default instead of actually
 * storing/reporting a shape, so a plain JVM unit test can never observe real outline state through
 * the genuine Android classes either way - kept as a single small, directly inlined call instead of
 * introducing a seam whose only purpose would be working around that in tests.
 * [resolveNativeClipModifier], which this feeds, is the actual decision logic and is fully
 * unit-tested on its own, with a plain [Float]? input. [android.view.ViewOutlineProvider.getOutline]
 * is arbitrary app code and can throw; a failure here degrades to null, same as any other
 * unsupported outline shape, rather than aborting the capture.
 */
@Suppress("ReturnCount", "TooGenericExceptionCaught")
private fun nativeOutlineRadiusPx(view: View, internalLogger: InternalLogger): Float? {
    if (!view.clipToOutline || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
    val provider = view.outlineProvider ?: return null

    val outline = Outline()
    try {
        // Arbitrary third-party ViewOutlineProvider code; any throw is caught below.
        @Suppress("UnsafeThirdPartyFunctionCall")
        provider.getOutline(view, outline)
    } catch (e: Exception) {
        internalLogger.log(
            InternalLogger.Level.WARN,
            InternalLogger.Target.TELEMETRY,
            { "Failed to read ViewOutlineProvider outline for composition clip" },
            e,
            onlyOnce = true
        )
        return null
    }
    val isRect = outline.getRect(Rect())
    if (!isRect) return null
    return outline.radius
}

/**
 * A shadow-only outline, or an outline with no meaningful rounding, is skipped - a plain rectangle
 * has no visual effect the existing per-wireframe ancestor-bounds crop ([com.datadog.android.internal.sessionreplay.composition.CapturedClip]) doesn't
 * already provide, matching Compose's own `GranularComposeDecomposer.resolveClipModifier`. Stateless
 * - kept out of [AndroidWindowTraversal] itself to stay within [TooManyFunctions]'s budget.
 */
@Suppress("ReturnCount") // Each guard bails out at the point it's no longer worth a Clip modifier.
internal fun resolveNativeClipModifier(
    radiusPx: Float?,
    bounds: CapturedBounds,
    density: Float
): CapturedModifier.Clip? {
    if (radiusPx == null) return null
    val radius = (radiusPx / density).toDouble()
    if (radius <= 0.0) return null
    val clampedRadius = radius.coerceAtMost(minOf(bounds.width, bounds.height) / 2.0)
    return CapturedModifier.Clip(path = roundedRectPath(bounds.width, bounds.height, clampedRadius))
}

/**
 * A closed SVG path for a [width]x[height] rectangle with all four corners rounded by [radius].
 * Coordinates are local to the layer's own rectangle, per [CapturedModifier.Clip]'s wire contract.
 * [radius] is expected to already be clamped to at most half of the shorter side by the caller.
 * Mirrors `GranularComposeDecomposer`'s own `roundedRectPath` - duplicated rather than shared since
 * the two live in separate Gradle modules with no existing shared home for this kind of small,
 * platform-specific geometry helper.
 */
private fun roundedRectPath(width: Long, height: Long, radius: Double): String {
    val w = width.toDouble()
    val h = height.toDouble()
    return "M $radius,0 " +
        "L ${w - radius},0 A $radius,$radius 0 0 1 $w,$radius " +
        "L $w,${h - radius} A $radius,$radius 0 0 1 ${w - radius},$h " +
        "L $radius,$h A $radius,$radius 0 0 1 0,${h - radius} " +
        "L 0,$radius A $radius,$radius 0 0 1 $radius,0 Z"
}

/**
 * Android's elevation shadow is a geometric light-source simulation (see hwui/Skia's ambient+spot
 * shadow renderer), not a simple offset/blur formula - there is no principled way to derive
 * [CapturedModifier.Shadow]'s offset/radius from elevation directly. This instead looks up
 * Google's own published Material Design elevation table (the same one Material Components
 * Web/MUI use to replicate Android shadows in CSS), using only its dominant "key" (umbra) layer -
 * the table's penumbra/ambient layers and its spread parameter have no equivalent in
 * [CapturedModifier.Shadow]'s single-shadow model, so this is a visual approximation, not an exact
 * reconstruction. Skipped entirely for zero/negative Z - a flat view casts no shadow. Mirrors
 * `GranularComposeDecomposer`'s own `resolveShadowModifier` - duplicated rather than shared for the
 * same reason as [roundedRectPath].
 */
private fun resolveNativeShadowModifier(view: View, density: Float): CapturedModifier.Shadow? {
    val zPx = view.elevation + view.translationZ
    if (zPx <= 0f) return null
    val zDp = zPx / density
    val level = zDp.roundToInt().coerceIn(1, MAX_ELEVATION_DP)
    val (offsetYDp, blurDp) = MATERIAL_KEY_SHADOW_DP[level]
    return CapturedModifier.Shadow(
        color = shadowColorHex(nativeSpotShadowColor(view)),
        offsetX = 0.0,
        offsetY = offsetYDp,
        radius = blurDp
    )
}

/** [View.getOutlineSpotShadowColor] requires API 28 - defaults to black below that, matching the platform's own default. */
private fun nativeSpotShadowColor(view: View): Int =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) view.outlineSpotShadowColor else Color.BLACK

private fun shadowColorHex(colorInt: Int): String {
    // Color.alpha is pure bit-shift arithmetic (`color ushr 24`); it never throws.
    @Suppress("UnsafeThirdPartyFunctionCall")
    val existingAlpha = Color.alpha(colorInt)
    val alpha = (existingAlpha * SHADOW_KEY_OPACITY).roundToInt()
    return DefaultColorStringFormatter.formatColorAndAlphaAsHexString(colorInt, alpha)
}

private const val SHADOW_KEY_OPACITY = 0.2
private const val MAX_ELEVATION_DP = 24

/**
 * (offsetY, blurRadius) in dp per elevation level, 0-24 - the "key"/umbra layer only, from Google's
 * own Material Design elevation table (values from
 * https://github.com/material-components/material-components-web/blob/master/packages/mdc-elevation/_variables.scss,
 * also used by Material Components Web/MUI to replicate these shadows in CSS). offsetX is always 0
 * at every level; the table's spread parameter has no equivalent in [CapturedModifier.Shadow] and
 * is dropped. Index 0 is unused - [resolveNativeShadowModifier] never looks up a non-positive Z.
 */
@Suppress("MagicNumber") // Every value here is a literal reference-table entry, not an arbitrary constant.
private val MATERIAL_KEY_SHADOW_DP = listOf(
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
