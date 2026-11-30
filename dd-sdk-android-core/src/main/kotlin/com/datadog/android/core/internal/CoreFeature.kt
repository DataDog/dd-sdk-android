/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.core.internal

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Process
import androidx.annotation.RequiresApi
import androidx.annotation.WorkerThread
import com.datadog.android.BuildConfig
import com.datadog.android.Datadog
import com.datadog.android.DatadogSite
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.storage.RawBatchEvent
import com.datadog.android.core.configuration.BackPressureStrategy
import com.datadog.android.core.configuration.BatchProcessingLevel
import com.datadog.android.core.configuration.BatchSize
import com.datadog.android.core.configuration.Configuration
import com.datadog.android.core.configuration.UploadFrequency
import com.datadog.android.core.configuration.UploadSchedulerStrategy
import com.datadog.android.core.internal.account.DatadogAccountInfoProvider
import com.datadog.android.core.internal.account.MutableAccountInfoProvider
import com.datadog.android.core.internal.account.NoOpMutableAccountInfoProvider
import com.datadog.android.core.internal.data.upload.CurlInterceptor
import com.datadog.android.core.internal.data.upload.GzipRequestInterceptor
import com.datadog.android.core.internal.data.upload.RotatingDnsResolver
import com.datadog.android.core.internal.net.DefaultFirstPartyHostHeaderTypeResolver
import com.datadog.android.core.internal.net.info.BroadcastReceiverNetworkInfoProvider
import com.datadog.android.core.internal.net.info.CallbackNetworkInfoProvider
import com.datadog.android.core.internal.net.info.NetworkInfoProvider
import com.datadog.android.core.internal.net.info.NoOpNetworkInfoProvider
import com.datadog.android.core.internal.persistence.JsonObjectDeserializer
import com.datadog.android.core.internal.persistence.file.FilePersistenceConfig
import com.datadog.android.core.internal.persistence.file.batch.BatchFileReaderWriter
import com.datadog.android.core.internal.persistence.file.deleteSafe
import com.datadog.android.core.internal.persistence.file.existsSafe
import com.datadog.android.core.internal.persistence.file.readTextSafe
import com.datadog.android.core.internal.persistence.file.writeTextSafe
import com.datadog.android.core.internal.privacy.ConsentProvider
import com.datadog.android.core.internal.privacy.NoOpConsentProvider
import com.datadog.android.core.internal.privacy.TrackingConsentProvider
import com.datadog.android.core.internal.system.AndroidInfoProvider
import com.datadog.android.core.internal.system.AppVersionProvider
import com.datadog.android.core.internal.system.BroadcastReceiverSystemInfoProvider
import com.datadog.android.core.internal.system.DefaultAndroidInfoProvider
import com.datadog.android.core.internal.system.DefaultAppVersionProvider
import com.datadog.android.core.internal.system.NoOpAndroidInfoProvider
import com.datadog.android.core.internal.system.NoOpAppVersionProvider
import com.datadog.android.core.internal.system.NoOpSystemInfoProvider
import com.datadog.android.core.internal.system.SystemInfoProvider
import com.datadog.android.core.internal.thread.BackPressureExecutorService
import com.datadog.android.core.internal.thread.BackPressuredBlockingQueue
import com.datadog.android.core.internal.thread.BroadcastReceiverThread
import com.datadog.android.core.internal.thread.DatadogThreadFactory
import com.datadog.android.core.internal.thread.LoggingScheduledThreadPoolExecutor
import com.datadog.android.core.internal.thread.ScheduledExecutorServiceFactory
import com.datadog.android.core.internal.time.DatadogNtpEndpoint
import com.datadog.android.core.internal.time.KronosTimeProvider
import com.datadog.android.core.internal.time.LoggingSyncListener
import com.datadog.android.core.internal.user.DatadogUserInfoProvider
import com.datadog.android.core.internal.user.MutableUserInfoProvider
import com.datadog.android.core.internal.user.NoOpMutableUserInfoProvider
import com.datadog.android.core.internal.utils.executeSafe
import com.datadog.android.core.internal.utils.getSafe
import com.datadog.android.core.internal.utils.submitSafe
import com.datadog.android.core.persistence.PersistenceStrategy
import com.datadog.android.core.thread.FlushableExecutorService
import com.datadog.android.internal.system.BuildSdkVersionProvider
import com.datadog.android.internal.telemetry.TelemetryContext
import com.datadog.android.internal.time.AppStartTimeProvider
import com.datadog.android.internal.time.DefaultTimeProvider
import com.datadog.android.internal.time.TimeProvider
import com.datadog.android.internal.utils.allowThreadDiskReads
import com.datadog.android.internal.utils.getSystemServiceAs
import com.datadog.android.ndk.internal.DatadogNdkCrashHandler
import com.datadog.android.ndk.internal.NdkCrashHandler
import com.datadog.android.ndk.internal.NdkCrashLogDeserializer
import com.datadog.android.ndk.internal.NoOpNdkCrashHandler
import com.datadog.android.privacy.TrackingConsent
import com.datadog.android.security.Encryption
import com.google.gson.JsonObject
import com.lyft.kronos.AndroidClockFactory
import com.lyft.kronos.KronosClock
import okhttp3.Call
import okhttp3.CipherSuite
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.TlsVersion
import java.io.File
import java.io.FileNotFoundException
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@Suppress("TooManyFunctions")
internal class CoreFeature(
    private val internalLogger: InternalLogger,
    private val appStartTimeProvider: AppStartTimeProvider,
    private val executorServiceFactory: FlushableExecutorService.Factory,
    private val scheduledExecutorServiceFactory: ScheduledExecutorServiceFactory,
    private val buildSdkVersionProvider: BuildSdkVersionProvider = BuildSdkVersionProvider.DEFAULT
) {

    /**
     * Lazy-initialized shared OkHttpClient instance with FIPS 140-2 compliant configuration.
     * This base client is used as the foundation for all HTTP clients in the SDK.
     * When creating new clients via newBuilder(), the new clients will share the
     * dispatcher (thread pool) and connection pool with this base client, reducing
     * resource consumption across the SDK.
     *
     * Configuration includes:
     * - FIPS 140-2 compliant TLS 1.2/1.3 with restricted cipher suites for GovCloud support
     * - Network timeouts (45 seconds)
     * - HTTP/2 and HTTP/1.1 protocol support
     * - Rotating DNS resolver for reliability
     */
    @Suppress("SpreadOperator", "UnsafeThirdPartyFunctionCall")
    private val lazySharedOkHttpClient: OkHttpClient by lazy {
        val connectionSpec = ConnectionSpec.Builder(ConnectionSpec.RESTRICTED_TLS)
            .tlsVersions(TlsVersion.TLS_1_2, TlsVersion.TLS_1_3)
            .cipherSuites(*RESTRICTED_CIPHER_SUITES)
            .build()

        OkHttpClient.Builder()
            .callTimeout(NETWORK_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .writeTimeout(NETWORK_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
            .connectionSpecs(listOf(connectionSpec))
            .dns(RotatingDnsResolver(timeProvider = timeProvider)) // NPE cannot happen here
            .build()
    }

    internal class OkHttpCallFactory(factory: () -> OkHttpClient) : Call.Factory {
        val okhttpClient by lazy(factory)

        override fun newCall(request: Request): Call = okhttpClient.newCall(request)
    }

    internal val initialized = AtomicBoolean(false)
    internal var appContext: Context? = null

    internal var firstPartyHostHeaderTypeResolver =
        DefaultFirstPartyHostHeaderTypeResolver(emptyMap())
    internal var networkInfoProvider: NetworkInfoProvider = NoOpNetworkInfoProvider()
    internal var systemInfoProvider: SystemInfoProvider = NoOpSystemInfoProvider()
    internal var timeProvider: TimeProvider = DefaultTimeProvider()
    internal var trackingConsentProvider: ConsentProvider = NoOpConsentProvider()
    internal var userInfoProvider: MutableUserInfoProvider = NoOpMutableUserInfoProvider()
    internal var accountInfoProvider: MutableAccountInfoProvider = NoOpMutableAccountInfoProvider()
    internal var contextProvider: ContextProvider = NoOpContextProvider()
    internal var packageVersionProvider: AppVersionProvider = NoOpAppVersionProvider()
    internal var androidInfoProvider: AndroidInfoProvider = NoOpAndroidInfoProvider()

    @Volatile
    private var needsClearTextHttp: Boolean = false

    internal lateinit var callFactory: OkHttpCallFactory
    internal var kronosClock: KronosClock? = null

    @Volatile
    internal var clientToken: String = ""

    @Volatile
    internal var serviceName: String = ""

    @Volatile
    internal var sourceName: String = DEFAULT_SOURCE_NAME

    @Volatile
    internal var sdkVersion: String = DEFAULT_SDK_VERSION

    @Volatile
    internal var isMainProcess: Boolean = true

    @Volatile
    internal var envName: String = ""

    @Volatile
    internal var variant: String = ""
    internal var batchSize: BatchSize = BatchSize.MEDIUM
    internal var uploadFrequency: UploadFrequency = UploadFrequency.AVERAGE
    internal var batchProcessingLevel: BatchProcessingLevel = BatchProcessingLevel.MEDIUM
    internal var metricTelemetrySampleRateBypass: Float? = null
    internal var ndkCrashHandler: NdkCrashHandler = NoOpNdkCrashHandler()

    @Volatile
    internal var site: DatadogSite = DatadogSite.US1

    @Volatile
    internal var appBuildId: String? = null

    @Volatile
    internal var remoteConfigurationId: String? = null
    internal var customUploadSchedulerStrategy: UploadSchedulerStrategy? = null

    internal lateinit var uploadExecutorService: ScheduledThreadPoolExecutor
    internal lateinit var persistenceExecutorService: FlushableExecutorService
    internal lateinit var contextExecutorService: ThreadPoolExecutor

    @Volatile
    internal var contextThread: Thread? = null
    internal lateinit var broadcastReceiverThread: BroadcastReceiverThread
    internal lateinit var backpressureStrategy: BackPressureStrategy

    internal var localDataEncryption: Encryption? = null
    internal var persistenceStrategyFactory: PersistenceStrategy.Factory? = null
    internal lateinit var storageDir: File

    internal val appStartTimeNs: Long
        get() = appStartTimeProvider.appStartTimeNs

    internal val appUptimeNs: Long
        get() = appStartTimeProvider.appUptimeNs

    // lazy here on purpose: we need to read it only once, even if it is used in different features
    @get:WorkerThread
    internal val lastViewEvent: JsonObject? by lazy {
        // TODO RUM-1462 address Thread safety
        @Suppress("ThreadSafety") // called in worker thread context
        val viewEvent = readLastViewEvent()
        if (viewEvent != null) {
            @Suppress("ThreadSafety") // called in worker thread context
            deleteLastViewEvent()
        }
        viewEvent
    }

    @get:WorkerThread
    private val lastViewEventFile: File by lazy { File(storageDir, LAST_RUM_VIEW_EVENT_FILE_NAME) }
    private val lastViewEventFileWriter: BatchFileReaderWriter by lazy {
        BatchFileReaderWriter.create(
            internalLogger = internalLogger,
            encryption = localDataEncryption
        )
    }

    internal val lastFatalAnrSent: Long?
        get() {
            val file = File(storageDir, LAST_FATAL_ANR_SENT_FILE_NAME)
            return if (file.existsSafe(internalLogger)) {
                file.readTextSafe(Charsets.UTF_8, internalLogger)?.toLongOrNull()
            } else {
                null
            }
        }

    fun initialize(
        appContext: Context,
        sdkInstanceId: String,
        configuration: Configuration,
        consent: TrackingConsent
    ) {
        if (initialized.get()) {
            return
        }
        this.appContext = appContext
        readConfigurationSettings(configuration.coreConfig)
        readApplicationInformation(appContext, configuration)
        resolveProcessInfo(appContext)
        setupExecutors()
        persistenceExecutorService.executeSafe("NTP Sync initialization", internalLogger) {
            // Kronos performs I/O operation on startup, it needs to run in background
            initializeClockSync(appContext)
        }
        setupOkHttpClient(configuration.coreConfig)
        firstPartyHostHeaderTypeResolver
            .addKnownHostsWithHeaderTypes(configuration.coreConfig.firstPartyHostsWithHeaderTypes)
        androidInfoProvider = DefaultAndroidInfoProvider(appContext)

        storageDir = allowThreadDiskReads {
            File(
                appContext.cacheDir,
                DATADOG_STORAGE_DIR_NAME.format(Locale.US, sdkInstanceId)
            )
        }

        // BIG NOTE !!
        // Please do not move the block bellow.
        // The NDK crash handler `prepareData` function needs to be called exactly at this moment
        // to make sure it is the first task that goes in the persistence ExecutorService.
        // Because all our persisting components are working asynchronously this will avoid
        // having corrupted data (data from previous process over - written in this process into the
        // ndk crash folder before the crash was actually handled)
        val nativeSourceOverride = configuration.additionalConfig[Datadog.DD_NATIVE_SOURCE_TYPE] as? String
        prepareNdkCrashData(nativeSourceOverride)
        setupInfoProviders(appContext, consent)
        initialized.set(true)
    }

    fun stop() {
        if (initialized.get()) {
            appContext?.let {
                networkInfoProvider.unregister(it)
                systemInfoProvider.unregister(it)
            }

            trackingConsentProvider.unregisterAllCallbacks()

            cleanupApplicationInfo()
            cleanupProviders()
            shutDownExecutors()

            try {
                kronosClock?.shutdown()
            } catch (ise: IllegalStateException) {
                // this may be called from the test
                // when Kronos is already shut down
                internalLogger.log(
                    InternalLogger.Level.WARN,
                    InternalLogger.Target.MAINTAINER,
                    { "Trying to shut down Kronos when it is already not running" },
                    ise
                )
            }

            needsClearTextHttp = false
            initialized.set(false)
            ndkCrashHandler = NoOpNdkCrashHandler()
            trackingConsentProvider = NoOpConsentProvider()
            appContext = null
        }
    }

    fun buildFilePersistenceConfig(): FilePersistenceConfig {
        return FilePersistenceConfig(
            recentDelayMs = batchSize.windowDurationMs
        )
    }

    fun createExecutorService(executorContext: String): ExecutorService {
        return executorServiceFactory.create(internalLogger, executorContext, backpressureStrategy, timeProvider)
    }

    fun createScheduledExecutorService(executorContext: String): ScheduledExecutorService {
        return scheduledExecutorServiceFactory.create(internalLogger, executorContext, backpressureStrategy)
    }

    fun createOkHttpCallFactory(block: OkHttpClient.Builder.() -> Unit): Call.Factory {
        return object : Call.Factory {
            // Create a new client that shares pools with the base client
            private val client = lazySharedOkHttpClient.newBuilder()
                .apply {
                    if (needsClearTextHttp) {
                        // Internal test endpoints may use HTTP while other features still need HTTPS.
                        connectionSpecs(lazySharedOkHttpClient.connectionSpecs + ConnectionSpec.CLEARTEXT)
                    }
                }
                .apply(block)
                .build()

            override fun newCall(request: Request): Call {
                return client.newCall(request)
            }
        }
    }

    /**
     * Whether the calling thread is the context thread.
     */
    internal fun isOnContextThread(): Boolean = Thread.currentThread() === contextThread

    fun flushContextThread() {
        contextExecutorService
            .submitSafe("context-drain-fence", internalLogger) {}
            ?.getSafe("context-drain-fence", DRAIN_WAIT_SECONDS, TimeUnit.SECONDS, internalLogger)
    }

    @Throws(UnsupportedOperationException::class, InterruptedException::class)
    @Suppress("UnsafeThirdPartyFunctionCall") // Used in Nightly tests only
    fun drainAndShutdownExecutors() {
        val contextTasks = arrayListOf<Runnable>()
        contextExecutorService.queue.drainTo(contextTasks)

        contextExecutorService.shutdown()
        contextExecutorService.awaitTermination(DRAIN_WAIT_SECONDS, TimeUnit.SECONDS)
        contextTasks.forEach {
            it.run()
        }

        // we need to make sure we drain the runnable list in both executors first
        // then we shut them down by using the await termination method to make sure we block
        // the thread until the active task is finished.
        val ioTasks = arrayListOf<Runnable>()
        persistenceExecutorService.drainTo(ioTasks)

        uploadExecutorService
            .queue
            .drainTo(ioTasks)
        persistenceExecutorService.shutdown()
        uploadExecutorService.shutdown()

        persistenceExecutorService.awaitTermination(DRAIN_WAIT_SECONDS, TimeUnit.SECONDS)
        uploadExecutorService.awaitTermination(DRAIN_WAIT_SECONDS, TimeUnit.SECONDS)

        ioTasks.forEach {
            it.run()
        }
    }

    // region Internal

    @WorkerThread
    internal fun writeLastViewEvent(data: ByteArray) {
        val telemetryContext = TelemetryContext(featureName = Feature.RUM_FEATURE_NAME)
        val serialized = lastViewEventFileWriter.serializeToBytes(
            RawBatchEvent(data = data),
            telemetryContext
        ) ?: return
        lastViewEventFileWriter.writeBinaryData(
            lastViewEventFile,
            serialized,
            append = false,
            telemetryContext
        )
    }

    @WorkerThread
    internal fun deleteLastViewEvent() {
        if (lastViewEventFile.existsSafe(internalLogger)) {
            lastViewEventFile.deleteSafe(internalLogger)
        } else {
            @Suppress("DEPRECATION")
            val legacyViewEventFile = DatadogNdkCrashHandler.getLastViewEventFile(storageDir)
            if (legacyViewEventFile.existsSafe(internalLogger)) {
                legacyViewEventFile.deleteSafe(internalLogger)
            }
        }
    }

    @WorkerThread
    internal fun writeLastFatalAnrSent(anrTimestamp: Long) {
        // TODO RUM-3790 this is temporary solution for storing just a timestamp, later we will
        //  migrate to a dedicated data store solution (same applies to the last RUM view event)
        val file = File(storageDir, LAST_FATAL_ANR_SENT_FILE_NAME)
        file.writeTextSafe(anrTimestamp.toString(), Charsets.UTF_8, internalLogger)
    }

    @WorkerThread
    internal fun deleteLastFatalAnrSent() {
        val file = File(storageDir, LAST_FATAL_ANR_SENT_FILE_NAME)
        if (file.existsSafe(internalLogger)) {
            file.deleteSafe(internalLogger)
        }
    }

    @WorkerThread
    private fun readLastViewEvent(): JsonObject? {
        val lastViewEventFile = if (lastViewEventFile.existsSafe(internalLogger)) {
            lastViewEventFile
        } else {
            @Suppress("DEPRECATION")
            val legacyViewEventFile = DatadogNdkCrashHandler.getLastViewEventFile(storageDir)
            if (legacyViewEventFile.existsSafe(internalLogger)) {
                legacyViewEventFile
            } else {
                null
            }
        }

        if (lastViewEventFile == null) return null

        val reader =
            BatchFileReaderWriter.create(internalLogger, localDataEncryption)
        val content = reader.readData(
            lastViewEventFile,
            TelemetryContext(featureName = Feature.RUM_FEATURE_NAME)
        )
        return if (content.isEmpty()) {
            null
        } else {
            @Suppress("UnsafeThirdPartyFunctionCall") // safe to call last, collection is not empty
            String(content.last().data, Charsets.UTF_8).run {
                JsonObjectDeserializer(internalLogger).deserialize(this)
            }
        }
    }

    private fun prepareNdkCrashData(nativeSourceType: String?) {
        if (isMainProcess) {
            ndkCrashHandler = DatadogNdkCrashHandler(
                storageDir,
                persistenceExecutorService,
                NdkCrashLogDeserializer(internalLogger),
                internalLogger,
                lastRumViewEventProvider = { lastViewEvent },
                nativeCrashSourceType = nativeSourceType ?: "ndk"
            )
            ndkCrashHandler.prepareData()
        }
    }

    @WorkerThread
    private fun initializeClockSync(appContext: Context) {
        val safeContext = if (buildSdkVersionProvider.isAtLeastN) {
            getSafeContext(appContext)
        } else {
            appContext
        }
        kronosClock = AndroidClockFactory.createKronosClock(
            safeContext,
            ntpHosts = listOf(
                DatadogNtpEndpoint.NTP_0,
                DatadogNtpEndpoint.NTP_1,
                DatadogNtpEndpoint.NTP_2,
                DatadogNtpEndpoint.NTP_3
            ).map { it.host },
            cacheExpirationMs = TimeUnit.MINUTES.toMillis(NTP_CACHE_EXPIRATION_MINUTES),
            minWaitTimeBetweenSyncMs = TimeUnit.MINUTES.toMillis(NTP_DELAY_BETWEEN_SYNCS_MINUTES),
            syncListener = LoggingSyncListener(internalLogger)
        ).apply {
            if (!disableKronosBackgroundSync) {
                try {
                    syncInBackground()
                } catch (ise: IllegalStateException) {
                    // should never happen
                    internalLogger.log(
                        InternalLogger.Level.ERROR,
                        InternalLogger.Target.MAINTAINER,
                        { "Unable to launch a synchronize local time with an NTP server." },
                        ise
                    )
                }
            }

            timeProvider = KronosTimeProvider(this, internalLogger)
        }
    }

    @RequiresApi(Build.VERSION_CODES.N)
    private fun getSafeContext(appContext: Context): Context {
        // When the host app uses the `directBootAware` flag on a  file encrypted device,
        // the app can wake up during the boot sequence before the device is unlocked
        // This mean any file I/O or access to shared preferences will throw an exception
        // This safe context creates a device-protected storage which can be used for non-sensitive
        // data. It should not be used to store the data captured by the SDK.
        return appContext.createDeviceProtectedStorageContext() ?: appContext
    }

    private fun readApplicationInformation(appContext: Context, configuration: Configuration) {
        val packageInfo = getPackageInfo(appContext)

        @Suppress("DEPRECATION")
        val versionCode = packageInfo?.versionCode

        val versionName =
            configuration.version ?: packageInfo?.versionName ?: versionCode?.toString() ?: DEFAULT_APP_VERSION

        packageVersionProvider = DefaultAppVersionProvider(
            initialVersion = versionName,
            versionCode = versionCode ?: 0
        )
        clientToken = configuration.clientToken
        serviceName = configuration.service ?: appContext.packageName
        envName = configuration.env
        variant = configuration.variant
        appBuildId = readBuildId(appContext)
    }

    private fun getPackageInfo(appContext: Context): PackageInfo? {
        return try {
            val packageName = appContext.packageName
            with(appContext.packageManager) {
                if (buildSdkVersionProvider.isAtLeastTiramisu) {
                    getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
                } else {
                    getPackageInfo(packageName, 0)
                }
            }
        } catch (e: PackageManager.NameNotFoundException) {
            internalLogger.log(
                InternalLogger.Level.ERROR,
                InternalLogger.Target.USER,
                { "Unable to read your application's version name" },
                e
            )
            null
        }
    }

    private fun readBuildId(context: Context): String? {
        return with(context.assets) {
            try {
                open(BUILD_ID_FILE_NAME).bufferedReader().use {
                    it.readText().trim()
                }
            } catch (@Suppress("SwallowedException") e: FileNotFoundException) {
                internalLogger.log(
                    InternalLogger.Level.INFO,
                    InternalLogger.Target.USER,
                    { BUILD_ID_IS_MISSING_INFO_MESSAGE }
                )
                null
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                internalLogger.log(
                    InternalLogger.Level.ERROR,
                    targets = listOf(InternalLogger.Target.USER, InternalLogger.Target.TELEMETRY),
                    { BUILD_ID_READ_ERROR },
                    e
                )
                null
            }
        }
    }

    private fun readConfigurationSettings(configuration: Configuration.Core) {
        needsClearTextHttp = configuration.needsClearTextHttp
        batchSize = configuration.batchSize
        uploadFrequency = configuration.uploadFrequency
        localDataEncryption = configuration.encryption
        persistenceStrategyFactory = configuration.persistenceStrategyFactory
        site = configuration.site
        backpressureStrategy = configuration.backpressureStrategy
        customUploadSchedulerStrategy = configuration.uploadSchedulerStrategy
        remoteConfigurationId = configuration.remoteConfigurationId
    }

    private fun setupInfoProviders(
        appContext: Context,
        consent: TrackingConsent
    ) {
        // Tracking Consent Provider
        trackingConsentProvider = TrackingConsentProvider(consent)

        val broadcastReceiverHandler = Handler(broadcastReceiverThread.looper)

        // System Info Provider
        systemInfoProvider = BroadcastReceiverSystemInfoProvider(
            internalLogger = internalLogger,
            handler = broadcastReceiverHandler
        )
        systemInfoProvider.register(appContext)

        // Network Info Provider
        setupNetworkInfoProviders(appContext, broadcastReceiverHandler)

        // User Info Provider
        userInfoProvider = DatadogUserInfoProvider()

        // Account Info Provider
        accountInfoProvider = DatadogAccountInfoProvider(internalLogger)
    }

    private fun setupNetworkInfoProviders(appContext: Context, broadcastReceiverHandler: Handler) {
        networkInfoProvider = if (buildSdkVersionProvider.isAtLeastN) {
            CallbackNetworkInfoProvider(
                internalLogger = internalLogger,
                buildSdkVersionProvider = buildSdkVersionProvider
            )
        } else {
            BroadcastReceiverNetworkInfoProvider(
                internalLogger = internalLogger,
                handler = broadcastReceiverHandler,
                buildSdkVersionProvider = buildSdkVersionProvider
            )
        }
        networkInfoProvider.register(appContext)
    }

    private fun setupOkHttpClient(configuration: Configuration.Core) {
        callFactory = OkHttpCallFactory {
            // Use shared base client to inherit FIPS-compliant configuration,
            // shared thread pool and connection pool
            val builder = lazySharedOkHttpClient.newBuilder()

            // Override connection specs for cleartext HTTP if needed
            if (configuration.needsClearTextHttp) {
                builder.connectionSpecs(listOf(ConnectionSpec.CLEARTEXT))
            }

            // Add debug or production interceptors
            if (BuildConfig.DEBUG) {
                @Suppress("UnsafeThirdPartyFunctionCall") // NPE cannot happen here
                builder.addNetworkInterceptor(CurlInterceptor())
            } else {
                @Suppress("UnsafeThirdPartyFunctionCall") // NPE cannot happen here
                builder.addInterceptor(GzipRequestInterceptor(internalLogger))
            }

            // Configure proxy if provided
            if (configuration.proxy != null) {
                builder.proxy(configuration.proxy)
                builder.proxyAuthenticator(configuration.proxyAuth)
            }

            builder.build()
        }
    }

    private fun setupExecutors() {
        uploadExecutorService = LoggingScheduledThreadPoolExecutor(
            corePoolSize = CORE_DEFAULT_POOL_SIZE,
            executorContext = "upload",
            logger = internalLogger,
            backPressureStrategy = backpressureStrategy
        )
        persistenceExecutorService = executorServiceFactory.create(
            internalLogger = internalLogger,
            executorContext = "storage",
            backPressureStrategy = backpressureStrategy,
            timeProvider = timeProvider
        )
        val contextQueue = BackPressuredBlockingQueue<Runnable>(
            internalLogger,
            executorContext = "context",
            capacity = Int.MAX_VALUE,
            notifyThreshold = 2048,
            // just notify when reached
            onItemDropped = {},
            onThresholdReached = {},
            backpressureMitigation = null,
            timeProvider = timeProvider
        )
        val datadogContextThreadFactory = DatadogThreadFactory("context")

        @Suppress("UnsafeThirdPartyFunctionCall") // the factory only creates a thread and records it
        val contextThreadFactory = ThreadFactory { runnable ->
            datadogContextThreadFactory.newThread(runnable).also { contextThread = it }
        }
        @Suppress("UnsafeThirdPartyFunctionCall") // all parameters are safe
        contextExecutorService = ThreadPoolExecutor(
            // core pool size
            1,
            // max pool size,
            1,
            // keep-alive time
            0L,
            TimeUnit.MILLISECONDS,
            contextQueue,
            contextThreadFactory
        )
        broadcastReceiverThread = BroadcastReceiverThread()
        @Suppress("UnsafeThirdPartyFunctionCall") // constructed once; start() is called exactly once here
        broadcastReceiverThread.start()
    }

    private fun resolveProcessInfo(appContext: Context) {
        val processName = if (buildSdkVersionProvider.isAtLeastP) {
            Application.getProcessName()
        } else {
            val currentProcessId = Process.myPid()
            appContext.getSystemServiceAs<ActivityManager>(Context.ACTIVITY_SERVICE)
                ?.runningAppProcesses
                ?.firstOrNull { it.pid == currentProcessId }
                ?.processName
        }
        isMainProcess = if (processName == null) {
            true
        } else {
            appContext.packageName == processName
        }
        if (!isMainProcess) {
            internalLogger.log(
                InternalLogger.Level.WARN,
                InternalLogger.Target.USER,
                { SDK_INITIALIZED_IN_SECONDARY_PROCESS_WARNING_MESSAGE }
            )
        }
    }

    private fun shutDownExecutors() {
        uploadExecutorService.shutdownNow()
        contextExecutorService.shutdownNow()
        persistenceExecutorService.shutdownNow()
        broadcastReceiverThread.quitSafely()
        contextThread = null

        try {
            uploadExecutorService.awaitTermination(1, TimeUnit.SECONDS)
            contextExecutorService.awaitTermination(1, TimeUnit.SECONDS)
            persistenceExecutorService.awaitTermination(1, TimeUnit.SECONDS)
        } catch (e: InterruptedException) {
            try {
                // Restore the interrupted status
                Thread.currentThread().interrupt()
            } catch (se: SecurityException) {
                // this should not happen
                internalLogger.log(
                    InternalLogger.Level.ERROR,
                    InternalLogger.Target.MAINTAINER,
                    { "Thread was unable to set its own interrupted state" },
                    se
                )
            }
        }
    }

    private fun cleanupApplicationInfo() {
        clientToken = ""
        packageVersionProvider = NoOpAppVersionProvider()
        serviceName = ""
        sourceName = DEFAULT_SOURCE_NAME
        sdkVersion = DEFAULT_SDK_VERSION
        isMainProcess = true
        envName = ""
        variant = ""
    }

    private fun cleanupProviders() {
        firstPartyHostHeaderTypeResolver = DefaultFirstPartyHostHeaderTypeResolver(emptyMap())
        networkInfoProvider = NoOpNetworkInfoProvider()
        systemInfoProvider = NoOpSystemInfoProvider()
        timeProvider = DefaultTimeProvider()
        trackingConsentProvider = NoOpConsentProvider()
        userInfoProvider = NoOpMutableUserInfoProvider()
        androidInfoProvider = NoOpAndroidInfoProvider()
    }

    // endregion

    companion object {
        internal const val SDK_INITIALIZED_IN_SECONDARY_PROCESS_WARNING_MESSAGE =
            "Datadog SDK was initialized in a secondary process: although data will still be captured," +
                " nothing will be uploaded from this process. Make sure to also initialize the SDK from the main" +
                " process of your application."

        internal val DEFAULT_FLUSHABLE_EXECUTOR_SERVICE_FACTORY =
            FlushableExecutorService.Factory { logger, executorContext, backPressureStrategy, timeProvider ->
                BackPressureExecutorService(logger, executorContext, backPressureStrategy, timeProvider)
            }

        internal val DEFAULT_SCHEDULED_EXECUTOR_SERVICE_FACTORY =
            ScheduledExecutorServiceFactory { logger, executorContext, backPressureStrategy ->
                LoggingScheduledThreadPoolExecutor(1, executorContext, logger, backPressureStrategy)
            }

        // region Constants

        internal val NETWORK_TIMEOUT_MS = TimeUnit.SECONDS.toMillis(45)
        private const val CORE_DEFAULT_POOL_SIZE = 1 // Only one thread will be kept alive
        internal const val DATADOG_STORAGE_DIR_NAME = "datadog-%s"

        // this is a default source to be used when uploading RUM/Logs/Span data, however there is a
        // possibility to override it which is useful when SDK is used via bridge, say
        // from React Native integration
        internal const val DEFAULT_SOURCE_NAME = "android"
        internal const val DEFAULT_SDK_VERSION = BuildConfig.SDK_VERSION_NAME
        internal const val DEFAULT_APP_VERSION = "?"

        internal const val LAST_RUM_VIEW_EVENT_FILE_NAME = "last_view_event"
        internal const val LAST_FATAL_ANR_SENT_FILE_NAME = "last_fatal_anr_sent"

        // should be the same as in dd-sdk-android-gradle-plugin
        internal const val BUILD_ID_FILE_NAME = "datadog.buildId"
        internal const val BUILD_ID_IS_MISSING_INFO_MESSAGE =
            "Build ID is not found in the application" +
                " assets. If you are using obfuscation, please use Datadog Gradle Plugin 1.13.0" +
                " or above to be able to de-obfuscate stacktraces."
        internal const val BUILD_ID_READ_ERROR =
            "Failed to read Build ID information, de-obfuscation may not work properly."

        internal val RESTRICTED_CIPHER_SUITES = arrayOf(
            // TLS 1.3

            // these 3 are mandatory to implement by TLS 1.3 RFC
            // https://datatracker.ietf.org/doc/html/rfc8446#section-9.1
            CipherSuite.TLS_AES_128_GCM_SHA256,
            CipherSuite.TLS_AES_256_GCM_SHA384,
            CipherSuite.TLS_CHACHA20_POLY1305_SHA256,

            // TLS 1.2

            // these 4 are FIPS 140-2 compliant by OpenSSL

            // GOV DC supports only that one and below
            CipherSuite.TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256,
            CipherSuite.TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384,

            CipherSuite.TLS_ECDHE_ECDSA_WITH_AES_128_GCM_SHA256,
            CipherSuite.TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384
        )

        const val DRAIN_WAIT_SECONDS = 10L
        const val NTP_CACHE_EXPIRATION_MINUTES = 30L
        const val NTP_DELAY_BETWEEN_SYNCS_MINUTES = 5L

        // TESTS ONLY, to prevent Kronos spinning sync threads in unit-tests, otherwise
        // LoggingSyncListener can interact with internalLogger, breaking mockito
        // verification expectations.
        // TODO RUM-3791 isolate Kronos somehow for unit-tests
        internal var disableKronosBackgroundSync = false

        // endregion
    }
}
