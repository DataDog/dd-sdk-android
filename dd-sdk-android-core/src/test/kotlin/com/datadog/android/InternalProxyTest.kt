/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android

import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureScope
import com.datadog.android.core.configuration.Configuration
import com.datadog.android.core.internal.CoreFeature
import com.datadog.android.core.internal.DatadogCore
import com.datadog.android.core.internal.system.AppVersionProvider
import com.datadog.android.internal.telemetry.InternalTelemetryEvent
import com.datadog.android.utils.forge.Configurator
import fr.xgouchet.elmyr.annotation.BoolForgery
import fr.xgouchet.elmyr.annotation.FloatForgery
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.argumentCaptor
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
internal class InternalProxyTest {

    @Test
    fun `M proxy telemetry to RumMonitor W debug()`(
        @StringForgery message: String
    ) {
        // Given
        val mockSdkCore = mock<DatadogCore>()
        val mockRumFeatureScope = mock<FeatureScope>()
        whenever(mockSdkCore.getFeature(Feature.RUM_FEATURE_NAME)) doReturn mockRumFeatureScope
        val proxy = _InternalProxy(mockSdkCore)

        // When
        proxy._telemetry.debug(message)

        // Then
        argumentCaptor<InternalTelemetryEvent> {
            verify(mockRumFeatureScope).sendEvent(capture())
            val logEvent = firstValue as InternalTelemetryEvent.Log.Debug
            assertThat(logEvent.message).isEqualTo(message)
            assertThat(logEvent.additionalProperties).isNull()
        }
    }

    @Test
    fun `M forward telemetry attributes W debug()`(
        @StringForgery fakeMessage: String,
        @StringForgery fakeReason: String
    ) {
        // Given
        val mockSdkCore = mock<DatadogCore>()
        val mockRumFeatureScope = mock<FeatureScope>()
        whenever(mockSdkCore.getFeature(Feature.RUM_FEATURE_NAME)) doReturn mockRumFeatureScope
        val testedProxy = _InternalProxy(mockSdkCore)
        val fakeAttributes = mapOf("reason" to fakeReason, "nullable" to null)

        // When
        testedProxy._telemetry.debug(fakeMessage, fakeAttributes)

        // Then
        argumentCaptor<InternalTelemetryEvent.Log.Debug> {
            verify(mockRumFeatureScope).sendEvent(capture())
            assertThat(firstValue.message).isEqualTo(fakeMessage)
            assertThat(firstValue.additionalProperties).isEqualTo(fakeAttributes)
        }
    }

    @Test
    fun `M proxy telemetry to RumMonitor W error()`(
        @StringForgery message: String,
        @StringForgery stack: String,
        @StringForgery kind: String
    ) {
        // Given
        val mockSdkCore = mock<DatadogCore>()
        val mockRumFeatureScope = mock<FeatureScope>()
        whenever(mockSdkCore.getFeature(Feature.RUM_FEATURE_NAME)) doReturn mockRumFeatureScope
        val proxy = _InternalProxy(mockSdkCore)

        // When
        proxy._telemetry.error(message, stack, kind)

        // Then
        argumentCaptor<InternalTelemetryEvent> {
            verify(mockRumFeatureScope).sendEvent(capture())
            val logEvent = firstValue as InternalTelemetryEvent.Log.Error
            assertThat(logEvent.message).isEqualTo(message)
            assertThat(logEvent.stacktrace).isEqualTo(stack)
            assertThat(logEvent.kind).isEqualTo(kind)
        }
    }

    @Test
    fun `M proxy telemetry to RumMonitor W error({message, throwable})`(
        @StringForgery message: String,
        @Forgery throwable: Throwable
    ) {
        // Given
        val mockSdkCore = mock<DatadogCore>()
        val mockRumFeatureScope = mock<FeatureScope>()
        whenever(mockSdkCore.getFeature(Feature.RUM_FEATURE_NAME)) doReturn mockRumFeatureScope
        val proxy = _InternalProxy(mockSdkCore)

        // When
        proxy._telemetry.error(message, throwable)

        // Then
        argumentCaptor<InternalTelemetryEvent> {
            verify(mockRumFeatureScope).sendEvent(capture())
            val logEvent = firstValue as InternalTelemetryEvent.Log.Error
            assertThat(logEvent.message).isEqualTo(message)
            assertThat(logEvent.error).isEqualTo(throwable)
        }
    }

