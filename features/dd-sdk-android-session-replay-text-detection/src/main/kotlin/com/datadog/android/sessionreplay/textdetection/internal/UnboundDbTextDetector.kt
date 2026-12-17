/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.textdetection.internal

import android.graphics.Bitmap
import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.time.DefaultTimeProvider
import com.datadog.android.internal.time.TimeProvider
import com.datadog.android.sessionreplay.recorder.privacy.TextDetectionOutcome
import com.datadog.android.sessionreplay.recorder.privacy.TextDetector
import java.util.concurrent.ScheduledExecutorService

/**
 * The [TextDetector] that
 * [com.datadog.android.sessionreplay.textdetection.TextDetectionExtensionSupport] hands to a Session
 * Replay configuration. A configuration is built before any SDK core exists and can be used by
 * several, so this holds no thread, no network and no counter: each pipeline calls [withExecutor] with
 * an executor and a logger of its own core and gets a [DbTextDetector] with state of its own. Used
 * without that, it finds no text, which resolves to [TextDetectionOutcome.Unavailable].
 */
internal class UnboundDbTextDetector : TextDetector {

    override fun detectTextRegions(bitmap: Bitmap, onComplete: (TextDetectionOutcome) -> Unit) {
        onComplete(TextDetectionOutcome.Unavailable)
    }

    override fun withExecutor(executor: ScheduledExecutorService, internalLogger: InternalLogger): TextDetector =
        DbTextDetector(
            executor = executor,
            internalLogger = internalLogger,
            timeProvider = executor as? TimeProvider ?: DefaultTimeProvider()
        )
}
