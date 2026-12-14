/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.tracking

import com.datadog.android.api.InternalLogger
import com.datadog.android.api.context.DatadogContext
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureScope
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.api.storage.datastore.DataStoreReadCallback
import com.datadog.android.api.storage.datastore.DataStoreWriteCallback
import com.datadog.android.core.internal.utils.scheduleSafe
import com.datadog.android.core.persistence.Serializer
import com.datadog.android.core.persistence.datastore.DataStoreContent
import com.datadog.android.privacy.TrackingConsent
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ScheduledExecutorService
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
 * initializes. An entry recorded while loading takes precedence over the persisted one. A full persistence queue
 * drops a read without a callback, so [waitForLoad] reads again while the entries are not loaded, and after a wait
 * that timed out, the next use reads again.
 *
 * A write replaces the whole persisted snapshot. Like the iOS SDK's cache, it runs [WRITE_DELAY_MS] after the first
 * unwritten change, so every change in that delay shares one write. The delay runs on an executor that the first
 * write creates. Writes wait for the entries to load. [stop] writes at once. A full persistence queue also drops a
 * write without a callback, so a change made after a write started schedules another one. After a failed write, the
 * cache writes its entries again, and the delay doubles after each failure, up to [MAX_WRITE_DELAY_MS].
 *
 * It writes only under [TrackingConsent.GRANTED]. Under [TrackingConsent.PENDING], the SDK can still delete the
 * exposure events, and under [TrackingConsent.NOT_GRANTED] it drops them. So a restart never keeps an exposure that
 * the SDK did not send. Like the client's cache, it checks exposures under every consent, and drops its entries when
 * the consent changes from [TrackingConsent.NOT_GRANTED]. See [onConsentUpdated].
 *
 * `Datadog.clearAllData()` clears it, in memory and in the datastore. See [clearAllData].
 *
 * Thread safety: all methods are thread-safe.
 *
 * @param sdkCore the SDK instance, whose Flags feature provides the datastore and the scope.
 * @param customExposureEndpoint the custom exposure endpoint, part of the scope.
 * @param maxEntries the most entries kept.
 */
