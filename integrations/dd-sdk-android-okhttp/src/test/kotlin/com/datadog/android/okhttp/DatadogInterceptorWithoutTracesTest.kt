/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.okhttp

import com.datadog.android.api.InternalLogger
import com.datadog.android.api.feature.Feature
import com.datadog.android.core.internal.net.DefaultFirstPartyHostHeaderTypeResolver
import com.datadog.android.core.sampling.Sampler
import com.datadog.android.internal.time.TimeProvider
import com.datadog.android.okhttp.trace.TracedRequestListener
import com.datadog.android.okhttp.trace.TracingInterceptor
import com.datadog.android.okhttp.trace.TracingInterceptorTest
import com.datadog.android.okhttp.trace.aDatadogTraceId
import com.datadog.android.okhttp.trace.newAgentPropagationMock
import com.datadog.android.okhttp.trace.newSpanBuilderMock
import com.datadog.android.okhttp.trace.newSpanContextMock
import com.datadog.android.okhttp.trace.newSpanMock
import com.datadog.android.okhttp.trace.newTracerMock
import com.datadog.android.okhttp.utils.ScriptedSource
import com.datadog.android.okhttp.utils.config.DatadogSingletonTestConfiguration
import com.datadog.android.okhttp.utils.config.GlobalRumMonitorTestConfiguration
import com.datadog.android.rum.RumErrorSource
import com.datadog.android.rum.RumResourceAttributesProvider
import com.datadog.android.rum.RumResourceKind
import com.datadog.android.rum.RumResourceMethod
import com.datadog.android.rum.resource.ResourceId
import com.datadog.android.tests.elmyr.anOkHttpResponse
import com.datadog.android.trace.TraceContextInjection
import com.datadog.android.trace.api.propagation.DatadogPropagation
import com.datadog.android.trace.api.span.DatadogSpan
import com.datadog.android.trace.api.span.DatadogSpanBuilder
import com.datadog.android.trace.api.span.DatadogSpanContext
import com.datadog.android.trace.api.trace.DatadogTraceId
import com.datadog.android.trace.api.tracer.DatadogTracer
import com.datadog.android.utils.verifyLog
import com.datadog.tools.unit.annotations.TestConfigurationsProvider
import com.datadog.tools.unit.extensions.TestConfigurationExtension
import com.datadog.tools.unit.extensions.config.TestConfiguration
import com.datadog.tools.unit.forge.BaseConfigurator
import com.datadog.tools.unit.forge.exhaustiveAttributes
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.BoolForgery
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.annotation.IntForgery
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.annotation.StringForgeryType
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.buffer
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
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
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class),
    ExtendWith(TestConfigurationExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(value = BaseConfigurator::class)
internal class DatadogInterceptorWithoutTracesTest {

    lateinit var testedInterceptor: TracingInterceptor

    // region Mocks

    private lateinit var mockLocalTracer: DatadogTracer

    private lateinit var mockSpanBuilder: DatadogSpanBuilder

    private lateinit var mockSpanContext: DatadogSpanContext

    private lateinit var mockPropagation: DatadogPropagation

    private lateinit var fakeSpan: DatadogSpan

    @Mock
    lateinit var mockChain: Interceptor.Chain

    @Mock
    lateinit var mockRequestListener: TracedRequestListener

    @Mock
    lateinit var mockRumAttributesProvider: RumResourceAttributesProvider

    @Mock
    lateinit var mockResolver: DefaultFirstPartyHostHeaderTypeResolver

    @Mock
    lateinit var mockTraceSampler: Sampler<DatadogSpan>

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    // endregion

    // region Fakes

    lateinit var fakeMethod: RumResourceMethod
    var fakeBody: String? = null
    var fakeMediaType: MediaType? = null

    @StringForgery(type = StringForgeryType.ASCII)
    lateinit var fakeResponseBody: String

    lateinit var fakeUrl: String

    lateinit var fakeRequest: Request
    lateinit var fakeResponse: Response

    lateinit var fakeResourceAttributes: Map<String, Any?>

    @LongForgery
    var fakeSpanId: Long = 0L

    @StringForgery(regex = "[a-f][0-9]{31}")
    lateinit var fakeTraceIdString: String

    lateinit var fakeTraceId: DatadogTraceId

    @BoolForgery
    var fakeRedacted404Resources: Boolean = true

    lateinit var forge: Forge

    private var fakeNowNs = 0L

    // endregion

    @BeforeEach
    fun `set up`(forge: Forge) {
        this.forge = forge
        fakeTraceId = forge.aDatadogTraceId(fakeTraceIdString)
        mockSpanContext = forge.newSpanContextMock(fakeTraceId, fakeSpanId)
        fakeSpan = forge.newSpanMock(mockSpanContext)
        mockSpanBuilder = forge.newSpanBuilderMock(fakeSpan, mockSpanContext)
        mockPropagation = newAgentPropagationMock()
        mockLocalTracer = forge.newTracerMock(mockSpanBuilder, mockPropagation)

        whenever(fakeSpan.samplingPriority) doReturn null
        whenever(mockTraceSampler.sample(any())) doReturn true
        whenever(rumMonitor.mockSdkCore.firstPartyHostResolver) doReturn mockResolver

        val mediaType = forge.anElementFrom("application", "image", "text", "model") +
            "/" + forge.anAlphabeticalString()
        fakeMediaType = mediaType.toMediaTypeOrNull()
        fakeRequest = forgeRequest()
        testedInterceptor = DatadogInterceptor(
            sdkInstanceName = null,
            tracedHosts = emptyMap(),
            tracedRequestListener = mockRequestListener,
            rumResourceAttributesProvider = mockRumAttributesProvider,
            traceSampler = mockTraceSampler,
            redacted404ResourceName = fakeRedacted404Resources,
            traceContextInjection = TraceContextInjection.ALL,
            localTracerFactory = { _, _ -> mockLocalTracer },
            globalTracerProvider = { null }
        )
        whenever(rumMonitor.mockSdkCore.getFeature(Feature.TRACING_FEATURE_NAME)) doReturn mock()
        whenever(rumMonitor.mockSdkCore.getFeature(Feature.RUM_FEATURE_NAME)) doReturn mock()
        whenever(rumMonitor.mockSdkCore.internalLogger) doReturn mockInternalLogger

        fakeResourceAttributes = forge.exhaustiveAttributes()

        @Suppress("DEPRECATION")
        whenever(
            mockRumAttributesProvider.onProvideAttributes(
                any<Request>(),
                anyOrNull<Response>(),
                anyOrNull<Throwable>()
            )
        ) doReturn fakeResourceAttributes
    }

    @Test
    fun `M start and stop RUM Resource W intercept() for successful request`(
        @IntForgery(min = 200, max = 300) statusCode: Int
    ) {
        // Given
        stubChain(mockChain, statusCode)
        val expectedStartAttrs = emptyMap<String, Any?>()
        val expectedStopAttrs = fakeResourceAttributes
        val mimeType = fakeMediaType?.type
        val kind = when {
            mimeType != null -> RumResourceKind.fromMimeType(mimeType)
            else -> RumResourceKind.NATIVE
        }

        // When
        testedInterceptor.intercept(mockChain)

        // Then
        inOrder(rumMonitor.mockInstance) {
            argumentCaptor<ResourceId> {
                verify(rumMonitor.mockInstance).startResource(
                    capture(),
                    eq(fakeMethod),
                    eq(fakeUrl),
                    eq(expectedStartAttrs)
                )
                verify(rumMonitor.mockInstance).stopResource(
                    capture(),
                    eq(statusCode),
                    eq(fakeResponseBody.toByteArray().size.toLong()),
                    eq(kind),
                    eq(expectedStopAttrs)
                )
                assertThat(firstValue).isEqualTo(secondValue)
            }
        }
    }

    @Test
    fun `M start and stop RUM Resource W intercept() for successful request { unknown method }`(
        @IntForgery(min = 200, max = 300) statusCode: Int,
        @StringForgery fakeMethod: String
    ) {
        // Given
        fakeRequest = forgeRequest {
            it.method(fakeMethod, null)
        }
        stubChain(mockChain, statusCode)
        val expectedStartAttrs = emptyMap<String, Any?>()
        val expectedStopAttrs = fakeResourceAttributes
        val mimeType = fakeMediaType?.type
        val kind = when {
            mimeType != null -> RumResourceKind.fromMimeType(mimeType)
            else -> RumResourceKind.NATIVE
        }

        // When
        testedInterceptor.intercept(mockChain)

        // Then
        inOrder(rumMonitor.mockInstance) {
            argumentCaptor<ResourceId> {
                verify(rumMonitor.mockInstance).startResource(
                    capture(),
                    eq(RumResourceMethod.GET),
                    eq(fakeUrl),
                    eq(expectedStartAttrs)
                )
                verify(rumMonitor.mockInstance).stopResource(
                    capture(),
                    eq(statusCode),
                    eq(fakeResponseBody.toByteArray().size.toLong()),
                    eq(kind),
                    eq(expectedStopAttrs)
                )
                assertThat(firstValue).isEqualTo(secondValue)
            }
        }

        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            targets = listOf(InternalLogger.Target.USER, InternalLogger.Target.TELEMETRY),
            DatadogInterceptor.UNSUPPORTED_HTTP_METHOD.format(Locale.US, fakeMethod)
        )
    }

    @Test
    fun `M start and stop RUM Resource W intercept() for failing request`(
        @IntForgery(min = 400, max = 500) statusCode: Int
    ) {
        // Given
        stubChain(mockChain, statusCode)
        val expectedStartAttrs = emptyMap<String, Any?>()
        val expectedStopAttrs = fakeResourceAttributes
        val mimeType = fakeMediaType?.type
        val kind = when {
            mimeType != null -> RumResourceKind.fromMimeType(mimeType)
            else -> RumResourceKind.NATIVE
        }

        // When
        testedInterceptor.intercept(mockChain)

        // Then
        inOrder(rumMonitor.mockInstance) {
            argumentCaptor<ResourceId> {
                verify(rumMonitor.mockInstance).startResource(
                    capture(),
                    eq(fakeMethod),
                    eq(fakeUrl),
                    eq(expectedStartAttrs)
                )
                verify(rumMonitor.mockInstance).stopResource(
                    capture(),
                    eq(statusCode),
                    eq(fakeResponseBody.toByteArray().size.toLong()),
                    eq(kind),
                    eq(expectedStopAttrs)
                )
                assertThat(firstValue).isEqualTo(secondValue)
            }
        }
    }

    @Test
    fun `M starts and stop RUM Resource W intercept() for throwing request`(
        @Forgery throwable: Throwable
    ) {
        // Given
        val expectedStartAttrs = emptyMap<String, Any?>()
        val expectedStopAttrs = fakeResourceAttributes
        whenever(mockChain.request()) doReturn fakeRequest
        whenever(mockChain.proceed(any())) doThrow throwable

        // When
        assertThrows<Throwable>(throwable.message.orEmpty()) {
            testedInterceptor.intercept(mockChain)
        }

        // Then
        inOrder(rumMonitor.mockInstance) {
            argumentCaptor<ResourceId> {
                verify(rumMonitor.mockInstance).startResource(
                    capture(),
                    eq(fakeMethod),
                    eq(fakeUrl),
                    eq(expectedStartAttrs)
                )
                verify(rumMonitor.mockInstance).stopResourceWithError(
                    capture(),
                    eq(null),
                    eq("OkHttp request error $fakeMethod ${fakeUrl.lowercase(Locale.US)}"),
                    eq(RumErrorSource.NETWORK),
                    eq(throwable),
                    eq(expectedStopAttrs)
                )
                assertThat(firstValue).isEqualTo(secondValue)
            }
        }
    }

    @Test
    fun `M create and drop a Span with info W intercept() for successful request`(
        @IntForgery(min = 200, max = 300) statusCode: Int
    ) {
        whenever(mockResolver.isFirstPartyUrl(fakeUrl.toHttpUrl())).thenReturn(true)
        stubChain(mockChain, statusCode)

        val response = testedInterceptor.intercept(mockChain)

        verify(mockSpanBuilder).withOrigin(DatadogInterceptor.ORIGIN_RUM)
        verify(fakeSpan).drop()
        assertThat(response).isSameAs(fakeResponse)
    }

    @Test
    fun `M create and drop a span with info W intercept() for failing request {4xx}`(
        @IntForgery(min = 400, max = 500) statusCode: Int
    ) {
        whenever(mockResolver.isFirstPartyUrl(fakeUrl.toHttpUrl())).thenReturn(true)
        stubChain(mockChain, statusCode)

        val response = testedInterceptor.intercept(mockChain)

        verify(mockSpanBuilder).withOrigin(DatadogInterceptor.ORIGIN_RUM)
        verify(fakeSpan).resourceName = fakeUrl.lowercase(Locale.US)
        verify(fakeSpan).isError = true
        verify(fakeSpan).drop()
        assertThat(response).isSameAs(fakeResponse)
    }

    // region LLM requests

    @Test
    fun `M add LLM attributes once the app read the stream W intercept() {streamed LLM response}`() {
        // Given
        val stream = listOf(
            """data: {"model":"gpt-4o-mini-2024-07-18","choices":[{"delta":{"content":"Hi"},""" +
                """"finish_reason":null}],"usage":null}""" + "\n\n",
            """data: {"model":"gpt-4o-mini-2024-07-18","choices":[{"delta":{},"finish_reason":"stop"}],""" +
                """"usage":null}""" + "\n\n",
            """data: {"model":"gpt-4o-mini-2024-07-18","choices":[],""" +
                """"usage":{"prompt_tokens":12,"completion_tokens":3,"total_tokens":15}}""" + "\n\n",
            "data: [DONE]\n\n"
        )
        val chunkTimesMs = listOf(500L, 600L, 1_600L, 1_700L)
        val llmRequest = Request.Builder()
            .url("https://api.openai.com/v1/chat/completions")
            .post("""{"model":"gpt-4o-mini","stream":true}""".toRequestBody("application/json".toMediaType()))
            .header("Authorization", "Bearer test-key")
            .build()
        stubLlmChain(
            llmRequest,
            statusCode = 200,
            contentType = "text/event-stream",
            body = ScriptedSource(stream) { index -> fakeNowNs = TimeUnit.MILLISECONDS.toNanos(chunkTimesMs[index]) },
            headers = mapOf("openai-processing-ms" to "420")
        )

        // When
        val response = testedInterceptor.intercept(mockChain)
        verify(rumMonitor.mockInstance, never())
            .stopResource(any<ResourceId>(), anyOrNull(), anyOrNull(), any(), any<Map<String, Any?>>())
        val appBody = checkNotNull(response.body).source().readUtf8()

        // Then
        assertThat(appBody).isEqualTo(stream.joinToString(""))
        val attributes = captureStopResourceAttributes(statusCode = 200)
        assertThat(attributes).containsAllEntriesOf(fakeResourceAttributes)
        assertThat(attributes).containsAllEntriesOf(
            mapOf(
                "llm.model_provider" to "openai",
                "llm.requested_model" to "gpt-4o-mini",
                "llm.model_name" to "gpt-4o-mini-2024-07-18",
                "llm.finish_reason" to "stop",
                "llm.client_side_key" to true,
                "llm.input_tokens" to 12L,
                "llm.output_tokens" to 3L,
                "llm.total_tokens" to 15L
            )
        )
        assertThat(attributes["llm.time_to_first_token"] as? Double).isCloseTo(0.5, within(0.001))
        assertThat(attributes["llm.provider_processing_time"] as? Double).isCloseTo(0.42, within(0.001))
        assertThat(attributes["llm.longest_network_gap"] as? Double).isCloseTo(1.0, within(0.001))
        assertThat(attributes["llm.time_per_output_token"] as? Double).isCloseTo(0.4, within(0.001))
        assertThat(attributes["llm.estimated_cost"] as? Double).isCloseTo(0.0000036, within(1e-12))
    }

    @Test
    fun `M add LLM attributes without stream timings W intercept() {streamed LLM error response}`() {
        // Given
        val errorBody = """{"error":{"code":503,"message":"This model is currently experiencing high demand.",""" +
            """"status":"UNAVAILABLE"}}"""
        val llmRequest = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models/m:streamGenerateContent?alt=sse")
            .build()
        stubLlmChain(
            llmRequest,
            statusCode = 503,
            contentType = "text/event-stream",
            body = ScriptedSource(listOf(errorBody)) { fakeNowNs = TimeUnit.MILLISECONDS.toNanos(900) }
        )

        // When
        checkNotNull(testedInterceptor.intercept(mockChain).body).source().readUtf8()

        // Then
        val attributes = captureStopResourceAttributes(statusCode = 503)
        assertThat(attributes["llm.model_provider"]).isEqualTo("google")
        assertThat(attributes["llm.requested_model"]).isEqualTo("m")
        assertThat(attributes["llm.client_side_key"]).isEqualTo(false)
        assertThat(attributes).doesNotContainKeys(
            "llm.model_name",
            "llm.estimated_cost",
            "llm.time_to_first_token",
            "llm.longest_network_gap",
            "llm.time_per_output_token"
        )
    }

    @Test
    fun `M add LLM request attributes W intercept() {throwing LLM request}`() {
        // Given
        val fakeError = IOException("connection reset")
        val llmRequest = Request.Builder()
            .url("https://api.anthropic.com/v1/messages")
            .post("""{"model":"claude-opus-5-5"}""".toRequestBody("application/json".toMediaType()))
            .header("x-api-key", "sk-ant-test")
            .build()
        stubLlmChain(llmRequest, statusCode = 200, contentType = "application/json", body = ScriptedSource(emptyList()))
        whenever(mockChain.proceed(any())) doThrow fakeError

        // When
        assertThrows<IOException> { testedInterceptor.intercept(mockChain) }

        // Then
        val captor = argumentCaptor<Map<String, Any?>>()
        verify(rumMonitor.mockInstance).stopResourceWithError(
            any<ResourceId>(),
            anyOrNull(),
            any(),
            eq(RumErrorSource.NETWORK),
            eq(fakeError),
            captor.capture()
        )
        assertThat(captor.firstValue).containsAllEntriesOf(
            mapOf(
                "llm.model_provider" to "anthropic",
                "llm.requested_model" to "claude-opus-5-5",
                "llm.client_side_key" to true
            )
        )
    }

    @Test
    fun `M add LLM attributes without waiting for the body W intercept() {JSON LLM response}`() {
        // Given
        val json = """{"model":"gpt-4o-mini-2024-07-18","choices":[{"finish_reason":"length"}],""" +
            """"usage":{"prompt_tokens":12,"completion_tokens":3,"total_tokens":15}}"""
        val llmRequest = Request.Builder().url("https://api.openai.com/v1/chat/completions").build()
        stubLlmChain(
            llmRequest,
            statusCode = 200,
            contentType = "application/json",
            body = ScriptedSource(listOf(json))
        )
        val customerAttributes = fakeResourceAttributes + mapOf(
            "llm.model_name" to "customer-model",
            "llm.estimated_cost" to 0.123
        )
        @Suppress("DEPRECATION")
        whenever(
            mockRumAttributesProvider.onProvideAttributes(any<Request>(), anyOrNull<Response>(), anyOrNull<Throwable>())
        ) doReturn customerAttributes

        // When
        val response = testedInterceptor.intercept(mockChain)

        // Then
        val attributes = captureStopResourceAttributes(statusCode = 200)
        assertThat(attributes).containsAllEntriesOf(customerAttributes)
        assertThat(attributes["llm.model_provider"]).isEqualTo("openai")
        assertThat(attributes["llm.input_tokens"]).isEqualTo(12L)
        assertThat(attributes["llm.finish_reason"]).isEqualTo("length")
        assertThat(attributes).doesNotContainKeys("llm.time_to_first_token", "llm.longest_network_gap")
        assertThat(checkNotNull(response.body).string()).isEqualTo(json)
    }

    // endregion

    // region Internal

    private fun stubLlmChain(
        request: Request,
        statusCode: Int,
        contentType: String,
        body: ScriptedSource,
        headers: Map<String, String> = emptyMap()
    ) {
        fakeNowNs = 0L
        val stubTimeProvider = mock<TimeProvider> { on { getDeviceElapsedTimeNanos() } doAnswer { fakeNowNs } }
        whenever(rumMonitor.mockSdkCore.timeProvider) doReturn stubTimeProvider
        whenever(mockChain.request()) doReturn request
        whenever(mockChain.proceed(any())) doAnswer { invocation ->
            Response.Builder()
                .request(invocation.getArgument(0))
                .protocol(Protocol.HTTP_1_1)
                .code(statusCode)
                .message("fake")
                .header(TracingInterceptor.HEADER_CT, contentType)
                .apply { headers.forEach { (name, value) -> header(name, value) } }
                .body(body.buffer().asResponseBody(contentType.toMediaType()))
                .build()
        }
    }

    private fun captureStopResourceAttributes(statusCode: Int): Map<String, Any?> {
        val captor = argumentCaptor<Map<String, Any?>>()
        verify(rumMonitor.mockInstance)
            .stopResource(any<ResourceId>(), eq(statusCode), anyOrNull(), any(), captor.capture())
        return captor.firstValue
    }

    private fun stubChain(chain: Interceptor.Chain, statusCode: Int) {
        fakeResponse = forge.anOkHttpResponse(fakeRequest, statusCode) {
            header(TracingInterceptor.HEADER_CT, fakeMediaType?.type.orEmpty())
            body(fakeResponseBody.toResponseBody(fakeMediaType))
        }

        whenever(chain.request()) doReturn fakeRequest
        whenever(chain.proceed(any())) doReturn fakeResponse
    }

    private fun forgeRequest(configure: (Request.Builder) -> Unit = {}): Request {
        val protocol = forge.anElementFrom("http", "https")
        // RUMM-2900 host is by definition case-insensitive,
        // and OkHttp lowercases it when building the request
        val host = forge.aStringMatching(TracingInterceptorTest.HOSTNAME_PATTERN).lowercase(Locale.US)
        val path = forge.anAlphaNumericalString()
        fakeUrl = "$protocol://$host/$path"
        val builder = Request.Builder().url(fakeUrl)
        if (forge.aBool()) {
            fakeMethod = forge.anElementFrom(
                RumResourceMethod.POST,
                RumResourceMethod.PATCH,
                RumResourceMethod.PUT
            )
            fakeBody = forge.anAlphabeticalString()
            builder.method(fakeMethod.name, fakeBody!!.toByteArray().toRequestBody(null))
        } else {
            fakeMethod = forge.anElementFrom(
                RumResourceMethod.GET,
                RumResourceMethod.HEAD,
                RumResourceMethod.DELETE,
                RumResourceMethod.CONNECT,
                RumResourceMethod.TRACE,
                RumResourceMethod.OPTIONS
            )
            fakeBody = null
            builder.method(fakeMethod.name, null)
        }

        configure(builder)

        return builder.build()
    }

    // endregion

    companion object {
        val datadogCore = DatadogSingletonTestConfiguration()
        val rumMonitor = GlobalRumMonitorTestConfiguration(datadogCore)

        @TestConfigurationsProvider
        @JvmStatic
        fun getTestConfigurations(): List<TestConfiguration> {
            return listOf(datadogCore, rumMonitor)
        }
    }
}
