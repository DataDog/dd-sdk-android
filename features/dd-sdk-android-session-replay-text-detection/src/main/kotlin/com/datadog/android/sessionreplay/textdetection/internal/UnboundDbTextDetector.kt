/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.textdetection.internal

import android.content.res.AssetManager
import android.graphics.Bitmap
import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.time.TimeProvider
import com.datadog.android.sessionreplay.recorder.privacy.TextDetectionOutcome
import com.datadog.android.sessionreplay.recorder.privacy.TextDetector
import java.util.concurrent.ScheduledExecutorService

/**
 * Stateless configuration placeholder; [withExecutor] creates a detector per SDK core.
 * [canDetect] mirrors the bound detector so refused captures can skip rasterization.
 */
internal class UnboundDbTextDetector : TextDetector {

    override fun detectTextRegions(bitmap: Bitmap, onComplete: (TextDetectionOutcome) -> Unit) {
        onComplete(TextDetectionOutcome.Unavailable)
    }

    override fun canDetect(widthPx: Int, heightPx: Int): Boolean =
        DbTextDetector.fitsPixelLimit(widthPx, heightPx, DbTextDetector.DEFAULT_MAX_PIXELS)

    override fun withExecutor(
        executor: ScheduledExecutorService,
        internalLogger: InternalLogger,
        timeProvider: TimeProvider,
        assetManager: AssetManager
    ): TextDetector =
        DbTextDetector(
            executor = executor,
            finderFactory = { DbRegionFinder(LiteRtTileInference.load(assetManager)) },
            internalLogger = internalLogger,
            timeProvider = timeProvider
        )
}
