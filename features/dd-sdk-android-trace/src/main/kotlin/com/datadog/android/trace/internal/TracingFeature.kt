/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.trace.internal

import android.content.Context
import com.datadog.android.api.SdkCore
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.api.feature.StorageBackedFeature
import com.datadog.android.api.net.RequestFactory
import com.datadog.android.api.storage.FeatureStorageConfiguration
import com.datadog.android.core.internal.utils.scheduleSafe
import com.datadog.android.core.internal.utils.submitSafe
import com.datadog.android.trace.DatadogTracing
import com.datadog.android.trace.InternalCoreWriterProvider
import com.datadog.android.trace.api.tracer.DatadogTracer
import com.datadog.android.trace.event.SpanEventMapper
import com.datadog.android.trace.internal.data.CoreTraceWriter
import com.datadog.android.trace.internal.domain.event.CoreTracerSpanToSpanEventMapper
import com.datadog.android.trace.internal.domain.event.SpanEventMapperWrapper
import com.datadog.android.trace.internal.domain.event.SpanEventSerializer
import com.datadog.android.trace.internal.net.TracesRequestFactory
import com.datadog.trace.common.writer.NoOpWriter
import com.datadog.trace.common.writer.Writer
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Tracing feature class, which needs to be registered with Datadog SDK instance.
 */
internal class TracingFeature(
    private val sdkCore: FeatureSdkCore,
    customEndpointUrl: String?,
    internal val spanEventMapper: SpanEventMapper,
    internal val networkInfoEnabled: Boolean,
    private val clientSideStatsEnabled: Boolean,
    private val tracerCloseTimeoutMs: Long = DEFAULT_TRACER_CLOSE_TIMEOUT_MS
) : InternalCoreWriterProvider, StorageBackedFeature {

    internal var coreTracerDataWriter: Writer = NoOpWriter()
    internal val initialized = AtomicBoolean(false)

    private val defaultTracerLock = Any()
    private var isDefaultTracerActive: Boolean = false
    internal var defaultTracer: DatadogTracer? = null

    // region Feature

    override val name: String = Feature.TRACING_FEATURE_NAME

    override fun onInitialize(appContext: Context) {
        coreTracerDataWriter = createDataWriter(sdkCore)
        initialized.set(true)
        synchronized(defaultTracerLock) {
            isDefaultTracerActive = true
        }
    }

    override val requestFactory: RequestFactory by lazy {
        TracesRequestFactory(
            customEndpointUrl,
            sdkCore.internalLogger
        )
    }

    override val storageConfiguration: FeatureStorageConfiguration =
        FeatureStorageConfiguration.DEFAULT

    override fun onStop() {
        initialized.set(false)
        stopDefaultTracer()
    }

    internal fun stopDefaultTracer() {
        val tracerToClose = synchronized(defaultTracerLock) {
            isDefaultTracerActive = false
            defaultTracer.also { defaultTracer = null }
        }
        val delegateToClose = (tracerToClose as? DatadogTracerAdapter)?.delegate ?: return
        val closeExecutor = sdkCore.createSingleThreadExecutorService(TRACER_SHUTDOWN_EXECUTOR_CONTEXT)
        val timeoutExecutor = sdkCore.createScheduledExecutorService(TRACER_SHUTDOWN_TIMEOUT_EXECUTOR_CONTEXT)
        val closeFutureRef = AtomicReference<Future<*>?>()
        val timeoutFuture = timeoutExecutor.scheduleSafe(
            CLOSE_DEFAULT_TRACER_TIMEOUT_OPERATION,
            tracerCloseTimeoutMs,
            TimeUnit.MILLISECONDS,
            sdkCore.internalLogger
        ) {
            closeFutureRef.get()?.cancel(true)
            closeExecutor.shutdownNow()
            timeoutExecutor.shutdown()
        }
        val closeFuture = closeExecutor.submitSafe(
            CLOSE_DEFAULT_TRACER_OPERATION,
            sdkCore.internalLogger,
            Runnable {
                try {
                    delegateToClose.close()
                } finally {
                    timeoutFuture?.cancel(false)
                    timeoutExecutor.shutdownNow()
                }
            }
        )
        closeFutureRef.set(closeFuture)
        if (closeFuture == null) {
            timeoutFuture?.cancel(false)
            timeoutExecutor.shutdownNow()
        }
        closeExecutor.shutdown()
        if (timeoutFuture == null) {
            timeoutExecutor.shutdown()
        }
    }

    internal fun getOrCreateDefaultTracer(
        tracerFactory: (SdkCore) -> DatadogTracer = { DatadogTracing.newTracerBuilder(it).build() }
    ): DatadogTracer? {
        return synchronized(defaultTracerLock) {
            if (!isDefaultTracerActive) {
                null
            } else {
                defaultTracer ?: tracerFactory(sdkCore).also { defaultTracer = it }
            }
        }
    }

    // endregion

    // region InternalCoreWriterProvider

    override fun getCoreTracerWriter() = DatadogSpanWriterWrapper(coreTracerDataWriter)

    // endregion

    private fun createDataWriter(sdkCore: FeatureSdkCore): Writer {
        val internalLogger = sdkCore.internalLogger
        return CoreTraceWriter(
            sdkCore,
            ddSpanToSpanEventMapper = CoreTracerSpanToSpanEventMapper(networkInfoEnabled, clientSideStatsEnabled),
            eventMapper = SpanEventMapperWrapper(spanEventMapper, internalLogger),
            serializer = SpanEventSerializer(internalLogger),
            internalLogger = internalLogger
        )
    }

    internal companion object {
        internal const val TRACER_SHUTDOWN_EXECUTOR_CONTEXT = "tracing-default-tracer-shutdown"
        internal const val TRACER_SHUTDOWN_TIMEOUT_EXECUTOR_CONTEXT = "tracing-default-tracer-shutdown-timeout"
        internal const val CLOSE_DEFAULT_TRACER_OPERATION = "close-default-tracer"
        internal const val CLOSE_DEFAULT_TRACER_TIMEOUT_OPERATION = "close-default-tracer-timeout"
        internal const val DEFAULT_TRACER_CLOSE_TIMEOUT_MS = 2_000L
    }
}
