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
 * provide [registerResource] to hand off bytes on their worker without another resource queue.
 */
internal class ResourceItemCreationHandler(
    private val recordedDataQueueHandler: DataQueueHandler,
    private val eagerDrain: Boolean = false,
    private val registerResource: (String, ByteArray) -> Unit = { identifier, resourceData ->
        recordedDataQueueHandler.addResourceItem(identifier, resourceData)
    },
    private val resourceIdIsCurrent: (String) -> Boolean = { true }
) {
    // This only avoids repeat queueing. ResourceDataStoreManager independently deduplicates uploads,
    // including IDs evicted from this recent history.
    @Suppress("UnsafeThirdPartyFunctionCall") // Empty LinkedHashSet construction has no failing arguments.
    @VisibleForTesting
    internal val resourceIdsSeen: MutableSet<String> =
        LinkedHashSet()

    @Synchronized
    internal fun queueItem(resourceId: String, resourceData: ByteArray) {
        if (resourceIdsSeen.add(resourceId) || !resourceIdIsCurrent(resourceId)) {
            if (resourceIdsSeen.size > MAX_RECENT_RESOURCES) {
                val oldest = resourceIdsSeen.iterator()
                @Suppress("UnsafeThirdPartyFunctionCall") // The locked set has more than the positive capacity.
                oldest.next()
                @Suppress("UnsafeThirdPartyFunctionCall") // A mutable set iterator, immediately after next().
                oldest.remove()
            }

            registerResource(resourceId, resourceData)
            if (eagerDrain) {
                recordedDataQueueHandler.tryToConsumeItems()
            }
        }
    }

    internal companion object {
        internal const val MAX_RECENT_RESOURCES = 1024
    }
}
