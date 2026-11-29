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
import java.util.concurrent.Executor
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * [TextDetector] backed by ML Kit's on-device text recognizer. Only ever consumes bounding boxes
 * from the recognition result - [com.google.mlkit.vision.text.Text.TextBlock.getText] is never
 * read, so recognized text can never flow through this class. A hung or slow recognition is
 * bounded by [timeoutMs], after which the result resolves to
 * [TextDetectionOutcome.Unavailable] exactly as a thrown exception would.
 *
 * [recognizer] is a [Lazy] because [TextRecognition.getClient] loads Google Play Services'
 * on-device OCR module, which can block for a second or more. [TextDetectionExtensionSupport] is
 * usually built on the main thread while the app configures the SDK, so the client is created on
 * the first [detectTextRegions] call instead, on the background thread that processes pixel
 * captures.
 */
internal class MlKitTextDetector(
    private val callbackExecutor: Executor,
    private val timeoutScheduler: ScheduledExecutorService,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    @Suppress("UnsafeThirdPartyFunctionCall") // getClient's failure modes are Play Services setup
    // issues (missing/outdated Play Services), which are outside this class's control and are
    // surfaced as a normal recognition failure via the try/catch and timeout below, not thrown here.
    private val recognizer: Lazy<TextRecognizer> =
        lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) },
    private val imageFactory: (Bitmap) -> InputImage = { InputImage.fromBitmap(it, NO_ROTATION) }
) : TextDetector {

    @Suppress("UnsafeThirdPartyFunctionCall", "SwallowedException")
    // schedule/fromBitmap/process/mapNotNull/addOnSuccessListener/addOnFailureListener can only
    // throw for programmer errors (bad arguments, shutdown executor) that would be bugs here, not
    // recoverable conditions; the IllegalArgumentException from fromBitmap is deliberately
    // swallowed since it already resolves to TextDetectionOutcome.Unavailable, same as a timeout.
    override fun detectTextRegions(bitmap: Bitmap, onComplete: (TextDetectionOutcome) -> Unit) {
        val alreadyCompleted = AtomicBoolean(false)
        val complete = { outcome: TextDetectionOutcome ->
            if (alreadyCompleted.compareAndSet(false, true)) onComplete(outcome)
        }

        timeoutScheduler.schedule(
            { complete(TextDetectionOutcome.Unavailable) },
            timeoutMs,
            TimeUnit.MILLISECONDS
        )

        val image = try {
            imageFactory(bitmap)
        } catch (e: IllegalArgumentException) {
            complete(TextDetectionOutcome.Unavailable)
            return
        }

        recognizer.value.process(image)
            .addOnSuccessListener(callbackExecutor) { visionText ->
                complete(visionText.toOutcome())
            }
            .addOnFailureListener(callbackExecutor) {
                complete(TextDetectionOutcome.Unavailable)
            }
    }

    // A block without a bounding box is text that cannot be masked, so the whole result is unusable.
    private fun Text.toOutcome(): TextDetectionOutcome {
        val regions = textBlocks.map { it.boundingBox ?: return TextDetectionOutcome.Unavailable }
        return TextDetectionOutcome.Detected(regions)
    }

    private companion object {
        const val DEFAULT_TIMEOUT_MS = 2_000L
        const val NO_ROTATION = 0
    }
}
