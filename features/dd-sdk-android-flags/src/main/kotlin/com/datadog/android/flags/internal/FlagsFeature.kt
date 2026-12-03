/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal

import android.content.Context
import android.content.pm.ApplicationInfo
import android.util.Log
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.feature.Feature.Companion.FLAGS_FEATURE_NAME
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.api.feature.StorageBackedFeature
import com.datadog.android.api.storage.FeatureStorageConfiguration
import com.datadog.android.core.internal.utils.scheduleSafe
import com.datadog.android.flags.ExperimentationOptOutMode
import com.datadog.android.flags.FlagsClient
import com.datadog.android.flags.FlagsConfiguration
import com.datadog.android.flags.internal.evaluation.InitializationTimeoutScheduler
import com.datadog.android.flags.internal.net.ExposuresRequestFactory
import com.datadog.android.flags.internal.net.PrecomputedAssignmentsRequestFactory
import com.datadog.android.flags.internal.selection.CanonicalFlagSelection
import com.datadog.android.flags.internal.selection.FlagSelectionCanonicalizer
import com.datadog.android.flags.internal.selection.FlagSelectionResult
import com.datadog.android.flags.internal.selection.logDroppedFlagSelection
import com.datadog.android.flags.internal.storage.ExposureEventRecordWriter
import com.datadog.android.flags.internal.storage.NoOpRecordWriter
import com.datadog.android.flags.internal.storage.RecordWriter
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Type alias for a function that logs a message with a given level.
 *
 * Used to bridge between module components and a graceful policy-enabled logger.
 */
internal typealias LogWithPolicy = (String, InternalLogger.Level) -> Unit

