/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sdk.integration.sessionreplay

import android.os.Bundle
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Rows of images that are all replaced by newly loaded ones on every images tick, under a countdown, like a launcher
 * loading new artwork. The application drops each image it replaces.
 */
internal class SessionReplaySustainedViewImagesActivity : BaseSessionReplaySustainedImagesActivity() {

    private lateinit var countdownView: TextView
    private lateinit var imageViews: List<ImageView>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val padding = (IMAGE_PADDING_DP * resources.displayMetrics.density).toInt()
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // Session Replay skips leaf nodes at the origin, so keep the content away from it.
            setPadding(padding, padding, padding, padding)
        }
        countdownView = TextView(this).apply { text = countdownText(0) }
        layout.addView(countdownView)
        imageViews = List(SLOT_COUNT) { slot ->
            ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                contentDescription = "Image $slot"
                setImageBitmap(createScreenImage(slot))
            }.also {
                layout.addView(it, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            }
        }
        setContentView(layout)
    }

    override fun onCountdownTick(tickCount: Int) {
        countdownView.text = countdownText(tickCount)
    }

    override fun onImagesTick(imagesTickCount: Int) {
        imageViews.forEachIndexed { slot, imageView ->
            imageView.setImageBitmap(createScreenImage(imagesTickCount * SLOT_COUNT + slot))
        }
    }
}
