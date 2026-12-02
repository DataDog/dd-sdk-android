/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.okhttp

import com.datadog.android.Datadog
import com.datadog.android.api.SdkCore
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.instrumentation.network.HttpRequestInfo
import com.datadog.android.api.instrumentation.network.HttpResponseInfo
import com.datadog.android.core.stub.StubEvent
import com.datadog.android.core.stub.StubSDKCore
import com.datadog.android.okhttp.tests.elmyr.OkHttpConfigurator
import com.datadog.android.okhttp.tests.utils.MainLooperTestConfiguration
import com.datadog.android.okhttp.tests.utils.unregisterGlobalRumMonitor
import com.datadog.android.rum.ExperimentalRumApi
import com.datadog.android.rum.GlobalRumMonitor
import com.datadog.android.rum.NoOpRumResourceAttributesProvider
import com.datadog.android.rum.Rum
import com.datadog.android.rum.RumConfiguration
import com.datadog.android.rum.RumMonitor
import com.datadog.android.rum.RumResourceAttributesProvider
import com.datadog.android.rum.configuration.RumNetworkInstrumentationConfiguration
import com.datadog.android.rum.model.ErrorEvent
import com.datadog.android.trace.ApmNetworkInstrumentationConfiguration
import com.datadog.android.trace.DatadogTracing
import com.datadog.android.trace.ExperimentalTraceApi
import com.datadog.android.trace.GlobalDatadogTracer
import com.datadog.android.trace.Trace
import com.datadog.android.trace.TraceConfiguration
import com.datadog.android.trace.api.replace
import com.datadog.tools.unit.annotations.TestConfigurationsProvider
import com.datadog.tools.unit.extensions.TestConfigurationExtension
import com.datadog.tools.unit.extensions.config.TestConfiguration
import com.datadog.tools.unit.getFieldValue
import com.datadog.tools.unit.getStaticValue
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.AutoClose
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * End-to-end integration test for the OkHttp resource timing feature.
 *
 * Wires [DatadogInterceptor] and [DatadogEventListener.Factory] on a real [OkHttpClient]
 * against a [MockWebServer] and asserts that RUM resource events carry the timing
 * breakdown sub-objects (dns / connect / first_byte / download).
 *
 * Coverage that unit tests cannot provide: the interceptor and the listener must agree
 * on the [com.datadog.android.rum.resource.ResourceId] derived from the request tag for
 * timings to reach the correct resource scope, and concurrent requests to the same URL
 * must each produce a distinct resource event.
 */
@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class),
    ExtendWith(TestConfigurationExtension::class)
)
@ForgeConfiguration(OkHttpConfigurator::class)
@MockitoSettings(strictness = Strictness.LENIENT)
@OptIn(ExperimentalRumApi::class, ExperimentalTraceApi::class)
internal class ResourceTimingIntegrationTest {

    @StringForgery
    lateinit var fakeViewKey: String

    @StringForgery
    lateinit var fakeViewName: String

    @StringForgery
    lateinit var fakeResponseBody: String

    @AutoClose
    private lateinit var stubSdkCore: StubSDKCore
    private lateinit var mockServer: MockWebServer
    private lateinit var okHttpClient: OkHttpClient
    private lateinit var rumMonitor: RumMonitor

    @BeforeEach
    fun `set up`(forge: Forge) {
        stubSdkCore = StubSDKCore(forge)
        // Drive deviceTimeNs from a strictly-advancing counter so every OkHttp callback
        // captures a unique value.
        val clockNs = AtomicLong(0L)
        whenever(stubSdkCore.time.deviceTimeNs).thenAnswer { clockNs.addAndGet(CLOCK_TICK_NS) }

        val registry: Any = Datadog::class.java.getStaticValue("registry")
        val instances: MutableMap<String, SdkCore> = registry.getFieldValue("instances")
        instances += stubSdkCore.name to stubSdkCore

        mockServer = MockWebServer()

        val fakeApplicationId = forge.anAlphabeticalString()
        val rumConfiguration = RumConfiguration.Builder(fakeApplicationId)
            .trackNonFatalAnrs(false)
            .build()
        Rum.enable(rumConfiguration, stubSdkCore)

        okHttpClient = OkHttpClient.Builder()
            .addInterceptor(
                DatadogInterceptor.Builder(tracedHosts = listOf(mockServer.hostName))
                    .setSdkInstanceName(stubSdkCore.name)
                    .build()
            )
            .eventListenerFactory(DatadogEventListener.Factory(stubSdkCore.name))
            .build()

        rumMonitor = GlobalRumMonitor.get(stubSdkCore)
    }

