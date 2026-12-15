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
 * Finds text on-device with LiteRT and returns bounding boxes. [executor] must run tasks serially.
 * [finderFactory] loads the model on the first detection. Loading failure disables detection for this instance.
 *
 * [canDetect] lets callers skip drawing captures over [maxPixels]; [maxInFlight] bounds queued bitmaps.
 * Requests rejected by these limits or by a stopped executor report [TextDetectionOutcome.Unavailable]
 * on the caller's thread. The detector checks [timeoutMs] between tiles across all backgrounds and readings.
 * It also checks whether the capture still needs a result before loading the model and between tiles.
 * The finder skips backgrounds where a full tile only needs one.
 *
 * Inversion helps the model find small light text.
 * If both readings miss tiny text, [TextDetectionOutcome.Unverifiable] lets the pipeline remember the placeholder.
 * Faint pixels outside detected masks fail closed. A uniform remainder can skip inversion on the default background.
 *
 * Each core binds the [TextDetectionExtensionSupport] detector to its own logger so failures are logged once per core.
 *
 * After [idleReleaseMs] of inactivity, the finder can close and reload on demand. The detector keeps one
 * idle check queued and lets it run, since cancelling executor tasks is reported as an error.
 * Checks reschedule while a request holds a slot or a newer detection has ended. [release]
 * stops admission before executor shutdown and queues the final model cleanup.
 */
@Suppress("TooManyFunctions") // Small steps of one detector: its lifecycle, its idle release and its failures.
internal class DbTextDetector(
    private val executor: ScheduledExecutorService,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    private val maxInFlight: Int = DEFAULT_MAX_IN_FLIGHT,
    private val maxPixels: Long = DEFAULT_MAX_PIXELS,
    private val idleReleaseMs: Long = DEFAULT_IDLE_RELEASE_MS,
    private val finderFactory: () -> DbRegionFinder,
    private val backgroundsOf: (Bitmap) -> List<BackgroundPass> = { TransparencyProfile.of(it).backgrounds() },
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
        if (!canDetect(bitmap.width, bitmap.height) || !enqueueDetection(bitmap, onComplete)) {
            onComplete(TextDetectionOutcome.Unavailable)
        }
    }

    override fun canDetect(widthPx: Int, heightPx: Int): Boolean = fitsPixelLimit(widthPx, heightPx, maxPixels)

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
            if (post { detect(bitmap, onComplete) }) {
                true
            } else {
                inFlight--
                false
            }
        }

    private fun post(task: Runnable): Boolean = try {
        @Suppress("UnsafeThirdPartyFunctionCall") // Non-null task; rejection is handled here.
        executor.execute(task)
        true
    } catch (@Suppress("SwallowedException") e: RejectedExecutionException) {
        false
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
                val canSkipInversion = inverted && background.color == null && !shouldStop()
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
        return verifiedOutcome(finder, bitmap, found, shouldStop)
    }

    private fun verifiedOutcome(
        finder: DbRegionFinder,
        bitmap: Bitmap,
        found: List<Rect>,
        shouldStop: () -> Boolean
    ): TextDetectionOutcome {
        val faintPixelsMasked = finder.areFaintPixelsMasked(bitmap, found, shouldStop)
        return when {
            shouldStop() || !faintPixelsMasked -> TextDetectionOutcome.Unavailable
            found.isEmpty() && bitmap.isTooSmallToTrust() -> TextDetectionOutcome.Unverifiable()
            else -> TextDetectionOutcome.Detected(found)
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

    // Each completed detection restarts the idle period.
    private fun armIdleRelease() {
        detectionsEnded++
        if (!idleCheckQueued && finder != null) queueIdleCheck()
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

    // A rejected request can hold a slot briefly and release it without completing a detection on the executor.
    // Keep checking while a slot is held, and restart the idle period if another detection has finished.
    private fun releaseIfIdle(endedWhenQueued: Long) {
        idleCheckQueued = false
        if (finder == null) return
        if (!hasInFlightRequests() && detectionsEnded == endedWhenQueued) closeFinder() else queueIdleCheck()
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

        // Multiplied as Long, because the pixel count of a large bitmap does not fit an Int.
        internal fun fitsPixelLimit(width: Int, height: Int, maxPixels: Long): Boolean =
            width.toLong() * height <= maxPixels
    }
}
