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
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * [TextDetector] backed by ML Kit's on-device text recognizer. Only ever consumes bounding boxes
 * from the recognition result - [com.google.mlkit.vision.text.Text.TextBlock.getText] is never
 * read, so recognized text can never flow through this class. Any failure, and a recognition
 * slower than [timeoutMs], resolves to [TextDetectionOutcome.Unavailable]. The timeout is
 * cancelled as soon as a result is reported, so it never keeps a finished capture reachable.
 *
 * This recognizer reads Latin script only: text in other scripts is not found, and that is
 * reported as [TextDetectionOutcome.Detected] with no region for it, not as a failure.
 *
 * [recognizer] is a [Lazy] so that a process that never takes a pixel capture never loads ML Kit's
 * on-device model. The first detection makes it on [executor], not on the thread that called
 * [detectTextRegions] and not on the main thread, where [TextDetectionExtensionSupport] is usually
 * built while the app configures the SDK.
 *
 * Everything after the pixel and in-flight checks runs on [executor], which must run one task at a
 * time: starting the recognition, the timeout and ML Kit's callbacks, so every result of a
 * recognition is reported there. Three results are reported on the calling thread instead: a capture
 * over [maxPixels], a request turned away by the in-flight limit, and one that an executor rejects.
 * A turned-away request is never queued, because its callback holds its capture, and an executor
 * that stalls, for example while making the recognizer, would then keep an unbounded number of
 * them. The timeout runs on [executor] too, so work that blocks it, such as making the recognizer,
 * delays the timeout until it returns.
 *
 * At most [maxInFlight] recognitions are unfinished at once, counted on the calling thread before
 * anything is queued, and a request beyond that resolves to [TextDetectionOutcome.Unavailable]
 * without starting recognition. The timeout does not cancel ML Kit's work, so a recognition counts
 * until ML Kit ends it, even after its timeout has fired; otherwise captures arriving faster than
 * ML Kit recognizes would queue bitmaps without bound.
 *
 * A capture of more than [maxPixels] pixels resolves to [TextDetectionOutcome.Unavailable] without
 * starting recognition. A text-heavy capture that large takes longer than the time that Session
 * Replay gives detection, and ML Kit goes on working after that time is up, so the work would only
 * be discarded. A large capture without text, which would have finished in time, is given up as
 * well: its size is all that can be checked beforehand.
 *
 * A failure while setting up or running a recognition is logged to [internalLogger], once, before
 * it resolves to [TextDetectionOutcome.Unavailable]. [TextDetectionExtensionSupport] is built before
 * any SDK core exists, so this is [InternalLogger.UNBOUND] unless the caller passes another.
 */
