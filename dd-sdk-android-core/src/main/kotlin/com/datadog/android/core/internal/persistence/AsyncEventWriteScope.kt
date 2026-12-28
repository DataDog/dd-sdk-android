/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.core.internal.persistence

import com.datadog.android.api.InternalLogger
import com.datadog.android.api.feature.EventWriteScope
import com.datadog.android.api.feature.RejectionAwareCallback
import com.datadog.android.api.storage.EventBatchWriter
import com.datadog.android.core.internal.thread.DiscardableRunnable
import com.datadog.android.core.internal.thread.notifyRejected
import com.datadog.android.core.internal.utils.executeSafe
import java.util.concurrent.Executor

internal class AsyncEventWriteScope(
    private val executor: Executor,
    private val writer: EventBatchWriter,
    private val featureWriteLock: Any,
    private val featureName: String,
    private val internalLogger: InternalLogger
) : EventWriteScope {
    override fun invoke(block: (EventBatchWriter) -> Unit) {
        val operationName = "eventWriteScopeInvoke-$featureName"
        val rejection = block as? RejectionAwareCallback
        if (rejection == null) {
            executor.executeSafe(operationName, internalLogger) { write(block) }
            return
        }
        val action = {
            var completed = false
            try {
                // Batch data and metadata share a feature-wide write lock.
                write(block)
                completed = true
            } finally {
                if (!completed) rejection.notifyRejected(internalLogger)
            }
        }
        val task = DiscardableRunnable(operationName, action) { rejection.notifyRejected(internalLogger) }
        executor.executeSafe(operationName, internalLogger, task)
    }

    private fun write(block: (EventBatchWriter) -> Unit) {
        synchronized(featureWriteLock) { block(writer) }
    }
}
