/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.resources

import android.text.format.DateUtils
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.api.storage.datastore.DataStoreReadCallback
import com.datadog.android.api.storage.datastore.DataStoreWriteCallback
import com.datadog.android.core.internal.persistence.Deserializer
import com.datadog.android.core.persistence.Serializer
import com.datadog.android.core.persistence.datastore.DataStoreContent
import com.datadog.android.sessionreplay.model.ResourceHashesEntry
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

internal class ResourceDataStoreManager(
    private val featureSdkCore: FeatureSdkCore,
    private val resourceHashesSerializer: Serializer<ResourceHashesEntry>,
    private val resourceHashesDeserializer: Deserializer<String, ResourceHashesEntry>
) {
    @Suppress("UnsafeThirdPartyFunctionCall") // map is initialized empty
    private val knownResources = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private val knownResourcesLock = Any()

    // Resource retention requires periodic reupload; writes must not extend this fixed window.
    private val storedWindowStartEpochMs = AtomicLong(featureSdkCore.timeProvider.getDeviceTimestampMillis())
    private val isInitialized = AtomicBoolean(false) // has init finished executing its async actions
    private var hasUnpersistedResourceHashes = false

    init {
        fetchStoredResourceHashes(
            onFetchSuccessful = lambda@{ storedEntry ->
                val storedData = storedEntry?.data

                if (storedData == null) {
                    finishedInitializingManager()
                    return@lambda
                }

                val lastUpdateTimestampMs = storedData.lastUpdateDateNs.toLong()
                if (storedEntry.versionCode != DATASTORE_VERSION ||
                    didDataStoreExpire(lastUpdateTimestampMs)
                ) {
                    deleteStoredHashesEntry(
                        callback = object : DataStoreWriteCallback {
                            override fun onSuccess() {
                                finishedInitializingManager()
                            }

                            override fun onFailure() {
                                finishedInitializingManager()
                            }
                        }
                    )
                } else {
                    finishedInitializingManager(storedData)
                }
            },
            onFetchFailure = {
                finishedInitializingManager()
            }
        )
    }

    internal fun isPreviouslySentResource(resourceHash: String): Boolean =
        !didDataStoreExpire(storedWindowStartEpochMs.get()) && knownResources.contains(resourceHash)

    internal fun markResourceAsSentIfNew(resourceHash: String): Boolean {
        return synchronized(knownResourcesLock) {
            resetExpiredWindow()
            if (!knownResources.add(resourceHash)) {
                false
            } else {
                if (isInitialized.get()) {
                    writeResourcesToStore()
                } else {
                    hasUnpersistedResourceHashes = true
                }
                true
            }
        }
    }

    internal fun isReady(): Boolean =
        isInitialized.get()

    // region internal

    private fun finishedInitializingManager(storedData: ResourceHashesEntry? = null) {
        synchronized(knownResourcesLock) {
            resetExpiredWindow()
            val storedWindowStart = storedData?.lastUpdateDateNs?.toLong()
            if (storedWindowStart != null && !didDataStoreExpire(storedWindowStart)) {
                knownResources.addAll(storedData.resourceHashes)
                storedWindowStartEpochMs.set(storedWindowStart)
            }
            isInitialized.set(true)
            if (hasUnpersistedResourceHashes) {
                hasUnpersistedResourceHashes = false
                writeResourcesToStore()
            }
        }
    }

    private fun resetExpiredWindow() {
        val currentEpochMs = featureSdkCore.timeProvider.getDeviceTimestampMillis()
        if (didDataStoreExpire(storedWindowStartEpochMs.get(), currentEpochMs)) {
            // Reads can happen during capture; reclaim expired membership only while registering or loading hashes.
            knownResources.clear()
            storedWindowStartEpochMs.set(currentEpochMs)
        }
    }

    private fun writeResourcesToStore() {
        val data = ResourceHashesEntry(
            // This generated model property keeps its legacy name for persisted-data compatibility.
            // Version 0 used uptime ns, version 1 used last-write epoch ms, and version 2 fixes the window start.
            lastUpdateDateNs = storedWindowStartEpochMs.get(),
            resourceHashes = knownResources.toList()
        )

        featureSdkCore.getFeature(
            Feature.SESSION_REPLAY_RESOURCES_FEATURE_NAME
        )?.dataStore?.setValue(
            data = data,
            key = DATASTORE_HASHES_ENTRY_NAME,
            version = DATASTORE_VERSION,
            serializer = resourceHashesSerializer
        )
    }

    private fun fetchStoredResourceHashes(
        onFetchSuccessful: (dataStoreContent: DataStoreContent<ResourceHashesEntry>?) -> Unit,
        onFetchFailure: () -> Unit
    ) {
        featureSdkCore.getFeature(
            Feature.SESSION_REPLAY_RESOURCES_FEATURE_NAME
        )?.dataStore?.value(
            key = DATASTORE_HASHES_ENTRY_NAME,
            deserializer = resourceHashesDeserializer,
            callback = object : DataStoreReadCallback<ResourceHashesEntry> {
                override fun onSuccess(dataStoreContent: DataStoreContent<ResourceHashesEntry>?) {
                    onFetchSuccessful(dataStoreContent)
                }

                override fun onFailure() {
                    onFetchFailure()
                }
            }
        )
    }

    private fun deleteStoredHashesEntry(callback: DataStoreWriteCallback) =
        featureSdkCore.getFeature(
            Feature.SESSION_REPLAY_RESOURCES_FEATURE_NAME
        )?.dataStore?.removeValue(
            key = DATASTORE_HASHES_ENTRY_NAME,
            callback = callback
        )

    private fun didDataStoreExpire(
        windowStartEpochMs: Long,
        currentEpochMs: Long = featureSdkCore.timeProvider.getDeviceTimestampMillis()
    ): Boolean = windowStartEpochMs !in 1..currentEpochMs ||
        currentEpochMs - windowStartEpochMs >= DATASTORE_EXPIRATION_MS

    // endregion

    internal companion object {
        internal const val DATASTORE_EXPIRATION_MS = DateUtils.DAY_IN_MILLIS * 30
        internal const val DATASTORE_HASHES_ENTRY_NAME = "resource-hash-store"
        internal const val DATASTORE_VERSION = 2
    }
}
