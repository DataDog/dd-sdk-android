/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.textdetection.internal

import android.graphics.Bitmap
import android.graphics.Rect
import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.time.TimeProvider
import com.datadog.android.internal.utils.CancellationAwareCallback
import com.datadog.android.sessionreplay.recorder.privacy.TextDetectionOutcome
import com.datadog.android.sessionreplay.recorder.privacy.TextDetector
import com.datadog.android.sessionreplay.textdetection.TextDetectionExtensionSupport
import com.datadog.android.sessionreplay.textdetection.internal.DbRegionFinder.FindResult
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * [TextDetector] backed by an on-device text detection network, run by LiteRT, that finds where text is in any
 * script and never reads it: only the boxes leave [DbRegionFinder], so no recognized text can flow through this
 * class. Any failure, and a detection slower than [timeoutMs], resolves to [TextDetectionOutcome.Unavailable].
 *
 * [finderFactory] makes the finder on the first detection, so that a process that never takes a pixel capture
 * never loads the model or LiteRT's native library. It runs on [executor], not on the thread that called
 * [detectTextRegions] and not on the main thread, where [TextDetectionExtensionSupport] is usually built while
 * the app configures the SDK. If LiteRT's native library fails to load or the network cannot be prepared, the
 * detector logs the failure once and returns [TextDetectionOutcome.Unavailable] on later calls without retrying.
 * A failure while reading one capture does not affect the next capture.
 *
 * Everything after the pixel and in-flight checks runs on [executor], which must run one task at a time. The
 * network runs tile by tile. The detector checks whether the capture still needs a result before loading the model
 * and between tiles, along with its own [timeoutMs] budget. Oversized captures, requests turned away by the
 * in-flight limit, and requests made after release or shutdown report their outcome on the calling thread. The SDK's executors log and silently drop tasks submitted after shutdown. [release] stops admission before
 * the pipeline shuts down its executor, and submission and release share one lock. At most
 * [maxInFlight] detections are unfinished at once, counted on the calling thread before anything is queued, because
 * a queued request holds its capture, and an executor that stalls would otherwise keep an unbounded number of them.
 *
 * The cost of a detection grows with the number of pixels, so a capture of more than
 * [maxPixels] resolves to [TextDetectionOutcome.Unavailable] without starting: such a capture takes longer than
 * the time that Session Replay gives detection, and a large capture without text is given up as well, since its
 * size is all that can be checked beforehand.
 *
 * The network finds light text on a dark or colored background less well than dark text on a light one when the
 * capture is small, a single character most often, and then finds nothing at all. So a capture with a side under 64
 * pixels is also read with its colors inverted, unless masking a region from the first reading already leaves
 * only a flat background. The regions of the readings are reported. A capture with a side under 24 pixels in which
 * the network finds no region resolves to [TextDetectionOutcome.Unavailable]: even read both ways, it still misses
 * text that small.
 *
 * A failure while loading or running the network is logged to [internalLogger], once, before it resolves to
 * [TextDetectionOutcome.Unavailable]. That is the logger of the SDK core that owns the pipeline, so that the
 * cores which share the extension each keep their own "once".
 *
 * A capture with transparent pixels is read over the backgrounds that [backgroundsOf] gives, which is two passes
 * for text of both light and dark colors, with the regions of both reported. The timeout covers all of them, a
 * small capture's two readings included.
 *
 * The network is also closed once [idleReleaseMs] have passed without a detection, which frees its memory inside the
 * app. The process keeps most of it, so its footprint falls by only a few MiB. The time starts when the last
 * detection ends, and a later one restarts it. The check is never cancelled, as cancelling a task on [executor] is
 * reported as an uncaught exception to the user and to telemetry: one check is queued at a time, and one that finds
 * a later detection queues the next, so the close comes between [idleReleaseMs] and twice that after the last
 * detection. Unlike a [release], this close is not final: a detection that arrives after it loads the network again.
 *
 * [release] stops accepting work immediately and closes the network on [executor] after previously admitted tasks
 * have drained. A queued detection that has yet to start resolves to [TextDetectionOutcome.Unavailable].
 */
