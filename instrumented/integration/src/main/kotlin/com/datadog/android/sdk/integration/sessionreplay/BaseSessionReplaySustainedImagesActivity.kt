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
import com.datadog.android.sessionreplay.ImagePrivacy
import com.datadog.android.sessionreplay.SessionReplayConfiguration
import com.datadog.android.sessionreplay.TextAndInputPrivacy
import com.datadog.android.sessionreplay.TouchPrivacy

/**
 * Shows large images under a countdown, as a carousel or a launcher does, and keeps changing the images between the
 * test's calls to [startChangingImages] and [stopChangingImages], so that Session Replay captures new images faster
 * than it can process them.
 *
 * Session Replay drops a snapshot whose images are not processed within a second, and snapshots a screen only when it
 * is drawn again, so the countdown keeps ticking to record the images shown even on a slow device.
 */
internal abstract class BaseSessionReplaySustainedImagesActivity : BaseSessionReplayActivity() {

    private val handler = Handler(Looper.getMainLooper())
    private var tickCount = 0
    private var isChangingImages = false
    private var isStopRequested = false

    @get:MainThread
    var imagesTickCount = 0
        private set

    private val ticker = object : Runnable {
        override fun run() {
            tickCount++
            onCountdownTick(tickCount)
            if (isChangingImages) {
                imagesTickCount++
                onImagesTick(imagesTickCount)
                if (isStopRequested && canStopChangingImagesAt(imagesTickCount)) isChangingImages = false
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

    override fun sessionReplayConfiguration(sampleRate: Float): SessionReplayConfiguration {
        val builder = RuntimeConfig.sessionReplayConfigBuilder(sampleRate)
            .setImagePrivacy(ImagePrivacy.MASK_NONE)
            .setTouchPrivacy(TouchPrivacy.SHOW)
            .setTextAndInputPrivacy(TextAndInputPrivacy.MASK_SENSITIVE_INPUTS)
        configure(builder)
        intent.getImagePrivacy()?.let { builder.setImagePrivacy(it) }
        return builder.build()
    }

    @MainThread
    fun startChangingImages() {
        isChangingImages = true
    }

    /** Stops changing the images on the next images tick that [canStopChangingImagesAt] accepts. */
    @MainThread
    fun stopChangingImages() {
        isStopRequested = true
    }

    /** Whether the images shown on [imagesTickCount] can be the last ones, which the test expects to be recorded. */
    @MainThread
    open fun canStopChangingImagesAt(imagesTickCount: Int): Boolean = true

    @MainThread
    abstract fun onCountdownTick(tickCount: Int)

    @MainThread
    abstract fun onImagesTick(imagesTickCount: Int)

    open fun configure(builder: SessionReplayConfiguration.Builder) {}

    protected fun countdownText(tickCount: Int): String {
        return "Next images in ${TICKS_PER_COUNTDOWN - tickCount % TICKS_PER_COUNTDOWN}"
    }

    /**
     * Creates an image distinct for each [seed]. From API 28 with [EXTRA_HARDWARE_IMAGES], it is a hardware bitmap, as
     * image loaders decode them by default, larger than Session Replay processes images, so that Session Replay
     * records it and draws the recording on the GPU, whether it shows as a bitmap or in a drawable. Below API 26 bitmap
     * pixels live in the Java heap, which can be as small as 48 MB, so the images are smaller there.
     */
    protected fun createScreenImage(seed: Int): Bitmap {
        val isHardware = intent.getBooleanExtra(EXTRA_HARDWARE_IMAGES, false)
        return if (isHardware && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val image = createImage(seed, HARDWARE_IMAGE_WIDTH_PX, HARDWARE_IMAGE_HEIGHT_PX)
            checkNotNull(image.copy(Bitmap.Config.HARDWARE, false)) { "Expected a hardware copy of image $seed" }
                .also { image.recycle() }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            createImage(seed, IMAGE_WIDTH_PX, IMAGE_HEIGHT_PX)
        } else {
            createImage(seed, IMAGE_WIDTH_PX / SMALL_HEAP_SIZE_DIVISOR, IMAGE_HEIGHT_PX / SMALL_HEAP_SIZE_DIVISOR)
        }
    }

    companion object {
        internal const val EXTRA_HARDWARE_IMAGES = "hardware_images"
        internal const val SLOT_COUNT = 4
        internal const val IMAGE_PADDING_DP = 16
        private const val TICK_MS = 100L
        private const val TICKS_PER_COUNTDOWN = 10
        private const val IMAGE_WIDTH_PX = 1600
        private const val IMAGE_HEIGHT_PX = 1200

        // 12 MB as ARGB_8888, above the 10 MB Session Replay scales images down to.
        private const val HARDWARE_IMAGE_WIDTH_PX = 2048
        private const val HARDWARE_IMAGE_HEIGHT_PX = 1536
        private const val SMALL_HEAP_SIZE_DIVISOR = 2
        private const val STRIPE_COUNT = 8
        private const val HUE_STEP_DEGREES = 37f
        private const val FULL_HUE_DEGREES = 360f

        // Colored stripes compress to a few kilobytes, so that the recorded requests stay small.
        private fun createImage(seed: Int, width: Int, height: Int): Bitmap {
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
