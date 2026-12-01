/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.tracking

import com.datadog.android.api.InternalLogger
import com.datadog.android.api.context.DatadogContext
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.api.storage.datastore.DataStoreReadCallback
import com.datadog.android.api.storage.datastore.DataStoreWriteCallback
import com.datadog.android.core.persistence.Serializer
import com.datadog.android.core.persistence.datastore.DataStoreContent
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The exposure cache of the standalone tracking path. It follows the browser SDK's exposure cache:
 * - An exposure is a repeat when the cache maps its key to the same value. See [ExposureCacheEntry].
 * - It keeps at most [maxEntries] entries, and evicts the least recently used one. A check counts as a use.
 * - It keeps its entries across application restarts, in the Flags datastore of the SDK instance, for one scope: the
 *   site, client token, custom exposure endpoint, env, service and source. Entries persisted for another scope are
 *   ignored, and the next write replaces them.
 *
 * Checks never wait for storage. The first use starts to load the persisted entries in the background. Call
 * [waitForLoad] before the first evaluation, as the browser SDK's `DatadogCoreProvider` waits for its cache when it
 * initializes. An entry recorded while loading takes precedence over the persisted one.
 *
 * A write replaces the whole persisted snapshot. It runs on the datastore worker after the entries load, and it takes
 * every change made until it runs.
 *
 * Thread safety: all methods are thread-safe.
 *
 * @param sdkCore the SDK instance, whose Flags feature provides the datastore and the scope.
 * @param customExposureEndpoint the custom exposure endpoint, part of the scope.
 * @param maxEntries the most entries kept.
 */
