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
 * The [TextDetector] that
 * [com.datadog.android.sessionreplay.textdetection.TextDetectionExtensionSupport] hands to a Session
 * Replay configuration. A configuration is built before any SDK core exists and can be used by
 * several, so this holds no thread, no network and no counter: each pipeline calls [withExecutor] with
 * its core's executor, logger and clock, and the host application's assets, and gets a [DbTextDetector]
 * with state of its own. Used
 * without that, it finds no text, which resolves to [TextDetectionOutcome.Unavailable]. [canDetect]
 * answers for the detector that [withExecutor] makes, as the pipeline asks it before any capture is drawn.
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
