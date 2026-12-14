/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.utils

import com.datadog.android.api.storage.datastore.DataStoreHandler
import com.datadog.android.api.storage.datastore.DataStoreReadCallback
import com.datadog.android.api.storage.datastore.DataStoreWriteCallback
import com.datadog.android.core.internal.persistence.Deserializer
import com.datadog.android.core.persistence.Serializer
import com.datadog.android.core.persistence.datastore.DataStoreContent

/**
 * A [DataStoreHandler] that keeps values in memory, as serialized text, like the file datastore does.
 *
 * Operations run at once, or, with [deferOperations], when [runPendingOperations] is called, like the datastore
 * worker runs them later. Sharing an instance between two components simulates an application restart.
 */
internal class InMemoryDataStoreHandler(var deferOperations: Boolean = false) : DataStoreHandler {

    private val values = mutableMapOf<String, String>()
    private val pendingOperations = ArrayDeque<() -> Unit>()

    var writeCount: Int = 0
        private set

    /** Drops the operations without a callback, as a full persistence queue drops its tasks. */
    var dropsOperations: Boolean = false

    /** Serializes the data of a write, then fails it, as a failed file write does. */
    var failsWrites: Boolean = false

    override fun <T : Any> setValue(
        key: String,
        data: T,
        version: Int,
        callback: DataStoreWriteCallback?,
        serializer: Serializer<T>
    ) = run {
        val serialized = serializer.serialize(data)
        if (serialized == null || failsWrites) {
            callback?.onFailure()
        } else {
            values[key] = serialized
            writeCount++
            callback?.onSuccess()
        }
    }

    override fun <T : Any> value(
        key: String,
        version: Int?,
        callback: DataStoreReadCallback<T>,
        deserializer: Deserializer<String, T>
    ) = run {
        val serialized = values[key]
        callback.onSuccess(serialized?.let { DataStoreContent(versionCode = 0, data = deserializer.deserialize(it)) })
    }

    override fun removeValue(key: String, callback: DataStoreWriteCallback?) = run {
        values.remove(key)
        callback?.onSuccess()
    }

    override fun clearAllData() = run { values.clear() }

    fun storedValue(key: String): String? = values[key]

    fun storeValue(key: String, serialized: String) {
        values[key] = serialized
    }

    fun runPendingOperations() {
        while (pendingOperations.isNotEmpty()) {
            pendingOperations.removeFirst().invoke()
        }
    }

    private fun run(operation: () -> Unit) {
        when {
            dropsOperations -> Unit
            deferOperations -> pendingOperations.addLast(operation)
            else -> operation()
        }
    }
}
