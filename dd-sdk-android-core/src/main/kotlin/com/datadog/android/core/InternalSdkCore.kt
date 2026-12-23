/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.core

import androidx.annotation.AnyThread
import androidx.annotation.WorkerThread
import com.datadog.android.api.context.DatadogContext
import com.datadog.android.api.context.NetworkInfo
import com.datadog.android.api.feature.FeatureScope
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.core.internal.net.FirstPartyHostHeaderTypeResolver
import com.datadog.android.core.internal.remote.model.RemoteConfigSyncMetadata
import com.datadog.android.core.internal.remote.model.RemoteConfiguration
import com.datadog.android.lint.InternalApi
import com.datadog.android.privacy.TrackingConsent
import com.google.gson.JsonObject
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future

/**
 * FOR INTERNAL USAGE ONLY. THIS INTERFACE CONTENT MAY CHANGE WITHOUT NOTICE.
 */
interface InternalSdkCore : FeatureSdkCore {

    /** SDK source configured during initialization, available without scheduling a context read. */
    @InternalApi
    val source: String

    /**
     * Returns current state of network connection.
     */
    @InternalApi
    val networkInfo: NetworkInfo

    /**
     * Current tracking consent.
     */
    @InternalApi
    val trackingConsent: TrackingConsent

    /**
     * Root folder for the hosting SDK instance.
     */
    @InternalApi
    val rootStorageDir: File?

    /**
     * Shows if core is running in developer mode (some settings are overwritten to simplify
     * debugging during app development).
     */
    @InternalApi
    val isDeveloperModeEnabled: Boolean

    /**
     * Returns an instance of [FirstPartyHostHeaderTypeResolver] associated with the current
     * SDK instance.
     */
    val firstPartyHostResolver: FirstPartyHostHeaderTypeResolver

    /**
     * Reads last known RUM view event stored.
     */
    @get:WorkerThread
    @InternalApi
    val lastViewEvent: JsonObject?

    /**
     * Reads information about last fatal ANR sent.
     */
    @get:WorkerThread
    @InternalApi
    val lastFatalAnrSent: Long?

    /**
     * Provide the time the application started in nanoseconds from device boot, or our best guess
     * if the actual start time is not available. Note: since the implementation may rely on [System.nanoTime],
     * this property can only be used to measure elapsed time and is not related to any other notion of system
     * or wall-clock time. The value is the time since VM start.
     */
    @InternalApi
    val appStartTimeNs: Long

    /**
     * Provide the time since the application started in nanoseconds from device boot, or our best guess
     * if the actual start time is not available. Note: since the implementation may rely on [System.nanoTime],
     * this property can only be used to measure elapsed time and is not related to any other notion of system
     * or wall-clock time. The value is the time since VM start.
     */
    @InternalApi
    val appUptimeNs: Long

    /**
     * The last successfully fetched and cached remote configuration, or `null` if none is
     * available (first launch, `remoteConfigurationId` not configured, deserialization failure, or
     * store-only mode, where a cross-platform wrapper applies the stored document itself).
     *
     * Features read this synchronously once at enable time to apply remote values on top of their
     * developer-supplied configuration. Remote values take precedence over in-code values.
     */
    @InternalApi
    val remoteConfiguration: RemoteConfiguration?

    /**
     * Sync/apply bookkeeping (CDN version, fetch time, first-applied time) for the currently
     * cached [remoteConfiguration] version, or `null` if [remoteConfiguration] is `null` or was
     * never actually synced from the CDN (e.g. read from a main-process-written cache file in a
     * secondary process). In store-only mode, [remoteConfiguration] is always `null` and this is
     * non-null only when the wrapper reported that it applied the stored document. Reported on
     * the SDK's configuration telemetry event once per session — see "RFC - Remote Configuration
     * Telemetry".
     */
    @InternalApi
    val remoteConfigurationSyncMetadata: RemoteConfigSyncMetadata?

    /**
     * Writes current RUM view event to the dedicated file for the needs of NDK crash reporting.
     *
     * @param data Serialized RUM view event.
     */
    @InternalApi
    @WorkerThread
    fun writeLastViewEvent(data: ByteArray)

    /**
     * Deletes last RUM view event written.
     */
    @InternalApi
    @WorkerThread
    fun deleteLastViewEvent()

    /**
     * Writes the timestamp of the last ANR RUM reported. Despite the "fatal" in the name,
     * this same timestamp is also written for non-fatal ANRs (see
     * `RumViewScope.persistLastNonFatalAnrSent`) so that the fatal-ANR pipeline, which
     * replays historical `ApplicationExitInfo` ANRs on the next launch, can dedupe
     * against an ANR the watchdog/profiling-trigger path already reported in-process.
     */
    @InternalApi
    @WorkerThread
    fun writeLastFatalAnrSent(anrTimestamp: Long)

    /**
     * Get an executor service for persistence purposes.
     * @return the persistence executor to use for this SDK
     */
    @InternalApi
    @AnyThread
    fun getPersistenceExecutorService(): ExecutorService

    /**
     * @return all the registered features.
     */
    @InternalApi
    fun getAllFeatures(): List<FeatureScope>

    /**
     * @param withFeatureContexts Feature contexts ([DatadogContext.featuresContext] property) to include
     * in the [DatadogContext] provided. The value should be the feature names as declared by [Feature.name].
     * Default is empty, meaning that no feature contexts will be included.
     * @return the current [DatadogContext], or null
     */
    @InternalApi
    fun getDatadogContext(withFeatureContexts: Set<String> = emptySet()): DatadogContext?

    /**
     * Reads the current [DatadogContext] asynchronously.
     * @param withFeatureContexts Feature contexts ([DatadogContext.featuresContext] property) to include
     * in the [DatadogContext] provided. The value should be the feature names as declared by [Feature.name].
     * Default is empty, meaning that no feature contexts will be included.
     * @return a future holding the [DatadogContext] in the state it has at the moment of the call
     * (or null if the SDK isn't initialized), or null if the read couldn't be scheduled.
     */
    @AnyThread
    @InternalApi
    fun getDatadogContextFuture(withFeatureContexts: Set<String> = emptySet()): Future<DatadogContext?>?

    /**
     * Flushes all currently pending tasks on the context thread and executes them synchronously on the calling thread
     *
     * You should not use this method in production code.
     */
    @InternalApi
    fun flushContextThread()

    /**
     * Flushes all stored data (send everything right now).
     */
    @InternalApi
    fun flushStoredData()
}