internal class FlagsFeature(
    private val sdkCore: FeatureSdkCore,
    internal val flagsConfiguration: FlagsConfiguration
) : StorageBackedFeature {

    @Volatile
    internal var processor: EventsProcessor = NoOpEventsProcessor()

    @Volatile
    internal var dataWriter: RecordWriter = NoOpRecordWriter()

    @Volatile
    private var isInitialized = false

    /**
     * Indicates whether the app is running in debug mode.
     * Set once during onInitialize() and never changes for the process lifetime.
     */
    @Volatile
    private var isDebugBuild: Boolean = false

    /**
     * Registry of [FlagsClient] instances by name.
     * This map stores all clients created for this feature instance.
     */
    private val registeredClients: MutableMap<String, FlagsClient> = mutableMapOf()

    // region Storage Feature

    override val storageConfiguration = FeatureStorageConfiguration.DEFAULT

    override val requestFactory =
        ExposuresRequestFactory(
            internalLogger = sdkCore.internalLogger,
            customExposureEndpoint = flagsConfiguration.customExposureEndpoint
        )

    // endregion

    // region Domain Objects

    private val flagSelectionResult = FlagSelectionCanonicalizer.canonicalize(flagsConfiguration.flagSelection)

    internal val flagSelection: CanonicalFlagSelection? =
        (flagSelectionResult as? FlagSelectionResult.Selected)?.selection

    internal val precomputedRequestFactory =
        PrecomputedAssignmentsRequestFactory(
            internalLogger = sdkCore.internalLogger,
            customFlagEndpoint = flagsConfiguration.customFlagEndpoint,
            flagSelection = flagSelection
        )

    internal val initializationTimeoutScheduler = InitializationTimeoutScheduler { timeoutMs, action ->
        val executor = sdkCore.createScheduledExecutorService(INITIALIZATION_TIMEOUT_EXECUTOR_NAME)
        // Cancellation shuts down this executor. Dropping delayed tasks prevents the worker from
        // remaining alive until the original timeout and avoids reporting cancellation as an error.
        if (executor is ScheduledThreadPoolExecutor) {
            executor.executeExistingDelayedTasksAfterShutdownPolicy = false
        }
        executor.scheduleSafe(
            operationName = INITIALIZATION_TIMEOUT_OPERATION_NAME,
            delay = timeoutMs.coerceAtLeast(0),
            unit = TimeUnit.MILLISECONDS,
            internalLogger = sdkCore.internalLogger,
            runnable = {
                try {
                    action()
                } finally {
                    executor.shutdownSafely()
                }
            }
        )
        val cancellation: () -> Unit = {
            executor.shutdownSafely()
        }
        cancellation
    }

    // One executor for every maxStaleAge timer of this feature, created at the first timer.
    private val maxStaleAgeExecutorLock = Any()
    private var maxStaleAgeExecutor: ScheduledExecutorService? = null

    // Set when the feature stops, so a late timer cannot create an executor that nothing shuts down.
    private var maxStaleAgeStopped = false

    internal val maxStaleAgeScheduler = InitializationTimeoutScheduler { delayMs, action ->
        // Scheduling under the lock keeps onStop from shutting the executor down between its lookup and the call.
        val scheduled = synchronized(maxStaleAgeExecutorLock) {
            getOrCreateMaxStaleAgeExecutorLocked()?.let { executor ->
                executor to executor.scheduleSafe(
                    operationName = MAX_STALE_AGE_OPERATION_NAME,
                    delay = delayMs.coerceAtLeast(0),
                    unit = TimeUnit.MILLISECONDS,
                    internalLogger = sdkCore.internalLogger,
                    runnable = { action() }
                )
            }
        }
        val cancellation: () -> Unit = {
            scheduled?.let { (executor, future) -> cancelMaxStaleAgeTimer(executor, future) }
        }
        cancellation
    }

    // endregion

    override val name: String = FLAGS_FEATURE_NAME

    override fun onInitialize(appContext: Context) {
        if (isInitialized) {
            sdkCore.internalLogger.log(
                InternalLogger.Level.WARN,
                InternalLogger.Target.MAINTAINER,
                { "onInitialize called multiple times - ignoring duplicate call" }
            )
            return
        }
        isDebugBuild = (appContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        isInitialized = true
        synchronized(maxStaleAgeExecutorLock) { maxStaleAgeStopped = false }
        (flagSelectionResult as? FlagSelectionResult.Dropped)?.let {
            sdkCore.internalLogger.logDroppedFlagSelection(it.error)
        }
        dataWriter = createDataWriter()
        // With exposure tracking off the cache still records, so evaluations keep correct exposure verdicts.
        processor = ExposureEventsProcessor(
            writer = dataWriter,
            timeProvider = sdkCore.timeProvider,
            writeEvents = flagsConfiguration.trackExposures
        )
    }

    override fun onStop() {
        dataWriter = NoOpRecordWriter()
        isInitialized = false // Allow re-initialization if feature is restarted
        val clients = synchronized(registeredClients) {
            registeredClients.values.toList().also { registeredClients.clear() }
        }
        clients.forEach { (it as? DatadogFlagsClient)?.stop() }
        synchronized(maxStaleAgeExecutorLock) {
            maxStaleAgeStopped = true
            maxStaleAgeExecutor.also { maxStaleAgeExecutor = null }
        }?.shutdownSafely()
    }

    // Callers hold maxStaleAgeExecutorLock.
    private fun getOrCreateMaxStaleAgeExecutorLocked(): ScheduledExecutorService? = when {
        maxStaleAgeStopped -> null
        else -> maxStaleAgeExecutor ?: createMaxStaleAgeExecutor().also { maxStaleAgeExecutor = it }
    }

    // Cancelling a running future makes LoggingScheduledThreadPoolExecutor log a false error, so only a
    // queued timer is removed. A timer that already runs finishes, and its check changes nothing.
    private fun cancelMaxStaleAgeTimer(executor: ScheduledExecutorService, future: ScheduledFuture<*>?) {
        if (executor is ScheduledThreadPoolExecutor && future is Runnable) {
            executor.remove(future)
        } else {
            future?.cancel(false)
        }
    }

    private fun createMaxStaleAgeExecutor(): ScheduledExecutorService {
        val executor = sdkCore.createScheduledExecutorService(MAX_STALE_AGE_EXECUTOR_NAME)
        // A replaced timer leaves the queue at once, and shutdown drops the timers that are left.
        if (executor is ScheduledThreadPoolExecutor) {
            executor.removeOnCancelPolicy = true
            executor.executeExistingDelayedTasksAfterShutdownPolicy = false
        }
        return executor
    }

    private fun createDataWriter(): RecordWriter = ExposureEventRecordWriter(sdkCore)

    // region FlagsClient Management

    /**
     * Gets a registered [FlagsClient] by name.
     *
     * @param name The client name to lookup
     * @return The registered [FlagsClient], or null if not found
     */
    internal fun getClient(name: String): FlagsClient? = synchronized(registeredClients) { registeredClients[name] }

    internal fun getOrRegisterNewClient(
        name: String,
        experimentationOptOutMode: ExperimentationOptOutMode = ExperimentationOptOutMode.DISABLED,
        newClientFactory: () -> FlagsClient
    ): FlagsClient {
        val existingClient = synchronized(registeredClients) {
            registeredClients[name] ?: run {
                val newClient = newClientFactory()
                registeredClients[name] = newClient
                return newClient
            }
        }
        val existingMode = (existingClient as? DatadogFlagsClient)?.experimentationOptOut?.mode
        val message = if (existingMode != null && existingMode != experimentationOptOutMode) {
            "Attempted to create a FlagsClient named '$name' with experimentation opt-out mode " +
                "$experimentationOptOutMode, but one already exists with mode $existingMode. " +
                "The existing client will be used. Use a separate client name for each mode."
        } else {
            "Attempted to create a FlagsClient named '$name', but one already " +
                "exists. The existing client will be used, and new configuration will be ignored."
        }
        logErrorWithPolicy(
            message = message,
            level = InternalLogger.Level.WARN,
            shouldCrashInStrict = true
        )
        return existingClient
    }

    internal fun unregisterClient(name: String) = registeredClients.remove(name)

    internal fun clearClients() = registeredClients.clear()

    // endregion

    /**
     * Logs an error message according to the graceful mode policy.
     *
     * Policy Selection:
     * - Release builds: Graceful (log through SDK logger - conditional)
     * - Debug + gracefulMode enabled: Error (log to Android Logcat)
     * - Debug + gracefulMode disabled: Strict (crash immediately)
     *
     * @param message The error message
     * @param level The log level for conditional logging (graceful policy)
     * @param shouldCrashInStrict If true, crashes in strict policy
     */
    internal fun logErrorWithPolicy(
        message: String,
        level: InternalLogger.Level = InternalLogger.Level.ERROR,
        shouldCrashInStrict: Boolean = false
    ) {
        val formattedMessage = "$LOG_TAG $message"

        when {
            // Release build: Always graceful (conditional log through SDK)
            !isDebugBuild -> {
                sdkCore.internalLogger.log(
                    level,
                    InternalLogger.Target.USER,
                    { formattedMessage }
                )
            }

            // Debug + gracefulMode enabled: Error policy (log to Android Logcat)
            flagsConfiguration.gracefulModeEnabled -> {
                Log.e(LOG_TAG, message)
            }

            // Debug + gracefulMode disabled: Strict policy (crash if requested)
            else -> {
                if (shouldCrashInStrict) {
                    @Suppress("UnsafeThirdPartyFunctionCall") // Intentional crash for strict mode
                    error(formattedMessage)
                } else {
                    // For NoOpFlagsClient method calls (already past creation/retrieval)
                    Log.e(LOG_TAG, message)
                }
            }
        }
    }

    internal companion object {
        private const val LOG_TAG = "[Datadog Flags]"
        private const val INITIALIZATION_TIMEOUT_EXECUTOR_NAME = "flags-initialization-timeout"
        private const val INITIALIZATION_TIMEOUT_OPERATION_NAME = "Wait for Flags initialization"
        private const val MAX_STALE_AGE_EXECUTOR_NAME = "flags-max-stale-age"
        private const val MAX_STALE_AGE_OPERATION_NAME = "Check the Flags maximum stale age"
    }
}

@Suppress("UnsafeThirdPartyFunctionCall") // Android does not use a SecurityManager.
private fun ScheduledExecutorService.shutdownSafely() {
    shutdown()
}
