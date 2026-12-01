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
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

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
    fun `M cache and reuse default tracer W getOrCreateDefaultTracer()`() {
        // Given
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
    fun `M close and clear cached default tracer W onStop()`() {
        // Given
        val mockDelegate = mock<AgentTracer.TracerAPI>()
        val cachedAdapter = DatadogTracerAdapter(
            sdkCore = mockSdkCore,
            delegate = mockDelegate,
            bundleWithRumEnabled = false,
            spanLogger = mock()
        )
        val replacementTracer = mock<DatadogTracer>()
        testedFeature.getOrCreateDefaultTracer { cachedAdapter }

        // When
        testedFeature.onStop()
        val afterStop = testedFeature.getOrCreateDefaultTracer { replacementTracer }

        // Then
        verify(mockDelegate).close()
        assertThat(afterStop).isSameAs(replacementTracer)
    }
}
