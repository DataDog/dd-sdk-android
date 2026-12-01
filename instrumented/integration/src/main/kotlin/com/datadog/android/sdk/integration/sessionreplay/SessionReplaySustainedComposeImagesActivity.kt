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
 * A carousel of images that moves on every tick, under a countdown, like a screen whose content rotates while a
 * timer runs. The images themselves never change, so each one only needs to be recorded once.
 */
internal class SessionReplaySustainedComposeImagesActivity : BaseSessionReplaySustainedImagesActivity() {

    private val tick = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val images = List(CAROUSEL_IMAGE_COUNT) { createImage(it).asImageBitmap() }

        setContentView(
            ComposeView(this).apply {
                setContent {
                    val tickCount = tick.intValue
                    // Session Replay skips leaf nodes at the origin, so keep the content away from it.
                    Column(modifier = Modifier.padding(IMAGE_PADDING_DP.dp)) {
                        Text(text = countdownText(tickCount))
                        repeat(SLOT_COUNT) { slot ->
                            Image(
                                bitmap = images[(tickCount + slot) % images.size],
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

    override fun onTick(tickCount: Int) {
        tick.intValue = tickCount
    }

    override fun configure(builder: SessionReplayConfiguration.Builder) {
        builder.addExtensionSupport(ComposeExtensionSupport())
    }

    companion object {
        internal const val CAROUSEL_IMAGE_COUNT = 8
    }
}
