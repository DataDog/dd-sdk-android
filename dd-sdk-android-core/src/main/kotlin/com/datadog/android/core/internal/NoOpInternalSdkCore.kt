/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.core.internal

import com.datadog.android.api.InternalLogger
import com.datadog.android.api.SdkCore
import com.datadog.android.api.context.DatadogContext
import com.datadog.android.api.context.NetworkInfo
import com.datadog.android.api.context.TimeInfo
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureContextUpdateReceiver
import com.datadog.android.api.feature.FeatureEventReceiver
import com.datadog.android.api.feature.FeatureScope
import com.datadog.android.core.InternalSdkCore
import com.datadog.android.core.internal.logger.SdkInternalLogger
import com.datadog.android.core.internal.net.DefaultFirstPartyHostHeaderTypeResolver
import com.datadog.android.core.internal.net.FirstPartyHostHeaderTypeResolver
import com.datadog.android.core.internal.remote.model.RemoteConfigSyncMetadata
import com.datadog.android.core.internal.remote.model.RemoteConfiguration
import com.datadog.android.internal.time.DefaultTimeProvider
import com.datadog.android.internal.time.TimeProvider
import com.datadog.android.privacy.TrackingConsent
import com.google.gson.JsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okio.Timeout
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Delayed
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * A no-op implementation of [SdkCore].
 */
internal object NoOpInternalSdkCore : InternalSdkCore {

    override val name: String = "no-op"

    override val time: TimeInfo = with(timeProvider.getDeviceTimestampMillis()) {
        TimeInfo.EMPTY.copy(
            deviceTimeNs = TimeUnit.MILLISECONDS.toNanos(this),
            serverTimeNs = TimeUnit.MILLISECONDS.toNanos(this),
            serverTimeOffsetNs = 0L,
            serverTimeOffsetMs = 0L
        )
    }

    override val service: String
        get() = ""

    override val internalLogger: InternalLogger = SdkInternalLogger(this)

    override val timeProvider: TimeProvider
        get() = DefaultTimeProvider()

    // region InternalSdkCore

    override val source: String = ""

    override val networkInfo: NetworkInfo
        get() = NetworkInfo(NetworkInfo.Connectivity.NETWORK_OTHER)
    override val trackingConsent: TrackingConsent
        get() = TrackingConsent.NOT_GRANTED
    override val rootStorageDir: File?
        get() = null
    override val isDeveloperModeEnabled: Boolean
        get() = false
    override val firstPartyHostResolver: FirstPartyHostHeaderTypeResolver
        get() = DefaultFirstPartyHostHeaderTypeResolver(emptyMap())
    override val lastViewEvent: JsonObject?
        get() = null
    override val lastFatalAnrSent: Long?
        get() = null
    override val appStartTimeNs: Long
        get() = 0
    override val appUptimeNs: Long
        get() = 0
    override val remoteConfiguration: RemoteConfiguration?
        get() = null
    override val remoteConfigurationSyncMetadata: RemoteConfigSyncMetadata?
        get() = null

    // endregion

    // region SdkCore

    override fun setTrackingConsent(consent: TrackingConsent) = Unit

    override fun setUserInfo(
        id: String,
        name: String?,
        email: String?,
        extraInfo: Map<String, Any>
    ) = Unit

    override fun addUserProperties(extraInfo: Map<String, Any>) = Unit

    override fun removeUserProperties(keys: Collection<String>) = Unit

    override fun clearUserInfo() = Unit

    override fun clearAllData() = Unit

    override fun setAccountInfo(
        id: String,
        name: String?,
        extraInfo: Map<String, Any>
    ) = Unit

    override fun addAccountExtraInfo(extraInfo: Map<String, Any>) = Unit

    override fun removeAccountExtraInfo(keys: Collection<String>) = Unit

    override fun clearAccountInfo() = Unit

    override fun isCoreActive(): Boolean = false

    // endregion

    // region FeatureSdkCore