    @AfterEach
    fun `tear down`() {
        GlobalDatadogTracer.clear()
        unregisterGlobalRumMonitor(stubSdkCore)
        Datadog.stopInstance(stubSdkCore.name)
        mockServer.shutdown()
    }

    @Test
    fun `M populate resource timing breakdown W single HTTP request`() {
        // Given
        rumMonitor.startView(fakeViewKey, fakeViewName)
        mockServer.enqueue(MockResponse().setResponseCode(200).setBody(fakeResponseBody))

        // When
        okHttpClient.newCall(
            Request.Builder().url(mockServer.url("/api/foo")).build()
        ).execute().close()

        // Then
        val resourceEvents = getResourceEvents()
        assertThat(resourceEvents).hasSize(1)

        val resource = resourceEvents.single().resourceJson()
        assertThat(resource.get("url").asString)
            .isEqualTo(mockServer.url("/api/foo").toString())
        assertThat(resource.get("status_code").asInt).isEqualTo(200)
        assertThat(resource.get("duration").asLong).isGreaterThan(0)

        // Timing sub-objects are only emitted when the listener's addResourceTiming reaches
        // the RUM resource scope under the SAME ResourceId used by the interceptor's
        // startResource. This is the contract that ties the two components together.
        assertHasTimingSection(resource, "dns")
        assertHasTimingSection(resource, "connect")
        assertHasTimingSection(resource, "first_byte", requireDurationGreaterThanZero = true)
        assertHasTimingSection(resource, "download")
        assertThat(resource.has("ssl"))
            .withFailMessage("Plain HTTP request must not produce an ssl timing section")
            .isFalse()
    }

    @Test
    fun `M still emit resource timing W response status is 4xx`() {
        // Given
        rumMonitor.startView(fakeViewKey, fakeViewName)
        mockServer.enqueue(MockResponse().setResponseCode(404).setBody(fakeResponseBody))

        // When
        okHttpClient.newCall(
            Request.Builder().url(mockServer.url("/api/missing")).build()
        ).execute().close()

        // Then
        // On HTTP >= 400 the listener flushes timings early from responseHeadersEnd rather
        // than waiting for callEnd, since the body may never be fully delivered.
        val resourceEvents = getResourceEvents()
        assertThat(resourceEvents).hasSize(1)

        val resource = resourceEvents.single().resourceJson()
        assertThat(resource.get("status_code").asInt).isEqualTo(404)
        assertHasTimingSection(resource, "dns")
        assertHasTimingSection(resource, "connect")
        assertHasTimingSection(resource, "first_byte", requireDurationGreaterThanZero = true)
    }

