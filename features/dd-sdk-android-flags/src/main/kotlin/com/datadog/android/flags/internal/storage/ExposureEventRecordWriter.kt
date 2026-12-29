/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.storage

import androidx.annotation.WorkerThread
import com.datadog.android.api.storage.EventBatchWriter
import com.datadog.android.api.storage.EventType
import com.datadog.android.api.storage.RawBatchEvent
import com.datadog.android.flags.internal.model.ExposureEvent

internal class ExposureEventRecordWriter : RecordWriter {
    @WorkerThread
    override fun write(record: ExposureEvent, batchWriter: EventBatchWriter) {
        val rawBatchEvent = RawBatchEvent(data = record.toJson().toString().toByteArray(Charsets.UTF_8))
        synchronized(this) {
            batchWriter.write(event = rawBatchEvent, batchMetadata = null, eventType = EventType.DEFAULT)
        }
    }
}
