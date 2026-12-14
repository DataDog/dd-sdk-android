/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.textdetection.smoke

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import com.datadog.android.api.InternalLogger
import com.datadog.android.sessionreplay.recorder.privacy.TextDetectionOutcome
import com.datadog.android.sessionreplay.textdetection.TextDetectionExtensionSupport
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class TextDetectionSmokeTest {

    @Test
    @SdkSuppress(maxSdkVersion = 23)
    fun extensionSuppliesNoDetectorBelowApi24() {
        // When
        val detector = TextDetectionExtensionSupport().getTextDetector()

        // Then
        assertNull(detector)
    }

    @Test
    @SdkSuppress(minSdkVersion = 24)
    fun releaseAppDetectsTextWithThePackagedModel() {
        // Given
        val bitmap = Bitmap.createBitmap(320, 120, Bitmap.Config.ARGB_8888)
        val bounds = drawText(bitmap)
        val executor = Executors.newSingleThreadScheduledExecutor()
        val detector = checkNotNull(TextDetectionExtensionSupport().getTextDetector())
            .withExecutor(executor, InternalLogger.UNBOUND)
        val outcomes = ArrayBlockingQueue<TextDetectionOutcome>(1)

        try {
            // When
            detector.detectTextRegions(bitmap) { outcomes.add(it) }
            val outcome = outcomes.poll(10, TimeUnit.SECONDS)

            // Then
            assertTrue(
                "Expected a result from packaged LiteRT inference, got $outcome",
                outcome is TextDetectionOutcome.Detected
            )
            val regions = (outcome as TextDetectionOutcome.Detected).regions
            assertTrue(
                "Expected a detected region over the text at $bounds, got $regions",
                regions.any { it.contains(bounds.centerX(), bounds.centerY()) }
            )
        } finally {
            detector.release()
            executor.shutdown()
            if (executor.awaitTermination(10, TimeUnit.SECONDS)) bitmap.recycle()
        }
    }

    private fun drawText(bitmap: Bitmap): Rect {
        val text = "Session Replay"
        val left = 24
        val baseline = 78
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 36f
        }
        val bounds = Rect().apply {
            paint.getTextBounds(text, 0, text.length, this)
            offset(left, baseline)
        }
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        canvas.drawText(text, left.toFloat(), baseline.toFloat(), paint)
        return bounds
    }
}
