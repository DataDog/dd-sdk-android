/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.webview.internal.profiling

import androidx.annotation.WorkerThread
import com.datadog.android.api.storage.DataWriter
import com.datadog.android.api.storage.EventBatchWriter
import com.datadog.android.api.storage.EventType
import com.datadog.android.api.storage.RawBatchEvent

internal class WebViewProfilingDataWriter(
    private val traceCompressor: WebViewTraceCompressor = WebViewTraceCompressor()
) : DataWriter<WebViewProfileEvent> {

    @WorkerThread
    override fun write(
        writer: EventBatchWriter,
        element: WebViewProfileEvent,
        eventType: EventType
    ): Boolean {
        val serializedProfile = element.profile.toString().toByteArray(Charsets.UTF_8)
        // TODO RUM-21193 Stream element.trace directly into bounded zlib compression without
        //  materializing intermediate String and ByteArray copies.
        val compressedTrace = traceCompressor.compress(
            element.trace.toString().toByteArray(Charsets.UTF_8)
        )
        return synchronized(this) {
            writer.write(
                event = RawBatchEvent(data = serializedProfile, metadata = compressedTrace),
                batchMetadata = null,
                eventType = eventType
            )
        }
    }
}
