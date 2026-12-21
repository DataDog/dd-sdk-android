/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.core.internal

import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import android.util.Log
import androidx.annotation.AnyThread
import androidx.annotation.WorkerThread
import com.datadog.android.Datadog
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.SdkCore
import com.datadog.android.api.context.DatadogContext
import com.datadog.android.api.context.NetworkInfo
import com.datadog.android.api.context.TimeInfo
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureContextUpdateReceiver
import com.datadog.android.api.feature.FeatureEventReceiver
import com.datadog.android.api.feature.FeatureScope
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.core.InternalSdkCore
import com.datadog.android.core.configuration.BatchSize
import com.datadog.android.core.configuration.Configuration
import com.datadog.android.core.configuration.UploadFrequency
import com.datadog.android.core.internal.lifecycle.ProcessLifecycleCallback
import com.datadog.android.core.internal.logger.SdkInternalLogger
import com.datadog.android.core.internal.net.FirstPartyHostHeaderTypeResolver
import com.datadog.android.core.internal.remote.NoOpRemoteConfigFetcher
import com.datadog.android.core.internal.remote.RemoteConfigCacheReader
import com.datadog.android.core.internal.remote.RemoteConfigLifecycleCallback
import com.datadog.android.core.internal.remote.RemoteConfigNetworkFetcher
import com.datadog.android.core.internal.remote.RemoteConfigService
import com.datadog.android.core.internal.remote.RemoteConfigServiceImpl
import com.datadog.android.core.internal.remote.model.RemoteConfigSyncMetadata
import com.datadog.android.core.internal.remote.model.RemoteConfiguration
import com.datadog.android.core.internal.time.composeTimeInfo
import com.datadog.android.core.internal.utils.executeSafe
import com.datadog.android.core.internal.utils.getSafe
import com.datadog.android.core.internal.utils.safeTryWithLock
import com.datadog.android.core.internal.utils.safeWithLock
import com.datadog.android.core.internal.utils.scheduleSafe
import com.datadog.android.core.internal.utils.submitSafe
import com.datadog.android.core.thread.FlushableExecutorService
import com.datadog.android.error.internal.CrashReportsFeature
import com.datadog.android.internal.lifecycle.ProcessLifecycleMonitor
import com.datadog.android.internal.system.BuildSdkVersionProvider
import com.datadog.android.internal.telemetry.InternalTelemetryEvent
import com.datadog.android.internal.time.DefaultAppStartTimeProvider
import com.datadog.android.internal.time.TimeProvider
import com.datadog.android.privacy.TrackingConsent
import com.google.gson.JsonObject
import okhttp3.Call
import okhttp3.OkHttpClient
import java.io.File
import java.util.Collections
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Internal implementation of the [SdkCore] interface.
 * @param context the application's Android [Context]
 * @param instanceId the unique identifier for this instance
 * @param name the name of this instance
 * @param internalLoggerProvider Provider for [InternalLogger] instance.
 * @param executorServiceFactory Custom factory for executors, used only in unit-tests
 * @param buildSdkVersionProvider Build.VERSION.SDK_INT provider used for the test
 * @param remoteConfigServiceFactory Factory for creating the remote config service, defaults to the real implementation
 */
