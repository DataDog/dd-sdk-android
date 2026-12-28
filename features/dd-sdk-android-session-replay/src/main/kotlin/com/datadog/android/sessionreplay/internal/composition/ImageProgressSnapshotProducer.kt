/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import com.datadog.android.sessionreplay.internal.recorder.resources.DefaultImageWireframeHelper

/** Shares one compatibility-image pass across every mapper and window in a native capture. */
internal class ImageProgressSnapshotProducer(
    private val delegate: CapturedSnapshotProducer,
    private val imageHelper: DefaultImageWireframeHelper,
    private val timeProvider: CaptureTimeProvider,
    private val recaptureTrigger: RecaptureTrigger
) : CapturedSnapshotProducer {
    override fun capture(context: CaptureGenerationContext): CapturedSnapshotInput? {
        imageHelper.beginImageSnapshot(
            context.imageRetryScope ?: context,
            context.deadlineNs,
            { timeProvider.elapsedRealtimeNanos() },
            { recaptureTrigger.requestRecapture() }
        )
        return try {
            delegate.capture(context)
        } finally {
            imageHelper.finishImageSnapshot()
        }
    }
}
