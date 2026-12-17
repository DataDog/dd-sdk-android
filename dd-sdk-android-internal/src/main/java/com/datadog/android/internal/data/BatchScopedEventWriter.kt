/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.internal.data

/**
 * Writes event-local metadata selected for the actual file that will receive the event.
 * The metadata supplier may be tried again if the current batch cannot fit the resulting event.
 */
interface BatchScopedEventWriter {
    /**
     * Writes [data] and the metadata for the selected batch together.
     * A null result from [metadataForBatch] rejects the write to that candidate batch.
     */
    fun writeBatchScoped(data: ByteArray, metadataForBatch: (String) -> ByteArray?): Boolean
}
