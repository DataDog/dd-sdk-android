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
import com.datadog.android.sessionreplay.internal.recorder.resources.DeferredResourceResolverCallback
import com.datadog.android.sessionreplay.internal.recorder.resources.ResourceResolver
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
    private val resolvedContent = LruCache<Long, String>(MIN_REMEMBERED_CONTENT_SIZE)

    @Suppress("UnsafeThirdPartyFunctionCall") // The size is positive.
    private val unverifiableContent = LruCache<Long, Boolean>(MIN_REMEMBERED_CONTENT_SIZE)

    // Unmasked source images must not reuse resources whose pixels have been text-masked.
    @Suppress("UnsafeThirdPartyFunctionCall") // The size is positive.
    private val undetectedContent = LruCache<Long, String>(MIN_REMEMBERED_CONTENT_SIZE)

    // Terminal encode/write failures finish this quiet pass, without hiding changed pixels or a fresh draw.
    @Suppress("UnsafeThirdPartyFunctionCall") // Positive cache capacity.
    private val failedEncodings = LruCache<Long, FailedEncoding>(MIN_REMEMBERED_CONTENT_SIZE)

    private val contentCaches = listOf(resolvedContent, unverifiableContent, undetectedContent, failedEncodings)

    // Lets the Compose decomposer reuse the resource of an unchanged source image without copying it again.
    val sourceImageResources = DefaultCompositionSourceImageResources(
        undetectedContent,
        resourceIdIsCurrent = resourceResolver::isResourceIdCurrent
    )

    // Lets the Compose decomposer reuse the resource of unchanged glyphs without drawing them again.
    val textResources = DefaultCompositionTextResources(
        undetectedContent,
        resourceIdIsCurrent = resourceResolver::isResourceIdCurrent
    )

    // Preserve retry requests that arrive while another retry is pending.
    private val retryRecaptureLock = Any()
    private var retryRecaptureRequested = false
    private var retryRecaptureMissed = false
    private var lastRetryContent: Long? = null
    private val lastSettledCount = AtomicInteger(0)
    private val unsettledCapturesRemain = AtomicBoolean(false)

    // Late results share a recapture until the next snapshot starts.
    private val rememberedRecapturePending = AtomicBoolean(false)

    // This callback is shared by all waiters and retains no capture or bitmap.
    private val onImageWorkCompletion: () -> Unit = {
        if (rememberedRecapturePending.compareAndSet(false, true)) recaptureTrigger.requestRecapture()
    }
    private val imageProgress = ImageProgress(resourceResolver, onImageWorkCompletion)

    override fun process(
        request: SnapshotProcessingRequest,
        callback: SnapshotProcessingCallback
    ): CancellableCaptureWork {
        rememberedRecapturePending.set(false)
        val pending = request.capturesInSnapshot()
        resizeContentCaches(request.snapshot as CapturedFullSnapshot, MIN_REMEMBERED_CONTENT_SIZE, contentCaches)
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

        // Kept apart from the request, whose captures would keep every bitmap until the last capture is done.
        val generation = request.generation
        val snapshot = request.snapshot as CapturedFullSnapshot
        val outcomes = ConcurrentHashMap<Long, PixelOutcome>()
        val content = SnapshotContent(pending.size)
        val imageBatch = imageProgress.begin(generation.imageRetryScope)
        val remaining = AtomicInteger(pending.size)

        @Suppress("UnsafeThirdPartyFunctionCall") // AtomicReference accepts nullable work.
        val timeout = AtomicReference<CancellableCaptureWork?>(null)
        val onCaptureDone: () -> Unit = {
            if (remaining.decrementAndGet() == 0) {
                cancelTimeout(timeout, generation)
                finish(generation, snapshot, outcomes, content, callback)
            }
        }

        val resolutions = pending.mapNotNull { capture ->
            val token = generation.createWorkToken()
            if (token == null) {
                onCaptureDone()
                return@mapNotNull null
            }
            CaptureResolution(capture, identityFactory, token, request.generation, content, imageBatch) { outcome ->
                if (token.isValid()) outcomes[capture.wireframeIdentity.wireId] = outcome
                token.complete()
                onCaptureDone()
            }
        }
        // Armed before any detector is called, so a call that blocks cannot stop the captures waiting for
        // detection from timing out.
        if (textDetector != null && remaining.get() > 0 && pending.any { !it.isResolvedWithoutDetection }) {
            scheduleDetectionTimeout(generation, resolutions, timeout, remaining)
        }
        resolutions.forEach { it.start() }
        imageProgress.finish(imageBatch)

        return CancellableCaptureWork.NONE
    }

    private fun scheduleDetectionTimeout(
        generation: CaptureGenerationContext,
        resolutions: List<CaptureResolution>,
        timeout: AtomicReference<CancellableCaptureWork?>,
        remaining: AtomicInteger
    ) {
        // Divided first: a generation without a practical deadline would overflow the product.
        val delayNs = generation.remainingBudgetNs() / PERCENT * DETECTION_BUDGET_PERCENT
        val work = detectionTimeoutScheduler.schedule(delayNs) {
            resolutions.forEach { it.failClosedIfUndetected() }
        }
        @Suppress("UnsafeThirdPartyFunctionCall") // AtomicReference accepts this work.
        timeout.set(work)
        generation.track(work)
        if (remaining.get() == 0) {
            cancelTimeout(timeout, generation)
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
        generation: CaptureGenerationContext,
        snapshot: CapturedFullSnapshot,
        outcomes: Map<Long, PixelOutcome>,
        content: SnapshotContent,
        callback: SnapshotProcessingCallback
    ) {
        if (generation.isActive()) {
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
        val resolvedSnapshot = applyOutcomes(snapshot, outcomes)
        callback.onProcessed(SnapshotProcessingResult.Completed(generation.id, resolvedSnapshot))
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
        private val generation: CaptureGenerationContext,
        private val content: SnapshotContent,
        private val imageBatch: ImageBatch,
        onOutcome: (PixelOutcome) -> Unit
    ) : InFlightDetections.Follower {
        // A capture that skips detection has none to wait for, so the timeout never applies to it.
        @Suppress("UnsafeThirdPartyFunctionCall") // AtomicReference accepts this non-null stage.
        private val stage = AtomicReference(if (capture.isResolvedWithoutDetection) Stage.RESOLVING else Stage.PENDING)
        private val detectionReported = AtomicBoolean(false)
        private val rememberedContent = if (capture.isResolvedWithoutDetection) undetectedContent else resolvedContent

        // Only the thread entering DONE accesses this receiver, which otherwise retains the whole snapshot.
        private var onOutcome: ((PixelOutcome) -> Unit)? = onOutcome

        @Volatile
        private var started: InFlightDetections.Detection? = null

        @Volatile
        private var waitingFor: InFlightDetections.Detection? = null

        fun start() {
            val detector = textDetector
            when {
                capture.isResolvedWithoutDetection -> {
                    if (token.isValid()) {
                        resolveUndetected()
                    } else {
                        content.record(capture.wireframeIdentity.wireId, signature = null)
                        failClosed()
                    }
                }

                detector == null -> {
                    content.record(capture.wireframeIdentity.wireId, signature = null)
                    failClosed()
                }
                else -> detect(detector)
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
            } else {
                failClosed()
            }
        }

        // Only source images and glyphs have resources that the Compose decomposer reuses.
        private fun publishReusableResource(signature: Long) {
            when (capture.kind) {
                PixelCaptureKind.SOURCE_IMAGE -> sourceImageResources.onSourceResolved(capture.bitmap, signature)
                PixelCaptureKind.TEXT_ONLY -> textResources.onTextResolved(capture.bitmap, signature)
                PixelCaptureKind.MIXED -> Unit
            }
        }

        private fun resolveUndetected() {
            val signature = signatureGenerator.generateSignature(capture.bitmap)
            val wireId = capture.wireframeIdentity.wireId
            content.record(wireId, signature = null)
            @Suppress("UnsafeThirdPartyFunctionCall") // The cache is bounded and its keys are never null.
            val remembered = signature?.let {
                val resourceId = undetectedContent.get(it)
                if (resourceId != null && !resourceResolver.isResourceIdCurrent(resourceId)) {
                    // Consume invalidation once: a failed refresh must not restart this pass indefinitely.
                    undetectedContent.remove(it)
                    imageBatch.restartForExpiredResource()
                    null
                } else {
                    resourceId
                }
            }
            val mayEncode = imageBatch.visit(wireId, signature)
            if (remembered != null) {
                publishReusableResource(signature)
                resolve(PixelOutcome.Resolved(remembered))
            } else if (mayEncode) {
                encode(signature, forThisCapture = true)
            } else {
                imageBatch.skipped = true
                failClosed()
            }
        }

        // Expired captures can still warm the cache; sign the pixels before masking mutates them.
        private fun detect(detector: TextDetector) {
            advance(Stage.PENDING, Stage.DETECTING)
            val bitmap = capture.bitmap
            if (guarded(DETECTION_FAILED_MESSAGE) { detector.canDetect(bitmap.width, bitmap.height) } != true) {
                content.record(capture.wireframeIdentity.wireId, signature = null)
                failClosed()
                return
            }
            val signature = signatureGenerator.generateSignature(bitmap)
            content.record(capture.wireframeIdentity.wireId, signature)

            @Suppress("UnsafeThirdPartyFunctionCall") // The caches are bounded and their keys are never null.
            val remembered = signature?.let { resolvedContent.get(it) }
                ?.takeIf { resourceResolver.isResourceIdCurrent(it) }

            @Suppress("UnsafeThirdPartyFunctionCall") // The caches are bounded and their keys are never null.
            val isUnverifiable = signature != null && unverifiableContent.get(signature) != null

            @Suppress("UnsafeThirdPartyFunctionCall") // Owned non-null wire ID.
            val failed = failedEncodings.get(capture.wireframeIdentity.wireId)
            when {
                remembered != null ->
                    if (advance(Stage.DETECTING, Stage.RESOLVING)) resolve(PixelOutcome.Resolved(remembered))


                isUnverifiable -> failClosed(isSettled = true)

                failed != null && failed.scope === generation.imageRetryScope && failed.signature == signature ->
                    failClosed(isSettled = true)

                // Detected when a later capture has the same pixels.
                signature != null && !detectionAdmission.admits(signature) -> failClosed()

                !canEncodeAfterDetection() -> failClosed()

                signature == null || startsDetection(signature) -> callDetector(detector, signature)
            }
        }

        private fun canEncodeAfterDetection(): Boolean {
            val version = resourceResolver.imageWorkCompletionVersion
            if (resourceResolver.hasImageWorkCapacity) return true
            resourceResolver.whenImageWorkCompletes(version, onImageWorkCompletion)
            return false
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
                detector.detectTextRegions(capture.bitmap, onComplete)
            }
            detectorReturned.set(true)
            if (called == null) {
                if (!detectionReported.get()) started?.end(resourceId = null)
                failClosedIfUndetected()
            }
        }

        private fun startsDetection(signature: Long): Boolean =
            when (val joined = inFlightDetections.join(signature, this)) {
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
                is TextDetectionOutcome.Unverifiable -> failDetection(isSettled = signature != null)

                is TextDetectionOutcome.Detected ->
                    if (maskRegions(capture.bitmap, detection.regions)) {
                        encode(signature, forThisCapture = true)
                    } else {
                        failDetection()
                    }
            }
        }

        private fun remember(detection: TextDetectionOutcome, signature: Long?) {
            if (signature != null && detection is TextDetectionOutcome.Detected &&
                maskRegions(capture.bitmap, detection.regions)
            ) {
                encode(signature, forThisCapture = false)
            } else {
                started?.end(resourceId = null)
            }
        }

        private fun encode(signature: Long?, forThisCapture: Boolean) {
            val observedVersion = resourceResolver.imageWorkCompletionVersion
            val callback = object : DeferredResourceResolverCallback {
                override fun onSuccess(resourceId: String) {
                    if (signature != null) {
                        @Suppress("UnsafeThirdPartyFunctionCall") // The cache is bounded; neither argument is null.
                        rememberedContent.put(signature, resourceId)
                        publishReusableResource(signature)
                    }
                    if (forThisCapture && signature != null && !capture.isResolvedWithoutDetection) {
                        content.hasNewResult.set(true)
                    }
                    started?.end(resourceId)
                    if (forThisCapture) {
                        resolve(PixelOutcome.Resolved(resourceId))
                    }
                    val hasReusableLateResult = signature != null && (!forThisCapture || generation.hasExpired)
                    if (hasReusableLateResult) onImageWorkCompletion()
                }

                override fun onFailure() = fail(remember = true)

                private fun fail(remember: Boolean) {
                    val failedScope = generation.imageRetryScope?.takeIf {
                        remember && !capture.isResolvedWithoutDetection
                    }
                    if (failedScope != null) {
                        @Suppress("UnsafeThirdPartyFunctionCall") // Owned non-null wire ID and value.
                        failedEncodings.put(capture.wireframeIdentity.wireId, FailedEncoding(failedScope, signature))
                    }
                    started?.end(resourceId = null)
                    if (forThisCapture) failClosed(isSettled = failedScope != null)
                    if (failedScope != null && generation.hasExpired) {
                        onImageWorkCompletion()
                    }
                }

                override fun onDeferred() {
                    if (capture.isResolvedWithoutDetection) {
                        if (imageBatch.deferred == null) {
                            imageBatch.deferred = capture.wireframeIdentity.wireId
                            imageBatch.deferredVersion = observedVersion
                        }
                    } else {
                        resourceResolver.whenImageWorkCompletes(observedVersion, onImageWorkCompletion)
                    }
                    fail(remember = false)
                }
            }
            if (signature != null && capture.isResolvedWithoutDetection) {
                resourceResolver.resolveResourceIdFromBitmap(capture.bitmap, callback, signature)
            } else {
                resourceResolver.resolveResourceIdFromBitmap(capture.bitmap, callback)
            }
        }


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

    private class FailedEncoding(val scope: Any, val signature: Long?)

    // Automatic retries finish one fair pass. An external draw or changed raw content starts another;
    // genuine failures in an earlier batch cannot consume the slots needed by its deferred tail.
    private class ImageProgress(
        private val resolver: ResourceResolver,
        private val onCapacity: () -> Unit
    ) {
        private var retryScope: Any? = null
        private var nextWireId: Long? = null
        private var complete = false
        private var lastContent: Long? = null

        fun begin(scope: Any?): ImageBatch {
            if (scope == null || retryScope !== scope) {
                retryScope = scope
                nextWireId = null
                complete = false
                lastContent = null
            }
            return ImageBatch(nextWireId, complete)
        }

        fun finish(batch: ImageBatch) {
            val signature = batch.signature()
            val changed = lastContent != null && signature != null && lastContent != signature
            if (signature != null) lastContent = signature
            if ((changed || batch.target != null) && batch.skipped) {
                nextWireId = null
                complete = false
                onCapacity()
            } else {
                nextWireId = batch.deferred
                complete = batch.deferred == null
                if (batch.deferred != null) resolver.whenImageWorkCompletes(batch.deferredVersion, onCapacity)
            }
        }
    }

    private class ImageBatch(var target: Long?, private var complete: Boolean) {
        var deferred: Long? = null
        var skipped = false
        var deferredVersion = 0L
        private var combined = 0L
        private var count = 0

        fun visit(wireId: Long, signature: Long?): Boolean {
            combined = (combined * HASH_MULTIPLIER + wireId) * HASH_MULTIPLIER + (signature ?: Long.MIN_VALUE)
            count++
            if (target == wireId) target = null
            return !complete && target == null && deferred == null
        }

        fun signature(): Long? = if (count == 0) null else combined * HASH_MULTIPLIER + count

        fun restartForExpiredResource() {
            target = null
            complete = false
        }

        private companion object {
            const val HASH_MULTIPLIER = 31L
        }
    }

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
        private const val MIN_REMEMBERED_CONTENT_SIZE = 200
    }
}

// A source image is governed by image privacy alone, as in the legacy recorder, and glyphs by text privacy.
private val PendingPixelCapture.isResolvedWithoutDetection: Boolean
    get() = skipsTextDetection || kind != PixelCaptureKind.MIXED

private fun resizeContentCaches(
    snapshot: CapturedFullSnapshot,
    minimumSize: Int,
    caches: List<LruCache<Long, *>>
) {
    // Include pixels reused by a decomposer without registering a pending capture.
    @Suppress("UnsafeThirdPartyFunctionCall") // Owned snapshot list; the predicate only checks the wireframe type.
    val capacity = maxOf(minimumSize, snapshot.wireframes.count { it is CapturedWireframe.Pixel })
    caches.forEach { cache ->
        @Suppress("UnsafeThirdPartyFunctionCall") // Positive input-scoped capacity.
        if (cache.maxSize() != capacity) cache.resize(capacity)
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

private fun cancelTimeout(
    timeout: AtomicReference<CancellableCaptureWork?>,
    generation: CaptureGenerationContext
) {
    @Suppress("UnsafeThirdPartyFunctionCall") // AtomicReference accepts null.
    timeout.getAndSet(null)?.let {
        generation.release(it)
        it.cancel()
    }
}
