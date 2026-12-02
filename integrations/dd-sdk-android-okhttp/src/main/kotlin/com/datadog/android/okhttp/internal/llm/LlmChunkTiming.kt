/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.okhttp.internal.llm

/**
 * When the chunks of a response body were read, in monotonic nanoseconds
 * ([com.datadog.android.internal.time.TimeProvider.getDeviceElapsedTimeNanos]).
 */
internal class LlmChunkTiming {
    var firstChunkTimeNs: Long? = null
        private set
    var lastChunkTimeNs: Long? = null
        private set
    var longestChunkGapNs: Long? = null
        private set

    fun register(chunkTimeNs: Long) {
        if (firstChunkTimeNs == null) {
            firstChunkTimeNs = chunkTimeNs
        }
        lastChunkTimeNs?.let { previousNs ->
            longestChunkGapNs = maxOf(longestChunkGapNs ?: 0L, chunkTimeNs - previousNs)
        }
        lastChunkTimeNs = chunkTimeNs
    }
}
