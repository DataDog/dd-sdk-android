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
import com.datadog.android.sessionreplay.textdetection.internal.UnboundDbTextDetector
import com.datadog.android.sessionreplay.utils.DrawableToColorMapper

/**
 * On-device text detection extension support implementation to be used in the Session Replay
 * configuration. Adding this to a [com.datadog.android.sessionreplay.SessionReplayConfiguration]
 * lets the experimental composition-tree pipeline's pixel-fallback captures mask visible text
 * before upload; without it, those captures fail closed to a placeholder instead.
 *
 * Detection finds where text is, in any script, and never reads it. This extension uses LiteRT and requires
 * API 24 or higher. Detection takes longer for larger captures, so any capture over about 150,000 pixels fails
 * closed to a placeholder. The artifact bundles the network, 3.5 MB, and LiteRT's native library, which together
 * add about 10 MB to the app per architecture.
 *
 * Session Replay releases the network when it stops, for example on `Datadog.stop()`, and the detector
 * releases it after ten seconds without a detection, loading it again when the next capture needs it.
 *
 * Once the network is loaded, expect the app's memory footprint to grow by roughly 30 to 50 MiB (measured on one
 * recent phone, so figures vary by device). Releasing the network frees its memory inside the app, but the
 * process keeps most of it, so the footprint falls by only a few MiB. A device that cannot afford this can skip
 * the extension: the captures that may show text then fail closed to a placeholder, and Session Replay keeps
 * running. Creating the extension is cheap, as the network only loads on the first detection. To switch Session
 * Replay off on such devices instead, see
 * [com.datadog.android.sessionreplay.SessionReplayConfiguration.Builder.setSystemRequirements].
 *
 * ```
 * val activityManager = context.getSystemService(ActivityManager::class.java)
 * val canDetectText = !activityManager.isLowRamDevice // or compare ActivityManager.MemoryInfo.totalMem to your limit
 * val configuration = SessionReplayConfiguration.Builder(sampleRate)
 *     .apply { if (canDetectText) addExtensionSupport(TextDetectionExtensionSupport()) }
 *     .build()
 * ```
 */
class TextDetectionExtensionSupport : TextDetectorProvider {

    // Each pipeline binds the detector to its own SDK core before running inference.
    private val textDetector = UnboundDbTextDetector()

    override fun getCustomViewMappers(): List<MapperTypeWrapper<*>> = emptyList()

    override fun getOptionSelectorDetectors(): List<OptionSelectorDetector> = emptyList()

    override fun getCustomDrawableMapper(): List<DrawableToColorMapper> = emptyList()

    @InternalApi
    override fun getTextDetector(): TextDetector? = textDetector

    override fun name(): String = TEXT_DETECTION_EXTENSION_SUPPORT_NAME

    internal companion object {
        internal const val TEXT_DETECTION_EXTENSION_SUPPORT_NAME = "TextDetectionExtensionSupport"
    }
}
