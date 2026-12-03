/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sdk.integration.sessionreplay

import android.os.Bundle
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.Text
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import com.datadog.android.sessionreplay.SessionReplayConfiguration
import com.datadog.android.sessionreplay.compose.ComposeExtensionSupport

/**
 * A carousel of images that moves on every images tick, under a countdown, like a screen whose content rotates while
 * a timer runs. The images themselves never change, so each one only needs to be recorded once.
 */
internal class SessionReplaySustainedComposeImagesActivity : BaseSessionReplaySustainedImagesActivity() {

    private val countdownTick = mutableIntStateOf(0)
    private val imagesTick = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val images = List(CAROUSEL_IMAGE_COUNT) { createScreenImage(it).asImageBitmap() }

        setContentView(
            ComposeView(this).apply {
                setContent {
                    val imagesTickCount = imagesTick.intValue
                    // Session Replay skips leaf nodes at the origin, so keep the content away from it.
                    Column(modifier = Modifier.padding(IMAGE_PADDING_DP.dp)) {
                        Text(text = countdownText(countdownTick.intValue))
                        repeat(SLOT_COUNT) { slot ->
                            Image(
                                bitmap = images[(imagesTickCount + slot) % images.size],
                                contentDescription = "Carousel image $slot",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxWidth().weight(1f)
                            )
                        }
                    }
                }
            }
        )
    }

    override fun onCountdownTick(tickCount: Int) {
        countdownTick.intValue = tickCount
    }

    override fun onImagesTick(imagesTickCount: Int) {
        imagesTick.intValue = imagesTickCount
    }

    // The carousel holds twice the images it shows, so it stops on the ones the first screen doesn't show, and the last
    // screen alone shows every image the test expects to be recorded.
    override fun canStopChangingImagesAt(imagesTickCount: Int): Boolean {
        return imagesTickCount % CAROUSEL_IMAGE_COUNT == SLOT_COUNT
    }

    override fun configure(builder: SessionReplayConfiguration.Builder) {
        builder.addExtensionSupport(ComposeExtensionSupport())
    }

    companion object {
        internal const val CAROUSEL_IMAGE_COUNT = 2 * SLOT_COUNT
    }
}
