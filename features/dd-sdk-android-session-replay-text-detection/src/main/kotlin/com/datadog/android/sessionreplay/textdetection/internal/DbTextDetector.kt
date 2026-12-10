/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.textdetection.internal

import android.graphics.Bitmap
import com.datadog.android.api.InternalLogger
import com.datadog.android.sessionreplay.recorder.privacy.TextDetectionOutcome
import com.datadog.android.sessionreplay.recorder.privacy.TextDetector
import com.datadog.android.sessionreplay.textdetection.TextDetectionExtensionSupport
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * [TextDetector] backed by an on-device text detection network, run by LiteRT, that finds where text is in any
 * script and never reads it: only the boxes leave [DbRegionFinder], so no recognized text can flow through this
 * class. Any failure, and a detection slower than [timeoutMs], resolves to [TextDetectionOutcome.Unavailable].
 *
 * [finderFactory] makes the finder on the first detection, so that a process that never takes a pixel capture
 * never loads the model or LiteRT's native library. It runs on [executor], not on the thread that called
 * [detectTextRegions] and not on the main thread, where [TextDetectionExtensionSupport] is usually built while
 * the app configures the SDK. A device that cannot load LiteRT's native library, as any below API 24, fails that
 * once: the failure is logged once and every later detection resolves to [TextDetectionOutcome.Unavailable]
 * without trying again.
 *
 * Everything after the pixel and in-flight checks runs on [executor], which must run one task at a time. The
 * network runs in the task, tile by tile, so [timeoutMs] is checked between two tiles: a detection that is late
 * stops there. Two results are reported on the calling thread instead: a capture over [maxPixels], and one that
 * the in-flight limit or an executor turns away. At most [maxInFlight] detections are unfinished at once, counted
 * on the calling thread before anything is queued, because a queued request holds its capture, and an executor
 * that stalls would otherwise keep an unbounded number of them.
 *
 * The cost of a detection grows with the number of pixels, so a capture of more than
 * [maxPixels] resolves to [TextDetectionOutcome.Unavailable] without starting: such a capture takes longer than
 * the time that Session Replay gives detection, and a large capture without text is given up as well, since its
 * size is all that can be checked beforehand.
 *
 * The network finds light text on a dark or colored background less well than dark text on a light one when the
 * capture is small, a single character most often, and then finds nothing at all. So a capture with a side under 64
 * pixels is read twice, as it is and with its colors inverted, and the regions of both are reported. One with a
 * side under 24 pixels in which the network finds no region resolves to [TextDetectionOutcome.Unavailable]: even
 * read both ways, it still misses text that small.
 *
 * A failure while loading or running the network is logged to [internalLogger], once, before it resolves to
 * [TextDetectionOutcome.Unavailable]. [TextDetectionExtensionSupport] is built before any SDK core exists, so
 * this is [InternalLogger.UNBOUND] unless the caller passes another.
 *
 * A capture with transparent pixels is read over the backgrounds that [backgroundsOf] gives, which is two passes
 * for text of both light and dark colors, with the regions of both reported. The timeout covers all of them, a
 * small capture's two readings included.
 *
 * The network is also closed once [idleReleaseMs] have passed without a detection, so that its memory is held
 * only while captures need it. The time starts when the last detection ends, and a later one restarts it. The
 * check is never cancelled, as cancelling a task on [executor] is reported as an uncaught exception to the user
 * and to telemetry: one check is queued at a time, and one that finds a later detection queues the next, so the
 * close comes between [idleReleaseMs] and twice that after the last detection. Unlike a [release], this close is
 * not final: a detection that arrives after it loads the network again.
 *
 * [release] closes the network, if one was made, so that its memory is no longer held. It runs on [executor]
 * after the detections already queued. A [release] is final: a detection that was queued after it resolves to
 * [TextDetectionOutcome.Unavailable] without loading the network again, so that a capture which was still being
 * built when Session Replay stopped cannot load what nothing would close. A [release] that the executor rejects
 * does nothing, as an executor that rejects runs no more detections.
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
    private val internalLogger: InternalLogger = InternalLogger.UNBOUND,
    private val nanoClock: () -> Long = System::nanoTime
) : TextDetector {

    private val inFlight = AtomicInteger(0)

    // Touched only by tasks on executor, which run one at a time. A detection queued after the release finds
    // released set, however late it was posted, which a flag read on the calling thread could not guarantee.
    private var finder: DbRegionFinder? = null
    private var released = false
    private var cannotLoad = false

    // The detections that have ended, so that an idle check can tell whether one ended after it was queued.
    private var detectionsEnded = 0L
    private var idleCheckQueued = false

    override fun detectTextRegions(bitmap: Bitmap, onComplete: (TextDetectionOutcome) -> Unit) {
        if (bitmap.exceedsPixelLimit() || !tryAcquireSlot()) {
            onComplete(TextDetectionOutcome.Unavailable)
            return
        }
        if (!post { detect(bitmap, onComplete) }) {
            inFlight.decrementAndGet()
            onComplete(TextDetectionOutcome.Unavailable)
        }
    }

    override fun release() {
        post {
            released = true
            closeFinder()
        }
    }

    // False when the executor rejects the task, which the caller then has to report itself.
    private fun post(task: () -> Unit): Boolean = try {
        @Suppress("UnsafeThirdPartyFunctionCall") // the task is never null; rejection is handled here
        executor.execute(task)
        true
    } catch (@Suppress("SwallowedException") e: RejectedExecutionException) {
        false
    }

    // The slot is released before the result is reported, so that a caller that starts another detection from its
    // callback finds the slot free.
    private fun detect(bitmap: Bitmap, onComplete: (TextDetectionOutcome) -> Unit) {
        val outcome = outcomeOf(bitmap)
        inFlight.decrementAndGet()
        armIdleRelease()
        onComplete(outcome)
    }

    // Anything thrown while loading or running the network, a recoverable Error included, only means that text
    // presence can't be verified, so it resolves to Unavailable.
    @Suppress("TooGenericExceptionCaught")
    private fun outcomeOf(bitmap: Bitmap): TextDetectionOutcome {
        if (released || cannotLoad) return TextDetectionOutcome.Unavailable
        return try {
            val deadlineNs = nanoClock() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
            detectOverBackgrounds(bitmap) { nanoClock() > deadlineNs }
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

    // One pass for each background that the transparency of the capture calls for, each in both colors when the
    // capture is small, with the regions of all of them.
    private fun detectOverBackgrounds(bitmap: Bitmap, shouldStop: () -> Boolean): TextDetectionOutcome {
        val finder = obtainFinder()
        val readings = if (bitmap.isSmall()) AS_IS_AND_INVERTED else AS_IS
        val regions = backgroundsOf(bitmap).flatMap { background ->
            readings.map { inverted ->
                finder.find(bitmap, background, inverted, shouldStop) ?: return TextDetectionOutcome.Unavailable
            }
        }
        val found = regions.flatten()
        return if (found.isEmpty() && bitmap.isTooSmallToTrust()) {
            TextDetectionOutcome.Unavailable
        } else {
            TextDetectionOutcome.Detected(found)
        }
    }

    private fun obtainFinder(): DbRegionFinder = finder ?: finderFactory().also { finder = it }

    // A detection that ends restarts the time, and only the last one to end leaves the network idle.
    private fun armIdleRelease() {
        detectionsEnded++
        if (!idleCheckQueued && finder != null && inFlight.get() == 0) queueIdleCheck()
    }

    @Suppress("UnsafeThirdPartyFunctionCall") // The task is never null; rejection is handled here.
    private fun queueIdleCheck() {
        val endedWhenQueued = detectionsEnded
        idleCheckQueued = try {
            executor.schedule({ releaseIfIdle(endedWhenQueued) }, idleReleaseMs, TimeUnit.MILLISECONDS)
            true
        } catch (@Suppress("SwallowedException") e: RejectedExecutionException) {
            false
        }
    }

    // A request that is queued or running holds a slot, so the network is never closed under one, and arms the next
    // check when it ends. A detection that ended after this check was queued starts the time again.
    private fun releaseIfIdle(endedWhenQueued: Long) {
        idleCheckQueued = false
        if (finder == null || inFlight.get() > 0) return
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

    private fun tryAcquireSlot(): Boolean {
        if (inFlight.incrementAndGet() <= maxInFlight) return true
        inFlight.decrementAndGet()
        return false
    }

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
