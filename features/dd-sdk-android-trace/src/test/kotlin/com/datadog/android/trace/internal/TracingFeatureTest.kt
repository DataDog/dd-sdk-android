/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.trace.internal

import com.datadog.android.api.InternalLogger
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.api.storage.FeatureStorageConfiguration
import com.datadog.android.trace.api.tracer.DatadogTracer
import com.datadog.android.trace.event.SpanEventMapper
import com.datadog.android.trace.internal.data.CoreTraceWriter
import com.datadog.android.trace.internal.domain.event.CoreTracerSpanToSpanEventMapper
import com.datadog.android.trace.internal.domain.event.SpanEventMapperWrapper
import com.datadog.android.trace.internal.net.TracesRequestFactory
import com.datadog.android.utils.forge.Configurator
import com.datadog.android.utils.verifyLog
import com.datadog.trace.bootstrap.instrumentation.api.AgentTracer
import fr.xgouchet.elmyr.annotation.BoolForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(Configurator::class)
internal class TracingFeatureTest {

    private lateinit var testedFeature: TracingFeature

    @Mock
    lateinit var mockSdkCore: FeatureSdkCore

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @Mock
    lateinit var mockSpanEventMapper: SpanEventMapper

    @StringForgery(regex = "https://[a-z]+\\.com")
    lateinit var fakeEndpointUrl: String

    @BoolForgery
    var fakeNetworkInfoEnabled: Boolean = false

    @BoolForgery
    var fakeClientStatsEnabled: Boolean = false

    @BeforeEach
    fun `set up`() {
        whenever(mockSdkCore.internalLogger) doReturn mockInternalLogger

        testedFeature = TracingFeature(
            mockSdkCore,
            fakeEndpointUrl,
            mockSpanEventMapper,
            fakeNetworkInfoEnabled,
            fakeClientStatsEnabled
        )
    }

    @Test
    fun `M initialize core writer W initialize()`() {
        // When
        testedFeature.onInitialize(mock())

        // Then
        val traceWriter = testedFeature.coreTracerDataWriter as CoreTraceWriter
        val ddSpanToSpanEventMapper = traceWriter.ddSpanToSpanEventMapper
        assertThat(ddSpanToSpanEventMapper).isInstanceOfSatisfying(CoreTracerSpanToSpanEventMapper::class.java) {
            assertThat(it.networkInfoEnabled).isEqualTo(fakeNetworkInfoEnabled)
            assertThat(it.clientSideStatsEnabled).isEqualTo(fakeClientStatsEnabled)
        }
    }

    @Test
    fun `M use the eventMapper for core writer W initialize()`() {
        // When
        testedFeature.onInitialize(mock())

        // Then
        val dataWriter = testedFeature.coreTracerDataWriter as? CoreTraceWriter
        val spanEventMapperWrapper = dataWriter?.eventMapper as? SpanEventMapperWrapper
        val spanEventMapper = spanEventMapperWrapper?.wrappedEventMapper
        assertThat(spanEventMapper).isSameAs(mockSpanEventMapper)
    }

    @Test
    fun `M provide tracing feature name W name()`() {
        // When+Then
        assertThat(testedFeature.name)
            .isEqualTo(Feature.TRACING_FEATURE_NAME)
    }

    @Test
    fun `M provide tracing request factory W requestFactory()`() {
        // Given
        testedFeature.onInitialize(mock())

        // When+Then
        assertThat(testedFeature.requestFactory)
            .isInstanceOf(TracesRequestFactory::class.java)
    }

    @Test
    fun `M provide default storage configuration W storageConfiguration()`() {
        // When+Then
        assertThat(testedFeature.storageConfiguration)
            .isEqualTo(FeatureStorageConfiguration.DEFAULT)
    }

    @Test
    fun `M return null without invoking factory W getOrCreateDefaultTracer() { before initialize }`() {
        // Given
        var factoryCalls = 0

        // When
        val result = testedFeature.getOrCreateDefaultTracer {
            factoryCalls++
            mock()
        }

        // Then
        assertThat(result).isNull()
        assertThat(factoryCalls).isZero()
    }

