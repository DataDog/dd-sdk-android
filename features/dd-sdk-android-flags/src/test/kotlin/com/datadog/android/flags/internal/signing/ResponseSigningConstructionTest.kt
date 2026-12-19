/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

@file:OptIn(ExperimentalFlagsApi::class)

package com.datadog.android.flags.internal.signing

import android.content.Context
import android.content.pm.ApplicationInfo
import com.datadog.android.DatadogSite
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.context.DatadogContext
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureScope
import com.datadog.android.api.storage.datastore.DataStoreHandler
import com.datadog.android.core.InternalSdkCore
import com.datadog.android.flags.ExperimentalFlagsApi
import com.datadog.android.flags.FlagsClient
import com.datadog.android.flags.FlagsConfiguration
import com.datadog.android.flags.ResponseSigningMode
import com.datadog.android.flags.internal.DatadogFlagsClient
import com.datadog.android.flags.internal.FlagsFeature
import com.datadog.android.internal.time.TimeProvider
import okhttp3.Call
import okhttp3.OkHttpClient
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeast
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.concurrent.ExecutorService

internal class ResponseSigningConstructionTest {
    private val mockLogger = mock<InternalLogger>()
    private val mockCalls = mock<Call.Factory>()
    private val mockExecutor = mock<ExecutorService> {
        on { execute(any()) } doAnswer { invocation -> invocation.getArgument<Runnable>(0).run() }
    }

    @ParameterizedTest(name = "{0} on {1}")
    @MethodSource("modesAndSites")
    fun `M enable signing only on signing sites W build() {explicit opt in}`(
        mode: ResponseSigningMode,
        site: DatadogSite
    ) {
        // Given
        val (mockCore, feature) = startFeature(mode, site)
        // The government sites have no signing endpoint.
        val signingSite = site != DatadogSite.US1_FED && site != DatadogSite.US2_FED
        val signed = mode != ResponseSigningMode.OFF && signingSite
        val observeUnsupported = mode == ResponseSigningMode.OBSERVE && !signingSite
        val requiredUnsupported = mode == ResponseSigningMode.REQUIRED && !signingSite

        // When
        val result = FlagsClient.Builder(sdkCore = mockCore).build()

        // Then
        assertThat(result).isInstanceOf(DatadogFlagsClient::class.java)
        val configuration = argumentCaptor<OkHttpClient.Builder.() -> Unit>()
        verify(mockCore).createOkHttpCallFactory(configuration.capture())
        val transport = OkHttpClient.Builder().apply(configuration.lastValue).build()
        assertThat(transport.followRedirects).isEqualTo(!signed)
        assertThat(transport.followSslRedirects).isEqualTo(!signed)
        assertThat(userMessages(InternalLogger.Level.WARN).count { it == OBSERVE_MESSAGE })
            .isEqualTo(if (observeUnsupported) 1 else 0)
        assertThat(userMessages(InternalLogger.Level.ERROR).count { it == REQUIRED_MESSAGE })
            .isEqualTo(if (requiredUnsupported) 1 else 0)
        // RUM is not part of the signing identity, so the feature registers no context receiver.
        verify(mockCore, never()).setContextUpdateReceiver(any())
        if (mode != ResponseSigningMode.OFF) {
            feature.onStop()
            assertThat(checkNotNull(feature.signingContext).snapshot().active).isFalse()
        }
    }

    private fun startFeature(mode: ResponseSigningMode, site: DatadogSite): Pair<InternalSdkCore, FlagsFeature> {
        val mockTime = mock<TimeProvider>()
        val mockStore = mock<DataStoreHandler>()
        val mockDatadogContext = mock<DatadogContext> {
            on { this.site } doReturn site
            on { clientToken } doReturn "pub-test"
            on { source } doReturn "android"
            on { env } doReturn "test"
            on { sdkVersion } doReturn "0.0.0"
            on { service } doReturn "test"
            on { featuresContext } doReturn emptyMap()
        }
        val mockCore = mock<InternalSdkCore> {
            on { internalLogger } doReturn mockLogger
            on { timeProvider } doReturn mockTime
            on { createSingleThreadExecutorService(any()) } doReturn mockExecutor
            on { createOkHttpCallFactory(any()) } doReturn mockCalls
            on { getDatadogContext(any()) } doReturn mockDatadogContext
        }
        val feature = FlagsFeature(
            mockCore,
            FlagsConfiguration.Builder()
                .trackEvaluations(false)
                .initializationTimeout(DEFAULT_TIMEOUT_MS)
                .experimentalResponseSigning(mode)
                .build()
        )
        val mockScope = mock<FeatureScope> {
            on { unwrap<FlagsFeature>() } doReturn feature
            on { dataStore } doReturn mockStore
        }
        whenever(mockCore.getFeature(Feature.FLAGS_FEATURE_NAME)) doReturn mockScope
        val applicationInfo = ApplicationInfo()
        val mockContext = mock<Context> { on { this.applicationInfo } doReturn applicationInfo }
        feature.onInitialize(mockContext)
        return mockCore to feature
    }

    private fun userMessages(level: InternalLogger.Level): List<String> {
        val messages = argumentCaptor<() -> String>()
        verify(mockLogger, atLeast(0)).log(
            eq(level),
            eq(InternalLogger.Target.USER),
            messages.capture(),
            anyOrNull(),
            any(),
            anyOrNull()
        )
        return messages.allValues.map { it() }
    }

    companion object {
        private const val DEFAULT_TIMEOUT_MS = 5_000L
        private const val OBSERVE_MESSAGE = FlagsClient.RESPONSE_SIGNING_OBSERVE_UNAVAILABLE_MESSAGE
        private val REQUIRED_MESSAGE = FlagsClient.RESPONSE_SIGNING_REQUIRED_UNAVAILABLE_MESSAGE

        @JvmStatic
        fun modesAndSites(): List<Arguments> = ResponseSigningMode.values().flatMap { mode ->
            DatadogSite.values().map { site -> Arguments.of(mode, site) }
        }
    }
}
