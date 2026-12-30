/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.rum.internal.net

import com.datadog.android.Datadog
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.SdkCore
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureScope
import com.datadog.android.api.instrumentation.network.ExtendedRequestInfo
import com.datadog.android.api.instrumentation.network.HttpBodySnapshot
import com.datadog.android.api.instrumentation.network.HttpCacheDelivery
import com.datadog.android.api.instrumentation.network.HttpCacheInfo
import com.datadog.android.api.instrumentation.network.HttpRequestBody
import com.datadog.android.api.instrumentation.network.HttpRequestInfo
import com.datadog.android.api.instrumentation.network.HttpRequestInfoBuilder
import com.datadog.android.api.instrumentation.network.HttpResponseInfo
import com.datadog.android.api.instrumentation.network.MutableHttpRequestInfo
import com.datadog.android.api.instrumentation.network.PeekableBodyInfo
import com.datadog.android.api.instrumentation.network.tag
import com.datadog.android.core.InternalSdkCore
import com.datadog.android.internal.network.GraphQLHeaders
import com.datadog.android.internal.network.HttpSpec
import com.datadog.android.internal.telemetry.InternalTelemetryEvent
import com.datadog.android.internal.telemetry.InternalTelemetryEvent.ApiUsage.NetworkInstrumentation.LibraryType
import com.datadog.android.internal.utils.toBase64
import com.datadog.android.rum.GlobalRumMonitor
import com.datadog.android.rum.RumAttributes
import com.datadog.android.rum.RumErrorSource
import com.datadog.android.rum.RumMonitor
import com.datadog.android.rum.RumResourceAttributesProvider
import com.datadog.android.rum.RumResourceKind
import com.datadog.android.rum.RumResourceMethod
import com.datadog.android.rum.internal.domain.event.ResourceTiming
import com.datadog.android.rum.internal.monitor.AdvancedNetworkRumMonitor
import com.datadog.android.rum.resource.ResourceHeadersExtractor
import com.datadog.android.rum.resource.ResourceId
import com.datadog.android.rum.utils.forge.Configurator
import com.datadog.android.utils.verifyLog
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.annotation.IntForgery
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.Locale
import java.util.UUID

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(Configurator::class)
internal class RumNetworkInstrumentationTest {

    private lateinit var testedInstrumentation: RumNetworkInstrumentation

    @Mock
    lateinit var mockSdkCore: InternalSdkCore

    @Mock
    lateinit var mockRumMonitor: FakeNetworkRumMonitor

    @Mock
    lateinit var mockRumResourceAttributesProvider: RumResourceAttributesProvider

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @Mock
    lateinit var mockRumFeature: FeatureScope

    @Mock
    lateinit var mockResponseInfo: HttpResponseInfo

    @Mock(extraInterfaces = [HttpCacheInfo::class])
    lateinit var mockCachedResponseInfo: HttpResponseInfo

    @Mock(extraInterfaces = [PeekableBodyInfo::class])
    lateinit var mockPeekableResponseInfo: HttpResponseInfo

    @StringForgery
    lateinit var fakeNetworkInstrumentationName: String

    @StringForgery
    lateinit var fakeUrl: String

    @StringForgery
    lateinit var fakeMethod: String

    private lateinit var fakeRequestInfo: StubHttpRequestInfo

    @Forgery
    private lateinit var fakeLibraryType: LibraryType

    @BeforeEach
    fun `set up`() {
        whenever(mockSdkCore.internalLogger) doReturn mockInternalLogger
        whenever(mockSdkCore.getFeature(Feature.RUM_FEATURE_NAME)) doReturn mockRumFeature

        datadogRegistryRegisterMethod.invoke(datadogRegistryField.get(null), null, mockSdkCore)
        GlobalRumMonitor.registerIfAbsent(mockRumMonitor, mockSdkCore)

        fakeRequestInfo = StubHttpRequestInfo(
            url = fakeUrl,
            method = fakeMethod,
            headers = emptyMap(),
            contentType = null,
            contentLength = null,
            tags = mutableMapOf()
        )

        testedInstrumentation = RumNetworkInstrumentation(
            sdkInstanceName = null,
            networkInstrumentationName = fakeNetworkInstrumentationName,
            rumResourceAttributesProvider = mockRumResourceAttributesProvider,
            libraryType = fakeLibraryType,
            resourceHeadersExtractor = null
        )
    }

    @AfterEach
    fun `tear down`() {
        GlobalRumMonitor.clear()
        datadogRegistryClearMethod.invoke(datadogRegistryField.get(null))
    }

    @Test
    fun `M call waitForResourceTiming W sendWaitForResourceTimingEvent()`() {
        // When
        testedInstrumentation.sendWaitForResourceTimingEvent(fakeRequestInfo)

        // Then
        argumentCaptor<ResourceId> {
            verify(mockRumMonitor).waitForResourceTiming(capture())
            assertThat(firstValue.key).isEqualTo("$fakeMethod•$fakeUrl")
            assertThat(firstValue.uuid).isNotNull()
        }
    }

    @Test
    fun `M generate new UUID W sendWaitForResourceTimingEvent()`() {
        // When
        testedInstrumentation.sendWaitForResourceTimingEvent(fakeRequestInfo)

        // Then
        argumentCaptor<ResourceId> {
            verify(mockRumMonitor).waitForResourceTiming(capture())
            assertThat(firstValue.uuid).isNotNull()
        }
    }

