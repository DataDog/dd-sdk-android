/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.compose.trace.internal

import com.datadog.android.api.InternalLogger
import com.datadog.android.api.SdkCore
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureScope
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.trace.GlobalDatadogTracer
import com.datadog.android.trace.api.tracer.DatadogTracer
import com.datadog.android.trace.api.tracer.NoOpDatadogTracer
import com.datadog.android.utils.verifyLog
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
internal class TracerResolverTest {

    @Mock
    lateinit var mockDefaultSdkCore: FeatureSdkCore

    @Mock
    lateinit var mockSecondarySdkCore: FeatureSdkCore

    @Mock
    lateinit var mockNonFeatureSdkCore: SdkCore

    @Mock
    lateinit var mockFeatureScope: FeatureScope

    @Mock
    lateinit var mockGlobalTracer: DatadogTracer

    @Mock
    lateinit var mockLocalTracerA: DatadogTracer

    @Mock
    lateinit var mockLocalTracerB: DatadogTracer

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @AfterEach
    fun `tear down`() {
        GlobalDatadogTracer.clear()
    }

    @Test
    fun `M return GlobalDatadogTracer W resolveTracer() { default sdkCore with global tracer }`() {
        // Given
        GlobalDatadogTracer.registerIfAbsent(mockGlobalTracer)
        var localFactoryInvoked = false

        // When
        val result = resolveTracer(
            sdkCore = mockDefaultSdkCore,
            internalLogger = mockInternalLogger,
            defaultSdkCoreProvider = { mockDefaultSdkCore },
            localTracerFactory = {
                localFactoryInvoked = true
                mockLocalTracerA
            }
        )

        // Then
        assertThat(result).isSameAs(mockGlobalTracer)
        assertThat(localFactoryInvoked).isFalse()
        verifyNoInteractions(mockInternalLogger)
    }

    @Test
    fun `M create local tracer W resolveTracer() { default sdkCore without global tracer }`() {
        // Given
        whenever(mockDefaultSdkCore.getFeature(Feature.TRACING_FEATURE_NAME)) doReturn mockFeatureScope
        var capturedSdkCore: SdkCore? = null

        // When
        val result = resolveTracer(
            sdkCore = mockDefaultSdkCore,
            internalLogger = mockInternalLogger,
            defaultSdkCoreProvider = { mockDefaultSdkCore },
            localTracerFactory = { core ->
                capturedSdkCore = core
                mockLocalTracerA
            }
        )

        // Then
        assertThat(result).isSameAs(mockLocalTracerA)
        assertThat(capturedSdkCore).isSameAs(mockDefaultSdkCore)
        verifyNoInteractions(mockInternalLogger)
    }

    @Test
    fun `M isolate tracers per SdkCore W resolveTracer() { two cores with global tracer registered }`() {
        // Given
        GlobalDatadogTracer.registerIfAbsent(mockGlobalTracer)
        whenever(mockDefaultSdkCore.getFeature(Feature.TRACING_FEATURE_NAME)) doReturn mockFeatureScope
        whenever(mockSecondarySdkCore.getFeature(Feature.TRACING_FEATURE_NAME)) doReturn mockFeatureScope
        val tracersByCore = mapOf<SdkCore, DatadogTracer>(
            mockDefaultSdkCore to mockLocalTracerA,
            mockSecondarySdkCore to mockLocalTracerB
        )

        // When
        val defaultResult = resolveTracer(
            sdkCore = mockDefaultSdkCore,
            internalLogger = mockInternalLogger,
            defaultSdkCoreProvider = { mockDefaultSdkCore },
            localTracerFactory = { core -> checkNotNull(tracersByCore[core]) }
        )
        val secondaryResult = resolveTracer(
            sdkCore = mockSecondarySdkCore,
            internalLogger = mockInternalLogger,
            defaultSdkCoreProvider = { mockDefaultSdkCore },
            localTracerFactory = { core -> checkNotNull(tracersByCore[core]) }
        )

        // Then
        assertThat(defaultResult).isSameAs(mockGlobalTracer)
        assertThat(secondaryResult).isSameAs(mockLocalTracerB)
        verifyNoInteractions(mockInternalLogger)
    }

    @Test
    fun `M return NoOpDatadogTracer and log warning W resolveTracer() { tracing feature disabled }`() {
        // Given
        whenever(mockDefaultSdkCore.getFeature(Feature.TRACING_FEATURE_NAME)) doReturn null

        // When
        val result = resolveTracer(
            sdkCore = mockDefaultSdkCore,
            internalLogger = mockInternalLogger,
            defaultSdkCoreProvider = { mockDefaultSdkCore }
        )

        // Then
        assertThat(result).isInstanceOf(NoOpDatadogTracer::class.java)
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.USER,
            WARNING_TRACING_DISABLED,
            onlyOnce = true
        )
    }

    @Test
    fun `M return NoOpDatadogTracer and log warning W resolveTracer() { non-FeatureSdkCore }`() {
        // When
        val result = resolveTracer(
            sdkCore = mockNonFeatureSdkCore,
            internalLogger = mockInternalLogger,
            defaultSdkCoreProvider = { mockDefaultSdkCore }
        )

        // Then
        assertThat(result).isInstanceOf(NoOpDatadogTracer::class.java)
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.USER,
            WARNING_TRACING_DISABLED,
            onlyOnce = true
        )
    }
}
