/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sdk.integration.sessionreplay

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.MainThread
import com.datadog.android.sdk.integration.RuntimeConfig
import com.datadog.android.sdk.utils.getImagePrivacy
import com.datadog.android.sessionreplay.SessionReplayConfiguration
import com.datadog.android.sessionreplay.SessionReplayPrivacy

/**
 * Shows large images under a countdown, as a carousel or a launcher does, and keeps changing the images once the test
 * calls [startChangingImages], so that Session Replay captures new images faster than it can process them.
 *
 * Session Replay drops a snapshot whose images are not processed within a second, and snapshots a screen only when it
 * is drawn again, so the countdown ticks from the start to record the first images even on a slow device.
 */
internal abstract class BaseSessionReplaySustainedImagesActivity : BaseSessionReplayActivity() {

    private val handler = Handler(Looper.getMainLooper())
    private var tickCount = 0
    private var imagesTickCount = 0
    private var isChangingImages = false

    private val ticker = object : Runnable {
        override fun run() {
            tickCount++
            onCountdownTick(tickCount)
            if (isChangingImages) {
                imagesTickCount++
                onImagesTick(imagesTickCount)
            }
            handler.postDelayed(this, TICK_MS)
        }
    }

    override fun onResume() {
        super.onResume()
        handler.postDelayed(ticker, TICK_MS)
    }

    override fun onPause() {
        handler.removeCallbacks(ticker)
        super.onPause()
    }

    @Suppress("DEPRECATION")
    override fun sessionReplayConfiguration(
        privacy: SessionReplayPrivacy,
        sampleRate: Float
    ): SessionReplayConfiguration {
        val builder = RuntimeConfig.sessionReplayConfigBuilder(sampleRate)
            .setPrivacy(privacy)
        configure(builder)
        intent.getImagePrivacy()?.let { builder.setImagePrivacy(it) }
        return builder.build()
    }

    @MainThread
    fun startChangingImages() {
        isChangingImages = true
    }

    @MainThread
    abstract fun onCountdownTick(tickCount: Int)

    @MainThread
    abstract fun onImagesTick(imagesTickCount: Int)

    open fun configure(builder: SessionReplayConfiguration.Builder) {}

    protected fun countdownText(tickCount: Int): String {
        return "Next images in ${TICKS_PER_COUNTDOWN - tickCount % TICKS_PER_COUNTDOWN}"
    }

    companion object {
        internal const val SLOT_COUNT = 4
        internal const val IMAGE_PADDING_DP = 16
        private const val TICK_MS = 100L
        private const val TICKS_PER_COUNTDOWN = 10
        private const val IMAGE_WIDTH_PX = 1600
        private const val IMAGE_HEIGHT_PX = 1200
        private const val SMALL_HEAP_SIZE_DIVISOR = 2
        private const val STRIPE_COUNT = 8
        private const val HUE_STEP_DEGREES = 37f
        private const val FULL_HUE_DEGREES = 360f

        /**
         * Creates an image distinct for each [seed], made of colored stripes so that it compresses to a few
         * kilobytes and the recorded requests stay small. Below API 26 bitmap pixels live in the Java heap, which
         * can be as small as 48 MB, so the images are smaller there.
         */
        internal fun createImage(seed: Int): Bitmap {
            val divisor = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) 1 else SMALL_HEAP_SIZE_DIVISOR
            val width = IMAGE_WIDTH_PX / divisor
            val height = IMAGE_HEIGHT_PX / divisor
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            val paint = Paint()
            val stripeHeight = height.toFloat() / STRIPE_COUNT
            repeat(STRIPE_COUNT) { stripe ->
                val hue = ((seed * STRIPE_COUNT + stripe) * HUE_STEP_DEGREES) % FULL_HUE_DEGREES
                paint.color = Color.HSVToColor(floatArrayOf(hue, 1f, 1f))
                canvas.drawRect(0f, stripe * stripeHeight, width.toFloat(), (stripe + 1) * stripeHeight, paint)
            }
            return bitmap
        }
    }
}