    @Test
    fun `M call addResourceTiming W sendTiming()`(
        @Forgery fakeResourceTiming: ResourceTiming
    ) {
        // When
        testedInstrumentation.sendTiming(fakeRequestInfo, fakeResourceTiming)

        // Then
        argumentCaptor<ResourceId> {
            verify(mockRumMonitor).addResourceTiming(capture(), eq(fakeResourceTiming))
            assertThat(firstValue.key).isEqualTo("$fakeMethod•$fakeUrl")
        }
    }

    @Test
    fun `M not generate new UUID W sendTiming()`(
        @Forgery fakeResourceTiming: ResourceTiming
    ) {
        // When
        testedInstrumentation.sendTiming(fakeRequestInfo, fakeResourceTiming)

        // Then
        argumentCaptor<ResourceId> {
            verify(mockRumMonitor).addResourceTiming(capture(), eq(fakeResourceTiming))
            assertThat(firstValue.uuid).isNull()
        }
    }

    @Test
    fun `M use existing UUID from request tag W sendTiming()`(
        @Forgery fakeResourceTiming: ResourceTiming,
        @Forgery fakeUuid: UUID
    ) {
        // Given
        fakeRequestInfo = fakeRequestInfo.copy(tags = mutableMapOf(UUID::class.java to fakeUuid))

        // When
        testedInstrumentation.sendTiming(fakeRequestInfo, fakeResourceTiming)

        // Then
        argumentCaptor<ResourceId> {
            verify(mockRumMonitor).addResourceTiming(capture(), eq(fakeResourceTiming))
            assertThat(firstValue.uuid).isEqualTo(fakeUuid.toString())
        }
    }

    @ParameterizedTest
    @MethodSource("httpMethodsToRumMethods")
    fun `M call startResource with correct method W startResource()`(
        httpMethod: String,
        expectedRumMethod: RumResourceMethod
    ) {
        // Given
        fakeRequestInfo = fakeRequestInfo.copy(method = httpMethod)

        // When
        testedInstrumentation.startResource(fakeRequestInfo)

        // Then
        argumentCaptor<ResourceId> {
            verify(mockRumMonitor).startResource(
                capture(),
                eq(expectedRumMethod),
                eq(fakeUrl),
                eq(emptyMap())
            )
            assertThat(firstValue.key).isEqualTo("$httpMethod•$fakeUrl")
            assertThat(firstValue.uuid).isNotNull()
        }
    }