    @Test
    fun `M cache and reuse default tracer W getOrCreateDefaultTracer()`() {
        // Given
        testedFeature.onInitialize(mock())
        val mockTracer = mock<DatadogTracer>()
        var factoryCalls = 0

        // When
        val first = testedFeature.getOrCreateDefaultTracer {
            factoryCalls++
            mockTracer
        }
        val second = testedFeature.getOrCreateDefaultTracer {
            factoryCalls++
            mock()
        }

        // Then
        assertThat(first).isSameAs(mockTracer)
        assertThat(second).isSameAs(mockTracer)
        assertThat(factoryCalls).isEqualTo(1)
    }

    @Test
    fun `M isolate default tracers across two features W getOrCreateDefaultTracer()`() {
        // Given
        val mockOtherSdkCore = mock<FeatureSdkCore> {
            on { internalLogger } doReturn mockInternalLogger
        }
        val otherFeature = TracingFeature(
            mockOtherSdkCore,
            fakeEndpointUrl,
            mockSpanEventMapper,
            fakeNetworkInfoEnabled,
            fakeClientStatsEnabled
        )
        testedFeature.onInitialize(mock())
        otherFeature.onInitialize(mock())
        val mockTracerA = mock<DatadogTracer>()
        val mockTracerB = mock<DatadogTracer>()

        // When
        val tracerA = testedFeature.getOrCreateDefaultTracer { mockTracerA }
        val tracerB = otherFeature.getOrCreateDefaultTracer { mockTracerB }

        // Then
        assertThat(tracerA).isSameAs(mockTracerA)
        assertThat(tracerB).isSameAs(mockTracerB)
    }

    @Test
    fun `M dispatch async close and refuse new tracers W onStop()`() {
        // Given
        val closeExecutor = Executors.newSingleThreadExecutor()
        val timeoutExecutor = Executors.newSingleThreadScheduledExecutor()
        whenever(
            mockSdkCore.createSingleThreadExecutorService(TracingFeature.TRACER_SHUTDOWN_EXECUTOR_CONTEXT)
        ) doReturn closeExecutor
        whenever(
            mockSdkCore.createScheduledExecutorService(TracingFeature.TRACER_SHUTDOWN_TIMEOUT_EXECUTOR_CONTEXT)
        ) doReturn timeoutExecutor

        val callingThread = Thread.currentThread()
        val closeThread = AtomicReference<Thread?>()
        val allowCloseToFinish = CountDownLatch(1)
        val closeCompleted = CountDownLatch(1)
        val mockDelegate = mock<AgentTracer.TracerAPI> {
            on { close() } doAnswer {
                closeThread.set(Thread.currentThread())
                allowCloseToFinish.await(2, TimeUnit.SECONDS)
                closeCompleted.countDown()
            }
        }
        val cachedAdapter = DatadogTracerAdapter(
            sdkCore = mockSdkCore,
            delegate = mockDelegate,
            bundleWithRumEnabled = false,
            spanLogger = mock()
        )
        testedFeature.onInitialize(mock())
        testedFeature.getOrCreateDefaultTracer { cachedAdapter }
        var postStopFactoryCalls = 0

        try {
            // When
            testedFeature.onStop()
            val afterStop = testedFeature.getOrCreateDefaultTracer {
                postStopFactoryCalls++
                mock()
            }

            // Then: onStop returned without waiting for close() to complete
            assertThat(afterStop).isNull()
            assertThat(postStopFactoryCalls).isZero()
            assertThat(closeCompleted.count).isEqualTo(1)

            allowCloseToFinish.countDown()
            assertThat(closeCompleted.await(2, TimeUnit.SECONDS)).isTrue()
            assertThat(closeThread.get()).isNotNull().isNotSameAs(callingThread)
            assertThat(closeExecutor.awaitTermination(2, TimeUnit.SECONDS)).isTrue()
            assertThat(timeoutExecutor.awaitTermination(2, TimeUnit.SECONDS)).isTrue()
        } finally {
            allowCloseToFinish.countDown()
            closeExecutor.shutdownNow()
            timeoutExecutor.shutdownNow()
        }
    }