    @Test
    fun `M set app version W setCustomAppVersion()`(
        @StringForgery version: String
    ) {
        // Given
        val mockSdkCore = mock<DatadogCore>()
        val mockAppVersionProvider = mock<AppVersionProvider>()
        val mockCoreFeature = mock<CoreFeature>()
        whenever(mockCoreFeature.packageVersionProvider) doReturn mockAppVersionProvider
        whenever(mockSdkCore.coreFeature) doReturn mockCoreFeature
        val proxy = _InternalProxy(mockSdkCore)

        // When
        proxy.setCustomAppVersion(version)

        // Then
        verify(mockAppVersionProvider).version = version
    }

    @Test
    fun `M set metric telemetry sample rate bypass W setMetricTelemetrySampleRateBypass()`(
        @FloatForgery(min = 0.0f, max = 100.0f) fakeSampleRate: Float
    ) {
        // Given
        val mockSdkCore = mock<DatadogCore>()
        val mockCoreFeature = mock<CoreFeature>()
        whenever(mockSdkCore.coreFeature) doReturn mockCoreFeature
        val proxy = _InternalProxy(mockSdkCore)

        // When
        proxy.setMetricTelemetrySampleRateBypass(fakeSampleRate)

        // Then
        verify(mockCoreFeature).metricTelemetrySampleRateBypass = fakeSampleRate
    }

    @Test
    fun `M enable store-only W setRemoteConfigurationStoreOnly()`(
        @StringForgery fakeClientToken: String,
        @StringForgery fakeEnv: String
    ) {
        // Given
        val builder = Configuration.Builder(fakeClientToken, fakeEnv)

        // When
        val result = _InternalProxy.setRemoteConfigurationStoreOnly(builder)

        // Then
        assertThat(result).isSameAs(builder)
        assertThat(result.build().coreConfig.remoteConfigurationStoreOnly).isTrue()
    }

    @Test
    fun `M set applied flag W setRemoteConfigurationApplied()`(
        @StringForgery fakeClientToken: String,
        @StringForgery fakeEnv: String,
        @BoolForgery fakeApplied: Boolean
    ) {
        // Given
        val builder = Configuration.Builder(fakeClientToken, fakeEnv)

        // When
        val result = _InternalProxy.setRemoteConfigurationApplied(builder, fakeApplied)
        val applied = result.build().coreConfig.remoteConfigurationApplied
        val toggledApplied = _InternalProxy.setRemoteConfigurationApplied(builder, !fakeApplied)
            .build().coreConfig.remoteConfigurationApplied

        // Then
        assertThat(result).isSameAs(builder)
        assertThat(applied).isEqualTo(fakeApplied)
        assertThat(toggledApplied).isEqualTo(!fakeApplied)
    }

    @Test
    fun `M send flush_and_stop_monitor event to RUM feature W flushAndShutdownExecutors()`() {
        // Given
        val mockSdkCore = mock<DatadogCore>()
        val mockRumFeatureScope = mock<FeatureScope>()
        whenever(mockSdkCore.getFeature(Feature.RUM_FEATURE_NAME)) doReturn mockRumFeatureScope
        Datadog.registry.register(null, mockSdkCore)
        val proxy = _InternalProxy(mockSdkCore)

        try {
            // When
            proxy.flushAndShutdownExecutors()

            // Then
            verify(mockRumFeatureScope).sendEvent(mapOf("type" to "flush_and_stop_monitor"))
        } finally {
            Datadog.registry.clear()
        }
    }

    @Test
    fun `M send flush_and_stop_stats event to Client Stats feature W flushAndShutdownExecutors()`() {
        // Given
        val mockSdkCore = mock<DatadogCore>()
        val mockStatsFeatureScope = mock<FeatureScope>()
        whenever(mockSdkCore.getFeature(Feature.TRACING_CLIENT_STATS_FEATURE_NAME)) doReturn mockStatsFeatureScope
        Datadog.registry.register(null, mockSdkCore)
        val proxy = _InternalProxy(mockSdkCore)

        try {
            // When
            proxy.flushAndShutdownExecutors()

            // Then
            verify(mockStatsFeatureScope).sendEvent(mapOf("type" to "flush_and_stop_stats"))
        } finally {
            Datadog.registry.clear()
        }
    }
}
