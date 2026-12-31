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
import androidx.collection.LruCache
import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.sessionreplay.composition.CapturedBounds
import com.datadog.android.internal.sessionreplay.composition.CapturedChild
import com.datadog.android.internal.sessionreplay.composition.CapturedClip
import com.datadog.android.internal.sessionreplay.composition.CapturedIdentity
import com.datadog.android.internal.sessionreplay.composition.CapturedLayer
import com.datadog.android.internal.sessionreplay.composition.CapturedWireframe
import com.datadog.android.internal.sessionreplay.composition.CompositionIdentityFactory
import com.datadog.android.internal.sessionreplay.composition.PixelResource
import com.datadog.android.internal.utils.CancellationAwareCallback
import com.datadog.android.sessionreplay.internal.recorder.resources.BitmapSignatureGenerator
import com.datadog.android.sessionreplay.internal.recorder.resources.ResourceResolver
import com.datadog.android.sessionreplay.internal.recorder.resources.ResourceResolverCallback
import com.datadog.android.sessionreplay.recorder.privacy.TextDetectionOutcome
import com.datadog.android.sessionreplay.recorder.privacy.TextDetector
import com.datadog.android.sessionreplay.recorder.wrappers.CanvasWrapper
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Masks and resolves pixel captures, falling back when text presence cannot be verified.
 * Late results may warm the cache without changing an already-completed capture.
 */