    @Test
    fun `M interrupt blocked close and terminate executors within deadline W onStop()`() {
        // Given
        val shortTimeoutFeature = TracingFeature(
            sdkCore = mockSdkCore,
            customEndpointUrl = fakeEndpointUrl,
            spanEventMapper = mockSpanEventMapper,
            networkInfoEnabled = fakeNetworkInfoEnabled,
            clientSideStatsEnabled = fakeClientStatsEnabled,
            tracerCloseTimeoutMs = 150L
        )
        val closeExecutor = Executors.newSingleThreadExecutor()
        val timeoutExecutor = Executors.newSingleThreadScheduledExecutor()
        whenever(
            mockSdkCore.createSingleThreadExecutorService(TracingFeature.TRACER_SHUTDOWN_EXECUTOR_CONTEXT)
        ) doReturn closeExecutor
        whenever(
            mockSdkCore.createScheduledExecutorService(TracingFeature.TRACER_SHUTDOWN_TIMEOUT_EXECUTOR_CONTEXT)
        ) doReturn timeoutExecutor

        val closeStarted = CountDownLatch(1)
        val closeInterrupted = CountDownLatch(1)
        val blockForever = CountDownLatch(1)
        val mockDelegate = mock<AgentTracer.TracerAPI> {
            on { close() } doAnswer {
                closeStarted.countDown()
                try {
                    blockForever.await()
                } catch (_: InterruptedException) {
                    closeInterrupted.countDown()
                }
            }
        }
        val cachedAdapter = DatadogTracerAdapter(
            sdkCore = mockSdkCore,
            delegate = mockDelegate,
            bundleWithRumEnabled = false,
            spanLogger = mock()
        )
        shortTimeoutFeature.onInitialize(mock())
        shortTimeoutFeature.getOrCreateDefaultTracer { cachedAdapter }

        try {
            // When
            shortTimeoutFeature.onStop()

            // Then: onStop returned immediately while close is still blocked; deadline interrupts it
            assertThat(closeInterrupted.count).isEqualTo(1)
            assertThat(closeStarted.await(2, TimeUnit.SECONDS)).isTrue()
            assertThat(closeInterrupted.await(2, TimeUnit.SECONDS)).isTrue()
            assertThat(closeExecutor.awaitTermination(2, TimeUnit.SECONDS)).isTrue()
            assertThat(timeoutExecutor.awaitTermination(2, TimeUnit.SECONDS)).isTrue()
        } finally {
            blockForever.countDown()
            closeExecutor.shutdownNow()
            timeoutExecutor.shutdownNow()
        }
    }

    @Test
    fun `M log error and shutdown executors W onStop() { shutdown task rejected }`() {
        // Given
        testedFeature.onInitialize(mock())
        val mockCloseExecutor = mock<ExecutorService>()
        val mockTimeoutExecutor = mock<ScheduledExecutorService>()
        val rejection = RejectedExecutionException("rejected")
        whenever(
            mockSdkCore.createSingleThreadExecutorService(TracingFeature.TRACER_SHUTDOWN_EXECUTOR_CONTEXT)
        ) doReturn mockCloseExecutor
        whenever(
            mockSdkCore.createScheduledExecutorService(TracingFeature.TRACER_SHUTDOWN_TIMEOUT_EXECUTOR_CONTEXT)
        ) doReturn mockTimeoutExecutor
        whenever(mockCloseExecutor.submit(any<Runnable>())) doThrow rejection
        val cachedAdapter = DatadogTracerAdapter(
            sdkCore = mockSdkCore,
            delegate = mock(),
            bundleWithRumEnabled = false,
            spanLogger = mock()
        )
        testedFeature.getOrCreateDefaultTracer { cachedAdapter }

        // When
        testedFeature.onStop()

        // Then
        verify(mockCloseExecutor).shutdown()
        verify(mockTimeoutExecutor).shutdownNow()
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            listOf(InternalLogger.Target.MAINTAINER, InternalLogger.Target.TELEMETRY),
            "Unable to schedule ${TracingFeature.CLOSE_DEFAULT_TRACER_OPERATION} task on the executor",
            rejection
        )
    }

    @Test
    fun `M not create shutdown executor W onStop() { no cached tracer }`() {
        // Given
        testedFeature.onInitialize(mock())

        // When
        testedFeature.onStop()

        // Then
        verify(mockSdkCore, never()).createSingleThreadExecutorService(any())
        verify(mockSdkCore, never()).createScheduledExecutorService(any())
        verifyNoInteractions(mockInternalLogger)
    }
}