@Suppress("TooManyFunctions") // Small steps of one detector: its lifecycle, its idle release and its failures.
internal class DbTextDetector(
    private val executor: ScheduledExecutorService,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    private val maxInFlight: Int = DEFAULT_MAX_IN_FLIGHT,
    private val maxPixels: Long = DEFAULT_MAX_PIXELS,
    private val idleReleaseMs: Long = DEFAULT_IDLE_RELEASE_MS,
    private val finderFactory: () -> DbRegionFinder = { DbRegionFinder(LiteRtTileInference.load()) },
    private val backgroundsOf: (Bitmap) -> List<Int?> = { TransparencyProfile.of(it).backgrounds() },
    private val internalLogger: InternalLogger,
    private val timeProvider: TimeProvider
) : TextDetector {

    private val admissionLock = Any()
    private var inFlight = 0

    @Volatile
    private var released = false

    // Touched only by tasks on executor, which run one at a time.
    private var finder: DbRegionFinder? = null
    private var cannotLoad = false

    // The detections that have ended, so that an idle check can tell whether one ended after it was queued.
    private var detectionsEnded = 0L
    private var idleCheckQueued = false

    override fun detectTextRegions(bitmap: Bitmap, onComplete: (TextDetectionOutcome) -> Unit) {
        if (bitmap.exceedsPixelLimit() || !enqueueDetection(bitmap, onComplete)) {
            onComplete(TextDetectionOutcome.Unavailable)
        }
    }

    override fun release() {
        synchronized(admissionLock) {
            if (released) return
            released = true
            if (!executor.isShutdown) post { closeFinder() }
        }
    }

    private fun enqueueDetection(bitmap: Bitmap, onComplete: (TextDetectionOutcome) -> Unit): Boolean =
        synchronized(admissionLock) {
            if (released || executor.isShutdown || inFlight >= maxInFlight) return@synchronized false
            inFlight++
            post { detect(bitmap, onComplete) }
            true
        }

    private fun post(task: Runnable) {
        @Suppress("UnsafeThirdPartyFunctionCall") // Non-null task; SDK shutdown follows serialized release.
        executor.execute(task)
    }

    private fun detect(bitmap: Bitmap, onComplete: (TextDetectionOutcome) -> Unit) {
        val outcome = try {
            outcomeOf(bitmap, onComplete as? CancellationAwareCallback<*>)
        } finally {
            synchronized(admissionLock) { inFlight-- }
            armIdleRelease()
        }
        onComplete(outcome)
    }

    // Anything thrown while loading or running the network, a recoverable Error included, only means that text
    // presence can't be verified, so it resolves to Unavailable.
    @Suppress("TooGenericExceptionCaught")
    private fun outcomeOf(bitmap: Bitmap, callback: CancellationAwareCallback<*>?): TextDetectionOutcome {
        if (released || cannotLoad) return TextDetectionOutcome.Unavailable
        return try {
            val deadlineNs = timeProvider.getDeviceElapsedTimeNanos() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
            detectOverBackgrounds(bitmap) {
                released || callback?.shouldStop() == true ||
                    timeProvider.getDeviceElapsedTimeNanos() - deadlineNs >= 0
            }
        } catch (e: LinkageError) {
            cannotLoad = true
            logFailure(NATIVE_LIBRARY_FAILED_MESSAGE, e)
            TextDetectionOutcome.Unavailable
        } catch (e: Exception) {
            logFailure(DETECTION_FAILED_MESSAGE, e)
            TextDetectionOutcome.Unavailable
        } catch (e: AssertionError) {
            logFailure(DETECTION_FAILED_MESSAGE, e)
            TextDetectionOutcome.Unavailable
        }
    }

    private fun detectOverBackgrounds(bitmap: Bitmap, shouldStop: () -> Boolean): TextDetectionOutcome =
        if (shouldStop()) {
            TextDetectionOutcome.Unavailable
        } else {
            obtainFinder()?.takeUnless { shouldStop() }?.let { readWith(it, bitmap, shouldStop) }
                ?: TextDetectionOutcome.Unavailable
        }

    // Small captures use both polarities. For the default background, a uniform remainder makes inversion redundant.
    private fun readWith(finder: DbRegionFinder, bitmap: Bitmap, shouldStop: () -> Boolean): TextDetectionOutcome {
        val readings = if (bitmap.isSmall()) AS_IS_AND_INVERTED else AS_IS
        val found = mutableListOf<Rect>()
        for (background in backgroundsOf(bitmap)) {
            for (inverted in readings) {
                val canSkipInversion = inverted && background == null && !shouldStop()
                if (canSkipInversion && finder.hasUniformRemainder(bitmap, found)) break
                val reading = if (shouldStop()) {
                    FindResult.Cancelled
                } else {
                    finder.findBoxes(bitmap, background, inverted, shouldStop)
                }
                when (reading) {
                    is FindResult.Completed -> found.addAll(reading.regions)
                    FindResult.Cancelled -> return TextDetectionOutcome.Unavailable
                }
            }
        }
        return if (shouldStop() || (found.isEmpty() && bitmap.isTooSmallToTrust())) {
            TextDetectionOutcome.Unavailable
        } else {
            TextDetectionOutcome.Detected(found)
        }
    }

    private fun obtainFinder(): DbRegionFinder? = finder ?: makeFinder()?.also { finder = it }

    // The model and the device do not change, so a finder that could not be made would fail again for every capture,
    // each time reading the model and preparing a network that is then dropped: it is not tried again. A failure of
    // the native library is held by the caller, which tells it apart.
    @Suppress("TooGenericExceptionCaught")
    private fun makeFinder(): DbRegionFinder? = try {
        finderFactory()
    } catch (e: Exception) {
        cannotLoad = true
        logFailure(DETECTION_FAILED_MESSAGE, e)
        null
    } catch (e: AssertionError) {
        cannotLoad = true
        logFailure(DETECTION_FAILED_MESSAGE, e)
        null
    }

    // A detection that ends restarts the time, and only the last one to end leaves the network idle.
    private fun armIdleRelease() {
        detectionsEnded++
        if (!idleCheckQueued && finder != null && !hasInFlightRequests()) queueIdleCheck()
    }

    private fun hasInFlightRequests(): Boolean = synchronized(admissionLock) { inFlight > 0 }

    // Idle work shares the submission guard so it cannot race the pipeline's shutdown.
    @Suppress("UnsafeThirdPartyFunctionCall") // The task is never null; rejection is handled here.
    private fun queueIdleCheck() {
        synchronized(admissionLock) {
            if (released || executor.isShutdown) return
            val endedWhenQueued = detectionsEnded
            idleCheckQueued = try {
                executor.schedule({ releaseIfIdle(endedWhenQueued) }, idleReleaseMs, TimeUnit.MILLISECONDS)
                true
            } catch (@Suppress("SwallowedException") e: RejectedExecutionException) {
                false
            }
        }
    }

    // A request that is queued or running holds a slot, so the network is never closed under one, and arms the next
    // check when it ends. A detection that ended after this check was queued starts the time again.
    private fun releaseIfIdle(endedWhenQueued: Long) {
        idleCheckQueued = false
        if (finder == null || hasInFlightRequests()) return
        if (detectionsEnded == endedWhenQueued) closeFinder() else queueIdleCheck()
    }

    private fun closeFinder() {
        val closing = finder ?: return
        finder = null
        closeQuietly(closing)
    }

    // This runs while the SDK stops, where nothing may be thrown.
    @Suppress("TooGenericExceptionCaught")
    private fun closeQuietly(toClose: DbRegionFinder) {
        try {
            toClose.close()
        } catch (e: Exception) {
            logFailure(CLOSE_FAILED_MESSAGE, e)
        } catch (e: LinkageError) {
            logFailure(CLOSE_FAILED_MESSAGE, e)
        }
    }

    private fun logFailure(message: String, error: Throwable) {
        internalLogger.log(
            level = InternalLogger.Level.WARN,
            target = InternalLogger.Target.MAINTAINER,
            messageBuilder = { message },
            throwable = error,
            onlyOnce = true
        )
    }

    private fun Bitmap.isSmall(): Boolean = minOf(width, height) < BOTH_READINGS_BELOW_PX

    // The network still misses text in a capture this small, read both ways, and finds no region at all, so finding
    // nothing there does not show that the capture has no text.
    private fun Bitmap.isTooSmallToTrust(): Boolean = minOf(width, height) < MIN_TRUSTED_SIDE_PX

    // Multiplied as Long, because the pixel count of a large bitmap does not fit an Int.
    private fun Bitmap.exceedsPixelLimit(): Boolean = width.toLong() * height > maxPixels

    internal companion object {
        internal const val DETECTION_FAILED_MESSAGE =
            "On-device text detection failed, so text presence can't be verified"
        internal const val NATIVE_LIBRARY_FAILED_MESSAGE =
            "The on-device text detection library can't be loaded on this device, so text presence can't be verified"
        internal const val CLOSE_FAILED_MESSAGE = "Closing the on-device text detection network failed"
        private const val DEFAULT_TIMEOUT_MS = 2_000L
        private const val DEFAULT_MAX_IN_FLIGHT = 8

        // Measured on single characters and short words in seven scripts: read as they are, up to three in ten are
        // missed from 20 pixels up to 40, a single character on a dark or colored background, and none from 64.
        private const val BOTH_READINGS_BELOW_PX = 64

        // Read both ways, none is missed from 20 pixels up, and a few in a hundred still are at 16 pixels. This keeps
        // a margin above 20.
        private const val MIN_TRUSTED_SIDE_PX = 24

        private val AS_IS = listOf(false)
        private val AS_IS_AND_INVERTED = listOf(false, true)

        // Long enough that a screen's captures, which arrive together, share one load of the network.
        internal const val DEFAULT_IDLE_RELEASE_MS = 10_000L

        // Cost grows with pixels: about where one detection of a text-heavy capture stays near the 45 ms that
        // detection is given at most, and where a text-heavy one is slow, but still done in a fraction of a second.
        internal const val DEFAULT_MAX_PIXELS = 150_000L
    }
}
