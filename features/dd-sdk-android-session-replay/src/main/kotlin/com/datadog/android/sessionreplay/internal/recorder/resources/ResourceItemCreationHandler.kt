/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.recorder.resources

import androidx.annotation.VisibleForTesting
import com.datadog.android.sessionreplay.internal.async.DataQueueHandler

/**
 * Suppresses repeat queueing within a bounded recent history. [eagerDrain] requests a drain after
 * registration for asynchronous consumers whose normal drain trigger can sit idle. Encoder callers
 * provide [registerResource] to hand off bytes on their worker; its result arrives after storage accepts or rejects
 * the resource. Recent history records only successful registration.
 */
internal class ResourceItemCreationHandler(
    private val recordedDataQueueHandler: DataQueueHandler,
    private val eagerDrain: Boolean = false,
    private val registerResource: (String, ByteArray, (Boolean) -> Unit) -> Unit = { identifier, resourceData, result ->
        recordedDataQueueHandler.addResourceItem(identifier, resourceData)
        result(true)
    },
    private val resourceIdIsCurrent: (String) -> Boolean = { true }
) {
    // This only avoids repeat queueing. ResourceDataStoreManager independently deduplicates uploads,
    // including IDs evicted from this recent history.
    @Suppress("UnsafeThirdPartyFunctionCall") // Empty LinkedHashSet construction has no failing arguments.
    @VisibleForTesting
    internal val resourceIdsSeen: MutableSet<String> =
        LinkedHashSet()

    internal fun queueItem(resourceId: String, resourceData: ByteArray, onResult: (Boolean) -> Unit = {}) {
        if (synchronized(this) { resourceId in resourceIdsSeen } && resourceIdIsCurrent(resourceId)) {
            onResult(true)
            return
        }
        registerResource(resourceId, resourceData) { success ->
            if (success) {
                synchronized(this) {
                    resourceIdsSeen.add(resourceId)
                    if (resourceIdsSeen.size > MAX_RECENT_RESOURCES) {
                        val oldest = resourceIdsSeen.iterator()
                        @Suppress("UnsafeThirdPartyFunctionCall") // Locked nonempty mutable set.
                        oldest.next()
                        @Suppress("UnsafeThirdPartyFunctionCall") // Immediately follows next().
                        oldest.remove()
                    }
                }
                if (eagerDrain) recordedDataQueueHandler.tryToConsumeItems()
            }
            onResult(success)
        }
    }

    internal companion object {
        internal const val MAX_RECENT_RESOURCES = 1024
    }
}
