/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.storage

import com.datadog.android.sessionreplay.internal.processor.EnrichedResource

internal interface ResourcesWriter {
    /**
     * Writes the resource to disk.
     * @param enrichedResource to write
     */
    fun write(enrichedResource: EnrichedResource)

    /** Reports whether the resource was persisted, including rejection and stop. */
    fun write(enrichedResource: EnrichedResource, onResult: (Boolean) -> Unit) {
        write(enrichedResource)
        onResult(true)
    }

    /** False defers admission; the caller retains the resource until [onReady] requests another attempt. */
    fun tryWrite(enrichedResource: EnrichedResource, onResult: (Boolean) -> Unit, onReady: () -> Unit): Boolean {
        write(enrichedResource, onResult)
        return true
    }

    /** The caller already owns an image-work slot through [onResult]. */
    fun writeImage(enrichedResource: EnrichedResource, onResult: (Boolean) -> Unit) {
        write(enrichedResource, onResult)
    }
}
