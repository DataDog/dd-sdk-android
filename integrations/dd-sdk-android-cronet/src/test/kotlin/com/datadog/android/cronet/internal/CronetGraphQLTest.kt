/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
package com.datadog.android.cronet.internal

import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureScope
import com.datadog.android.cronet.tests.config.DatadogSingletonTestConfiguration
import com.datadog.android.cronet.tests.config.GlobalRumMonitorTestConfiguration
import com.datadog.android.internal.network.GraphQLHeaders
import com.datadog.android.internal.telemetry.InternalTelemetryEvent.ApiUsage.NetworkInstrumentation.LibraryType
import com.datadog.android.internal.utils.toBase64
import com.datadog.android.rum.ExperimentalRumApi
import com.datadog.android.rum.RumAttributes
import com.datadog.android.rum._RumInternalProxy
import com.datadog.android.rum.configuration.RumNetworkInstrumentationConfiguration
import com.datadog.android.rum.resource.ResourceId
import com.datadog.android.tests.elmyr.anUrlString
import com.datadog.android.utils.forge.Configurator
import com.datadog.android.utils.forge.StubRequestFinishedInfoMetrics
import com.datadog.tools.unit.annotations.TestConfigurationsProvider
import com.datadog.tools.unit.extensions.TestConfigurationExtension
import com.datadog.tools.unit.extensions.config.TestConfiguration
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.BoolForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.chromium.net.RequestFinishedInfo
import org.chromium.net.UrlRequest
import org.chromium.net.UrlResponseInfo
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeast
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.Locale

/**
 * Runs GraphQL requests through the real request, callback, listener and RUM instrumentation. Only
 * the Cronet engine, the application callback and the RUM monitor are mocked.
 */
@OptIn(ExperimentalRumApi::class)
@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class),
    ExtendWith(TestConfigurationExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(Configurator::class)
internal class CronetGraphQLTest {

    @Mock
    lateinit var mockEngine: DatadogCronetEngine

    @Mock
    lateinit var mockDelegateBuilder: UrlRequest.Builder

    @Mock
    lateinit var mockDelegateRequest: UrlRequest

    @Mock
    lateinit var mockAppCallback: UrlRequest.Callback

    @Mock
    lateinit var mockRumFeature: FeatureScope

    @Mock
    lateinit var mockResponse: UrlResponseInfo

    @StringForgery
    lateinit var fakeOperationName: String

    @StringForgery
    lateinit var fakeOperationType: String

    @StringForgery(regex = "[a-z]{4,16}")
    lateinit var fakeHeaderName: String

    @StringForgery
    lateinit var fakeHeaderValue: String

    private lateinit var testedBuilder: CronetUrlRequestBuilder
    private lateinit var testedRequest: CronetUrlRequest
    private lateinit var testedListener: CronetRequestFinishedInfoListener

    @BeforeEach
    fun `set up`(forge: Forge) {
        whenever(datadogCore.mockInstance.internalLogger) doReturn mock()
        whenever(datadogCore.mockInstance.getFeature(Feature.RUM_FEATURE_NAME)) doReturn mockRumFeature

        mockDelegateBuilder.stubBuilder()
        whenever(mockEngine.newDelegateUrlRequestBuilder(any(), any(), any())) doReturn mockDelegateBuilder

        val rumInstrumentation = _RumInternalProxy.createRumNetworkInstrumentation(
            "cronet",
            LibraryType.CRONET,
            RumNetworkInstrumentationConfiguration()
        )
        testedListener = CronetRequestFinishedInfoListener(mock(), rumInstrumentation)
        val fakeBuilderCallback = CronetRequestCallback(mockAppCallback, null, rumInstrumentation, null)
        testedBuilder = CronetUrlRequestBuilder(
            CronetRequestContext(
                url = forge.anUrlString(),
                engine = mockEngine,
                requestCallback = fakeBuilderCallback,
                executor = mock()
            ),
            fakeBuilderCallback
        )
            .addHeader(GraphQLHeaders.DD_GRAPHQL_NAME_HEADER.headerValue, fakeOperationName.toBase64())
            .addHeader(GraphQLHeaders.DD_GRAPHQL_TYPE_HEADER.headerValue, fakeOperationType.toBase64())
            .addHeader(fakeHeaderName, fakeHeaderValue) as CronetUrlRequestBuilder
        testedRequest = testedBuilder.build()
    }

    @Test
    fun `M remove only the GraphQL headers W start()`(@BoolForgery fakeRumEnabled: Boolean) {
        // Given
        if (!fakeRumEnabled) {
            whenever(datadogCore.mockInstance.getFeature(Feature.RUM_FEATURE_NAME)) doReturn null
        }

        // When
        testedRequest.start()

        // Then
        argumentCaptor<String> {
            verify(mockDelegateBuilder).addHeader(capture(), any())
            assertThat(allValues).containsExactly(fakeHeaderName)
        }
    }

    @Test
    fun `M report the operation W request succeeds`() {
        // Given
        testedRequest.start()

        // When
        notifyFinished(RequestFinishedInfo.SUCCEEDED)

        // Then
        val attributes = captureAttributes()
        assertThat(attributes).containsEntry(RumAttributes.GRAPHQL_OPERATION_NAME, fakeOperationName)
        assertThat(attributes).containsEntry(RumAttributes.GRAPHQL_OPERATION_TYPE, fakeOperationType)
    }

    @Test
    fun `M remove the GraphQL headers W start() {header name in another case}`() {
        // Given
        val fakeRequest = testedBuilder
            .addHeader(
                GraphQLHeaders.DD_GRAPHQL_VARIABLES_HEADER.headerValue.uppercase(Locale.US),
                fakeHeaderValue.toBase64()
            )
            .build()

        // When
        fakeRequest.start()

        // Then
        argumentCaptor<String> {
            verify(mockDelegateBuilder).addHeader(capture(), any())
            assertThat(allValues).containsExactly(fakeHeaderName)
        }
    }

    private fun notifyFinished(reason: Int) {
        val annotationCaptor = argumentCaptor<Any>()
        verify(mockDelegateBuilder, atLeast(1)).addRequestAnnotation(annotationCaptor.capture())
        testedListener.onRequestFinished(
            mock {
                on { annotations } doReturn annotationCaptor.allValues
                on { metrics } doReturn StubRequestFinishedInfoMetrics.NULL_METRICS
                on { finishedReason } doReturn reason
                on { responseInfo } doReturn mockResponse
            }
        )
    }

    private fun captureAttributes(): Map<String, Any?> {
        val captor = argumentCaptor<Map<String, Any?>>()
        verify(rumMonitor.mockInstance).stopResource(
            any<ResourceId>(),
            anyOrNull(),
            anyOrNull(),
            any(),
            captor.capture()
        )
        return captor.lastValue
    }

    private fun UrlRequest.Builder.stubBuilder() {
        whenever(setHttpMethod(any())) doReturn this
        whenever(addHeader(any(), any())) doReturn this
        whenever(addRequestAnnotation(any())) doReturn this
        whenever(build()) doReturn mockDelegateRequest
    }

    companion object {
        private val datadogCore = DatadogSingletonTestConfiguration()
        private val rumMonitor = GlobalRumMonitorTestConfiguration(datadogCore)

        @TestConfigurationsProvider
        @JvmStatic
        fun getTestConfigurations(): List<TestConfiguration> = listOf(datadogCore, rumMonitor)
    }
}
