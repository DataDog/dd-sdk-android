/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.compose.trace.internal

import com.datadog.android.api.InternalLogger
import com.datadog.android.api.SdkCore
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
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.quality.Strictness

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
internal class TracerResolverTest {

    @Mock
    lateinit var mockSdkCoreA: FeatureSdkCore

    @Mock
    lateinit var mockSdkCoreB: FeatureSdkCore

    @Mock
    lateinit var mockExplicitTracer: DatadogTracer

    @Mock
    lateinit var mockGlobalTracer: DatadogTracer

    @Mock
    lateinit var mockCachedTracerA: DatadogTracer

    @Mock
    lateinit var mockCachedTracerB: DatadogTracer

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @AfterEach
    fun `tear down`() {
        GlobalDatadogTracer.clear()
    }

    @Test
    fun `M return explicit tracer W resolveTracer() { explicit tracer provided }`() {
        // Given
        GlobalDatadogTracer.registerIfAbsent(mockGlobalTracer)
        var coreProviderInvoked = false

        // When
        val result = resolveTracer(
            sdkCore = mockSdkCoreA,
            internalLogger = mockInternalLogger,
            explicitTracer = mockExplicitTracer,
            tracerSdkCoreProvider = { mockSdkCoreA },
            coreScopedTracerProvider = {
                coreProviderInvoked = true
                mockCachedTracerA
            }
        )

        // Then
        assertThat(result).isSameAs(mockExplicitTracer)
        assertThat(coreProviderInvoked).isFalse()
        verifyNoInteractions(mockInternalLogger)
    }

    @Test
    fun `M return GlobalDatadogTracer W resolveTracer() { global tracer belongs to sdkCore }`() {
        // Given
        GlobalDatadogTracer.registerIfAbsent(mockGlobalTracer)
        var coreProviderInvoked = false

        // When
        val result = resolveTracer(
            sdkCore = mockSdkCoreA,
            internalLogger = mockInternalLogger,
            tracerSdkCoreProvider = { tracer ->
                if (tracer === mockGlobalTracer) mockSdkCoreA else null
            },
            coreScopedTracerProvider = {
                coreProviderInvoked = true
                mockCachedTracerA
            }
        )

        // Then
        assertThat(result).isSameAs(mockGlobalTracer)
        assertThat(coreProviderInvoked).isFalse()
        verifyNoInteractions(mockInternalLogger)
    }

    @Test
    fun `M ignore GlobalDatadogTracer W resolveTracer() { global tracer belongs to different core }`() {
        // Given
        GlobalDatadogTracer.registerIfAbsent(mockGlobalTracer)
        val cachedByCore = mapOf<SdkCore, DatadogTracer>(
            mockSdkCoreA to mockCachedTracerA,
            mockSdkCoreB to mockCachedTracerB
        )

        // When
        val resultA = resolveTracer(
            sdkCore = mockSdkCoreA,
            internalLogger = mockInternalLogger,
            tracerSdkCoreProvider = { tracer ->
                if (tracer === mockGlobalTracer) mockSdkCoreB else null
            },
            coreScopedTracerProvider = { core -> cachedByCore[core] }
        )
        val resultB = resolveTracer(
            sdkCore = mockSdkCoreB,
            internalLogger = mockInternalLogger,
            tracerSdkCoreProvider = { tracer ->
                if (tracer === mockGlobalTracer) mockSdkCoreB else null
            },
            coreScopedTracerProvider = { core -> cachedByCore[core] }
        )

        // Then
        assertThat(resultA).isSameAs(mockCachedTracerA)
        assertThat(resultB).isSameAs(mockGlobalTracer)
        verifyNoInteractions(mockInternalLogger)
    }

    @Test
    fun `M ignore GlobalDatadogTracer W resolveTracer() { global tracer has unknown owner }`() {
        // Given
        GlobalDatadogTracer.registerIfAbsent(mockGlobalTracer)

        // When
        val result = resolveTracer(
            sdkCore = mockSdkCoreA,
            internalLogger = mockInternalLogger,
            tracerSdkCoreProvider = { null },
            coreScopedTracerProvider = { core ->
                if (core === mockSdkCoreA) mockCachedTracerA else null
            }
        )

        // Then
        assertThat(result).isSameAs(mockCachedTracerA)
        verifyNoInteractions(mockInternalLogger)
    }

    @Test
    fun `M reuse cached tracer across multiple roots W resolveTracer() { same sdkCore }`() {
        // Given
        val createdByCore = mutableMapOf<SdkCore, DatadogTracer>()
        var creations = 0
        val provider: (SdkCore) -> DatadogTracer = { core ->
            createdByCore.getOrPut(core) {
                creations++
                if (core === mockSdkCoreA) mockCachedTracerA else mockCachedTracerB
            }
        }

        // When
        val firstRoot = resolveTracer(
            sdkCore = mockSdkCoreA,
            internalLogger = mockInternalLogger,
            coreScopedTracerProvider = provider
        )
        val secondRoot = resolveTracer(
            sdkCore = mockSdkCoreA,
            internalLogger = mockInternalLogger,
            coreScopedTracerProvider = provider
        )
        val otherCoreRoot = resolveTracer(
            sdkCore = mockSdkCoreB,
            internalLogger = mockInternalLogger,
            coreScopedTracerProvider = provider
        )

        // Then
        assertThat(firstRoot).isSameAs(mockCachedTracerA)
        assertThat(secondRoot).isSameAs(mockCachedTracerA)
        assertThat(otherCoreRoot).isSameAs(mockCachedTracerB)
        assertThat(creations).isEqualTo(2)
        verifyNoInteractions(mockInternalLogger)
    }

    @Test
    fun `M return NoOpDatadogTracer and log warning W resolveTracer() { tracing feature disabled }`() {
        // When
        val result = resolveTracer(
            sdkCore = mockSdkCoreA,
            internalLogger = mockInternalLogger,
            coreScopedTracerProvider = { null }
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
