/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.sessionreplay.composition.CapturedBounds
import com.datadog.android.internal.sessionreplay.composition.CapturedChild
import com.datadog.android.internal.sessionreplay.composition.CapturedClip
import com.datadog.android.internal.sessionreplay.composition.CapturedIdentity
import com.datadog.android.internal.sessionreplay.composition.CapturedLayer
import com.datadog.android.internal.sessionreplay.composition.CapturedLayerKind
import com.datadog.android.internal.sessionreplay.composition.CapturedWireframe
import com.datadog.android.internal.sessionreplay.composition.CompositionIdentityFactory
import com.datadog.android.internal.sessionreplay.composition.PixelResource
import com.datadog.android.internal.utils.CancellationAwareCallback
import com.datadog.android.sessionreplay.internal.recorder.obfuscator.StringObfuscator
import com.datadog.android.sessionreplay.internal.recorder.resources.ResourceResolver
import com.datadog.android.sessionreplay.internal.recorder.resources.ResourceResolverCallback
import com.datadog.android.sessionreplay.recorder.mapper.TextViewMapper
import com.datadog.android.sessionreplay.recorder.privacy.TextDetectionOutcome
import com.datadog.android.sessionreplay.recorder.privacy.TextDetector
import com.datadog.android.sessionreplay.recorder.wrappers.CanvasWrapper
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Resolves each [PendingPixelCapture] whose wireframe survived construction: text-region
 * masking (fails closed to a placeholder when text presence can't be verified), then hash/encode/
 * dedup/register via the existing [ResourceResolver] pipeline. Native captures replace only their
 * own wireframe and child references. A Compose owner can also carry structural fallback children:
 * resolution selects its pixel child alone, while failure retains those structural children.
 * Unselected fallback content is removed before validation and wire mapping.
 *
 * The [TextDetector] is optional third-party code, so neither its failures nor the data it reports can
 * leave a capture unresolved or upload unmasked pixels: a detector that throws before reporting a
 * result, or does not complete within [DETECTION_BUDGET_PERCENT] of the time left when processing
 * starts, resolves that capture to a placeholder, and the rest of the snapshot still completes. Only
 * the first result a detector reports counts, even if it throws afterwards. A detection that has no
 * chance of being used is not acted on: once the generation has expired or been accepted,
 * [CaptureGenerationContext] invalidates every [CaptureWorkToken] this processor created, and a result
 * arriving then is neither masked nor encoded. A cooperative detector can skip stale work or stop
 * between inference steps. A call that blocks still holds the thread processing the snapshot: the
 * timeout ends its capture and the captures waiting behind it, but the captures that skip
 * detection start when it returns, and the snapshot is dropped at the generation deadline if that is later.
 */
internal class PixelFallbackSnapshotProcessor(
    private val resourceResolver: ResourceResolver,
    private val textDetector: TextDetector?,
    private val internalLogger: InternalLogger,
    private val detectionTimeoutScheduler: CaptureTaskScheduler,
    private val canvasWrapper: CanvasWrapper = CanvasWrapper(internalLogger)
) : CapturedSnapshotProcessor {

    override fun process(
        request: SnapshotProcessingRequest,
        callback: SnapshotProcessingCallback
    ): CancellableCaptureWork {
        val snapshot = request.snapshot as CapturedFullSnapshot
        val pending = request.capturesInSnapshot()
        val identityFactory = request.identityFactory
        if (pending.isEmpty() || identityFactory == null) {
            callback.onProcessed(
                SnapshotProcessingResult.Completed(request.generation.id, snapshot)
            )
            return CancellableCaptureWork.NONE
        }

        val readableTextFallbackIds = snapshot.readableTextFallbackPixelIds(pending)
        val outcomes = ConcurrentHashMap<Long, PixelOutcome>()
        val remaining = AtomicInteger(pending.size)
        val onCaptureDone: () -> Unit = {
            if (remaining.decrementAndGet() == 0) finish(request, outcomes, callback)
        }

        val resolutions = pending.mapNotNull { capture ->
            val token = request.generation.createWorkToken()
            if (token == null) {
                onCaptureDone()
                return@mapNotNull null
            }
            val preferStructuralFallback = capture.wireframeIdentity.wireId in readableTextFallbackIds
            CaptureResolution(capture, identityFactory, token, preferStructuralFallback) { outcome ->
                if (token.isValid()) outcomes[capture.wireframeIdentity.wireId] = outcome
                token.complete()
                onCaptureDone()
            }
        }
        // Armed before any detector is called, so a call that blocks cannot stop the captures waiting for
        // detection from timing out.
        if (textDetector != null && remaining.get() > 0 && pending.any { !it.skipsTextDetection }) {
            scheduleDetectionTimeout(request.generation, resolutions)
        }
        resolutions.forEach { it.start() }

        return CancellableCaptureWork.NONE
    }

    // Left to run out once the captures are done: cancelling a task on the SDK's scheduled executor is
    // reported as an uncaught exception to the user and to telemetry. A late run finds nothing waiting.
    private fun scheduleDetectionTimeout(
        generation: CaptureGenerationContext,
        resolutions: List<CaptureResolution>
    ) {
        // Divided first: a generation without a practical deadline would overflow the product.
        val delayNs = generation.remainingBudgetNs() / PERCENT * DETECTION_BUDGET_PERCENT
        detectionTimeoutScheduler.schedule(delayNs) {
            resolutions.forEach { it.failClosedIfUndetected() }
        }
    }

    private fun finish(
        request: SnapshotProcessingRequest,
        outcomes: Map<Long, PixelOutcome>,
        callback: SnapshotProcessingCallback
    ) {
        val resolvedSnapshot = applyOutcomes(request.snapshot as CapturedFullSnapshot, outcomes)
        callback.onProcessed(SnapshotProcessingResult.Completed(request.generation.id, resolvedSnapshot))
    }

    private fun applyOutcomes(snapshot: CapturedFullSnapshot, outcomes: Map<Long, PixelOutcome>): CapturedFullSnapshot {
        if (outcomes.isEmpty()) return snapshot

        val wireframesById = snapshot.wireframes.associateBy { it.identity.wireId }.toMutableMap()
        val childRewrites = mutableMapOf<Long, CapturedIdentity>()
        val omittedWireIds = mutableSetOf<Long>()
        val alternatives = snapshot.pixelAlternatives(outcomes)

        outcomes.forEach { (wireId, outcome) ->
            val original = wireframesById[wireId] as? CapturedWireframe.Pixel ?: return@forEach
            when (outcome) {
                is PixelOutcome.Resolved -> {
                    wireframesById[wireId] = original.copy(
                        resource = PixelResource.Resolved(outcome.resourceId, MIME_TYPE_WEBP)
                    )
                }

                is PixelOutcome.Placeholder -> {
                    wireframesById.remove(wireId)
                    val bounds = outcome.bounds
                    if (alternatives.containsKey(wireId)) return@forEach
                    wireframesById[outcome.identity.wireId] = CapturedWireframe.PrivacyPlaceholder(
                        identity = outcome.identity,
                        bounds = bounds ?: original.bounds,
                        clip = if (bounds == null) original.clip else original.clipOver(bounds),
                        label = MASK_ALL_CONTENT_LABEL
                    )
                    childRewrites[wireId] = outcome.identity
                }

                is PixelOutcome.Omitted -> {
                    wireframesById.remove(wireId)
                    omittedWireIds += wireId
                }
            }
        }

        val layers = if (canReuseLayers(alternatives, childRewrites, omittedWireIds)) {
            snapshot.layers
        } else {
            snapshot.layers.map { layer ->
                val pixel = layer.children.firstOrNull { alternatives[it.identity.wireId] === layer }
                when (if (pixel == null) null else outcomes[pixel.identity.wireId]) {
                    is PixelOutcome.Resolved -> layer.copy(
                        children = layer.children.filter {
                            it === pixel
                        },
                        modifiers = emptyList()
                    )
                    is PixelOutcome.Placeholder, is PixelOutcome.Omitted -> layer.copy(
                        children = layer.children.filter {
                            it !==
                                pixel
                        }
                    )
                    null -> layer.withRewrittenChildren(childRewrites, omittedWireIds)
                }
            }
        }
        val selected = snapshot.copy(wireframes = wireframesById.values.toList(), layers = layers)
        return if (alternatives.isEmpty()) selected else selected.withoutUnreferencedContent()
    }

    private fun CapturedFullSnapshot.pixelAlternatives(outcomes: Map<Long, PixelOutcome>): Map<Long, CapturedLayer> {
        // Compose owners carry structural alternatives alongside their pixel child. Native owners
        // keep their existing child semantics. Selection happens before validation and wire mapping.
        return layers.filter { layer ->
            layer.kind == CapturedLayerKind.COMPOSE_NODE && layer.children.size > 1
        }.mapNotNull { layer ->
            layer.children.firstOrNull {
                it is CapturedChild.Wireframe && outcomes.containsKey(it.identity.wireId)
            }?.let { it.identity.wireId to layer }
        }.toMap()
    }

    private fun CapturedFullSnapshot.withoutUnreferencedContent(): CapturedFullSnapshot {
        val layersById = layers.associateBy { it.identity.wireId }
        val layerIds = mutableSetOf<Long>()
        val wireframeIds = mutableSetOf<Long>()
        val pending = root?.children?.toMutableList() ?: return this
        while (pending.isNotEmpty()) {
            when (val child = pending.removeAt(pending.lastIndex)) {
                is CapturedChild.Layer -> if (child.identity.wireId !in layerIds) {
                    layerIds += child.identity.wireId
                    layersById[child.identity.wireId]?.let { pending.addAll(it.children) }
                }
                is CapturedChild.Wireframe -> wireframeIds += child.identity.wireId
            }
        }
        return copy(
            layers = layers.filter { it.identity.wireId in layerIds },
            wireframes = wireframes.filter { it.identity.wireId in wireframeIds }
        )
    }

    private fun CapturedLayer.withRewrittenChildren(
        rewrites: Map<Long, CapturedIdentity>,
        omittedWireIds: Set<Long>
    ): CapturedLayer {
        val hasRewrite = children.any { child ->
            child is CapturedChild.Wireframe &&
                (child.identity.wireId in rewrites || child.identity.wireId in omittedWireIds)
        }
        if (!hasRewrite) return this
        return copy(
            children = children.mapNotNull { child ->
                when {
                    child !is CapturedChild.Wireframe -> child
                    child.identity.wireId in omittedWireIds -> null
                    else -> rewrites[child.identity.wireId]?.let { CapturedChild.Wireframe(it) } ?: child
                }
            }
        )
    }

    /**
     * Resolves one [PendingPixelCapture] to exactly one [PixelOutcome], whichever of the detector's
     * callback, a failure or the detection timeout comes first. Those race from different threads, so
     * [stage] is the only state and each of its changes is a single compare-and-set: whoever makes the
     * change owns the outcome.
     */
    private inner class CaptureResolution(
        private val capture: PendingPixelCapture,
        private val identityFactory: CompositionIdentityFactory,
        private val token: CaptureWorkToken,
        private val preferStructuralFallback: Boolean,
        private val onOutcome: (PixelOutcome) -> Unit
    ) {
        // A capture that skips detection has none to wait for, so the timeout never applies to it.
        @Suppress("UnsafeThirdPartyFunctionCall") // AtomicReference accepts this non-null stage.
        private val stage = AtomicReference(if (capture.skipsTextDetection) Stage.RESOLVING else Stage.PENDING)

        private lateinit var bitmap: Bitmap

        fun start() {
            if (!token.isValid()) {
                failClosed()
                return
            }
            val rendered = capture.bitmap ?: capture.renderBitmap?.invoke(token)
            if (rendered == null || !token.isValid()) {
                failClosed()
                return
            }
            bitmap = rendered
            val detector = textDetector
            when {
                !token.isValid() -> failClosed()
                capture.skipsTextDetection -> resolveBitmap()
                detector == null -> failClosed()
                else -> detect(detector)
            }
        }

        // Also ends a capture that has not started, so that it never calls the detector after the deadline.
        fun failClosedIfUndetected() {
            if (advance(Stage.PENDING, Stage.DONE) || advance(Stage.DETECTING, Stage.DONE)) {
                onOutcome(failedOutcome())
            }
        }

        private fun detect(detector: TextDetector) {
            if (!advance(Stage.PENDING, Stage.DETECTING)) return
            val called = guarded(DETECTION_FAILED_MESSAGE) {
                val onComplete = object : CancellationAwareCallback<TextDetectionOutcome> {
                    override fun shouldStop(): Boolean = !needsDetection()

                    override fun invoke(result: TextDetectionOutcome) {
                        onDetection(result)
                    }
                }
                detector.detectTextRegions(bitmap, onComplete)
            }
            if (called == null) failClosedIfUndetected()
        }

        private fun needsDetection(): Boolean = stage.get() == Stage.DETECTING && token.isValid()

        private fun onDetection(detection: TextDetectionOutcome) {
            if (!advance(Stage.DETECTING, Stage.RESOLVING)) {
                internalLogger.log(
                    level = InternalLogger.Level.WARN,
                    target = InternalLogger.Target.MAINTAINER,
                    messageBuilder = { IGNORED_DETECTION_MESSAGE },
                    onlyOnce = true
                )
                return
            }
            resolveDetection(detection)
        }

        private fun resolveDetection(detection: TextDetectionOutcome) {
            if (!token.isValid()) {
                failClosed()
                return
            }
            when (detection) {
                is TextDetectionOutcome.Unavailable -> failClosed()
                is TextDetectionOutcome.Detected ->
                    if (maskRegions(bitmap, detection.regions, preferStructuralFallback)) {
                        resolveBitmap()
                    } else {
                        failClosed()
                    }
            }
        }

        private fun resolveBitmap() {
            if (!token.isValid()) {
                failClosed()
                return
            }
            resourceResolver.resolveResourceIdFromBitmap(
                bitmap,
                object : ResourceResolverCallback {
                    override fun onSuccess(resourceId: String) {
                        resolve(PixelOutcome.Resolved(resourceId))
                    }

                    override fun onFailure() {
                        failClosed()
                    }
                }
            )
        }

        private fun failClosed() {
            resolve(failedOutcome())
        }

        private fun failedOutcome(): PixelOutcome = when (capture.failure) {
            PixelFailure.PLACEHOLDER -> PixelOutcome.Placeholder(
                identityFactory.placeholderWireframe(capture.ownerIdentity),
                capture.placeholderBounds
            )

            PixelFailure.OMIT -> PixelOutcome.Omitted()
        }

        private fun resolve(outcome: PixelOutcome) {
            @Suppress("UnsafeThirdPartyFunctionCall") // AtomicReference accepts this non-null stage.
            val previous = stage.getAndSet(Stage.DONE)
            if (previous != Stage.DONE) onOutcome(outcome)
        }

        @Suppress("UnsafeThirdPartyFunctionCall") // AtomicReference accepts these non-null stages.
        private fun advance(from: Stage, to: Stage): Boolean = stage.compareAndSet(from, to)
    }

    /**
     * Painted directly onto the pixels, pre-upload - never a separate overlay wireframe. False when
     * the pixels can't be painted on, in which case the bitmap must not be uploaded. The regions come
     * from the detector, so they are only read inside the guard.
     */
    private fun maskRegions(bitmap: Bitmap, regions: List<Rect>, rejectRedacted: Boolean): Boolean =
        guarded(MASKING_FAILED_MESSAGE) { paintRegions(bitmap, regions, rejectRedacted) } == true

    private fun paintRegions(bitmap: Bitmap, regions: List<Rect>, rejectRedacted: Boolean): Boolean = when {
        regions.isEmpty() -> true
        rejectRedacted -> false
        else -> drawRegions(bitmap, regions)
    }

    private fun drawRegions(bitmap: Bitmap, regions: List<Rect>): Boolean {
        val canvas = canvasWrapper.createCanvas(bitmap) ?: return false
        val paint = Paint().apply {
            color = Color.BLACK
            style = Paint.Style.FILL
        }
        regions.forEach { canvas.drawRect(it, paint) }
        return true
    }

    // Only for the optional detector and the data it hands over: its failures must fail closed.
    @Suppress("TooGenericExceptionCaught")
    private fun <T : Any> guarded(failureMessage: String, block: () -> T): T? = try {
        block()
    } catch (e: Exception) {
        logGuardedFailure(failureMessage, e)
        null
    } catch (e: LinkageError) {
        logGuardedFailure(failureMessage, e)
        null
    } catch (e: AssertionError) {
        logGuardedFailure(failureMessage, e)
        null
    }

    private fun logGuardedFailure(failureMessage: String, error: Throwable) {
        internalLogger.log(
            level = InternalLogger.Level.WARN,
            target = InternalLogger.Target.MAINTAINER,
            messageBuilder = { failureMessage },
            throwable = error,
            onlyOnce = true
        )
    }

    // The detection timeout may still end PENDING (detector not called yet) and DETECTING (result awaited).
    // RESOLVING has its result, or never needed one, and is left to encode; DONE has its outcome.
    private enum class Stage { PENDING, DETECTING, RESOLVING, DONE }

    private sealed interface PixelOutcome {
        data class Resolved(val resourceId: String) : PixelOutcome
        data class Placeholder(val identity: CapturedIdentity, val bounds: CapturedBounds?) : PixelOutcome

        class Omitted : PixelOutcome
    }

    internal companion object {
        // Detection gets this share of the time left when processing starts; the rest is for
        // encoding the captures that did resolve, and for completing the snapshot.
        internal const val DETECTION_BUDGET_PERCENT = 50L
        private const val PERCENT = 100L
        private const val MIME_TYPE_WEBP = "image/webp"
        private const val MASK_ALL_CONTENT_LABEL = "Image"
        internal const val DETECTION_FAILED_MESSAGE =
            "Text detection failed; the pixel capture is replaced by a placeholder"
        internal const val MASKING_FAILED_MESSAGE =
            "Painting the detected text regions failed; the pixel capture is replaced by a placeholder"
        internal const val IGNORED_DETECTION_MESSAGE =
            "Text detection completed more than once or too late; the extra result is ignored"
    }
}

private fun CapturedFullSnapshot.readableTextFallbackPixelIds(
    pending: List<PendingPixelCapture>
): Set<Long> {
    val pendingIds = pending.mapTo(mutableSetOf()) { it.wireframeIdentity.wireId }
    val candidateLayers = layers.filter { layer ->
        layer.kind == CapturedLayerKind.COMPOSE_NODE && layer.children.size > 1
    }
    if (candidateLayers.isEmpty()) return emptySet()
    val layersById = layers.associateBy { it.identity.wireId }
    val wireframesById = wireframes.associateBy { it.identity.wireId }
    val result = mutableSetOf<Long>()
    for (layer in candidateLayers) {
        val pixel = layer.children.firstOrNull {
            it is CapturedChild.Wireframe && it.identity.wireId in pendingIds
        } ?: continue
        if (hasReadableText(layer.children, pixel, layersById, wireframesById)) {
            result += pixel.identity.wireId
        }
    }
    return result
}

private fun hasReadableText(
    children: List<CapturedChild>,
    excluded: CapturedChild,
    layersById: Map<Long, CapturedLayer>,
    wireframesById: Map<Long, CapturedWireframe>
): Boolean {
    val visitedLayers = mutableSetOf<Long>()
    val stack = children.filter { it !== excluded }.toMutableList()
    while (stack.isNotEmpty()) {
        when (val child = stack.removeAt(stack.lastIndex)) {
            is CapturedChild.Wireframe -> {
                val wireframe = wireframesById[child.identity.wireId]
                if (wireframe is CapturedWireframe.Text && isReadableText(wireframe.text)) {
                    return true
                }
            }
            is CapturedChild.Layer -> if (child.identity.wireId !in visitedLayers) {
                visitedLayers += child.identity.wireId
                layersById[child.identity.wireId]?.let { stack.addAll(it.children) }
            }
        }
    }
    return false
}

private fun isReadableText(text: String): Boolean =
    text.isNotBlank() &&
        text != TextViewMapper.FIXED_INPUT_MASK &&
        text.any { it != StringObfuscator.CHARACTER_MASK && !Character.isWhitespace(it.code) }

private fun canReuseLayers(
    alternatives: Map<Long, CapturedLayer>,
    childRewrites: Map<Long, CapturedIdentity>,
    omittedWireIds: Set<Long>
): Boolean = alternatives.isEmpty() && childRewrites.isEmpty() && omittedWireIds.isEmpty()

// Construction drops occluded views' wireframes but keeps their pending captures.
private fun SnapshotProcessingRequest.capturesInSnapshot(): List<PendingPixelCapture> {
    if (pendingPixelCaptures.isEmpty()) return pendingPixelCaptures
    val pixelWireIds = (snapshot as CapturedFullSnapshot).wireframes
        .filterIsInstance<CapturedWireframe.Pixel>()
        .mapTo(mutableSetOf()) { it.identity.wireId }
    return pendingPixelCaptures.filter { it.wireframeIdentity.wireId in pixelWireIds }
}

// A clip is a set of offsets into the wireframe it is on, so the same visible area is expressed over other bounds.
private fun CapturedWireframe.clipOver(other: CapturedBounds): CapturedClip? {
    val left = bounds.x + (clip?.left ?: 0)
    val top = bounds.y + (clip?.top ?: 0)
    val right = bounds.x + bounds.width - (clip?.right ?: 0)
    val bottom = bounds.y + bounds.height - (clip?.bottom ?: 0)
    return ClipBounds(CapturedBounds(left, top, right - left, bottom - top)).clip(other)
}