internal class MlKitTextDetector(
    private val executor: ScheduledExecutorService,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    private val maxInFlight: Int = DEFAULT_MAX_IN_FLIGHT,
    private val maxPixels: Long = DEFAULT_MAX_PIXELS,
    private val recognizer: Lazy<TextRecognizer> = lazy {
        @Suppress("UnsafeThirdPartyFunctionCall") // failures are caught in Detection.start
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    },
    private val imageFactory: (Bitmap) -> InputImage = {
        @Suppress("UnsafeThirdPartyFunctionCall") // failures are caught in Detection.start
        InputImage.fromBitmap(it, NO_ROTATION)
    },
    private val internalLogger: InternalLogger = InternalLogger.UNBOUND
) : TextDetector {

    private val inFlight = AtomicInteger(0)

    override fun detectTextRegions(bitmap: Bitmap, onComplete: (TextDetectionOutcome) -> Unit) {
        if (bitmap.exceedsPixelLimit() || !tryAcquireSlot()) {
            onComplete(TextDetectionOutcome.Unavailable)
            return
        }
        val detection = Detection(onComplete)
        if (!post { detection.start(bitmap) }) detection.reject()
    }

    // False when the executor rejects the task, which the caller then has to report itself.
    private fun post(task: () -> Unit): Boolean = try {
        @Suppress("UnsafeThirdPartyFunctionCall") // the task is never null; rejection is handled here
        executor.execute(task)
        true
    } catch (@Suppress("SwallowedException") e: RejectedExecutionException) {
        false
    }

    // Multiplied as Long: the pixel count of a large bitmap does not fit an Int.
    private fun Bitmap.exceedsPixelLimit(): Boolean = width.toLong() * height > maxPixels

    private fun tryAcquireSlot(): Boolean {
        if (inFlight.incrementAndGet() <= maxInFlight) return true
        inFlight.decrementAndGet()
        return false
    }

    // A block without a bounding box is text that cannot be masked, so the whole result is unusable.
    private fun Text.toOutcome(): TextDetectionOutcome {
        val regions = textBlocks.map { it.boundingBox ?: return TextDetectionOutcome.Unavailable }
        return TextDetectionOutcome.Detected(regions)
    }

    /**
     * One request, from the slot it holds to its single result. Its state is touched only by tasks
     * on [executor], which run one at a time, apart from [reject], which runs when none was queued.
     */
    private inner class Detection(private val onComplete: (TextDetectionOutcome) -> Unit) {

        private var completed = false
        private var holdsSlot = true
        private var timeout: ScheduledFuture<*>? = null

        // Armed before anything that can block or throw, so the capture is always bounded.
        // Anything thrown while setting up recognition, a recoverable Error included, only means that
        // text presence can't be verified, so it resolves to Unavailable.
        @Suppress("TooGenericExceptionCaught", "UnsafeThirdPartyFunctionCall")
        fun start(bitmap: Bitmap) {
            var recognitionStarted = false
            try {
                timeout = executor.schedule(
                    { complete(TextDetectionOutcome.Unavailable) },
                    timeoutMs,
                    TimeUnit.MILLISECONDS
                )
                val image = imageFactory(bitmap)
                recognizer.value.process(image)
                    .addOnCompleteListener(executor) { releaseSlot() }
                    .addOnSuccessListener(executor) { visionText -> complete(visionText.toOutcome()) }
                    .addOnFailureListener(executor) { error -> fail(error) }
                    .addOnCanceledListener(executor) { complete(TextDetectionOutcome.Unavailable) }
                recognitionStarted = true
            } catch (e: Exception) {
                fail(e)
            } catch (e: LinkageError) {
                fail(e)
            } catch (e: AssertionError) {
                fail(e)
            } finally {
                if (!recognitionStarted) releaseSlot()
            }
        }

        fun reject() {
            releaseSlot()
            complete(TextDetectionOutcome.Unavailable)
        }

        private fun fail(error: Throwable) {
            internalLogger.log(
                level = InternalLogger.Level.WARN,
                target = InternalLogger.Target.MAINTAINER,
                messageBuilder = { RECOGNITION_FAILED_MESSAGE },
                throwable = error,
                onlyOnce = true
            )
            complete(TextDetectionOutcome.Unavailable)
        }

        private fun complete(outcome: TextDetectionOutcome) {
            if (completed) return
            completed = true
            timeout?.cancel(false)
            onComplete(outcome)
        }

        private fun releaseSlot() {
            if (!holdsSlot) return
            holdsSlot = false
            inFlight.decrementAndGet()
        }
    }

    internal companion object {
        internal const val RECOGNITION_FAILED_MESSAGE =
            "ML Kit text recognition failed, so text presence can't be verified"
        private const val DEFAULT_TIMEOUT_MS = 2_000L
        private const val DEFAULT_MAX_IN_FLIGHT = 8

        // About where recognizing a text-heavy capture on a recent phone reaches the 45 ms that detection
        // is given at most: 30 ms at 0.16 MP and 63 ms at 1.3 MP. Slower phones reach it sooner.
        private const val DEFAULT_MAX_PIXELS = 600_000L
        private const val NO_ROTATION = 0
    }
}