    @Test
    fun `M log warning and use GET W startResource() {unknown HTTP method}`(
        @StringForgery fakeUnknownMethod: String
    ) {
        // Given
        fakeRequestInfo = fakeRequestInfo.copy(method = fakeUnknownMethod)

        // When
        testedInstrumentation.startResource(fakeRequestInfo)

        // Then
        verify(mockRumMonitor).startResource(
            any<ResourceId>(),
            eq(RumResourceMethod.GET),
            eq(fakeUrl),
            eq(emptyMap())
        )

        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            listOf(InternalLogger.Target.USER, InternalLogger.Target.TELEMETRY),
            RumNetworkInstrumentation.UNSUPPORTED_HTTP_METHOD.format(
                Locale.US,
                fakeUnknownMethod,
                fakeNetworkInstrumentationName
            )
        )
    }

    @Test
    fun `M call stopResource W stopResource()`(
        @IntForgery(min = 200, max = 600) fakeStatusCode: Int,
        @LongForgery(min = 0) fakeContentLength: Long,
        @StringForgery fakeMimeType: String
    ) {
        // Given
        whenever(mockResponseInfo.statusCode) doReturn fakeStatusCode
        whenever(mockResponseInfo.contentLength) doReturn fakeContentLength
        whenever(mockResponseInfo.contentType) doReturn fakeMimeType
        whenever(mockResponseInfo.headers) doReturn emptyMap()
        whenever(
            mockRumResourceAttributesProvider.onProvideAttributes(
                any<HttpRequestInfo>(),
                anyOrNull<HttpResponseInfo>(),
                anyOrNull()
            )
        ) doReturn emptyMap()

        // When
        testedInstrumentation.stopResource(fakeRequestInfo, mockResponseInfo)

        // Then
        argumentCaptor<ResourceId> {
            verify(mockRumMonitor).stopResource(
                capture(),
                eq(fakeStatusCode),
                eq(fakeContentLength),
                eq(RumResourceKind.fromMimeType(fakeMimeType)),
                any<Map<String, Any?>>()
            )
            assertThat(firstValue.key).isEqualTo("$fakeMethod•$fakeUrl")
        }
    }

    @Test
    fun `M merge attributes W stopResource()`(
        @IntForgery(min = 200, max = 600) fakeStatusCode: Int,
        @LongForgery(min = 0) fakeContentLength: Long,
        forge: Forge
    ) {
        // Given
        val fakePassedAttributes = forge.aMap { forge.aString() to forge.aString() }
        val fakeProviderAttributes = forge.aMap { forge.aString() to forge.aString() }

        whenever(mockResponseInfo.statusCode) doReturn fakeStatusCode
        whenever(mockResponseInfo.contentLength) doReturn fakeContentLength
        whenever(mockResponseInfo.contentType) doReturn null
        whenever(mockResponseInfo.headers) doReturn emptyMap()
        whenever(
            mockRumResourceAttributesProvider.onProvideAttributes(
                any<HttpRequestInfo>(),
                anyOrNull<HttpResponseInfo>(),
                anyOrNull()
            )
        ) doReturn fakeProviderAttributes

        // When
        testedInstrumentation.stopResource(fakeRequestInfo, mockResponseInfo, fakePassedAttributes)

        // Then
        argumentCaptor<Map<String, Any?>> {
            verify(mockRumMonitor).stopResource(
                any<ResourceId>(),
                anyOrNull(),
                anyOrNull(),
                any<RumResourceKind>(),
                capture()
            )
            assertThat(firstValue).containsAllEntriesOf(fakePassedAttributes)
            assertThat(firstValue).containsAllEntriesOf(fakeProviderAttributes)
        }
    }

    @Test
    fun `M let cache delivery attributes take precedence W stopResource() { conflicting attributes }`(
        @IntForgery(min = 200, max = 600) fakeStatusCode: Int,
        forge: Forge
    ) {
        // Given
        val fakeConflictingAttributes = {
            mapOf(
                RumAttributes.INTERNAL_RESOURCE_DELIVERY_TYPE to forge.anAlphabeticalString(),
                RumAttributes.INTERNAL_RESOURCE_TRANSFER_SIZE to forge.aPositiveLong()
            )
        }
        stubCachedResponseInfo(fakeStatusCode)
        stubProviderAttributes(fakeConflictingAttributes())

        // When
        testedInstrumentation.stopResource(fakeRequestInfo, mockCachedResponseInfo, fakeConflictingAttributes())

        // Then
        assertThat(captureStopResourceAttributes())
            .containsEntry(RumAttributes.INTERNAL_RESOURCE_DELIVERY_TYPE, "cache")
            .containsEntry(RumAttributes.INTERNAL_RESOURCE_TRANSFER_SIZE, 0L)
    }

    @Test
    fun `M let network load attributes take precedence W stopResource() { conflicting attributes }`(
        @IntForgery(min = 200, max = 600) fakeStatusCode: Int,
        @LongForgery(min = 1) fakeNetworkBytes: Long,
        forge: Forge
    ) {
        // Given
        val fakeConflictingAttributes = {
            mapOf(
                RumAttributes.INTERNAL_RESOURCE_DELIVERY_TYPE to forge.anAlphabeticalString(),
                RumAttributes.INTERNAL_RESOURCE_TRANSFER_SIZE to forge.aPositiveLong()
            )
        }
        stubCachedResponseInfo(fakeStatusCode, HttpCacheDelivery.NetworkLoad(fakeNetworkBytes))
        stubProviderAttributes(fakeConflictingAttributes())

        // When
        testedInstrumentation.stopResource(fakeRequestInfo, mockCachedResponseInfo, fakeConflictingAttributes())

        // Then
        assertThat(captureStopResourceAttributes())
            .containsEntry(RumAttributes.INTERNAL_RESOURCE_DELIVERY_TYPE, "other")
            .containsEntry(RumAttributes.INTERNAL_RESOURCE_TRANSFER_SIZE, fakeNetworkBytes)
    }

    @Test
    fun `M keep provider cache delivery attributes W stopResource() { delivery unknown }`(
        @IntForgery(min = 200, max = 600) fakeStatusCode: Int,
        forge: Forge
    ) {
        // Given
        val fakeProviderAttributes = mapOf(
            RumAttributes.INTERNAL_RESOURCE_DELIVERY_TYPE to forge.anAlphabeticalString(),
            RumAttributes.INTERNAL_RESOURCE_TRANSFER_SIZE to forge.aLong()
        )
        whenever(mockResponseInfo.statusCode) doReturn fakeStatusCode
        whenever(mockResponseInfo.headers) doReturn emptyMap()
        stubProviderAttributes(fakeProviderAttributes)

        // When
        testedInstrumentation.stopResource(fakeRequestInfo, mockResponseInfo)

        // Then
        assertThat(captureStopResourceAttributes()).containsAllEntriesOf(fakeProviderAttributes)
    }

    @Test
    fun `M return null body length for stream W stopResource() {streaming content type}`(
        @IntForgery(min = 200, max = 600) fakeStatusCode: Int
    ) {
        // Given
        whenever(mockResponseInfo.statusCode) doReturn fakeStatusCode
        whenever(mockResponseInfo.contentLength) doReturn 1000L
        whenever(mockResponseInfo.contentType) doReturn HttpSpec.ContentType.TEXT_EVENT_STREAM
        whenever(mockResponseInfo.headers) doReturn emptyMap()
        whenever(
            mockRumResourceAttributesProvider.onProvideAttributes(
                any<HttpRequestInfo>(),
                anyOrNull<HttpResponseInfo>(),
                anyOrNull()
            )
        ) doReturn emptyMap()

        // When
        testedInstrumentation.stopResource(fakeRequestInfo, mockResponseInfo)

        // Then
        verify(mockRumMonitor).stopResource(
            any<ResourceId>(),
            eq(fakeStatusCode),
            eq(null),
            any<RumResourceKind>(),
            any<Map<String, Any?>>()
        )
    }

    @Test
    fun `M return null body length W stopResource() {WebSocket}`(
        @IntForgery(min = 200, max = 600) fakeStatusCode: Int,
        @StringForgery fakeWebSocketAccept: String
    ) {
        // Given
        whenever(mockResponseInfo.statusCode) doReturn fakeStatusCode
        whenever(mockResponseInfo.contentLength) doReturn 1000L
        whenever(mockResponseInfo.contentType) doReturn null
        whenever(mockResponseInfo.headers) doReturn mapOf(
            HttpSpec.Header.WEBSOCKET_ACCEPT_HEADER to listOf(fakeWebSocketAccept)
        )
        whenever(
            mockRumResourceAttributesProvider.onProvideAttributes(
                any<HttpRequestInfo>(),
                anyOrNull<HttpResponseInfo>(),
                anyOrNull()
            )
        ) doReturn emptyMap()

        // When
        testedInstrumentation.stopResource(fakeRequestInfo, mockResponseInfo)

        // Then
        verify(mockRumMonitor).stopResource(
            any<ResourceId>(),
            eq(fakeStatusCode),
            eq(null),
            any<RumResourceKind>(),
            any<Map<String, Any?>>()
        )
    }

    @Test
    fun `M return RumResourceKind NATIVE W stopResource() {null content type}`(
        @IntForgery(min = 200, max = 600) fakeStatusCode: Int
    ) {
        // Given
        whenever(mockResponseInfo.statusCode) doReturn fakeStatusCode
        whenever(mockResponseInfo.contentLength) doReturn null
        whenever(mockResponseInfo.contentType) doReturn null
        whenever(mockResponseInfo.headers) doReturn emptyMap()
        whenever(
            mockRumResourceAttributesProvider.onProvideAttributes(
                any<HttpRequestInfo>(),
                anyOrNull<HttpResponseInfo>(),
                anyOrNull()
            )
        ) doReturn emptyMap()

        // When
        testedInstrumentation.stopResource(fakeRequestInfo, mockResponseInfo)

        // Then
        verify(mockRumMonitor).stopResource(
            any<ResourceId>(),
            anyOrNull(),
            anyOrNull(),
            eq(RumResourceKind.NATIVE),
            any<Map<String, Any?>>()
        )
    }

    @Test
    fun `M call stopResourceWithError W stopResourceWithError()`(
        @Forgery fakeThrowable: Throwable
    ) {
        // Given
        whenever(
            mockRumResourceAttributesProvider.onProvideAttributes(
                any<HttpRequestInfo>(),
                anyOrNull<HttpResponseInfo>(),
                anyOrNull()
            )
        ) doReturn emptyMap()

        // When
        testedInstrumentation.stopResourceWithError(fakeRequestInfo, fakeThrowable)

        // Then
        val expectedMessage = RumNetworkInstrumentation.ERROR_MSG_FORMAT.format(
            Locale.US,
            fakeNetworkInstrumentationName,
            fakeMethod,
            fakeUrl
        )

        argumentCaptor<ResourceId> {
            verify(mockRumMonitor).stopResourceWithError(
                capture(),
                eq(null),
                eq(expectedMessage),
                eq(RumErrorSource.NETWORK),
                eq(fakeThrowable),
                any<Map<String, Any?>>()
            )
            assertThat(firstValue.key).isEqualTo("$fakeMethod•$fakeUrl")
        }
    }

    @Test
    fun `M pass provider attributes W stopResourceWithError()`(
        @Forgery fakeThrowable: Throwable,
        forge: Forge
    ) {
        // Given
        val fakeProviderAttributes = forge.aMap { forge.aString() to forge.aString() }
        whenever(
            mockRumResourceAttributesProvider.onProvideAttributes(
                any<HttpRequestInfo>(),
                anyOrNull<HttpResponseInfo>(),
                anyOrNull()
            )
        ) doReturn fakeProviderAttributes

        // When
        testedInstrumentation.stopResourceWithError(fakeRequestInfo, fakeThrowable)

        // Then
        argumentCaptor<Map<String, Any?>> {
            verify(mockRumMonitor).stopResourceWithError(
                any<ResourceId>(),
                anyOrNull(),
                any<String>(),
                any<RumErrorSource>(),
                any<Throwable>(),
                capture()
            )
            assertThat(firstValue).containsAllEntriesOf(fakeProviderAttributes)
        }
    }

    @Test
    fun `M log warning W reportInstrumentationError()`(
        @StringForgery fakeErrorMessage: String
    ) {
        // When
        testedInstrumentation.reportInstrumentationError { fakeErrorMessage }

        // Then
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.MAINTAINER,
            "Unable to instrument RUM resource: $fakeErrorMessage"
        )
    }

    @Test
    fun `M include header attributes W stopResource() { trackResourceHeaders enabled }`(
        @IntForgery(min = 200, max = 600) fakeStatusCode: Int,
        @LongForgery(min = 0) fakeContentLength: Long,
        forge: Forge
    ) {
        // Given
        val fakeHeaderName = "x-request-id"
        val fakeHeaderValue = forge.anAsciiString()
        val fakeResHeaderName = "x-cache"
        val fakeResHeaderValue = forge.anAsciiString()

        val extractor = ResourceHeadersExtractor.Builder(includeDefaults = false)
            .captureHeaders(fakeHeaderName, fakeResHeaderName)
            .build()

        testedInstrumentation = RumNetworkInstrumentation(
            sdkInstanceName = null,
            networkInstrumentationName = fakeNetworkInstrumentationName,
            rumResourceAttributesProvider = mockRumResourceAttributesProvider,
            libraryType = fakeLibraryType,
            resourceHeadersExtractor = extractor
        )

        fakeRequestInfo = fakeRequestInfo.copy(
            headers = mapOf(fakeHeaderName to listOf(fakeHeaderValue))
        )
        whenever(mockResponseInfo.statusCode) doReturn fakeStatusCode
        whenever(mockResponseInfo.contentLength) doReturn fakeContentLength
        whenever(mockResponseInfo.contentType) doReturn null
        whenever(mockResponseInfo.headers) doReturn mapOf(
            fakeResHeaderName to listOf(fakeResHeaderValue)
        )
        whenever(
            mockRumResourceAttributesProvider.onProvideAttributes(
                any<HttpRequestInfo>(),
                anyOrNull<HttpResponseInfo>(),
                anyOrNull()
            )
        ) doReturn emptyMap()

        // When
        testedInstrumentation.stopResource(fakeRequestInfo, mockResponseInfo)

        // Then
        argumentCaptor<Map<String, Any?>> {
            verify(mockRumMonitor).stopResource(
                any<ResourceId>(),
                anyOrNull(),
                anyOrNull(),
                any<RumResourceKind>(),
                capture()
            )
            @Suppress("UNCHECKED_CAST")
            val extractedRequestHeaders = firstValue[RumAttributes.REQUEST_HEADERS] as? Map<String, String>
            assertThat(extractedRequestHeaders).isNotNull
            assertThat(extractedRequestHeaders).containsEntry(fakeHeaderName, fakeHeaderValue)

            @Suppress("UNCHECKED_CAST")
            val extractedResponseHeaders = firstValue[RumAttributes.RESPONSE_HEADERS] as? Map<String, String>
            assertThat(extractedResponseHeaders).isNotNull
            assertThat(extractedResponseHeaders).containsEntry(fakeResHeaderName, fakeResHeaderValue)
        }
    }

    @Test
    fun `M prefer on-wire request headers W stopResource() { responseInfo has request }`(
        @IntForgery(min = 200, max = 600) fakeStatusCode: Int,
        @LongForgery(min = 0) fakeContentLength: Long,
        forge: Forge
    ) {
        // Given
        val fakeHeaderName = "x-request-id"
        val fakeOriginalHeaderValue = forge.anAsciiString()
        val fakeOnWireHeaderValue = forge.anAsciiString()

        val extractor = ResourceHeadersExtractor.Builder(includeDefaults = false)
            .captureHeaders(fakeHeaderName)
            .build()

        testedInstrumentation = RumNetworkInstrumentation(
            sdkInstanceName = null,
            networkInstrumentationName = fakeNetworkInstrumentationName,
            rumResourceAttributesProvider = mockRumResourceAttributesProvider,
            libraryType = fakeLibraryType,
            resourceHeadersExtractor = extractor
        )

        fakeRequestInfo = fakeRequestInfo.copy(
            headers = mapOf(fakeHeaderName to listOf(fakeOriginalHeaderValue))
        )
        val onWireRequestInfo = fakeRequestInfo.copy(
            headers = mapOf(fakeHeaderName to listOf(fakeOnWireHeaderValue))
        )
        whenever(mockResponseInfo.request) doReturn onWireRequestInfo
        whenever(mockResponseInfo.statusCode) doReturn fakeStatusCode
        whenever(mockResponseInfo.contentLength) doReturn fakeContentLength
        whenever(mockResponseInfo.contentType) doReturn null
        whenever(mockResponseInfo.headers) doReturn emptyMap()
        whenever(
            mockRumResourceAttributesProvider.onProvideAttributes(
                any<HttpRequestInfo>(),
                anyOrNull<HttpResponseInfo>(),
                anyOrNull()
            )
        ) doReturn emptyMap()

        // When
        testedInstrumentation.stopResource(fakeRequestInfo, mockResponseInfo)

        // Then
        argumentCaptor<Map<String, Any?>> {
            verify(mockRumMonitor).stopResource(
                any<ResourceId>(),
                anyOrNull(),
                anyOrNull(),
                any<RumResourceKind>(),
                capture()
            )
            @Suppress("UNCHECKED_CAST")
            val extractedRequestHeaders = firstValue[RumAttributes.REQUEST_HEADERS] as? Map<String, String>
            assertThat(extractedRequestHeaders).isNotNull
            assertThat(extractedRequestHeaders).containsEntry(fakeHeaderName, fakeOnWireHeaderValue)
        }
    }

    @Test
    fun `M not include header attributes W stopResource() { no trackResourceHeaders }`(
        @IntForgery(min = 200, max = 600) fakeStatusCode: Int,
        @LongForgery(min = 0) fakeContentLength: Long
    ) {
        // Given
        whenever(mockResponseInfo.statusCode) doReturn fakeStatusCode
        whenever(mockResponseInfo.contentLength) doReturn fakeContentLength
        whenever(mockResponseInfo.contentType) doReturn null
        whenever(mockResponseInfo.headers) doReturn emptyMap()
        whenever(
            mockRumResourceAttributesProvider.onProvideAttributes(
                any<HttpRequestInfo>(),
                anyOrNull<HttpResponseInfo>(),
                anyOrNull()
            )
        ) doReturn emptyMap()

        // When
        testedInstrumentation.stopResource(fakeRequestInfo, mockResponseInfo)

        // Then
        argumentCaptor<Map<String, Any?>> {
            verify(mockRumMonitor).stopResource(
                any<ResourceId>(),
                anyOrNull(),
                anyOrNull(),
                any<RumResourceKind>(),
                capture()
            )
            assertThat(firstValue).doesNotContainKey(RumAttributes.REQUEST_HEADERS)
            assertThat(firstValue).doesNotContainKey(RumAttributes.RESPONSE_HEADERS)
        }
    }

    @Test
    fun `M call reportNetworkingLibraryType W sdkCoreReference resolved`() {
        // When
        testedInstrumentation.sdkCore

        // Then
        verify(mockRumMonitor).reportNetworkingLibraryType(fakeLibraryType)
    }

    @Test
    fun `M call notifyResourceHeadersTrackingConfigured W sdkCoreReference resolved { extractor uses defaults }`() {
        // Given
        val extractor = ResourceHeadersExtractor.Builder().build()
        testedInstrumentation = RumNetworkInstrumentation(
            sdkInstanceName = null,
            networkInstrumentationName = fakeNetworkInstrumentationName,
            rumResourceAttributesProvider = mockRumResourceAttributesProvider,
            libraryType = fakeLibraryType,
            resourceHeadersExtractor = extractor
        )

        // When
        testedInstrumentation.sdkCore

        // Then
        verify(mockRumMonitor).notifyResourceHeadersTrackingConfigured(
            InternalTelemetryEvent.ResourceHeadersTrackingConfigured.Mode.DEFAULT_HEADERS
        )
    }

    @Test
    fun `M call notifyResourceHeadersTracking W sdkCoreReference resolved { extractor uses custom }`() {
        // Given
        val extractor = ResourceHeadersExtractor.Builder(includeDefaults = false)
            .captureHeaders("x-request-id")
            .build()
        testedInstrumentation = RumNetworkInstrumentation(
            sdkInstanceName = null,
            networkInstrumentationName = fakeNetworkInstrumentationName,
            rumResourceAttributesProvider = mockRumResourceAttributesProvider,
            libraryType = fakeLibraryType,
            resourceHeadersExtractor = extractor
        )

        // When
        testedInstrumentation.sdkCore

        // Then
        verify(mockRumMonitor).notifyResourceHeadersTrackingConfigured(
            InternalTelemetryEvent.ResourceHeadersTrackingConfigured.Mode.CUSTOM
        )
    }

    @Test
    fun `M not call notifyResourceHeadersTracking W sdkCoreReference resolved { no extractor }`() {
        // Given - default testedInstrumentation has resourceHeadersExtractor = null

        // When
        testedInstrumentation.sdkCore

        // Then
        verify(mockRumMonitor, never()).notifyResourceHeadersTrackingConfigured(any())
    }

    @Test
    fun `M generate UUID W buildResourceId() {generateUuid = true}`() {
        // When
        val resourceId = RumNetworkInstrumentation.buildResourceId(fakeRequestInfo, generateUuid = true)

        // Then
        assertThat(resourceId.key).isEqualTo("$fakeMethod•$fakeUrl")
        assertThat(resourceId.uuid).isNotNull()
    }

    @Test
    fun `M not generate UUID W buildResourceId() {generateUuid = false}`() {
        // When
        val resourceId = RumNetworkInstrumentation.buildResourceId(fakeRequestInfo, generateUuid = false)

        // Then
        assertThat(resourceId.key).isEqualTo("$fakeMethod•$fakeUrl")
        assertThat(resourceId.uuid).isNull()
    }

    @Test
    fun `M use existing UUID from request tag W buildResourceId()`(
        @Forgery fakeUuid: UUID
    ) {
        // Given
        fakeRequestInfo = fakeRequestInfo.copy(tags = mutableMapOf(UUID::class.java to fakeUuid))

        // When
        val resourceId = RumNetworkInstrumentation.buildResourceId(fakeRequestInfo, generateUuid = false)

        // Then
        assertThat(resourceId.uuid).isEqualTo(fakeUuid.toString())
    }

    @Test
    fun `M include content length and type in key W buildResourceId() {non-empty body}`(
        @LongForgery(min = 1) fakeContentLength: Long,
        @StringForgery fakeContentType: String
    ) {
        // Given
        fakeRequestInfo = fakeRequestInfo.copy(contentLength = fakeContentLength, contentType = fakeContentType)

        // When
        val resourceId = RumNetworkInstrumentation.buildResourceId(fakeRequestInfo, generateUuid = false)

        // Then
        assertThat(resourceId.key).isEqualTo("$fakeMethod•$fakeUrl•$fakeContentLength•$fakeContentType")
    }

    @Test
    fun `M include content type in key W buildResourceId() {with content type only}`(
        @StringForgery fakeContentType: String
    ) {
        // Given
        fakeRequestInfo = fakeRequestInfo.copy(contentLength = 0L, contentType = fakeContentType)

        // When
        val resourceId = RumNetworkInstrumentation.buildResourceId(fakeRequestInfo, generateUuid = false)

        // Then
        assertThat(resourceId.key).isEqualTo("$fakeMethod•$fakeUrl•0•$fakeContentType")
    }

    @Test
    fun `M log info W startResource() {RUM disabled}`() {
        // Given
        whenever(mockSdkCore.getFeature(Feature.RUM_FEATURE_NAME)) doReturn null

        val testedInstrumentationNoRum = RumNetworkInstrumentation(
            sdkInstanceName = null,
            networkInstrumentationName = fakeNetworkInstrumentationName,
            rumResourceAttributesProvider = mockRumResourceAttributesProvider,
            libraryType = fakeLibraryType,
            resourceHeadersExtractor = null
        )

        // When
        testedInstrumentationNoRum.startResource(fakeRequestInfo)

        // Then
        mockInternalLogger.verifyLog(
            InternalLogger.Level.INFO,
            InternalLogger.Target.USER,
            RumNetworkInstrumentation.WARN_RUM_DISABLED.format(
                Locale.US,
                fakeNetworkInstrumentationName,
                "Default SDK instance"
            )
        )
    }

    // region GraphQL

    @Test
    fun `M remove GraphQL headers W saveApolloData() {RUM enabled or not, SDK initialized or not}`(
        forge: Forge,
        @StringForgery fakeOperationName: String
    ) {
        // Given
        if (forge.aBool()) {
            whenever(mockSdkCore.getFeature(Feature.RUM_FEATURE_NAME)) doReturn null
        }
        if (forge.aBool()) {
            datadogRegistryClearMethod.invoke(datadogRegistryField.get(null))
        }

        // When
        val result = testedInstrumentation.saveApolloData(aGraphQLRequestInfo(fakeOperationName))

        // Then
        assertThat(result.headers).isEmpty()
        assertThat(result.tag(GraphQLOperationTracker.GraphQLAttributes::class.java)?.attributes)
            .isEqualTo(mapOf(RumAttributes.GRAPHQL_OPERATION_NAME to fakeOperationName))
    }

    @Test
    fun `M return the same request W saveApolloData() {no GraphQL headers}`() {
        // When
        val result = testedInstrumentation.saveApolloData(fakeRequestInfo)

        // Then
        assertThat(result).isSameAs(fakeRequestInfo)
    }

    @Test
    fun `M add GraphQL attributes and errors W stopResource() {GraphQL request}`(
        @StringForgery fakeOperationName: String,
        @StringForgery(regex = "[a-z]{4,16}") fakeErrorMessage: String,
        @StringForgery fakeTraceId: String
    ) {
        // Given
        stubProviderAttributes(emptyMap())
        val requestInfo = testedInstrumentation.saveApolloData(aGraphQLRequestInfo(fakeOperationName))
        stubPeekableResponseInfo("""{"errors":[{"message":"$fakeErrorMessage"}]}""")

        // When
        testedInstrumentation.stopResource(
            requestInfo,
            mockPeekableResponseInfo,
            mapOf(RumAttributes.TRACE_ID to fakeTraceId)
        )

        // Then
        assertThat(captureStopResourceAttributes()).isEqualTo(
            mapOf(
                RumAttributes.TRACE_ID to fakeTraceId,
                RumAttributes.GRAPHQL_OPERATION_NAME to fakeOperationName,
                RumAttributes.GRAPHQL_ERRORS to """[{"message":"$fakeErrorMessage"}]"""
            )
        )
    }

    @Test
    fun `M let provider attributes take precedence W stopResource() {GraphQL request}`(
        @StringForgery fakeOperationName: String,
        @StringForgery fakeProvidedName: String,
        @StringForgery fakeProvidedErrors: String
    ) {
        // Given
        val providedAttributes = mapOf(
            RumAttributes.GRAPHQL_OPERATION_NAME to fakeProvidedName,
            RumAttributes.GRAPHQL_ERRORS to fakeProvidedErrors
        )
        stubProviderAttributes(providedAttributes)
        val requestInfo = testedInstrumentation.saveApolloData(aGraphQLRequestInfo(fakeOperationName))
        stubPeekableResponseInfo("""{"errors":[{"message":"err"}]}""")

        // When
        testedInstrumentation.stopResource(requestInfo, mockPeekableResponseInfo)

        // Then
        assertThat(captureStopResourceAttributes()).isEqualTo(providedAttributes)
    }

    @Test
    fun `M not add GraphQL attributes W stopResourceWithError() {GraphQL request}`(
        @StringForgery fakeOperationName: String,
        @Forgery fakeThrowable: Throwable
    ) {
        // Given
        stubProviderAttributes(emptyMap())
        val requestInfo = testedInstrumentation.saveApolloData(aGraphQLRequestInfo(fakeOperationName))

        // When
        testedInstrumentation.stopResourceWithError(requestInfo, fakeThrowable)

        // Then
        argumentCaptor<Map<String, Any?>> {
            verify(mockRumMonitor).stopResourceWithError(
                any<ResourceId>(),
                anyOrNull(),
                any<String>(),
                any<RumErrorSource>(),
                eq(fakeThrowable),
                capture()
            )
            assertThat(firstValue).isEmpty()
        }
    }

    @Test
    fun `M return true W isResponseBodyNeeded() {GraphQL request, JSON response}`(
        @StringForgery fakeOperationName: String
    ) {
        // Given
        val requestInfo = testedInstrumentation.saveApolloData(aGraphQLRequestInfo(fakeOperationName))

        // When
        val result = testedInstrumentation.isResponseBodyNeeded(requestInfo, HttpSpec.ContentType.APPLICATION_JSON)

        // Then
        assertThat(result).isTrue()
    }

    @Test
    fun `M return false W isResponseBodyNeeded() {regular request, or not a JSON response}`(
        @StringForgery fakeOperationName: String,
        forge: Forge
    ) {
        // Given
        val graphQLRequestInfo = testedInstrumentation.saveApolloData(aGraphQLRequestInfo(fakeOperationName))
        val (requestInfo, contentType) = forge.anElementFrom(
            fakeRequestInfo to HttpSpec.ContentType.APPLICATION_JSON,
            graphQLRequestInfo to HttpSpec.ContentType.TEXT_EVENT_STREAM,
            graphQLRequestInfo to null
        )

        // When
        val result = testedInstrumentation.isResponseBodyNeeded(requestInfo, contentType)

        // Then
        assertThat(result).isFalse()
    }

    @Test
    fun `M return false W isResponseBodyNeeded() {RUM disabled}`(@StringForgery fakeOperationName: String) {
        // Given
        whenever(mockSdkCore.getFeature(Feature.RUM_FEATURE_NAME)) doReturn null
        val requestInfo = testedInstrumentation.saveApolloData(aGraphQLRequestInfo(fakeOperationName))

        // When
        val result = testedInstrumentation.isResponseBodyNeeded(requestInfo, HttpSpec.ContentType.APPLICATION_JSON)

        // Then
        assertThat(result).isFalse()
    }

    // endregion

    private fun aGraphQLRequestInfo(operationName: String) = fakeRequestInfo.copy(
        headers = mapOf(GraphQLHeaders.DD_GRAPHQL_NAME_HEADER.headerValue to listOf(operationName.toBase64()))
    )

    private fun stubPeekableResponseInfo(body: String) {
        whenever(mockPeekableResponseInfo.contentType) doReturn HttpSpec.ContentType.APPLICATION_JSON
        whenever(mockPeekableResponseInfo.headers) doReturn emptyMap()
        whenever((mockPeekableResponseInfo as PeekableBodyInfo).peekBody(any())) doReturn
            HttpBodySnapshot(body.toByteArray())
    }

    private fun stubProviderAttributes(attributes: Map<String, Any?>) {
        whenever(
            mockRumResourceAttributesProvider.onProvideAttributes(
                any<HttpRequestInfo>(),
                anyOrNull<HttpResponseInfo>(),
                anyOrNull()
            )
        ) doReturn attributes
    }

    private fun captureStopResourceAttributes(): Map<String, Any?> {
        return argumentCaptor<Map<String, Any?>> {
            verify(mockRumMonitor).stopResource(
                any<ResourceId>(),
                anyOrNull(),
                anyOrNull(),
                any<RumResourceKind>(),
                capture()
            )
        }.firstValue
    }

    private fun stubCachedResponseInfo(
        statusCode: Int,
        delivery: HttpCacheDelivery = HttpCacheDelivery.LocalHit
    ) {
        whenever(mockCachedResponseInfo.statusCode) doReturn statusCode
        whenever(mockCachedResponseInfo.headers) doReturn emptyMap()
        whenever((mockCachedResponseInfo as HttpCacheInfo).cacheDelivery) doReturn delivery
    }

    companion object {
        private val datadogRegistryField = Datadog::class.java.getDeclaredField("registry").apply {
            isAccessible = true
        }
        private val datadogRegistryRegisterMethod = datadogRegistryField.type.getMethod(
            "register",
            String::class.java,
            SdkCore::class.java
        )
        private val datadogRegistryClearMethod = datadogRegistryField.type.getMethod("clear")

        @JvmStatic
        fun httpMethodsToRumMethods() = listOf(
            Arguments.of(HttpSpec.Method.GET, RumResourceMethod.GET),
            Arguments.of(HttpSpec.Method.POST, RumResourceMethod.POST),
            Arguments.of(HttpSpec.Method.PUT, RumResourceMethod.PUT),
            Arguments.of(HttpSpec.Method.DELETE, RumResourceMethod.DELETE),
            Arguments.of(HttpSpec.Method.PATCH, RumResourceMethod.PATCH),
            Arguments.of(HttpSpec.Method.HEAD, RumResourceMethod.HEAD),
            Arguments.of(HttpSpec.Method.OPTIONS, RumResourceMethod.OPTIONS),
            Arguments.of(HttpSpec.Method.TRACE, RumResourceMethod.TRACE),
            Arguments.of(HttpSpec.Method.CONNECT, RumResourceMethod.CONNECT)
        )
    }

    private data class StubHttpRequestInfo(
        override val url: String,
        override val method: String,
        override val headers: Map<String, List<String>>,
        override val contentType: String?,
        val contentLength: Long?,
        val tags: MutableMap<Any, Any?>
    ) : HttpRequestInfo, ExtendedRequestInfo, MutableHttpRequestInfo {
        @Suppress("UNCHECKED_CAST")
        override fun <T> tag(type: Class<out T>): T? = tags[type] as? T

        override fun contentLength(): Long? = contentLength

        override fun newBuilder(): HttpRequestInfoBuilder = StubHttpRequestInfoBuilder(this.copy())
    }

    private data class StubHttpRequestInfoBuilder(
        private var request: StubHttpRequestInfo
    ) : HttpRequestInfoBuilder {
        override fun setUrl(url: String) = apply { request = request.copy(url = url) }

        override fun addHeader(key: String, vararg values: String) = apply {
            request = request.copy(
                headers = request.headers.toMutableMap().also { it[key] = values.asList() }
            )
        }

        override fun removeHeader(key: String) = apply {
            request = request.copy(headers = request.headers.toMutableMap().also { it.remove(key) })
        }

        override fun <T> addTag(type: Class<in T>, tag: T?) = apply {
            request = request.copy(tags = request.tags.toMutableMap().also { it[type] = tag })
        }

        override fun setMethod(
            method: String,
            body: HttpRequestBody?
        ): HttpRequestInfoBuilder = apply {
            request = request.copy(method = method)
        }

        override fun build(): HttpRequestInfo = request.copy()
    }

    internal interface FakeNetworkRumMonitor : RumMonitor, AdvancedNetworkRumMonitor
}