internal class ExposureCache(
    private val sdkCore: FeatureSdkCore,
    private val customExposureEndpoint: String?,
    private val maxEntries: Int = MAX_ENTRIES
) {
    private val codec = ExposureCacheCodec(sdkCore.internalLogger)
    private val lock = Any()

    // Access order, so that the eldest entry is the least recently used one.
    private val entries = object : LinkedHashMap<Long, Long>(INITIAL_CAPACITY, LOAD_FACTOR, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Long>?): Boolean = size > maxEntries
    }

    @Suppress("UnsafeThirdPartyFunctionCall") // The count is positive.
    private val loadedLatch = CountDownLatch(1)

    private var isLoadStarted = false
    private var isLoaded = false
    private var scope: String? = null
    private var hasUnwrittenChanges = false
    private var isWriteScheduled = false

    private val writeCallback = object : DataStoreWriteCallback {
        override fun onSuccess() = Unit

        override fun onFailure() {
            sdkCore.internalLogger.log(
                InternalLogger.Level.WARN,
                InternalLogger.Target.MAINTAINER,
                { WRITE_FAILED_MESSAGE }
            )
        }
    }

    /**
     * Starts to load the persisted entries if needed, and waits until they are loaded.
     * @return true when the entries are loaded, false when [timeoutMs] passed first.
     */
    fun waitForLoad(timeoutMs: Long): Boolean {
        startLoading()
        return try {
            loadedLatch.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            @Suppress("UnsafeThirdPartyFunctionCall") // Self-interruption is always permitted.
            Thread.currentThread().interrupt()
            false
        }
    }

    /** @return true when [entry] repeats a recorded exposure. It records nothing. */
    fun contains(entry: ExposureCacheEntry): Boolean {
        startLoading()
        return synchronized(lock) { entries[entry.key] == entry.value }
    }

    /**
     * Records [entry], unless it repeats a recorded exposure.
     * @return true when [entry] repeats a recorded exposure.
     */
    fun record(entry: ExposureCacheEntry): Boolean {
        startLoading()
        var shouldWrite = false
        val isRepeat = synchronized(lock) {
            if (entries[entry.key] == entry.value) {
                true
            } else {
                entries[entry.key] = entry.value
                hasUnwrittenChanges = true
                shouldWrite = claimWrite()
                false
            }
        }
        if (shouldWrite) scheduleWrite()
        return isRepeat
    }

    private fun startLoading() {
        val shouldStart = synchronized(lock) {
            val notStarted = !isLoadStarted
            isLoadStarted = true
            notStarted
        }
        if (!shouldStart) return
        val featureScope = sdkCore.getFeature(Feature.FLAGS_FEATURE_NAME)
        if (featureScope == null) {
            onLoaded(null, null)
        } else {
            featureScope.withContext { datadogContext ->
                val currentScope = scopeOf(datadogContext, customExposureEndpoint)
                featureScope.dataStore.value(
                    key = STORAGE_KEY,
                    callback = object : DataStoreReadCallback<ExposureCacheSnapshot> {
                        override fun onSuccess(dataStoreContent: DataStoreContent<ExposureCacheSnapshot>?) {
                            onLoaded(currentScope, dataStoreContent?.data)
                        }

                        override fun onFailure() {
                            sdkCore.internalLogger.log(
                                InternalLogger.Level.WARN,
                                InternalLogger.Target.MAINTAINER,
                                { ExposureCacheCodec.READ_FAILED_MESSAGE }
                            )
                            onLoaded(currentScope, null)
                        }
                    },
                    deserializer = codec
                )
            }
        }
    }

    private fun onLoaded(currentScope: String?, snapshot: ExposureCacheSnapshot?) {
        val shouldWrite = synchronized(lock) {
            scope = currentScope
            if (snapshot != null && snapshot.scope == currentScope) {
                val recordedWhileLoading = entries.map { it.key to it.value }
                entries.clear()
                snapshot.entries.forEach { entries[it.key] = it.value }
                recordedWhileLoading.forEach { (key, value) -> entries[key] = value }
                // Like the browser SDK, rewrite a snapshot that is over the limit.
                if (snapshot.entries.size > maxEntries) hasUnwrittenChanges = true
            }
            isLoaded = true
            claimWrite()
        }
        loadedLatch.countDown()
        if (shouldWrite) scheduleWrite()
    }

    /** Must hold [lock]. Writes wait for the load, so that they do not replace the persisted entries. */
    private fun claimWrite(): Boolean {
        val canWrite = isLoaded && scope != null && hasUnwrittenChanges && !isWriteScheduled
        if (canWrite) isWriteScheduled = true
        return canWrite
    }

    private fun scheduleWrite() {
        val dataStore = sdkCore.getFeature(Feature.FLAGS_FEATURE_NAME)?.dataStore
        if (dataStore == null) {
            synchronized(lock) { isWriteScheduled = false }
        } else {
            dataStore.setValue(
                key = STORAGE_KEY,
                data = this,
                callback = writeCallback,
                serializer = SnapshotSerializer
            )
        }
    }

    private fun takeSnapshot(): ExposureCacheSnapshot? = synchronized(lock) {
        isWriteScheduled = false
        hasUnwrittenChanges = false
        scope?.let { currentScope ->
            ExposureCacheSnapshot(currentScope, entries.map { ExposureCacheEntry(it.key, it.value) })
        }
    }

    /** Takes the snapshot when the write runs, so that one write saves every change made until then. */
    private object SnapshotSerializer : Serializer<ExposureCache> {
        override fun serialize(model: ExposureCache): String? = model.takeSnapshot()?.let { model.codec.encode(it) }
    }

    internal companion object {
        /** The browser SDK's limit, which matches the Node.js provider's. */
        internal const val MAX_ENTRIES = 50_000
        internal const val STORAGE_KEY = "flags-exposure-cache-v1"
        internal const val WRITE_FAILED_MESSAGE = "Failed to persist the flag exposures"
        private const val INITIAL_CAPACITY = 16
        private const val LOAD_FACTOR = 0.75f

        /**
         * The scope of the browser SDK's exposure cache, without the RUM application id: the Flags feature can start
         * before RUM, so that id is not known when the cache loads.
         */
        internal fun scopeOf(datadogContext: DatadogContext, customExposureEndpoint: String?): String =
            ExposureCacheHash.toHex(
                ExposureCacheHash.of(
                    listOf(
                        datadogContext.site.name,
                        datadogContext.clientToken,
                        customExposureEndpoint,
                        datadogContext.env,
                        datadogContext.service,
                        datadogContext.source
                    )
                )
            )
    }
}