@Suppress("TooManyFunctions")
internal class DatadogCore(
    context: Context,
    internal val instanceId: String,
    override val name: String,
    internalLoggerProvider: (FeatureSdkCore) -> InternalLogger = { SdkInternalLogger(it) },
    // only for unit tests
    private val executorServiceFactory: FlushableExecutorService.Factory? = null,
    private val buildSdkVersionProvider: BuildSdkVersionProvider = BuildSdkVersionProvider.DEFAULT,
    private val remoteConfigServiceFactory: RemoteConfigService.Factory = DEFAULT_REMOTE_CONFIG_SERVICE_FACTORY
) : InternalSdkCore {

    internal lateinit var coreFeature: CoreFeature

    internal var remoteConfigService: RemoteConfigService? = null

    internal var rcLifecycleMonitor: ProcessLifecycleMonitor? = null

    private lateinit var shutdownHook: Thread

    internal val features: MutableMap<String, SdkFeature> = ConcurrentHashMap()

    internal val appContext: Context = context.applicationContext

    internal var contextProvider: ContextProvider = NoOpContextProvider()

    internal val isActive: Boolean
        get() = coreFeature.initialized.get()

    private var processLifecycleMonitor: ProcessLifecycleMonitor? = null

    @Suppress("UnsafeThirdPartyFunctionCall") // the argument is always empty
    internal val featureContextUpdateReceivers: MutableSet<FeatureContextUpdateReceiver> =
        Collections.newSetFromMap(ConcurrentHashMap())

    // region SdkCore

    /** @inheritDoc */
    override val time: TimeInfo
        get() {
            return timeProvider.composeTimeInfo()
        }

    /** @inheritDoc */
    override val service: String
        get() = coreFeature.serviceName

    /** @inheritDoc */
    override val source: String
        get() = coreFeature.sourceName

    /** @inheritDoc */
    override val firstPartyHostResolver: FirstPartyHostHeaderTypeResolver
        get() = coreFeature.firstPartyHostHeaderTypeResolver

    /** @inheritDoc */
    override val internalLogger: InternalLogger = internalLoggerProvider(this)

    /** @inheritDoc */
    override val timeProvider: TimeProvider
        get() = coreFeature.timeProvider

    /** @inheritDoc */
    override var isDeveloperModeEnabled: Boolean = false
        internal set

    /** @inheritDoc */
    override fun registerFeature(feature: Feature) {
        val sdkFeature = SdkFeature(
            coreFeature,
            contextProvider,
            feature,
            internalLogger
        )
        features[feature.name] = sdkFeature
        sdkFeature.initialize(appContext, instanceId)

        if (feature.name == Feature.RUM_FEATURE_NAME) {
            coreFeature.ndkCrashHandler.handleNdkCrash(this)
        }
    }

    /** @inheritDoc */
    override fun getFeature(featureName: String): FeatureScope? {
        return features[featureName]
    }

    /** @inheritDoc */
    @AnyThread
    override fun setTrackingConsent(consent: TrackingConsent) {
        coreFeature.contextExecutorService.executeSafe("DatadogCore.setTrackingConsent", internalLogger) {
            coreFeature.trackingConsentProvider.setConsent(consent)
        }
    }

    /** @inheritDoc */
    @AnyThread
    override fun setUserInfo(
        id: String,
        name: String?,
        email: String?,
        extraInfo: Map<String, Any>
    ) {
        val extraInfoSnapshot = extraInfo.toMap()
        coreFeature.contextExecutorService.executeSafe("DatadogCore.setUserInfo", internalLogger) {
            coreFeature.userInfoProvider.setUserInfo(id, name, email, extraInfoSnapshot)
        }
    }

    /** @inheritDoc */
    @AnyThread
    override fun addUserProperties(extraInfo: Map<String, Any>) {
        val extraInfoSnapshot = extraInfo.toMap()
        coreFeature.contextExecutorService.executeSafe("DatadogCore.addUserProperties", internalLogger) {
            coreFeature.userInfoProvider.addUserProperties(extraInfoSnapshot)
        }
    }

    /** @inheritDoc */
    @AnyThread
    override fun removeUserProperties(keys: Collection<String>) {
        val keysSnapshot = keys.toList()
        coreFeature.contextExecutorService.executeSafe("DatadogCore.removeUserProperties", internalLogger) {
            coreFeature.userInfoProvider.removeUserProperties(keysSnapshot)
        }
    }

    /** @inheritDoc */
    @AnyThread
    override fun clearUserInfo() {
        coreFeature.contextExecutorService.executeSafe("DatadogCore.clearUserInfo", internalLogger) {
            coreFeature.userInfoProvider.clearUserInfo()
        }
    }

    /** @inheritDoc */
    @AnyThread
    override fun clearAllData() {
        coreFeature.contextExecutorService.executeSafe("DatadogCore.clearAllData", internalLogger) {
            features.values.forEach {
                it.clearAllData()
            }
            getPersistenceExecutorService().executeSafe("Clear all data", internalLogger) {
                coreFeature.clearAllData()
            }
        }
    }

    override fun setAccountInfo(
        id: String,
        name: String?,
        extraInfo: Map<String, Any>
    ) {
        val extraInfoSnapshot = extraInfo.toMap()
        coreFeature.contextExecutorService.executeSafe("DatadogCore.setAccountInfo", internalLogger) {
            coreFeature.accountInfoProvider.setAccountInfo(id, name, extraInfoSnapshot)
        }
    }

    override fun addAccountExtraInfo(
        extraInfo: Map<String, Any>
    ) {
        val extraInfoSnapshot = extraInfo.toMap()
        coreFeature.contextExecutorService.executeSafe("DatadogCore.addAccountExtraInfo", internalLogger) {
            coreFeature.accountInfoProvider.addExtraInfo(extraInfoSnapshot)
        }
    }

    /** @inheritDoc */
    @AnyThread
    override fun removeAccountExtraInfo(keys: Collection<String>) {
        val keysSnapshot = keys.toList()
        coreFeature.contextExecutorService.executeSafe("DatadogCore.removeAccountExtraInfo", internalLogger) {
            coreFeature.accountInfoProvider.removeExtraInfo(keysSnapshot)
        }
    }

    override fun clearAccountInfo() {
        coreFeature.contextExecutorService.executeSafe("DatadogCore.clearAccountInfo", internalLogger) {
            coreFeature.accountInfoProvider.clearAccountInfo()
        }
    }

    /** @inheritDoc */
    override fun updateFeatureContext(
        featureName: String,
        useContextThread: Boolean,
        updateCallback: (context: MutableMap<String, Any?>) -> Unit
    ) {
        val runnable = runnable@{
            val feature = features[featureName] ?: return@runnable
            feature.featureContextLock.writeLock().safeTryWithLock(1, TimeUnit.SECONDS, internalLogger) {
                val currentContext = feature.featureContext
                updateCallback(currentContext)
                featureContextUpdateReceivers.forEach {
                    it.onContextUpdate(featureName, currentContext)
                }
            }
        }
        if (useContextThread) {
            coreFeature.contextExecutorService.executeSafe(
                "DatadogCore.updateFeatureContext-$featureName",
                internalLogger,
                runnable
            )
        } else {
            runnable.invoke()
        }
    }

    /** @inheritDoc */
    override fun getFeatureContext(featureName: String, useContextThread: Boolean): Map<String, Any?> {
        val callable = Callable {
            val feature = features[featureName] ?: return@Callable emptyMap()
            return@Callable feature.featureContextLock.readLock().safeWithLock(internalLogger) {
                // Creating copy here is VERY important - this will make
                // independent snapshot of the features context which is not affected by the
                // changes which can be made later by another thread.
                // Use HashMap instead of .toMutableMap() for faster init
                @Suppress("UnsafeThirdPartyFunctionCall") // NPE cannot happen here
                HashMap(feature.featureContext)
            }.orEmpty()
        }
        return if (useContextThread) {
            coreFeature.contextExecutorService
                .submitSafe(
                    "DatadogCore.getFeatureContext-$featureName",
                    internalLogger,
                    callable
                )
                ?.getSafe("DatadogCore.getFeatureContext-$featureName", internalLogger)
                .orEmpty()
        } else {
            @Suppress("UnsafeThirdPartyFunctionCall") // not 3rd party
            callable.call()
        }
    }

    /** @inheritDoc */
    override fun setEventReceiver(featureName: String, receiver: FeatureEventReceiver) {
        val feature = features[featureName]
        if (feature == null) {
            internalLogger.log(
                InternalLogger.Level.WARN,
                InternalLogger.Target.USER,
                { MISSING_FEATURE_FOR_EVENT_RECEIVER.format(Locale.US, featureName) }
            )
        } else {
            if (feature.eventReceiver.get() != null) {
                internalLogger.log(
                    InternalLogger.Level.WARN,
                    InternalLogger.Target.USER,
                    { EVENT_RECEIVER_ALREADY_EXISTS.format(Locale.US, featureName) }
                )
            }
            feature.eventReceiver.set(receiver)
        }
    }

    override fun setContextUpdateReceiver(listener: FeatureContextUpdateReceiver) {
        // the argument is always non - null, so we can suppress the warning
        @Suppress("UnsafeThirdPartyFunctionCall")
        if (featureContextUpdateReceivers.contains(listener)) {
            internalLogger.log(
                InternalLogger.Level.WARN,
                InternalLogger.Target.USER,
                { CONTEXT_UPDATE_LISTENER_ALREADY_REGISTERED.format(Locale.US, listener) }
            )
        }
        features.forEach {
            val currentContext = getFeatureContext(it.key, false)
            if (currentContext.isNotEmpty()) {
                listener.onContextUpdate(it.key, currentContext)
            }
        }
        featureContextUpdateReceivers.add(listener)
    }

    override fun removeContextUpdateReceiver(listener: FeatureContextUpdateReceiver) {
        featureContextUpdateReceivers.remove(listener)
    }

    /** @inheritDoc */
    override fun removeEventReceiver(featureName: String) {
        features[featureName]?.eventReceiver?.set(null)
    }

    /** @inheritDoc */
    override fun createSingleThreadExecutorService(executorContext: String): ExecutorService {
        return coreFeature.createExecutorService(executorContext)
    }

    /** @inheritDoc */
    override fun createScheduledExecutorService(executorContext: String): ScheduledExecutorService {
        return coreFeature.createScheduledExecutorService(executorContext)
    }

    /** @inheritDoc */
    override fun createOkHttpCallFactory(block: OkHttpClient.Builder.() -> Unit): Call.Factory {
        return coreFeature.createOkHttpCallFactory(block)
    }

    override fun setAnonymousId(anonymousId: UUID?) {
        coreFeature.contextExecutorService.executeSafe("DatadogCore.setAnonymousId", internalLogger) {
            coreFeature.userInfoProvider.setAnonymousId(anonymousId?.toString())
        }
    }

    override fun isCoreActive(): Boolean = isActive

    // endregion

    // region InternalSdkCore

    override val networkInfo: NetworkInfo
        get() = coreFeature.networkInfoProvider.getLatestNetworkInfo()

    override val trackingConsent: TrackingConsent
        get() {
            return coreFeature.contextExecutorService.submitSafe(
                "getTrackingConsent",
                internalLogger,
                Callable {
                    coreFeature.trackingConsentProvider.getConsent()
                }
            )?.getSafe("getTrackingConsent", internalLogger) ?: TrackingConsent.NOT_GRANTED
        }

    override val rootStorageDir: File
        get() = coreFeature.storageDir

    @get:WorkerThread
    override val lastViewEvent: JsonObject?
        get() = coreFeature.lastViewEvent

    @get:WorkerThread
    override val lastFatalAnrSent: Long?
        get() = coreFeature.lastFatalAnrSent

    override val appStartTimeNs: Long
        get() = coreFeature.appStartTimeNs

    override val appUptimeNs: Long
        get() = coreFeature.appUptimeNs

    @WorkerThread
    override fun writeLastViewEvent(data: ByteArray) {
        // we need to write it only if we are going to read ApplicationExitInfo (available on
        // API 30+) or if there is NDK crash tracking enabled
        if (buildSdkVersionProvider.isAtLeastR ||
            features.containsKey(Feature.NDK_CRASH_REPORTS_FEATURE_NAME)
        ) {
            coreFeature.writeLastViewEvent(data)
        } else {
            internalLogger.log(
                InternalLogger.Level.INFO,
                InternalLogger.Target.MAINTAINER,
                { NO_NEED_TO_WRITE_LAST_VIEW_EVENT }
            )
        }
    }

    @WorkerThread
    override fun writeLastFatalAnrSent(anrTimestamp: Long) {
        coreFeature.writeLastFatalAnrSent(anrTimestamp)
    }

    override fun getPersistenceExecutorService(): ExecutorService {
        return coreFeature.persistenceExecutorService
    }

    override fun getAllFeatures(): List<FeatureScope> {
        return features.values.toList()
    }

    override fun getDatadogContext(withFeatureContexts: Set<String>): DatadogContext? {
        return getDatadogContextFuture(withFeatureContexts)
            ?.getSafe("getDatadogContext", internalLogger)
    }

    override fun getDatadogContextFuture(withFeatureContexts: Set<String>): Future<DatadogContext?>? {
        return coreFeature.contextExecutorService
            .submitSafe(
                "getDatadogContextFuture",
                internalLogger,
                Callable {
                    with(contextProvider) { if (this is NoOpContextProvider) null else getContext(withFeatureContexts) }
                }
            )
    }

    override val remoteConfiguration: RemoteConfiguration?
        get() = remoteConfigService?.getCurrentConfig()

    override val remoteConfigurationSyncMetadata: RemoteConfigSyncMetadata?
        get() = remoteConfigService?.getSyncMetadata()

    // endregion

    // region Internal

    internal fun initialize(configuration: Configuration) {
        if (!isEnvironmentNameValid(configuration.env)) {
            @Suppress("ThrowingInternalException")
            throw IllegalArgumentException(MESSAGE_ENV_NAME_NOT_VALID)
        }

        val isDebug = isAppDebuggable(appContext)

        var mutableConfig = configuration
        if (isDebug and configuration.coreConfig.enableDeveloperModeWhenDebuggable) {
            mutableConfig = modifyConfigurationForDeveloperDebug(configuration)
            isDeveloperModeEnabled = true
            Datadog.setVerbosity(Log.VERBOSE)
        }

        // always initialize Core Features first
        val flushableExecutorServiceFactory =
            executorServiceFactory ?: CoreFeature.DEFAULT_FLUSHABLE_EXECUTOR_SERVICE_FACTORY
        coreFeature = CoreFeature(
            internalLogger,
            DefaultAppStartTimeProvider(timeProviderFactory = { timeProvider }),
            flushableExecutorServiceFactory,
            CoreFeature.DEFAULT_SCHEDULED_EXECUTOR_SERVICE_FACTORY
        )
        coreFeature.initialize(
            appContext,
            instanceId,
            mutableConfig,
            TrackingConsent.PENDING
        )

        contextProvider = DatadogContextProvider(coreFeature) {
            // useContextThread = false to infer the caller thread (caller is responsible for the thread selection)
            getFeatureContext(it, false)
        }

        applyAdditionalConfiguration(mutableConfig.additionalConfig)

        setupRemoteConfiguration(mutableConfig)

        mutableConfig = mutableConfig.copy(
            crashReportsEnabled = remoteConfiguration?.rum?.crashReportsEnabled
                ?: mutableConfig.crashReportsEnabled
        )

        if (mutableConfig.crashReportsEnabled) {
            initializeCrashReportFeature()
        }

        setupLifecycleMonitorCallback(appContext)

        setupShutdownHook()
        sendCoreConfigurationTelemetryEvent(mutableConfig)
    }

    internal fun setupRemoteConfiguration(configuration: Configuration) {
        if (configuration.coreConfig.remoteConfigurationMode is Configuration.RemoteConfigurationMode.StoreOnly &&
            coreFeature.isMainProcess
        ) {
            updateLastUsedRemoteConfiguration(configuration.coreConfig)
        }
        val id = configuration.coreConfig.remoteConfigurationId ?: return
        val fetcher = if (coreFeature.isMainProcess) {
            RemoteConfigNetworkFetcher(
                callFactoryProvider = { httpCache ->
                    coreFeature.createOkHttpCallFactory {
                        cache(httpCache)
                        val proxy = configuration.coreConfig.proxy
                        if (proxy != null) {
                            proxy(proxy)
                            proxyAuthenticator(configuration.coreConfig.proxyAuth)
                        }
                    }
                },
                internalLogger = internalLogger,
                storageDir = coreFeature.storageDir
            )
        } else {
            // Secondary process: read from the JSON file written by the main process,
            // but never fetch from the network or create an OkHttp cache.
            NoOpRemoteConfigFetcher()
        }
        remoteConfigService = remoteConfigServiceFactory.create(
            remoteConfigurationId = id,
            remoteConfigurationEndpoint = configuration.coreConfig.site.remoteConfigurationEndpoint,
            fetcher = fetcher,
            storageDir = coreFeature.storageDir,
            executor = coreFeature.uploadExecutorService,
            internalLogger = internalLogger,
            timeProvider = coreFeature.timeProvider,
            mode = configuration.coreConfig.remoteConfigurationMode
        )
        remoteConfigService?.syncWithRemote()

        val service = remoteConfigService ?: return
        if (appContext is Application && coreFeature.isMainProcess) {
            rcLifecycleMonitor = ProcessLifecycleMonitor(
                RemoteConfigLifecycleCallback(service)
            ).apply {
                appContext.registerActivityLifecycleCallbacks(this)
            }
        }
    }

    private fun updateLastUsedRemoteConfiguration(coreConfig: Configuration.Core) {
        val rcId = coreConfig.remoteConfigurationId
        val storageFolderName = coreFeature.storageDir.name
        coreFeature.uploadExecutorService.executeSafe(LAST_USED_RC_OPERATION_NAME, internalLogger) {
            val cacheDir = appContext.cacheDir
            if (rcId != null) {
                RemoteConfigCacheReader.writeLastUsed(
                    cacheDir = cacheDir,
                    instanceName = name,
                    rcId = rcId,
                    site = coreConfig.site,
                    folderName = storageFolderName,
                    internalLogger = internalLogger
                )
            } else {
                RemoteConfigCacheReader.deleteLastUsed(cacheDir, name, internalLogger)
            }
        }
    }

    private fun initializeCrashReportFeature() {
        val crashReportsFeature = CrashReportsFeature(this)
        registerFeature(crashReportsFeature)
    }

    @Suppress("FunctionMaxLength")
    private fun modifyConfigurationForDeveloperDebug(configuration: Configuration): Configuration {
        return configuration.copy(
            coreConfig = configuration.coreConfig.copy(
                batchSize = BatchSize.SMALL,
                uploadFrequency = UploadFrequency.FREQUENT
            )
        )
    }

    @Suppress("CyclomaticComplexMethod")
    private fun applyAdditionalConfiguration(
        additionalConfiguration: Map<String, Any>
    ) {
        // NOTE: be careful with the logic in this method - it is a part of initialization sequence,
        // so some things may yet not be initialized -> not accessible, some things may already be
        // initialized and be not mutable anymore
        additionalConfiguration[Datadog.DD_SOURCE_TAG]?.let {
            if (it is String && it.isNotBlank()) {
                coreFeature.sourceName = it
            }
        }

        additionalConfiguration[Datadog.DD_SDK_VERSION_TAG]?.let {
            if (it is String && it.isNotBlank()) {
                coreFeature.sdkVersion = it
            }
        }

        additionalConfiguration[Datadog.DD_APP_VERSION_TAG]?.let {
            if (it is String && it.isNotBlank()) {
                coreFeature.packageVersionProvider.version = it
            }
        }
    }

    private fun setupLifecycleMonitorCallback(appContext: Context) {
        if (appContext is Application) {
            processLifecycleMonitor = ProcessLifecycleMonitor(
                ProcessLifecycleCallback(
                    appContext,
                    name,
                    internalLogger
                )
            ).apply {
                appContext.registerActivityLifecycleCallbacks(this)
            }
        }
    }

    private fun isEnvironmentNameValid(envName: String): Boolean {
        return envName.matches(Regex(ENV_NAME_VALIDATION_REG_EX))
    }

    private fun isAppDebuggable(context: Context): Boolean {
        return (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    }

    private fun setupShutdownHook() {
        // Issue #154 (“Thread starting during runtime shutdown”)
        // Make sure we stop Datadog when the Runtime shuts down
        try {
            val hookRunnable = Runnable { stop() }

            @Suppress("UnsafeThirdPartyFunctionCall") // NPE cannot happen here
            shutdownHook = Thread(hookRunnable, SHUTDOWN_THREAD_NAME)
            @Suppress("UnsafeThirdPartyFunctionCall") // NPE cannot happen here
            Runtime.getRuntime().addShutdownHook(shutdownHook)
        } catch (e: IllegalStateException) {
            // Most probably Runtime is already shutting down
            internalLogger.log(
                InternalLogger.Level.ERROR,
                InternalLogger.Target.MAINTAINER,
                { "Unable to add shutdown hook, Runtime is already shutting down" },
                e
            )
            stop()
        } catch (e: IllegalArgumentException) {
            // can only happen if hook is already added, or already running
            internalLogger.log(
                InternalLogger.Level.ERROR,
                InternalLogger.Target.MAINTAINER,
                { "Shutdown hook was rejected" },
                e
            )
        } catch (e: SecurityException) {
            internalLogger.log(
                InternalLogger.Level.ERROR,
                InternalLogger.Target.MAINTAINER,
                { "Security Manager denied adding shutdown hook " },
                e
            )
        }
    }

    private fun removeShutdownHook() {
        if (this::shutdownHook.isInitialized) {
            try {
                Runtime.getRuntime().removeShutdownHook(shutdownHook)
            } catch (e: IllegalStateException) {
                // Most probably Runtime is already shutting down
                internalLogger.log(
                    InternalLogger.Level.ERROR,
                    InternalLogger.Target.MAINTAINER,
                    { "Unable to remove shutdown hook, Runtime is already shutting down" },
                    e
                )
            } catch (e: SecurityException) {
                internalLogger.log(
                    InternalLogger.Level.ERROR,
                    InternalLogger.Target.MAINTAINER,
                    { "Security Manager denied removing shutdown hook " },
                    e
                )
            }
        }
    }

    @Suppress("FunctionMaxLength")
    private fun sendCoreConfigurationTelemetryEvent(configuration: Configuration) {
        val runnable = Runnable {
            val rumFeature = getFeature(Feature.RUM_FEATURE_NAME) ?: return@Runnable

            val event = InternalTelemetryEvent.Configuration(
                trackErrors = configuration.crashReportsEnabled,
                batchSize = configuration.coreConfig.batchSize.windowDurationMs,
                useProxy = configuration.coreConfig.proxy != null,
                useLocalEncryption = configuration.coreConfig.encryption != null,
                batchUploadFrequency = configuration.coreConfig.uploadFrequency.baseStepMs,
                batchProcessingLevel = configuration.coreConfig.batchProcessingLevel.maxBatchesPerUploadJob
            )
            rumFeature.sendEvent(event)
        }

        coreFeature.uploadExecutorService.scheduleSafe(
            "Configuration telemetry",
            CONFIGURATION_TELEMETRY_DELAY_MS,
            TimeUnit.MILLISECONDS,
            internalLogger,
            runnable
        )
    }

    /**
     * Stops all process for this instance of the Datadog SDK.
     */
    internal fun stop() {
        features.keys.forEach {
            features.remove(it)?.stop()
        }

        val lifecycleMonitor = processLifecycleMonitor
        if (appContext is Application && lifecycleMonitor != null) {
            appContext.unregisterActivityLifecycleCallbacks(lifecycleMonitor)
        }
        processLifecycleMonitor = null

        val rcMonitor = rcLifecycleMonitor
        if (appContext is Application && rcMonitor != null) {
            appContext.unregisterActivityLifecycleCallbacks(rcMonitor)
        }
        rcLifecycleMonitor = null
        remoteConfigService?.stop()
        remoteConfigService = null

        contextProvider = NoOpContextProvider()
        coreFeature.stop()
        isDeveloperModeEnabled = false

        removeShutdownHook()
    }

    @WorkerThread
    override fun flushContextThread() {
        coreFeature.flushContextThread()
    }

    @WorkerThread
    override fun flushStoredData() {
        // We need to drain and shutdown the executors first to make sure we avoid duplicated
        // data due to async operations.
        coreFeature.drainAndShutdownExecutors()

        features.values.forEach {
            it.flushStoredData()
        }
    }

    // endregion

    companion object {
        internal const val SHUTDOWN_THREAD_NAME = "datadog_shutdown"

        internal const val ENV_NAME_VALIDATION_REG_EX = "[a-zA-Z0-9_:./-]{0,195}[a-zA-Z0-9_./-]"
        internal const val MESSAGE_ENV_NAME_NOT_VALID =
            "The environment name should contain maximum 196 of the following allowed characters " +
                "[a-zA-Z0-9_:./-] and should never finish with a semicolon." +
                "In this case the Datadog SDK will not be initialised."

        internal const val MISSING_FEATURE_FOR_EVENT_RECEIVER =
            "Cannot add event receiver for feature \"%s\", it is not registered."
        internal const val EVENT_RECEIVER_ALREADY_EXISTS =
            "Feature \"%s\" already has event receiver registered, overwriting it."

        internal const val NO_NEED_TO_WRITE_LAST_VIEW_EVENT =
            "No need to write last RUM view event: NDK" +
                " crash reports feature is not enabled and API is below 30."

        internal const val CONTEXT_UPDATE_LISTENER_ALREADY_REGISTERED =
            "SDK core already has \"%s\" listener registered."

        internal val CONFIGURATION_TELEMETRY_DELAY_MS = TimeUnit.SECONDS.toMillis(5)

        internal const val LAST_USED_RC_OPERATION_NAME = "rc last-used record update"

        internal val DEFAULT_REMOTE_CONFIG_SERVICE_FACTORY =
            RemoteConfigService.Factory {
                    id,
                    endpoint,
                    fetcher,
                    storageDir,
                    executor,
                    logger,
                    timeProvider,
                    mode
                ->
                RemoteConfigServiceImpl(
                    remoteConfigurationId = id,
                    remoteConfigurationEndpoint = endpoint,
                    fetcher = fetcher,
                    storageDir = storageDir,
                    executor = executor,
                    internalLogger = logger,
                    timeProvider = timeProvider,
                    mode = mode
                )
            }
    }
}
