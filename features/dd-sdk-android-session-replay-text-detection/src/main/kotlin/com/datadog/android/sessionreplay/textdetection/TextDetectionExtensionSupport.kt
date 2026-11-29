/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.textdetection

import com.datadog.android.lint.InternalApi
import com.datadog.android.sessionreplay.MapperTypeWrapper
import com.datadog.android.sessionreplay.internal.composition.TextDetectorProvider
import com.datadog.android.sessionreplay.recorder.OptionSelectorDetector
import com.datadog.android.sessionreplay.recorder.privacy.TextDetector
import com.datadog.android.sessionreplay.textdetection.internal.MlKitTextDetector
import com.datadog.android.sessionreplay.utils.DrawableToColorMapper
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * On-device text detection extension support implementation to be used in the Session Replay
 * configuration. Adding this to a [com.datadog.android.sessionreplay.SessionReplayConfiguration]
 * lets the experimental composition-tree pipeline's pixel-fallback captures mask visible text
 * before upload; without it, those captures fail closed to a placeholder instead.
 *
 * Detection reads Latin script only: text in other scripts (for example Chinese, Japanese, Korean,
 * Devanagari or Arabic) is not found, so a capture that shows it is uploaded without that text
 * masked. The artifact bundles ML Kit's recognition model, which adds about 17 MB to the app.
 */
class TextDetectionExtensionSupport : TextDetectorProvider {

    private val textDetector: TextDetector = MlKitTextDetector(createExecutor())

    override fun getCustomViewMappers(): List<MapperTypeWrapper<*>> = emptyList()

    override fun getOptionSelectorDetectors(): List<OptionSelectorDetector> = emptyList()

    override fun getCustomDrawableMapper(): List<DrawableToColorMapper> = emptyList()

    @InternalApi
    override fun getTextDetector(): TextDetector = textDetector

    override fun name(): String = TEXT_DETECTION_EXTENSION_SUPPORT_NAME

    internal companion object {
        internal const val TEXT_DETECTION_EXTENSION_SUPPORT_NAME = "TextDetectionExtensionSupport"
        private const val THREAD_NAME = "dd-sr-text-detection"
        private const val IDLE_THREAD_TIMEOUT_SECONDS = 10L

        // A daemon thread that exits when idle: nothing stops this extension, so it can't hold a thread forever.
        @Suppress("UnsafeThirdPartyFunctionCall") // constant, valid arguments
        private fun createExecutor() = ScheduledThreadPoolExecutor(1) { task ->
            Thread(task, THREAD_NAME).apply { isDaemon = true }
        }.apply {
            setKeepAliveTime(IDLE_THREAD_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            allowCoreThreadTimeOut(true)
            removeOnCancelPolicy = true
        }
    }
}