@Suppress("TooManyFunctions")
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

    // The Flags feature of the load. Writes keep using it: the SDK core removes the feature before it stops it.
    @Volatile
    private var featureScope: FeatureScope? = null

    // Set from the start of a read until it completes or a wait for it times out.
    private var isReadPending = false
    private var isLoaded = false
    private var isStopped = false

    // Null until the load reads the context, or the SDK reports a change first.
    private var trackingConsent: TrackingConsent? = null

    // Set by a clear before the load completes: the load can return the entries persisted before the clear.
    private var dropsPersistedEntries = false
    private var scope: String? = null
    private var hasUnwrittenChanges = false
    private var isWriteScheduled = false
    private var writeDelayMs = WRITE_DELAY_MS
    private var writeExecutor: ScheduledExecutorService? = null

    private val writeCallback = object : DataStoreWriteCallback {
        override fun onSuccess() {
            synchronized(lock) { writeDelayMs = WRITE_DELAY_MS }
        }

        override fun onFailure() {
            sdkCore.internalLogger.log(
                InternalLogger.Level.WARN,
                InternalLogger.Target.MAINTAINER,
                { WRITE_FAILED_MESSAGE }
            )
            // The snapshot of the write is lost, so the cache writes its entries again.
            synchronized(lock) {
                hasUnwrittenChanges = true
                writeDelayMs = (writeDelayMs * 2).coerceAtMost(MAX_WRITE_DELAY_MS)
                scheduleWrite()
            }
        }
    }

    /**
     * Loads the persisted entries, unless they are loaded, and waits until they are loaded. It reads them again
     * when a read is pending, as the read can be dropped.
     * @return true when the entries are loaded, false when [timeoutMs] passed first.
     */
    fun waitForLoad(timeoutMs: Long): Boolean {
        startLoading(readsAgain = true)
        val isLoadedInTime = try {
            loadedLatch.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            @Suppress("UnsafeThirdPartyFunctionCall") // Self-interruption is always permitted.
            Thread.currentThread().interrupt()
            false
        }
        // The next use reads again, in case the read was dropped.
        if (!isLoadedInTime) synchronized(lock) { isReadPending = false }
        return isLoadedInTime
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
        return synchronized(lock) {
            if (entries[entry.key] == entry.value) {
                true
            } else {
                entries[entry.key] = entry.value
                hasUnwrittenChanges = true
                scheduleWrite()
                false
            }
        }
    }

    /**
     * Applies a change of the tracking consent. A change from [TrackingConsent.NOT_GRANTED] drops the entries, so the
     * next evaluation sends each exposure again. Without it, an exposure checked under [TrackingConsent.NOT_GRANTED],
     * whose event the SDK dropped, would stay a repeat after the consent is granted. Persisted entries that are still
     * loading are kept: the cache wrote them under [TrackingConsent.GRANTED], so their exposures were sent.
     */
    fun onConsentUpdated(previousConsent: TrackingConsent, newConsent: TrackingConsent) {
        synchronized(lock) {
            if ((trackingConsent ?: previousConsent) == TrackingConsent.NOT_GRANTED &&
                newConsent != TrackingConsent.NOT_GRANTED
            ) {
                entries.clear()
                hasUnwrittenChanges = true
            }
            trackingConsent = newConsent
            scheduleWrite()
        }
    }

    /**
     * Drops the entries in memory, when the application clears all data. The SDK core deletes the persisted entries
     * after this call, so a write cannot save the cleared entries again. A load in progress still completes, but
     * without the entries persisted before the clear.
     */
    fun clearAllData() {
        synchronized(lock) {
            entries.clear()
            hasUnwrittenChanges = false
            if (!isLoaded) dropsPersistedEntries = true
        }
    }

    /**
     * Writes the unwritten changes at once and shuts the write executor down. Call it when the Flags feature stops:
     * the delayed write does not run after the SDK stops. The SDK core can still drop this write when it stops its
     * persistence worker. After it, the cache still answers, but writes nothing.
     */
    fun stop() {
        val (executor, shouldWrite) = synchronized(lock) {
            val shouldWrite = hasUnwrittenChanges && canWrite()
            isStopped = true
            val executor = writeExecutor
            writeExecutor = null
            executor to shouldWrite
        }
        executor?.shutdownNow()
        if (shouldWrite) write()
    }

    /** Reads the persisted entries, unless they are loaded, or a read is pending and [readsAgain] is false. */
    private fun startLoading(readsAgain: Boolean = false) {
        val shouldRead = synchronized(lock) {
            (!isLoaded && (readsAgain || !isReadPending)).also { if (it) isReadPending = true }
        }
        if (!shouldRead) return
        val loadedFeatureScope = featureScope ?: sdkCore.getFeature(Feature.FLAGS_FEATURE_NAME)
        featureScope = loadedFeatureScope
        if (loadedFeatureScope == null) {
            onLoaded(null, null)
        } else {
            loadedFeatureScope.withContext { datadogContext ->
                val currentScope = scopeOf(datadogContext, customExposureEndpoint)
                loadedFeatureScope.dataStore.value(
                    key = STORAGE_KEY,
                    callback = object : DataStoreReadCallback<ExposureCacheSnapshot> {
                        override fun onSuccess(dataStoreContent: DataStoreContent<ExposureCacheSnapshot>?) {
                            onLoaded(currentScope, dataStoreContent?.data, datadogContext.trackingConsent)
                        }

                        override fun onFailure() {
                            sdkCore.internalLogger.log(
                                InternalLogger.Level.WARN,
                                InternalLogger.Target.MAINTAINER,
                                { ExposureCacheCodec.READ_FAILED_MESSAGE }
                            )
                            onLoaded(currentScope, null, datadogContext.trackingConsent)
                        }
                    },
                    deserializer = codec
                )
            }
        }
    }

    private fun onLoaded(
        currentScope: String?,
        snapshot: ExposureCacheSnapshot?,
        consentAtLoad: TrackingConsent? = null
    ) {
        synchronized(lock) {
            // A read issued again can complete after the load.
            if (isLoaded) return
            scope = currentScope
            if (trackingConsent == null) trackingConsent = consentAtLoad
            val isCleared = dropsPersistedEntries
            dropsPersistedEntries = false
            if (snapshot != null && snapshot.scope == currentScope && !isCleared) {
                val recordedWhileLoading = entries.map { it.key to it.value }
                entries.clear()
                snapshot.entries.forEach { entries[it.key] = it.value }
                recordedWhileLoading.forEach { (key, value) -> entries[key] = value }
                // Like the browser SDK, rewrite a snapshot that is over the limit.
                if (snapshot.entries.size > maxEntries) hasUnwrittenChanges = true
            }
            isLoaded = true
            scheduleWrite()
        }
        loadedLatch.countDown()
    }

    /**
     * Must hold [lock]. Whether the cache can write: the entries loaded, for a scope, the consent is granted and the
     * cache did not stop. A write before the load would replace the persisted entries.
     */
    private fun canWrite(): Boolean =
        isLoaded && scope != null && !isStopped && trackingConsent == TrackingConsent.GRANTED

    /** Must hold [lock]. Schedules a write [writeDelayMs] from now, unless one is scheduled or nothing is unwritten. */
    private fun scheduleWrite() {
        val needsWrite = hasUnwrittenChanges && !isWriteScheduled
        if (!needsWrite || !canWrite()) return
        val executor = writeExecutor ?: sdkCore.createScheduledExecutorService(WRITE_EXECUTOR_NAME).also {
            writeExecutor = it
        }
        isWriteScheduled = true
        val scheduledWrite = executor.scheduleSafe(
            operationName = WRITE_OPERATION_NAME,
            delay = writeDelayMs,
            unit = TimeUnit.MILLISECONDS,
            internalLogger = sdkCore.internalLogger,
            runnable = {
                // Cleared before the write, which can be dropped without a callback: a change from now on schedules
                // another write. If the consent changed since the write was scheduled, the changes stay unwritten.
                val isAllowed = synchronized(lock) {
                    isWriteScheduled = false
                    canWrite()
                }
                if (isAllowed) write()
            }
        )
        if (scheduledWrite == null) isWriteScheduled = false
    }

    private fun write() {
        featureScope?.dataStore?.setValue(
            key = STORAGE_KEY,
            data = this,
            callback = writeCallback,
            serializer = SnapshotSerializer
        )
    }

    private fun takeSnapshot(): ExposureCacheSnapshot? = synchronized(lock) {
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

        /** The delay of a write after the first unwritten change, as in the iOS SDK. */
        internal const val WRITE_DELAY_MS = 1_000L

        /** The longest delay of a write after failed writes. */
        internal const val MAX_WRITE_DELAY_MS = 60_000L
        internal const val WRITE_EXECUTOR_NAME = "flags-exposure-cache"
        private const val WRITE_OPERATION_NAME = "Write the flag exposure cache"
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
