/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
package com.datadog.android.cronet.internal

import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureScope
import com.datadog.android.api.instrumentation.network.HttpRequestInfo
import com.datadog.android.cronet.tests.config.DatadogSingletonTestConfiguration
import com.datadog.android.cronet.tests.config.GlobalRumMonitorTestConfiguration
import com.datadog.android.internal.network.GraphQLHeaders
import com.datadog.android.internal.network.HttpSpec
import com.datadog.android.internal.telemetry.InternalTelemetryEvent.ApiUsage.NetworkInstrumentation.LibraryType
import com.datadog.android.internal.utils.toBase64
import com.datadog.android.rum.ExperimentalRumApi
import com.datadog.android.rum.RumAttributes
import com.datadog.android.rum.RumResourceAttributesProvider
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
import fr.xgouchet.elmyr.annotation.IntForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.chromium.net.RequestFinishedInfo
import org.chromium.net.UrlRequest
import org.chromium.net.UrlResponseInfo
import org.json.JSONArray
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeast
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.nio.ByteBuffer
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
    lateinit var mockAttributesProvider: RumResourceAttributesProvider

    @Mock
    lateinit var mockRumFeature: FeatureScope

    @Mock
    lateinit var mockResponse: UrlResponseInfo

    @StringForgery
    lateinit var fakeOperationName: String

    @StringForgery
    lateinit var fakeOperationType: String

    @StringForgery(regex = "[a-z]{4,16}")
    lateinit var fakeErrorMessage: String

    @StringForgery(regex = "[a-z]{4,16}")
    lateinit var fakeHeaderName: String

    @StringForgery
    lateinit var fakeHeaderValue: String

    private lateinit var fakeResponseBody: String
    private lateinit var testedCallback: CronetRequestCallback
    private lateinit var testedBuilder: CronetUrlRequestBuilder
    private lateinit var testedRequest: CronetUrlRequest
    private lateinit var testedListener: CronetRequestFinishedInfoListener

    @BeforeEach
    fun `set up`(forge: Forge) {
        whenever(datadogCore.mockInstance.internalLogger) doReturn mock()
        whenever(datadogCore.mockInstance.getFeature(Feature.RUM_FEATURE_NAME)) doReturn mockRumFeature

        mockDelegateBuilder.stubBuilder()
        whenever(mockEngine.newDelegateUrlRequestBuilder(any(), any(), any())) doReturn mockDelegateBuilder
        fakeResponseBody = """{"data":null,"errors":[{"message":"$fakeErrorMessage"}]}"""
        stubResponse(HttpSpec.ContentType.APPLICATION_JSON)

        val rumInstrumentation = _RumInternalProxy.createRumNetworkInstrumentation(
            "cronet",
            LibraryType.CRONET,
            RumNetworkInstrumentationConfiguration().setRumResourceAttributesProvider(mockAttributesProvider)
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
    fun `M report the operation and the errors W request succeeds`(@BoolForgery fakeReadFromOriginalRequest: Boolean) {
        // Given
        startRequest()
        testedCallback.onResponseStarted(mockDelegateRequest, mockResponse)

        // When
        readResponse(fakeReadFromOriginalRequest)
        finish(RequestFinishedInfo.SUCCEEDED)

        // Then
        val attributes = captureAttributes()
        assertThat(attributes).containsEntry(RumAttributes.GRAPHQL_OPERATION_NAME, fakeOperationName)
        assertThat(attributes).containsEntry(RumAttributes.GRAPHQL_OPERATION_TYPE, fakeOperationType)
        val errors = JSONArray(attributes[RumAttributes.GRAPHQL_ERRORS] as String)
        assertThat(errors.length()).isEqualTo(1)
        assertThat(errors.getJSONObject(0).getString("message")).isEqualTo(fakeErrorMessage)
    }

    @Test
    fun `M report the operation only W request succeeds {not a JSON response}`() {
        // Given
        stubResponse(HttpSpec.ContentType.TEXT_PLAIN)
        startRequest()
        testedCallback.onResponseStarted(mockDelegateRequest, mockResponse)

        // When
        readResponse(fromOriginalRequest = false)
        finish(RequestFinishedInfo.SUCCEEDED)

        // Then
        val attributes = captureAttributes()
        assertThat(attributes).containsEntry(RumAttributes.GRAPHQL_OPERATION_NAME, fakeOperationName)
        assertThat(attributes).doesNotContainKey(RumAttributes.GRAPHQL_ERRORS)
        verify(mockAppCallback).onResponseStarted(mockDelegateRequest, mockResponse)
    }

    @Test
    fun `M not keep the body in the request of the application W request ends`(
        @IntForgery(min = RequestFinishedInfo.SUCCEEDED, max = RequestFinishedInfo.CANCELED + 1) fakeReason: Int
    ) {
        // Given
        startRequest()
        testedCallback.onResponseStarted(mockDelegateRequest, mockResponse)
        val appRequest = captureAppRequest() as CronetBodyCapturingRequestWrapper
        readResponse(fromOriginalRequest = false)
        checkNotNull(appRequest.responseBody.snapshot(MAX_BYTES, null)) { "Expected a captured body" }

        // When
        when (fakeReason) {
            RequestFinishedInfo.SUCCEEDED -> finish(fakeReason)
            RequestFinishedInfo.FAILED -> testedCallback.onFailed(mockDelegateRequest, mockResponse, null)
            else -> testedCallback.onCanceled(mockDelegateRequest, mockResponse)
        }

        // Then
        assertThat(appRequest.responseBody.snapshot(MAX_BYTES, null)).isNull()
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

    @Test
    fun `M release the body and report no response W request cancelled {in the middle of the response}`() {
        // Given
        startRequest()
        testedCallback.onResponseStarted(mockDelegateRequest, mockResponse)
        readResponse(fromOriginalRequest = false)

        // When
        testedCallback.onCanceled(mockDelegateRequest, mockResponse)
        val capturedBody = testedCallback.takeResponseBody()
        notifyFinished(RequestFinishedInfo.CANCELED)

        // Then
        assertThat(capturedBody).isNull()
        verify(rumMonitor.mockInstance, never()).stopResource(any<ResourceId>(), anyOrNull(), anyOrNull(), any(), any())
    }

    @Test
    fun `M give each request its own body W build() twice {concurrent requests from one builder}`() {
        // Given
        val mockOtherDelegateRequest = mock<UrlRequest>()
        val fakeBuffer = ByteBuffer.allocateDirect(BUFFER_SIZE)
        startRequest()
        val firstCallback = testedCallback
        testedRequest = testedBuilder.build()
        startRequest()
        val secondCallback = testedCallback

        // When
        firstCallback.onResponseStarted(mockDelegateRequest, mockResponse)
        val firstAppRequest = captureAppRequest()
        secondCallback.onResponseStarted(mockOtherDelegateRequest, mockResponse)
        firstAppRequest.read(fakeBuffer)
        firstCallback.onReadCompleted(mockDelegateRequest, mockResponse, fakeBuffer)

        // Then
        verify(mockAppCallback).onReadCompleted(firstAppRequest, mockResponse, fakeBuffer)
        verify(mockOtherDelegateRequest, never()).read(any())
    }

    @Test
    fun `M not keep the body in the request of the application W request succeeds {attributes provider throws}`() {
        // Given
        whenever(mockAttributesProvider.onProvideAttributes(any<HttpRequestInfo>(), anyOrNull(), anyOrNull())) doThrow
            IllegalStateException()
        startRequest()
        testedCallback.onResponseStarted(mockDelegateRequest, mockResponse)
        val appRequest = captureAppRequest() as CronetBodyCapturingRequestWrapper
        readResponse(fromOriginalRequest = false)

        // When
        assertThrows<IllegalStateException> { finish(RequestFinishedInfo.SUCCEEDED) }

        // Then
        assertThat(appRequest.responseBody.snapshot(MAX_BYTES, null)).isNull()
    }

    private fun startRequest() {
        testedRequest.start()
        argumentCaptor<UrlRequest.Callback> {
            verify(mockEngine, atLeast(1)).newDelegateUrlRequestBuilder(any(), capture(), any())
            testedCallback = lastValue as CronetRequestCallback
        }
    }

    private fun stubResponse(contentType: String) {
        whenever(mockResponse.allHeaders) doReturn mapOf(HttpSpec.Header.CONTENT_TYPE to listOf(contentType))
    }

    private fun readResponse(fromOriginalRequest: Boolean) {
        val chunks = fakeResponseBody.toByteArray().asList().chunked(BUFFER_SIZE).map { it.toByteArray() }
        val remainingChunks = chunks.iterator()
        doAnswer { it.getArgument<ByteBuffer>(0).put(remainingChunks.next()) }
            .whenever(mockDelegateRequest).read(any())
        doAnswer { it.getArgument<ByteBuffer>(2).clear() }
            .whenever(mockAppCallback).onReadCompleted(any(), any(), any())

        val request = if (fromOriginalRequest) testedRequest else captureAppRequest()
        val buffer = ByteBuffer.allocateDirect(BUFFER_SIZE)
        repeat(chunks.size) {
            request.read(buffer)
            testedCallback.onReadCompleted(mockDelegateRequest, mockResponse, buffer)
        }
    }

    private fun captureAppRequest(): UrlRequest {
        val captor = argumentCaptor<UrlRequest>()
        verify(mockAppCallback).onResponseStarted(captor.capture(), any())
        return captor.lastValue
    }

    private fun finish(finishedReason: Int) {
        testedCallback.onSucceeded(mockDelegateRequest, mockResponse)
        notifyFinished(finishedReason)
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
        private const val BUFFER_SIZE = 16
        private const val MAX_BYTES = 1024L

        private val datadogCore = DatadogSingletonTestConfiguration()
        private val rumMonitor = GlobalRumMonitorTestConfiguration(datadogCore)

        @TestConfigurationsProvider
        @JvmStatic
        fun getTestConfigurations(): List<TestConfiguration> = listOf(datadogCore, rumMonitor)
    }
}
