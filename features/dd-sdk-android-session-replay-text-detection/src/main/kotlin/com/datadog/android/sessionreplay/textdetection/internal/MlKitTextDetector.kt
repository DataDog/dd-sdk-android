/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.textdetection.internal

import android.graphics.Bitmap
import com.datadog.android.sessionreplay.recorder.privacy.TextDetectionOutcome
import com.datadog.android.sessionreplay.recorder.privacy.TextDetector
import com.datadog.android.sessionreplay.textdetection.TextDetectionExtensionSupport
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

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
 * [recognizer] is a [Lazy] because [TextRecognition.getClient] initializes ML Kit's on-device
 * model, which can block for a second or more. [TextDetectionExtensionSupport] is usually built
 * on the main thread while the app configures the SDK, so the client is created on the first
 * [detectTextRegions] call instead, on the background thread that processes pixel captures.
 *
 * Recognition results are reported on [executor], which must run one task at a time. A failure
 * while starting recognition is reported inline, on the calling thread.
 *
 * At most [maxInFlight] recognitions are unfinished at once, and a request beyond that resolves to
 * [TextDetectionOutcome.Unavailable] without starting recognition. The timeout does not cancel
 * ML Kit's work, so a recognition counts until ML Kit ends it, even after its timeout has fired;
 * otherwise captures arriving faster than ML Kit recognizes would queue bitmaps without bound.
 */
internal class MlKitTextDetector(
    private val executor: ScheduledExecutorService,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    private val maxInFlight: Int = DEFAULT_MAX_IN_FLIGHT,
    private val recognizer: Lazy<TextRecognizer> = lazy {
        @Suppress("UnsafeThirdPartyFunctionCall") // failures are caught in detectTextRegions
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    },
    private val imageFactory: (Bitmap) -> InputImage = {
        @Suppress("UnsafeThirdPartyFunctionCall") // failures are caught in detectTextRegions
        InputImage.fromBitmap(it, NO_ROTATION)
    }
) : TextDetector {

    private val inFlight = AtomicInteger(0)

    override fun detectTextRegions(bitmap: Bitmap, onComplete: (TextDetectionOutcome) -> Unit) {
        if (inFlight.incrementAndGet() > maxInFlight) {
            inFlight.decrementAndGet()
            onComplete(TextDetectionOutcome.Unavailable)
            return
        }
        val slotReleased = AtomicBoolean(false)
        val releaseSlot = {
            if (slotReleased.compareAndSet(false, true)) inFlight.decrementAndGet()
        }
        val alreadyCompleted = AtomicBoolean(false)

        @Suppress("UnsafeThirdPartyFunctionCall") // a constructor that takes a null initial value can't throw
        val timeout = AtomicReference<ScheduledFuture<*>?>(null)
        val complete = { outcome: TextDetectionOutcome ->
            if (alreadyCompleted.compareAndSet(false, true)) {
                timeout.get()?.cancel(false)
                onComplete(outcome)
            }
        }

        var recognitionStarted = false

        // Armed before anything that can block or throw, so the capture is always bounded.
        @Suppress("TooGenericExceptionCaught", "UnsafeThirdPartyFunctionCall")
        // Anything thrown while setting up recognition, a recoverable Error included, only means that
        // text presence can't be verified, so it resolves to Unavailable.
        try {
            timeout.set(
                executor.schedule({ complete(TextDetectionOutcome.Unavailable) }, timeoutMs, TimeUnit.MILLISECONDS)
            )
            if (alreadyCompleted.get()) timeout.get()?.cancel(false)
            val image = imageFactory(bitmap)
            val textRecognizer = recognizer.value
            if (alreadyCompleted.get()) return
            textRecognizer.process(image)
                .addOnCompleteListener(executor) { releaseSlot() }
                .addOnSuccessListener(executor) { visionText -> complete(visionText.toOutcome()) }
                .addOnFailureListener(executor) { complete(TextDetectionOutcome.Unavailable) }
                .addOnCanceledListener(executor) { complete(TextDetectionOutcome.Unavailable) }
            recognitionStarted = true
        } catch (@Suppress("SwallowedException") e: Exception) {
            complete(TextDetectionOutcome.Unavailable)
        } catch (@Suppress("SwallowedException") e: LinkageError) {
            complete(TextDetectionOutcome.Unavailable)
        } catch (@Suppress("SwallowedException") e: AssertionError) {
            complete(TextDetectionOutcome.Unavailable)
        } finally {
            if (!recognitionStarted) releaseSlot()
        }
    }

    // A block without a bounding box is text that cannot be masked, so the whole result is unusable.
    private fun Text.toOutcome(): TextDetectionOutcome {
        val regions = textBlocks.map { it.boundingBox ?: return TextDetectionOutcome.Unavailable }
        return TextDetectionOutcome.Detected(regions)
    }

    private companion object {
        const val DEFAULT_TIMEOUT_MS = 2_000L
        const val DEFAULT_MAX_IN_FLIGHT = 8
        const val NO_ROTATION = 0
    }
}
