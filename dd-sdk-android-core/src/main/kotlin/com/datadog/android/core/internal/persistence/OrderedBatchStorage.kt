/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.core.internal.persistence

import androidx.annotation.WorkerThread
import com.datadog.android.core.internal.metrics.RemovalReason

/** Keeps the scheduled uploader and WorkManager from consuming dependent batches out of order. */
internal class OrderedBatchStorage(private val delegate: Storage) : Storage by delegate {
    private val lock = Any()
    private var readingBatch = false

    @WorkerThread
    override fun readNextBatch(): BatchData? = synchronized(lock) {
        if (readingBatch) return@synchronized null
        delegate.readNextBatch()?.also { readingBatch = true }
    }

    @WorkerThread
    override fun confirmBatchRead(batchId: BatchId, removalReason: RemovalReason, deleteBatch: Boolean) {
        synchronized(lock) {
            try {
                delegate.confirmBatchRead(batchId, removalReason, deleteBatch)
            } finally {
                readingBatch = false
            }
        }
    }
}
