/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.storage

import com.datadog.android.sessionreplay.internal.composition.CapturedViewportSize
import com.datadog.android.sessionreplay.model.MobileSegment

internal class CompositionCheckpoint(
    val timestamp: Long,
    private val viewport: CapturedViewportSize,
    val fullSnapshot: () -> MobileSegment.MobileRecord.MobileFullSnapshotRecord?
) {
    fun openingRecords(): List<MobileSegment.MobileRecord> = listOf(
        MobileSegment.MobileRecord.MetaRecord(
            timestamp = timestamp,
            data = MobileSegment.Data1(viewport.width, viewport.height)
        ),
        MobileSegment.MobileRecord.FocusRecord(timestamp = timestamp, data = MobileSegment.Data2(true))
    )

    fun resizeRecord(): MobileSegment.MobileRecord = MobileSegment.MobileRecord.MobileIncrementalSnapshotRecord(
        timestamp,
        MobileSegment.MobileIncrementalData.ViewportResizeData(viewport.width, viewport.height)
    )
}
