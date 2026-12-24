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
 * Resolves each [PendingPixelCapture] whose wireframe survived construction: text-region
 * masking (fails closed to a placeholder when text presence can't be verified), then hash/encode/
 * dedup/register via the existing [ResourceResolver] pipeline. Only ever replaces the exact
 * wireframes/child-references its own pending captures produced - everything else in the snapshot
 * passes through untouched.
 *
 * The [TextDetector] is optional third-party code, so neither its failures nor the data it reports can
 * leave a capture unresolved or upload unmasked pixels: a detector that throws before reporting a
 * result, or does not complete within [DETECTION_BUDGET_PERCENT] of the time left when processing
 * starts, resolves that capture to a placeholder, and the rest of the snapshot still completes. Only
 * the first result a detector reports counts, even if it throws afterwards. A cooperative detector can
 * stop when the capture has expired and its result cannot be cached. A call that blocks
 * holds the thread processing the snapshot: the timeout still ends it and the captures waiting behind
 * it, but the captures that skip detection start when it returns, and the snapshot is dropped at the
 * generation deadline if that is later.
 *
 * A result that its capture can no longer use never reaches the snapshot: once the generation has
 * expired or been accepted, [CaptureGenerationContext] invalidates every [CaptureWorkToken] this
 * processor created, and a capture that was given its placeholder keeps it. Such a result is still
 * masked and encoded, only to be remembered.
 *
 * Each resource that was encoded after masking is remembered by the [signatureGenerator] signature of
 * the pixels it came from, so that a later capture of the same pixels takes it without detecting
 * again. The signature must cover every pixel, as a hit stands in for the capture: it never encodes
 * the pixels it replaces, so a change that the signature missed shows the earlier masked pixels
 * instead of exposing text. When a result is remembered too late for its own capture, a recapture is
 * requested through [recaptureTrigger] so that the next capture uses it, and the results remembered
 * before that capture starts share it. These recaptures cannot keep the processor capturing: a result
 * is remembered only for pixels that an earlier capture had, and the next capture of them takes it
 * without detecting.
 *
 * A partial snapshot that settles more captures than the last one requests a recapture, so captures
 * turned away for want of a detector slot get another turn after detections free capacity.
 * Resolved resources and remembered unverifiable decisions both settle a capture.
 * A detection that reports no result after the detector returned may also have freed a slot of the detector:
 * its recognition ended, unless the detector timed out while it still runs. So while the last snapshot
 * had captures still needing detection it asks for a recapture too: the captures turned away for want of a
 * slot get another turn, and are turned away again if that slot is still held. Such a recapture is
 * requested once, and further ones wait for a snapshot in which every capture settled or more captures
 * settled than in the snapshot before, or changed pixels produce a newly remembered result. A detector
 * that keeps failing therefore cannot keep the processor
 * capturing, while content that needs several rounds of detection gets them. A recapture asked for in the
 * meantime goes out then.
 *
 * Captures of the same pixels share a detection. While one runs, another capture of those pixels
 * waits for its result instead of starting a new one, even if the detection began for an earlier
 * snapshot, and takes the resource that it resolved to. A capture that gives up waiting keeps its
 * placeholder, and the detection goes on to be remembered.
 *
 * A capture whose time ran out before its turn comes keeps its placeholder, and still detects when
 * its turn comes, only to remember the result: otherwise the captures behind a slow one would never
 * be detected, and a screen that does not change would keep its placeholders. These detections are
 * bounded as the others are, by what the detector admits at once.
 *
 * Pixels that no earlier capture had are not detected yet: the capture keeps its placeholder, and
 * [detectionAdmission] admits the pixels to detection when a later capture has them again. Content that
 * changes with every capture therefore never reaches the detector, and content that stays is detected
 * on its second capture, which [detectionAdmission] makes happen once the screen is quiet.
 *
 * A capture that the detector cannot take at its size keeps its placeholder without being signed or
 * detected. So do the pixels that the detector once reported as unverifiable, as detecting them again
 * would give the same answer; they are remembered as the masked resources are.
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

    // The resource that each distinct set of pixels resolved to once its text was masked.
    @Suppress("UnsafeThirdPartyFunctionCall") // The size is positive.
    private val resolvedContent = LruCache<Long, String>(MAX_REMEMBERED_CONTENT_SIZE)

    // The pixels that the detector reported as unverifiable, which keep their placeholder without detecting again.
    @Suppress("UnsafeThirdPartyFunctionCall") // The size is positive.
    private val unverifiableContent = LruCache<Long, Boolean>(MAX_REMEMBERED_CONTENT_SIZE)

    // Retries wait for progress; record a request made while another is outstanding in the same transition.
    private val retryRecaptureLock = Any()
    private var retryRecaptureRequested = false
    private var retryRecaptureMissed = false
    private var lastRetryContent: Long? = null
    private val lastSettledCount = AtomicInteger(0)
    private val unsettledCapturesRemain = AtomicBoolean(false)

    // A recapture for remembered results that no snapshot has started for yet, which later results share.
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
            var unsettled = 0
            outcomes.values.forEach { if (it.isSettled) settled++ else unsettled++ }
            unsettledCapturesRemain.set(unsettled > 0)
            val progressed = settled > lastSettledCount.getAndSet(settled)
            val changed = synchronized(retryRecaptureLock) {
                val signature = content.signature()
                val changed = signature != null && signature != lastRetryContent
                if (signature != null) lastRetryContent = signature
                changed
            }
            val detectedChangedContent = changed && content.hasNewResult.get()
            if (detectedChangedContent || progressed || unsettled == 0) {
                allowRetryRecapture(retryForProgress = settled > 0 && unsettled > 0)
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

    /**
     * Resolves one [PendingPixelCapture] to exactly one [PixelOutcome], whichever of the detector's
     * callback, a failure or the detection timeout comes first. Those race from different threads, so
     * [stage] is the only state and each of its changes is a single compare-and-set: whoever makes the
     * change owns the outcome.
     *
     * A capture of pixels that a running detection already covers does not start another one: it waits
     * for that detection to end and takes the resource that it resolved to, or falls back on a
     * placeholder if there is none. The capture that started a detection ends it on every path, so that
     * no waiting capture depends on a result that cannot come.
     */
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

        // Reaches the whole snapshot, so it is dropped once delivered: a detection that goes on after this capture
        // has its outcome, only to remember the result, then keeps no more than this capture reachable. Only the
        // thread that moves the stage to DONE touches it.
        private var onOutcome: ((PixelOutcome) -> Unit)? = onOutcome

        // The detection that this capture started, which only it may end.
        @Volatile
        private var started: InFlightDetections.Detection? = null

        // The detection that this capture waits for.
        @Volatile
        private var waitingFor: InFlightDetections.Detection? = null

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
                    failClosed()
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
                    failClosed()
                    null
                }

                else -> deferred
            }
        }

        // Also ends a capture that has not started, which still detects when its turn comes, only to remember.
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
            } else {
                failClosed()
            }
        }

        // The signature is taken before the detector or the masking touch the pixels. A capture that already has its
        // placeholder, from the timeout or an expired generation, goes on: its result is only remembered. A capture that
        // the detector cannot take is not signed, as nothing would be remembered for it.
        private fun detect(detector: TextDetector) {
            advance(Stage.PENDING, Stage.DETECTING)
            if (guarded(DETECTION_FAILED_MESSAGE) { detector.canDetect(bitmap.width, bitmap.height) } != true) {
                content.record(capture.wireframeIdentity.wireId, signature = null)
                failClosed()
                return
            }
            val signature = signatureGenerator.generateSignature(bitmap)
            content.record(capture.wireframeIdentity.wireId, signature)

            @Suppress("UnsafeThirdPartyFunctionCall") // The caches are bounded and their keys are never null.
            val remembered = signature?.let { resolvedContent.get(it) }

            @Suppress("UnsafeThirdPartyFunctionCall") // The caches are bounded and their keys are never null.
            val isUnverifiable = signature != null && unverifiableContent.get(signature) != null
            when {
                remembered != null ->
                    if (advance(Stage.DETECTING, Stage.RESOLVING)) resolve(PixelOutcome.Resolved(remembered))

                // Detecting these pixels again would give the same answer.
                isUnverifiable -> failClosed(isSettled = true)

                // Detected when a later capture has the same pixels.
                signature != null && !detectionAdmission.admits(signature) -> failClosed()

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

        // False when a running detection covers the pixels, which this capture then waits for.
        private fun startsDetection(signature: Long): Boolean =
            when (val joined = inFlightDetections.join(signature, this)) {
                is InFlightDetections.Joined.Leads -> {
                    started = joined.detection
                    true
                }

                is InFlightDetections.Joined.Follows -> {
                    waitingFor = joined.detection
                    // A capture that already has its placeholder has no use for the result: the detection remembers it.
                    if (stage.get() == Stage.DONE) joined.detection.unfollow(this)
                    false
                }
            }

        private fun needsDetection(): Boolean = stage.get() == Stage.DETECTING && token.isValid()

        // A result that comes after the detector returned ended its recognition, which freed its slot, or reports
        // a timeout, after which the recognition can still hold it.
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
            // The captures that the detector turned away for want of a slot get another turn. A recognition that
            // ends with a result asks for the recapture itself, once it is remembered.
            if (ranToTheEnd && detection !is TextDetectionOutcome.Detected && unsettledCapturesRemain.get()) {
                requestRetryRecapture()
            }
        }

        private fun resolveDetection(detection: TextDetectionOutcome, signature: Long?) {
            when (detection) {
                is TextDetectionOutcome.Unavailable -> failDetection()
                is TextDetectionOutcome.Unverifiable -> failDetection(isSettled = signature != null)

                is TextDetectionOutcome.Detected ->
                    if (maskRegions(bitmap, detection.regions)) {
                        encode(signature, forThisCapture = true)
                    } else {
                        failDetection()
                    }
            }
        }

        // This capture has its placeholder already, so only the next capture of the same pixels gains.
        private fun remember(detection: TextDetectionOutcome, signature: Long?) {
            if (signature != null && detection is TextDetectionOutcome.Detected &&
                maskRegions(bitmap, detection.regions)
            ) {
                encode(signature, forThisCapture = false)
            } else {
                started?.end(resourceId = null)
            }
        }

        // The pixels are remembered by their signature, which is null for a capture that was not detected.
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

        // Nothing was resolved for the pixels, so the captures that wait for the detection fall back as well.
        private fun failDetection(isSettled: Boolean = false) {
            failClosed(isSettled)
            started?.end(resourceId = null)
        }

        private fun failClosed(isSettled: Boolean = false) {
            resolve(failedOutcome(isSettled))
        }

        private fun failedOutcome(isSettled: Boolean = false): PixelOutcome = when (capture.failure) {
            PixelFailure.PLACEHOLDER -> PixelOutcome.Placeholder(
                identityFactory.placeholderWireframe(capture.ownerIdentity),
                capture.placeholderBounds,
                isSettled
            )

            PixelFailure.OMIT -> PixelOutcome.Omitted(isSettled)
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

    // No pixels or captures are retained. Only a fully recorded snapshot can reset another screen's retry gate;
    // a timeout can finish while captures still wait for their turn to be signed.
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

    private sealed interface PixelOutcome {
        val isSettled: Boolean

        data class Resolved(val resourceId: String) : PixelOutcome {
            override val isSettled: Boolean get() = true
        }
        data class Placeholder(
            val identity: CapturedIdentity,
            val bounds: CapturedBounds?,
            override val isSettled: Boolean = false
        ) : PixelOutcome

        class Omitted(override val isSettled: Boolean = false) : PixelOutcome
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

        // A signature and a short value each: room in each cache for every distinct pixel capture on screen at once.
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
