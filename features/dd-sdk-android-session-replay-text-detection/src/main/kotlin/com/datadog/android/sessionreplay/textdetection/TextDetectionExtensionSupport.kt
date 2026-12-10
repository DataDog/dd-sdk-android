/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.textdetection

import com.datadog.android.internal.system.BuildSdkVersionProvider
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
 * Detection finds where text is, in any script, and never reads it. It runs a text detection network on
 * LiteRT, which needs API 24 or higher: on an older device the extension supplies no detector, and the captures
 * that need one are given a placeholder without being drawn. Detection takes longer for a larger capture, so one of
 * more than about 150,000 pixels is not checked and fails closed too. The artifact bundles the network, 3.5 MB, and
 * LiteRT's native library, which together add about 10 MB to the app per architecture.
 *
 * Session Replay releases the network when it stops, for example on `Datadog.stop()`.
 */
class TextDetectionExtensionSupport internal constructor(
    buildSdkVersionProvider: BuildSdkVersionProvider
) : TextDetectorProvider {

    constructor() : this(BuildSdkVersionProvider.DEFAULT)

    // Built before any SDK core exists, so it holds no thread and no network: each pipeline binds it to its own
    // executor. There is none where LiteRT cannot load, so that a capture that needs a detector is given its
    // placeholder without being drawn first, which a detector that can only fail would not spare it.
    private val textDetector: TextDetector? =
        if (buildSdkVersionProvider.isAtLeastN) UnboundDbTextDetector() else null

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