    override fun registerFeature(feature: Feature) {
        internalLogger.log(
            level = InternalLogger.Level.ERROR,
            target = InternalLogger.Target.USER,
            messageBuilder = {
                REGISTER_FEATURE_INVOKED_ON_NO_OP_CORE_ERROR.format(
                    Locale.US,
                    feature.name
                )
            },
            onlyOnce = true
        )
    }

    override fun getFeature(featureName: String): FeatureScope? {
        internalLogger.log(
            level = InternalLogger.Level.ERROR,
            target = InternalLogger.Target.USER,
            messageBuilder = {
                GET_FEATURE_INVOKED_ON_NO_OP_CORE_ERROR.format(
                    Locale.US,
                    featureName
                )
            },
            onlyOnce = true
        )
        return null
    }

    override fun updateFeatureContext(
        featureName: String,
        useContextThread: Boolean,
        updateCallback: (MutableMap<String, Any?>) -> Unit
    ) = Unit

    override fun getFeatureContext(featureName: String, useContextThread: Boolean): Map<String, Any?> = emptyMap()

    override fun setEventReceiver(featureName: String, `receiver`: FeatureEventReceiver) = Unit

    override fun removeEventReceiver(featureName: String) = Unit

    override fun setContextUpdateReceiver(
        listener: FeatureContextUpdateReceiver
    ) = Unit

    override fun removeContextUpdateReceiver(
        listener: FeatureContextUpdateReceiver
    ) = Unit

    override fun createSingleThreadExecutorService(executorContext: String): ExecutorService {
        return NoOpExecutorService()
    }

    override fun createScheduledExecutorService(executorContext: String): ScheduledExecutorService {
        return NoOpScheduledExecutorService()
    }

    override fun createOkHttpCallFactory(block: OkHttpClient.Builder.() -> Unit): Call.Factory {
        return NoOpCallFactory
    }

    override fun setAnonymousId(anonymousId: UUID?) = Unit

    // endregion

    // region InternalSdkCore

    override fun writeLastViewEvent(data: ByteArray) = Unit

    override fun writeLastFatalAnrSent(anrTimestamp: Long) = Unit

    override fun getPersistenceExecutorService(): ExecutorService = NoOpExecutorService()

    override fun getAllFeatures(): List<FeatureScope> = emptyList()

    override fun getDatadogContext(withFeatureContexts: Set<String>): DatadogContext? = null

    override fun getDatadogContextFuture(withFeatureContexts: Set<String>): Future<DatadogContext?>? = null

    override fun flushContextThread() {}

    override fun flushStoredData() {}

    // endregion

    class NoOpExecutorService : ExecutorService {
        override fun execute(command: Runnable?) = Unit

        override fun shutdown() = Unit

        override fun shutdownNow(): MutableList<Runnable> = mutableListOf()

        override fun isShutdown(): Boolean = true

        override fun isTerminated(): Boolean = true

        override fun awaitTermination(timeout: Long, unit: TimeUnit?): Boolean = true

        override fun <T> submit(task: Callable<T>?): Future<T>? = null

        override fun <T> submit(task: Runnable?, result: T): Future<T>? = null

        override fun submit(task: Runnable?): Future<*>? = null

        override fun <T> invokeAll(
            tasks: MutableCollection<out Callable<T>>?
        ): MutableList<Future<T>> = mutableListOf()

        override fun <T> invokeAll(
            tasks: MutableCollection<out Callable<T>>?,
            timeout: Long,
            unit: TimeUnit?
        ): MutableList<Future<T>> = mutableListOf()

        override fun <T> invokeAny(tasks: MutableCollection<out Callable<T>>?): T? = null

        override fun <T> invokeAny(
            tasks: MutableCollection<out Callable<T>>?,
            timeout: Long,
            unit: TimeUnit?
        ): T? = null
    }

    class NoOpScheduledExecutorService : ScheduledExecutorService {
        override fun execute(command: Runnable?) = Unit

        override fun shutdown() = Unit

        override fun shutdownNow(): MutableList<Runnable> = mutableListOf()

