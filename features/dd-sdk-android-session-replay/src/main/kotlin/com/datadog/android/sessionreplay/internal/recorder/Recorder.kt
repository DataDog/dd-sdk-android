/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.recorder

import com.datadog.android.sessionreplay.internal.processor.ResourceProcessor
import com.datadog.tools.annotation.NoOpImplementation

@NoOpImplementation
internal interface Recorder : ResourceProcessor {
    /** Embedded ingress has already validated the application and session when receiving this resource. */
    override fun process(identifier: String, data: ByteArray, mimeType: String?) = Unit

    fun registerCallbacks()

    fun unregisterCallbacks()

    fun stopProcessingRecords()

    fun resumeRecorders()

    /** A composition snapshot is also needed when navigation changes scope without redrawing. */
    fun onRumViewChanged() = Unit

    fun requestCapture(slotIds: Set<String>)

    /**
     * Schedules a snapshot on a RUM view change, bypassing the previous screen's capture debt.
     */
    fun onViewTransition()

    fun stopRecorders()
}