    @Test
    fun `M emit error event W call failed { socket disconnected at start }`() {
        // Given
        rumMonitor.startView(fakeViewKey, fakeViewName)
        mockServer.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))

        // When
        // The dropped socket causes OkHttp to throw an IOException, which routes through
        // EventListener.callFailed and DatadogInterceptor's throwable handling.
        @Suppress("SwallowedException")
        try {
            okHttpClient.newCall(
                Request.Builder().url(mockServer.url("/api/disconnect")).build()
            ).execute().close()
        } catch (_: IOException) {
            // Intentionally ignored.
        }

        // Then
        // stopResourceWithError closes the resource scope by emitting a RUM error event
        // (with error.resource populated), not a resource event. Asserting on both event
        // types pins this contract: resource events are reserved for successful exchanges.
        assertThat(getResourceEvents()).isEmpty()

        val errorEvents = getEventsByType("error")
        assertThat(errorEvents).hasSize(1)
        val errorEvent = ErrorEvent.fromJson(errorEvents.single().eventData)
        assertThat(errorEvent.error.resource)
            .withFailMessage("Network failure error must carry an 'error.resource' section")
            .isNotNull
        assertThat(errorEvent.error.resource!!.url)
            .isEqualTo(mockServer.url("/api/disconnect").toString())
    }

    @Test
    fun `M emit one resource per concurrent request W concurrent calls to same URL`() {
        // Given
        rumMonitor.startView(fakeViewKey, fakeViewName)
        repeat(CONCURRENT_REQUESTS) {
            mockServer.enqueue(MockResponse().setResponseCode(200).setBody(fakeResponseBody))
        }
        val executor = Executors.newFixedThreadPool(CONCURRENT_REQUESTS)
        val startGate = CountDownLatch(1)
        val doneGate = CountDownLatch(CONCURRENT_REQUESTS)

        // When
        repeat(CONCURRENT_REQUESTS) {
            executor.execute {
                try {
                    startGate.await()
                    okHttpClient.newCall(
                        Request.Builder().url(mockServer.url("/api/concurrent")).build()
                    ).execute().close()
                } finally {
                    doneGate.countDown()
                }
            }
        }
        startGate.countDown()
        check(doneGate.await(CONCURRENT_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            "Concurrent requests did not complete within $CONCURRENT_TIMEOUT_SECONDS seconds"
        }
        executor.shutdown()

        // Then
        // Each concurrent request produces its own resource event with its own status
        // and total duration. Per-phase timing values may be cross-attributed between
        // concurrent same-URL requests; tracked under RUM-13566.
        val resourceEvents = getResourceEvents()
        assertThat(resourceEvents).hasSize(CONCURRENT_REQUESTS)
        resourceEvents.forEach { event ->
            val resource = event.resourceJson()
            assertThat(resource.get("url").asString)
                .isEqualTo(mockServer.url("/api/concurrent").toString())
            assertThat(resource.get("status_code").asInt).isEqualTo(200)
            assertThat(resource.get("duration").asLong).isGreaterThan(0)
            assertThat(resource.has("first_byte")).isTrue()
        }
    }

    @ParameterizedTest
    @CsvSource(
        "openai,api.openai.com,gpt-4o-mini-2024-07-18,12,3,stop,0.0000036,false",
        "openai,api.openai.com,gpt-4o-mini-2024-07-18,12,3,stop,0.0000036,true",
        "anthropic,api.anthropic.com,claude-opus-5-5,20,7,end_turn,0.00022,false",
        "anthropic,api.anthropic.com,claude-opus-5-5,20,7,end_turn,0.00022,true",
        "gemini,generativelanguage.googleapis.com,gemini-3.5-flash-lite,8,4,stop,0.0000124,false",
        "gemini,generativelanguage.googleapis.com,gemini-3.5-flash-lite,8,4,stop,0.0000124,true"
    )
    fun `M emit LLM metadata and cost W execute() {new instrumentation JSON and SSE}`(
        fixtureProvider: String,
        host: String,
        model: String,
        input: Long,
        output: Long,
        finishReason: String,
        cost: Double,
        stream: Boolean
    ) {
        // Given
        rumMonitor.startView(fakeViewKey, fakeViewName)
        val suffix = if (stream) "stream.txt" else "response.json"
        val body = llmFixture("${fixtureProvider}_$suffix")
        mockServer.enqueue(
            MockResponse().setHeader("Content-Type", if (stream) "text/event-stream" else "application/json")
                .setHeader("openai-processing-ms", "420").setBody(body)
        )

        // When
        val answer = modernClient().newCall(llmRequest(host, model)).execute().use { it.body?.string() }

        // Then
        assertThat(answer).isEqualTo(body)
        val attributes = singleResourceAttributes()
        assertThat(attributes["llm.model_provider"].asString)
            .isEqualTo(if (fixtureProvider == "gemini") "google" else fixtureProvider)
        assertThat(attributes["llm.model_name"].asString).isEqualTo(model)
        assertThat(attributes["llm.requested_model"].asString).isEqualTo(model)
        assertThat(attributes["llm.input_tokens"].asLong).isEqualTo(input)
        assertThat(attributes["llm.output_tokens"].asLong).isEqualTo(output)
        assertThat(attributes["llm.total_tokens"].asLong).isEqualTo(input + output)
        assertThat(attributes["llm.finish_reason"].asString).isEqualTo(finishReason)
        assertThat(attributes["llm.client_side_key"].asBoolean).isTrue()
        assertThat(attributes["llm.provider_processing_time"].asDouble).isCloseTo(0.42, within(1e-12))
        assertThat(attributes["llm.estimated_cost"].asDouble).isCloseTo(cost, within(1e-12))
        assertThat(attributes.has("llm.time_to_first_token")).isEqualTo(stream)
        if (!stream) {
            assertThat(attributes.has("llm.longest_network_gap")).isFalse()
            assertThat(attributes.has("llm.time_per_output_token")).isFalse()
        }
    }

    @Test
    fun `M preserve streaming and stop once on EOF W execute() {new instrumentation}`() {
        // Given
        rumMonitor.startView(fakeViewKey, fakeViewName)
        val frames = llmFixture("openai_stream.txt").split("\n\n").filter { it.isNotBlank() }.map { "$it\n\n" }
        val client = scriptedClient(frames)

        // When
        val response = client.newCall(llmRequest("api.openai.com", "gpt-4o-mini")).execute()
        val source = checkNotNull(response.body).source()
        val firstLine = source.readUtf8Line()

        // Then
        assertThat(firstLine).startsWith("data:")
        assertThat(getResourceEvents()).isEmpty()

        // When
        source.readUtf8()
        response.close()

        // Then
        val attributes = singleResourceAttributes()
        assertThat(attributes["llm.time_to_first_token"].asDouble).isCloseTo(0.5, within(1e-12))
        assertThat(attributes["llm.longest_network_gap"].asDouble).isCloseTo(0.7, within(1e-12))
        assertThat(attributes["llm.time_per_output_token"].asDouble).isCloseTo(0.7, within(1e-12))
        assertThat(attributes["llm.estimated_cost"].asDouble).isCloseTo(0.0000036, within(1e-12))
    }

    @Test
    fun `M report once on early body close W execute() {new instrumentation}`() {
        // Given
        rumMonitor.startView(fakeViewKey, fakeViewName)
        val client = scriptedClient(listOf(llmFixture("openai_stream.txt")))

        // When
        client.newCall(llmRequest("api.openai.com", "gpt-4o-mini")).execute().close()

        // Then
        val attributes = singleResourceAttributes()
        assertThat(attributes["llm.model_provider"].asString).isEqualTo("openai")
        assertThat(attributes.has("llm.time_to_first_token")).isFalse()
        assertThat(attributes.has("llm.estimated_cost")).isFalse()
    }

    @Test
    fun `M retain request metadata W execute() {new instrumentation connection failure}`() {
        // Given
        rumMonitor.startView(fakeViewKey, fakeViewName)
        val fakeFailure = IOException("connection reset")
        val client = modernClient().newBuilder().addInterceptor { throw fakeFailure }.build()

        // When
        val thrown = assertThrows<IOException> {
            client.newCall(llmRequest("api.openai.com", "gpt-4o-mini")).execute()
        }

        // Then
        assertThat(thrown).isSameAs(fakeFailure)
        assertThat(getResourceEvents()).isEmpty()
        val event = JsonParser.parseString(getEventsByType("error").single().eventData).asJsonObject
        val attributes = event.getAsJsonObject("context")
        assertThat(attributes["llm.model_provider"].asString).isEqualTo("openai")
        assertThat(attributes["llm.requested_model"].asString).isEqualTo("gpt-4o-mini")
        assertThat(attributes["llm.client_side_key"].asBoolean).isTrue()
        assertThat(attributes.has("llm.estimated_cost")).isFalse()
    }

    @Test
    fun `M omit successful stream timings W execute() {new instrumentation HTTP error}`() {
        // Given
        rumMonitor.startView(fakeViewKey, fakeViewName)
        mockServer.enqueue(MockResponse().setResponseCode(404).setHeader("Content-Type", "text/event-stream"))

        // When
        modernClient().newCall(llmRequest("api.openai.com", "unavailable-model")).execute().close()

        // Then
        val attributes = singleResourceAttributes()
        assertThat(attributes["llm.model_provider"].asString).isEqualTo("openai")
        assertThat(attributes["llm.requested_model"].asString).isEqualTo("unavailable-model")
        assertThat(attributes.has("llm.time_to_first_token")).isFalse()
        assertThat(attributes.has("llm.longest_network_gap")).isFalse()
        assertThat(attributes.has("llm.time_per_output_token")).isFalse()
        assertThat(attributes.has("llm.estimated_cost")).isFalse()
    }

    @Test
    fun `M leave other hosts unchanged W execute() {new instrumentation}`() {
        // Given
        rumMonitor.startView(fakeViewKey, fakeViewName)
        val body = llmFixture("openai_response.json")
        mockServer.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(body))

        // When
        val answer = modernClient().newCall(llmRequest("api.shopist.io", "gpt-4o-mini")).execute().use {
            it.body?.string()
        }

        // Then
        assertThat(answer).isEqualTo(body)
        val event = JsonParser.parseString(getResourceEvents().single().eventData).asJsonObject
        assertThat(event.getAsJsonObject("context")?.keySet().orEmpty()).noneMatch { it.startsWith("llm.") }
    }

    @Test
    fun `M retain metadata and HTTP status W execute() {stream read fails}`() {
        // Given
        rumMonitor.startView(fakeViewKey, fakeViewName)
        val fakeFailure = IOException("interrupted stream")
        val client = scriptedClient(listOf(llmFixture("openai_stream.txt")), fakeFailure)

        // When
        val thrown = assertThrows<IOException> {
            client.newCall(llmRequest("api.openai.com", "gpt-4o-mini")).execute().use {
                checkNotNull(it.body).string()
            }
        }

        // Then
        assertThat(thrown).isSameAs(fakeFailure)
        assertThat(getResourceEvents()).isEmpty()
        val event = JsonParser.parseString(getEventsByType("error").single().eventData).asJsonObject
        assertThat(event.getAsJsonObject("context")["llm.model_provider"].asString).isEqualTo("openai")
        assertThat(event.getAsJsonObject("error").getAsJsonObject("resource")["status_code"].asInt).isEqualTo(200)
    }

    @Test
    fun `M preserve LLM metadata and tracing W execute() {new instrumentation with APM}`() {
        // Given
        Trace.enable(TraceConfiguration.Builder().build(), stubSdkCore)
        GlobalDatadogTracer.replace(DatadogTracing.newTracerBuilder(stubSdkCore).withPartialFlushMinSpans(1))
        rumMonitor.startView(fakeViewKey, fakeViewName)
        val body = llmFixture("openai_stream.txt")
        mockServer.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(body))
        val client = modernClient(withApm = true)

        // When
        val answer = client.newCall(llmRequest("api.openai.com", "gpt-4o-mini")).execute().use { it.body?.string() }

        // Then
        assertThat(answer).isEqualTo(body)
        assertThat(mockServer.takeRequest().getHeader("x-datadog-trace-id")).isNotNull()
        assertThat(singleResourceAttributes()["llm.estimated_cost"].asDouble).isCloseTo(0.0000036, within(1e-12))
        val event = JsonParser.parseString(getResourceEvents().single().eventData).asJsonObject
        assertThat(event.getAsJsonObject("_dd").has("trace_id")).isTrue()
    }

    @Test
    fun `M preserve customer overrides W execute() {new instrumentation}`() {
        // Given
        rumMonitor.startView(fakeViewKey, fakeViewName)
        mockServer.enqueue(
            MockResponse().setHeader("Content-Type", "application/json").setBody(llmFixture("openai_response.json"))
        )
        val client = modernClient(
            object : RumResourceAttributesProvider by NoOpRumResourceAttributesProvider() {
                override fun onProvideAttributes(
                    request: HttpRequestInfo,
                    response: HttpResponseInfo?,
                    throwable: Throwable?
                ): Map<String, Any?> = mapOf("llm.model_name" to "customer-model", "llm.estimated_cost" to 0.25)
            }
        )

        // When
        client.newCall(llmRequest("api.openai.com", "gpt-4o-mini")).execute().close()

        // Then
        val attributes = singleResourceAttributes()
        assertThat(attributes["llm.model_name"].asString).isEqualTo("customer-model")
        assertThat(attributes["llm.estimated_cost"].asDouble).isEqualTo(0.25)
    }

    // region Helpers

    private fun modernClient(
        provider: RumResourceAttributesProvider = NoOpRumResourceAttributesProvider(),
        withApm: Boolean = false
    ): OkHttpClient =
        OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> = listOf(InetAddress.getLoopbackAddress())
            })
            .configureDatadogInstrumentation(
                apmInstrumentationConfiguration = if (withApm) {
                    ApmNetworkInstrumentationConfiguration(listOf("api.openai.com"))
                        .setSdkInstanceName(stubSdkCore.name).setTraceSampleRate(100f)
                } else {
                    null
                },
                rumInstrumentationConfiguration = RumNetworkInstrumentationConfiguration()
                    .setSdkInstanceName(stubSdkCore.name)
                    .setRumResourceAttributesProvider(provider)
            ).build()

    private fun llmRequest(host: String, model: String): Request = Request.Builder()
        .url(mockServer.url("/v1beta/models/$model:generateContent").newBuilder().host(host).build())
        .header(if (host == "api.openai.com") "Authorization" else "x-api-key", "Bearer fixture-key")
        .post("""{"model":"$model"}""".toRequestBody("application/json".toMediaType()))
        .build()

    private fun llmFixture(name: String): String = checkNotNull(javaClass.classLoader?.getResourceAsStream("llm/$name"))
        .use { it.readBytes().toString(Charsets.UTF_8) }
        // SSE frames end with a blank line; text fixtures keep a single trailing newline.
        .let { if (name.endsWith("_stream.txt")) "$it\n" else it }

    private fun singleResourceAttributes(): JsonObject {
        val events = getResourceEvents()
        assertThat(events).hasSize(1)
        return JsonParser.parseString(events.single().eventData).asJsonObject.getAsJsonObject("context")
    }

    private fun scriptedClient(frames: List<String>, failure: IOException? = null): OkHttpClient {
        val source = object : Source {
            private var index = 0
            override fun read(sink: Buffer, byteCount: Long): Long {
                if (index >= frames.size) return failure?.let { throw it } ?: -1
                stubSdkCore.advanceTimeBy(if (index == 0) 500 else 700)
                val frame = frames[index++]
                sink.writeUtf8(frame)
                return frame.toByteArray().size.toLong()
            }
            override fun timeout(): Timeout = Timeout.NONE
            override fun close() = Unit
        }
        val body = source.buffer().asResponseBody("text/event-stream".toMediaType(), -1)
        return modernClient().newBuilder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").header("Content-Type", "text/event-stream").body(body).build()
        }.build()
    }

    private fun getResourceEvents(): List<StubEvent> = getEventsByType("resource")

    private fun getEventsByType(type: String): List<StubEvent> {
        val events = stubSdkCore.eventsWritten(Feature.RUM_FEATURE_NAME)
        return events.filter { event ->
            JsonParser.parseString(event.eventData).asJsonObject.get("type")?.asString == type
        }
    }

    private fun StubEvent.resourceJson(): JsonObject {
        val root = JsonParser.parseString(eventData).asJsonObject
        return root.getAsJsonObject("resource")
    }

    private fun assertHasTimingSection(
        resource: JsonObject,
        section: String,
        requireDurationGreaterThanZero: Boolean = false
    ) {
        assertThat(resource.has(section))
            .withFailMessage("Resource event JSON is missing timing section '%s'", section)
            .isTrue()
        val sectionJson = resource.getAsJsonObject(section)
        assertThat(sectionJson.has("start"))
            .withFailMessage("Timing section '%s' is missing 'start'", section)
            .isTrue()
        assertThat(sectionJson.has("duration"))
            .withFailMessage("Timing section '%s' is missing 'duration'", section)
            .isTrue()
        if (requireDurationGreaterThanZero) {
            assertThat(sectionJson.get("duration").asLong)
                .withFailMessage("Timing section '%s' has non-positive duration", section)
                .isGreaterThan(0)
        }
    }

    // endregion

    companion object {
        private const val CONCURRENT_REQUESTS = 5
        private const val CONCURRENT_TIMEOUT_SECONDS = 10L

        // 1 ms per call — large enough to be human-readable in failure messages, small
        // enough that even thousands of callbacks across all tests stay well within Long.
        private const val CLOCK_TICK_NS = 1_000_000L

        private val mainLooper = MainLooperTestConfiguration()

        @TestConfigurationsProvider
        @JvmStatic
        @Suppress("Unused")
        fun getTestConfigurations(): List<TestConfiguration> {
            return listOf(mainLooper)
        }
    }
}