internal class PixelFallbackSnapshotProcessor(
    private val resourceResolver: ResourceResolver,
    private val textDetector: TextDetector?,
    private val internalLogger: InternalLogger,
    private val detectionTimeoutScheduler: CaptureTaskScheduler,
    private val recaptureTrigger: RecaptureTrigger,
    private val inFlightDetections: InFlightDetections,
    private val detectionAdmission: DetectionAdmission,
    private val signatureGenerator: BitmapSignatureGenerator = FullBitmapSignatureGenerator(),
    private val canvasWrapper: CanvasWrapper = CanvasWrapper(internalLogger)
) : CapturedSnapshotProcessor {

    @Suppress("UnsafeThirdPartyFunctionCall") // The size is positive.
    private val resolvedContent = LruCache<Long, String>(MAX_REMEMBERED_CONTENT_SIZE)

    @Suppress("UnsafeThirdPartyFunctionCall") // The size is positive.
    private val unverifiableContent = LruCache<Long, Boolean>(MAX_REMEMBERED_CONTENT_SIZE)

    // Preserve retry requests that arrive while another retry is pending.
    private val retryRecaptureLock = Any()
    private var retryRecaptureRequested = false
    private var retryRecaptureMissed = false
    private var lastRetryContent: Long? = null
    private val lastSettledCount = AtomicInteger(0)
    private val unsettledCapturesRemain = AtomicBoolean(false)

    // Late results share a recapture until the next snapshot starts.
    private val rememberedRecapturePending = AtomicBoolean(false)

    override fun process(
        request: SnapshotProcessingRequest,
        callback: SnapshotProcessingCallback
    ): CancellableCaptureWork {
        rememberedRecapturePending.set(false)
        val pending = request.capturesInSnapshot()
        detectionAdmission.snapshotStarted(pending.size)
        val identityFactory = request.identityFactory
        if (pending.isEmpty() || identityFactory == null) {
            if (pending.isEmpty()) {
                synchronized(retryRecaptureLock) {
                    retryRecaptureRequested = false
                    retryRecaptureMissed = false
                    lastRetryContent = null
                }
                lastSettledCount.set(0)
                unsettledCapturesRemain.set(false)
            }
            callback.onProcessed(
                SnapshotProcessingResult.Completed(request.generation.id, request.snapshot as CapturedFullSnapshot)
            )
            return CancellableCaptureWork.NONE
        }

        val outcomes = ConcurrentHashMap<Long, PixelOutcome>()
        val content = SnapshotContent(pending.size)
        val remaining = AtomicInteger(pending.size)
        val onCaptureDone: () -> Unit = {
            if (remaining.decrementAndGet() == 0) finish(request, outcomes, content, callback)
        }

        val resolutions = pending.mapNotNull { capture ->
            val token = request.generation.createWorkToken()
            if (token == null) {
                onCaptureDone()
                return@mapNotNull null
            }
            CaptureResolution(capture, identityFactory, token, content) { outcome ->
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

    private fun requestRetryRecapture() {
        val request = synchronized(retryRecaptureLock) {
            if (retryRecaptureRequested) {
                retryRecaptureMissed = true
                false
            } else {
                retryRecaptureRequested = true
                true
            }
        }
        if (request) recaptureTrigger.requestRecapture()
    }

    private fun allowRetryRecapture(retryForProgress: Boolean) {
        val request = synchronized(retryRecaptureLock) {
            val retry = retryRecaptureMissed || retryForProgress
            retryRecaptureRequested = retry
            retryRecaptureMissed = false
            retry
        }
        if (request) recaptureTrigger.requestRecapture()
    }

    private fun finish(
        request: SnapshotProcessingRequest,
        outcomes: Map<Long, PixelOutcome>,
        content: SnapshotContent,
        callback: SnapshotProcessingCallback
    ) {
        if (request.generation.isActive()) {
            var settled = 0
            var retryable = 0
            outcomes.values.forEach { outcome ->
                when (outcome.state) {
                    OutcomeState.SETTLED -> settled++
                    OutcomeState.RETRYABLE -> retryable++
                    OutcomeState.NON_RETRYABLE -> Unit
                }
            }
            unsettledCapturesRemain.set(retryable > 0)
            val progressed = settled > lastSettledCount.getAndSet(settled)
            val changed = synchronized(retryRecaptureLock) {
                val signature = content.signature()
                val changed = signature != null && signature != lastRetryContent
                if (signature != null) lastRetryContent = signature
                changed
            }
            val detectedChangedContent = changed && content.hasNewResult.get()
            if (detectedChangedContent || progressed || retryable == 0) {
                allowRetryRecapture(retryForProgress = settled > 0 && retryable > 0)
            } else if (settled > 0) {
                requestRetryRecapture()
            }
        }
        val resolvedSnapshot = applyOutcomes(request.snapshot as CapturedFullSnapshot, outcomes)
        callback.onProcessed(SnapshotProcessingResult.Completed(request.generation.id, resolvedSnapshot))
    }

    private fun applyOutcomes(snapshot: CapturedFullSnapshot, outcomes: Map<Long, PixelOutcome>): CapturedFullSnapshot {
        if (outcomes.isEmpty()) return snapshot

        val wireframesById = snapshot.wireframes.associateBy { it.identity.wireId }.toMutableMap()
        val childRewrites = mutableMapOf<Long, CapturedIdentity>()
        val omittedWireIds = mutableSetOf<Long>()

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

        val layers = if (childRewrites.isEmpty() && omittedWireIds.isEmpty()) {
            snapshot.layers
        } else {
            snapshot.layers.map { it.withRewrittenChildren(childRewrites, omittedWireIds) }
        }

        return snapshot.copy(wireframes = wireframesById.values.toList(), layers = layers)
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

    @Suppress("TooManyFunctions") // The steps of one capture's resolution, which share its state.
    private inner class CaptureResolution(
        private val capture: PendingPixelCapture,
        private val identityFactory: CompositionIdentityFactory,
        private val token: CaptureWorkToken,
        private val content: SnapshotContent,
        onOutcome: (PixelOutcome) -> Unit
    ) : InFlightDetections.Follower {
        // A capture that skips detection has none to wait for, so the timeout never applies to it.
        @Suppress("UnsafeThirdPartyFunctionCall") // AtomicReference accepts this non-null stage.
        private val stage = AtomicReference(if (capture.skipsTextDetection) Stage.RESOLVING else Stage.PENDING)
        private val detectionReported = AtomicBoolean(false)

        private lateinit var bitmap: Bitmap

        // Only the thread entering DONE accesses this receiver, which otherwise retains the whole snapshot.
        private var onOutcome: ((PixelOutcome) -> Unit)? = onOutcome

        @Volatile
        private var started: InFlightDetections.Detection? = null

        @Volatile
        private var waitingFor: InFlightDetections.Detection? = null

        @Volatile
        private var followedSignature: Long? = null

        fun start() {
            val rendered = resolveInputBitmap() ?: return
            bitmap = rendered
            val detector = textDetector
            when {
                capture.skipsTextDetection -> if (token.isValid()) {
                    content.record(capture.wireframeIdentity.wireId, signature = null)
                    encode(signature = null, forThisCapture = true)
                } else {
                    failClosed()
                }

                detector == null -> {
                    content.record(capture.wireframeIdentity.wireId, signature = null)
                    failClosed(OutcomeState.NON_RETRYABLE)
                }
                else -> detect(detector)
            }
        }

        private fun resolveInputBitmap(): Bitmap? {
            capture.bitmap?.let { return it }
            val deferred = if (token.isValid()) capture.renderBitmap?.invoke(token) else null
            return when {
                !token.isValid() -> {
                    failClosed()
                    null
                }

                deferred == null -> {
                    content.record(capture.wireframeIdentity.wireId, signature = null)
                    failClosed(OutcomeState.NON_RETRYABLE)
                    null
                }

                else -> deferred
            }
        }

        fun failClosedIfUndetected() {
            if (advance(Stage.PENDING, Stage.DONE) || advance(Stage.DETECTING, Stage.DONE)) {
                waitingFor?.unfollow(this)
                deliver(failedOutcome())
            }
        }

        override fun onEnded(resourceId: String?) {
            if (!advance(Stage.DETECTING, Stage.RESOLVING)) return
            if (resourceId != null && token.isValid()) {
                content.hasNewResult.set(true)
                resolve(PixelOutcome.Resolved(resourceId))
            } else if (token.isValid() && isUnverifiable(followedSignature)) {
                content.hasNewResult.set(true)
                failClosed(OutcomeState.SETTLED)
            } else {
                failClosed()
            }
        }

        // Expired captures can still warm the cache; sign the pixels before masking mutates them.
        private fun detect(detector: TextDetector) {
            advance(Stage.PENDING, Stage.DETECTING)
            if (guarded(DETECTION_FAILED_MESSAGE) { detector.canDetect(bitmap.width, bitmap.height) } != true) {
                content.record(capture.wireframeIdentity.wireId, signature = null)
                failClosed(OutcomeState.NON_RETRYABLE)
                return
            }
            val signature = signatureGenerator.generateSignature(bitmap)
            content.record(capture.wireframeIdentity.wireId, signature)

            @Suppress("UnsafeThirdPartyFunctionCall") // The caches are bounded and their keys are never null.
            val remembered = signature?.let { resolvedContent.get(it) }

            when {
                remembered != null ->
                    if (advance(Stage.DETECTING, Stage.RESOLVING)) resolve(PixelOutcome.Resolved(remembered))

                isUnverifiable(signature) -> failClosed(OutcomeState.SETTLED)

                signature != null && !detectionAdmission.admits(signature) -> failClosed(OutcomeState.NON_RETRYABLE)

                signature == null || startsDetection(signature) -> callDetector(detector, signature)
            }
        }

        private fun callDetector(detector: TextDetector, signature: Long?) {
            val detectorReturned = AtomicBoolean(false)
            val called = guarded(DETECTION_FAILED_MESSAGE) {
                val onComplete = object : CancellationAwareCallback<TextDetectionOutcome> {
                    override fun shouldStop(): Boolean = signature == null && !needsDetection()

                    override fun invoke(result: TextDetectionOutcome) {
                        onDetection(result, signature, ranToTheEnd = detectorReturned.get())
                    }
                }
                detector.detectTextRegions(bitmap, onComplete)
            }
            detectorReturned.set(true)
            if (called == null) {
                if (!detectionReported.get()) started?.end(resourceId = null)
                failClosedIfUndetected()
            }
        }

        private fun startsDetection(signature: Long): Boolean {
            followedSignature = signature
            return when (val joined = inFlightDetections.join(signature, this)) {
                is InFlightDetections.Joined.Leads -> {
                    started = joined.detection
                    true
                }

                is InFlightDetections.Joined.Follows -> {
                    waitingFor = joined.detection
                    if (stage.get() == Stage.DONE) joined.detection.unfollow(this)
                    false
                }
            }
        }

        private fun needsDetection(): Boolean = stage.get() == Stage.DETECTING && token.isValid()

        private fun onDetection(detection: TextDetectionOutcome, signature: Long?, ranToTheEnd: Boolean) {
            if (!detectionReported.compareAndSet(false, true)) {
                internalLogger.log(
                    level = InternalLogger.Level.WARN,
                    target = InternalLogger.Target.MAINTAINER,
                    messageBuilder = { IGNORED_DETECTION_MESSAGE },
                    onlyOnce = true
                )
                return
            }
            if (detection is TextDetectionOutcome.Unverifiable && signature != null) {
                @Suppress("UnsafeThirdPartyFunctionCall") // The cache is bounded; neither argument is null.
                unverifiableContent.put(signature, true)
                content.hasNewResult.set(true)
            }
            if (advance(Stage.DETECTING, Stage.RESOLVING) && token.isValid()) {
                resolveDetection(detection, signature)
            } else {
                failClosed()
                remember(detection, signature)
            }
            // Async failures may free a slot; successful results request recapture after encoding.
            if (ranToTheEnd && detection !is TextDetectionOutcome.Detected && unsettledCapturesRemain.get()) {
                requestRetryRecapture()
            }
        }

        private fun resolveDetection(detection: TextDetectionOutcome, signature: Long?) {
            when (detection) {
                is TextDetectionOutcome.Unavailable -> failDetection()
                is TextDetectionOutcome.Unverifiable -> failDetection(
                    if (signature != null) OutcomeState.SETTLED else OutcomeState.NON_RETRYABLE
                )

                is TextDetectionOutcome.Detected ->
                    if (maskRegions(bitmap, detection.regions)) {
                        encode(signature, forThisCapture = true)
                    } else {
                        failDetection()
                    }
            }
        }

        private fun remember(detection: TextDetectionOutcome, signature: Long?) {
            if (signature != null && detection is TextDetectionOutcome.Detected &&
                maskRegions(bitmap, detection.regions)
            ) {
                encode(signature, forThisCapture = false)
            } else {
                started?.end(resourceId = null)
            }
        }

        private fun encode(signature: Long?, forThisCapture: Boolean) {
            if (signature == null && !token.isValid()) {
                started?.end(resourceId = null)
                if (forThisCapture) failClosed()
                return
            }
            resourceResolver.resolveResourceIdFromBitmap(
                bitmap,
                object : ResourceResolverCallback {
                    override fun onSuccess(resourceId: String) {
                        if (signature != null) {
                            @Suppress("UnsafeThirdPartyFunctionCall") // The cache is bounded; neither argument is null.
                            resolvedContent.put(signature, resourceId)
                        }
                        if (forThisCapture && signature != null) content.hasNewResult.set(true)
                        started?.end(resourceId)
                        if (forThisCapture) {
                            resolve(PixelOutcome.Resolved(resourceId))
                        } else if (rememberedRecapturePending.compareAndSet(false, true)) {
                            recaptureTrigger.requestRecapture()
                        }
                    }

                    override fun onFailure() {
                        started?.end(resourceId = null)
                        if (forThisCapture) failClosed()
                    }
                }
            )
        }

        private fun isUnverifiable(signature: Long?): Boolean {
            if (signature == null) return false
            @Suppress("UnsafeThirdPartyFunctionCall") // The cache is bounded and the key is non-null.
            return unverifiableContent.get(signature) != null
        }

        private fun failDetection(state: OutcomeState = OutcomeState.RETRYABLE) {
            failClosed(state)
            started?.end(resourceId = null)
        }

        private fun failClosed(state: OutcomeState = OutcomeState.RETRYABLE) {
            resolve(failedOutcome(state))
        }

        private fun failedOutcome(state: OutcomeState = OutcomeState.RETRYABLE): PixelOutcome =
            when (capture.failure) {
                PixelFailure.PLACEHOLDER -> PixelOutcome.Placeholder(
                    identityFactory.placeholderWireframe(capture.ownerIdentity),
                    capture.placeholderBounds,
                    state
                )

                PixelFailure.OMIT -> PixelOutcome.Omitted(state)
            }

        private fun resolve(outcome: PixelOutcome) {
            @Suppress("UnsafeThirdPartyFunctionCall") // AtomicReference accepts this non-null stage.
            val previous = stage.getAndSet(Stage.DONE)
            if (previous != Stage.DONE) deliver(outcome)
        }

        private fun deliver(outcome: PixelOutcome) {
            val receiver = onOutcome ?: return
            onOutcome = null
            receiver(outcome)
        }

        @Suppress("UnsafeThirdPartyFunctionCall") // AtomicReference accepts these non-null stages.
        private fun advance(from: Stage, to: Stage): Boolean = stage.compareAndSet(from, to)
    }

    /**
     * Painted directly onto the pixels, pre-upload - never a separate overlay wireframe. False when
     * the pixels can't be painted on, in which case the bitmap must not be uploaded. The regions come
     * from the detector, so they are only read inside the guard.
     */
    private fun maskRegions(bitmap: Bitmap, regions: List<Rect>): Boolean =
        guarded(MASKING_FAILED_MESSAGE) { paintRegions(bitmap, regions) } == true

    private fun paintRegions(bitmap: Bitmap, regions: List<Rect>): Boolean =
        regions.isEmpty() || drawRegions(bitmap, regions)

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

    // A timeout can finish before signing; incomplete content must not reopen the retry gate.
    private class SnapshotContent(private val captureCount: Int) {
        val hasNewResult = AtomicBoolean(false)
        private var combined = captureCount.toLong()
        private val recorded = AtomicInteger(0)

        fun record(wireId: Long, signature: Long?) {
            // Captures start serially; observing every record publishes the combined value to completion threads.
            combined = (combined * HASH_MULTIPLIER + wireId) * HASH_MULTIPLIER + (signature ?: Long.MIN_VALUE)
            recorded.incrementAndGet()
        }

        fun signature(): Long? = if (recorded.get() == captureCount) combined else null

        private companion object {
            const val HASH_MULTIPLIER = 31L
        }
    }

    private enum class OutcomeState { SETTLED, RETRYABLE, NON_RETRYABLE }

    private sealed interface PixelOutcome {
        val state: OutcomeState

        data class Resolved(val resourceId: String) : PixelOutcome {
            override val state: OutcomeState get() = OutcomeState.SETTLED
        }
        data class Placeholder(
            val identity: CapturedIdentity,
            val bounds: CapturedBounds?,
            override val state: OutcomeState = OutcomeState.RETRYABLE
        ) : PixelOutcome

        class Omitted(override val state: OutcomeState = OutcomeState.RETRYABLE) : PixelOutcome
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
            "Text detection completed more than once; the extra result is ignored"

        private const val MAX_REMEMBERED_CONTENT_SIZE = 200
    }
}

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