        override fun isShutdown(): Boolean = true

        override fun isTerminated(): Boolean = true

        override fun awaitTermination(timeout: Long, unit: TimeUnit?): Boolean = true

        override fun <T> submit(task: Callable<T>?): Future<T>? = null

        override fun <T> submit(task: Runnable?, result: T): Future<T>? = null

        override fun submit(task: Runnable?): Future<*>? = null

        override fun <T> invokeAll(
            tasks: MutableCollection<out Callable<T>>?
        ): MutableList<Future<T>> = mutableListOf()

        override fun <T> invokeAll(
            tasks: MutableCollection<out Callable<T>>?,
            timeout: Long,
            unit: TimeUnit?
        ): MutableList<Future<T>> = mutableListOf()

        override fun <T> invokeAny(tasks: MutableCollection<out Callable<T>>?): T? = null

        override fun <T> invokeAny(
            tasks: MutableCollection<out Callable<T>>?,
            timeout: Long,
            unit: TimeUnit?
        ): T? = null

        override fun <V> schedule(callable: Callable<V>?, delay: Long, unit: TimeUnit?): ScheduledFuture<V> {
            return NoOpScheduledFuture()
        }

        override fun schedule(command: Runnable?, delay: Long, unit: TimeUnit?): ScheduledFuture<*> {
            return NoOpScheduledFuture<Unit>()
        }

        override fun scheduleAtFixedRate(
            command: Runnable?,
            initialDelay: Long,
            period: Long,
            unit: TimeUnit?
        ): ScheduledFuture<*> {
            return NoOpScheduledFuture<Unit>()
        }

        override fun scheduleWithFixedDelay(
            command: Runnable?,
            initialDelay: Long,
            delay: Long,
            unit: TimeUnit?
        ): ScheduledFuture<*> {
            return NoOpScheduledFuture<Unit>()
        }
    }

    class NoOpScheduledFuture<O> : ScheduledFuture<O> {
        override fun compareTo(other: Delayed?): Int {
            return 0
        }

        override fun getDelay(unit: TimeUnit?): Long {
            return 0L
        }

        override fun cancel(mayInterruptIfRunning: Boolean): Boolean {
            return false
        }

        override fun isCancelled(): Boolean {
            return false
        }

        override fun isDone(): Boolean {
            return false
        }

        override fun get(): O {
            throw ExecutionException("Unsupported", UnsupportedOperationException())
        }

        override fun get(timeout: Long, unit: TimeUnit?): O {
            throw ExecutionException("Unsupported", UnsupportedOperationException())
        }
    }

    object NoOpCallFactory : Call.Factory {
        override fun newCall(request: Request): Call {
            return NoOpCall(request)
        }
    }

    class NoOpCall(private val originalRequest: Request) : Call {
        override fun cancel() = Unit

        override fun clone(): Call {
            return NoOpCall(originalRequest)
        }

        override fun enqueue(responseCallback: Callback) = Unit

        @Suppress("UnsafeThirdPartyFunctionCall") // All required fields are set, won't throw
        override fun execute(): Response {
            // Response.Builder.build() requires: request, protocol, code, and message
            // to be set, otherwise it throws IllegalStateException
            return Response.Builder()
                .request(originalRequest)
                .protocol(Protocol.HTTP_1_1)
                .message("OK")
                .build()
        }

        override fun isCanceled(): Boolean {
            return false
        }

        override fun isExecuted(): Boolean {
            return false
        }

        override fun request(): Request {
            return originalRequest
        }

        override fun timeout(): Timeout {
            return Timeout.NONE
        }
    }
}

internal const val REGISTER_FEATURE_INVOKED_ON_NO_OP_CORE_ERROR =
    "Feature \"%s\" is being registered, but no SDK instance is available. " +
        "Make sure the SDK is properly initialized."

internal const val GET_FEATURE_INVOKED_ON_NO_OP_CORE_ERROR =
    "Feature \"%s\" is being retrieved, but no SDK instance is available. " +
        "Make sure the SDK is properly initialized."
