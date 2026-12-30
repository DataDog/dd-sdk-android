/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.okhttp

import com.datadog.android.Datadog
import com.datadog.android.api.feature.Feature
import com.datadog.android.core.stub.StubSDKCore
import com.datadog.android.internal.network.GraphQLHeaders
import com.datadog.android.internal.network.HttpSpec
import com.datadog.android.okhttp.tests.elmyr.OkHttpConfigurator
import com.datadog.android.okhttp.tests.utils.InstrumentationPath
import com.datadog.android.okhttp.tests.utils.MainLooperTestConfiguration
import com.datadog.android.okhttp.tests.utils.unregisterGlobalRumMonitor
import com.datadog.android.rum.GlobalRumMonitor
import com.datadog.android.rum.Rum
import com.datadog.android.rum.RumConfiguration
import com.datadog.android.rum.model.ResourceEvent
import com.datadog.android.rum.utils.graphql.GraphQLExchange
import com.datadog.android.rum.utils.graphql.GraphQLScenario
import com.datadog.android.trace.GlobalDatadogTracer
import com.datadog.android.trace.Trace
import com.datadog.android.trace.TraceConfiguration
import com.datadog.android.utils.registerInstance
import com.datadog.tools.unit.annotations.TestConfigurationsProvider
import com.datadog.tools.unit.extensions.TestConfigurationExtension
import com.datadog.tools.unit.extensions.config.TestConfiguration
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import okio.GzipSink
import okio.buffer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.AutoClose
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.MethodSource
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * End-to-end test for the GraphQL data reported on RUM resources.
 *
 * Runs the scenarios shared with the other network libraries through both the legacy
 * [DatadogInterceptor] and the [configureDatadogInstrumentation] paths, which must report the same data.
 */
@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class),
    ExtendWith(TestConfigurationExtension::class)
)
@ForgeConfiguration(OkHttpConfigurator::class)
@MockitoSettings(strictness = Strictness.LENIENT)
internal class GraphQLIntegrationTest {

    @StringForgery
    lateinit var fakeViewKey: String

    @StringForgery
    lateinit var fakeViewName: String

    @AutoClose
    private lateinit var stubSdkCore: StubSDKCore

    @AutoClose
    private lateinit var mockServer: MockWebServer

    @BeforeEach
    fun `set up`(forge: Forge) {
        stubSdkCore = StubSDKCore(forge)
        Datadog.registerInstance(stubSdkCore.name, stubSdkCore)
        mockServer = MockWebServer()

        val rumConfiguration = RumConfiguration.Builder(forge.anAlphabeticalString())
            .trackNonFatalAnrs(false)
            .build()
        Rum.enable(rumConfiguration, stubSdkCore)
        Trace.enable(TraceConfiguration.Builder().build(), stubSdkCore)
        GlobalRumMonitor.get(stubSdkCore).startView(fakeViewKey, fakeViewName)
    }

    @AfterEach
    fun `tear down`() {
        GlobalDatadogTracer.clear()
        unregisterGlobalRumMonitor(stubSdkCore)
        Datadog.stopInstance(stubSdkCore.name)
    }

    @ParameterizedTest(name = "{1} {0}")
    @MethodSource("allScenariosOnAllPaths")
    fun `M report the GraphQL data W request {sampled trace}`(
        scenario: GraphQLScenario,
        path: InstrumentationPath,
        forge: Forge
    ) {
        // Given
        val fakeExchange = scenario.create(forge)

        // When
        val receivedBody = buildClient(path).execute(fakeExchange)

        // Then
        assertThat(receivedBody).isEqualTo(fakeExchange.responseBody)
        assertNoGraphQLHeaders(takeRequest())
        assertThat(getSingleResource().graphql).isEqualTo(fakeExchange.expectedGraphQL)
    }

    @Test
    fun `M drop the GraphQL data W request {DatadogInterceptor, trace not sampled}`(forge: Forge) {
        // Given
        val fakeExchange = GraphQLScenario.SEVERAL_ERRORS.create(forge)
        val okHttpClient = buildClient(InstrumentationPath.DATADOG_INTERCEPTOR, traceSampleRate = 0f)

        // When
        okHttpClient.execute(fakeExchange)

        // Then
        assertNoGraphQLHeaders(takeRequest())
        assertThat(getSingleResource().graphql).isNull()
    }

    @Test
    fun `M report the GraphQL data W request {RumNetworkInstrumentation, trace not sampled}`(forge: Forge) {
        // Given
        val fakeExchange = GraphQLScenario.SEVERAL_ERRORS.create(forge)
        val okHttpClient = buildClient(InstrumentationPath.RUM_NETWORK_INSTRUMENTATION, traceSampleRate = 0f)

        // When
        okHttpClient.execute(fakeExchange)

        // Then
        assertNoGraphQLHeaders(takeRequest())
        assertThat(getSingleResource().graphql).isEqualTo(fakeExchange.expectedGraphQL)
    }

    @ParameterizedTest
    @EnumSource(InstrumentationPath::class)
    fun `M report an error without GraphQL data W request {network failure}`(
        path: InstrumentationPath,
        forge: Forge
    ) {
        // Given
        val fakeExchange = GraphQLScenario.OPERATION_WITH_PAYLOAD.create(forge)
        mockServer.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        val okHttpClient = buildClient(path, builder = OkHttpClient.Builder().retryOnConnectionFailure(false))

        // When
        assertThrows<IOException> { okHttpClient.newCall(fakeExchange.toRequest()).execute() }

        // Then
        assertNoGraphQLHeaders(takeRequest())
        assertThat(getEvents("resource")).isEmpty()
        val error = getEvents("error").single()
        assertThat(error.toString()).doesNotContain("\"graphql\"", "_dd.graphql")
    }

    // region Helpers

    private fun buildClient(
        path: InstrumentationPath,
        traceSampleRate: Float = 100f,
        builder: OkHttpClient.Builder = OkHttpClient.Builder()
    ): OkHttpClient = path.buildClient(builder, stubSdkCore.name, listOf(mockServer.hostName), traceSampleRate)

    private fun OkHttpClient.execute(exchange: GraphQLExchange): String? {
        mockServer.enqueue(exchange.toMockResponse())
        return newCall(exchange.toRequest()).execute().use { response ->
            val body = response.body
            if (exchange.contentType == HttpSpec.ContentType.TEXT_EVENT_STREAM) {
                assertThat(body?.source()?.buffer?.size)
                    .describedAs("Bytes of the stream read by the instrumentation")
                    .isZero()
            }
            body?.string()
        }
    }

    private fun GraphQLExchange.toRequest(): Request = Request.Builder()
        .url(mockServer.url("/graphql"))
        .apply { requestHeaders.forEach { (name, value) -> header(name, value) } }
        .post(requestBody.toRequestBody(HttpSpec.ContentType.APPLICATION_JSON.toMediaType()))
        .build()

    private fun GraphQLExchange.toMockResponse(): MockResponse {
        val response = MockResponse()
            .setResponseCode(statusCode)
            .setHeader(HttpSpec.Header.CONTENT_TYPE, contentType)
        return if (isGzipped) {
            val compressed = Buffer()
            GzipSink(compressed).buffer().use { it.writeUtf8(responseBody) }
            response.setHeader("Content-Encoding", "gzip").setBody(compressed)
        } else {
            response.setBody(responseBody)
        }
    }

    private fun takeRequest(): RecordedRequest {
        assertThat(mockServer.requestCount).isEqualTo(1)
        return checkNotNull(mockServer.takeRequest(TAKE_REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            "Expected a request"
        }
    }

    private fun assertNoGraphQLHeaders(request: RecordedRequest) {
        GraphQLHeaders.entries.forEach {
            assertThat(request.getHeader(it.headerValue)).describedAs(it.headerValue).isNull()
        }
    }

    private fun getSingleResource(): ResourceEvent.Resource =
        ResourceEvent.fromJsonObject(getEvents("resource").single()).resource

    private fun getEvents(type: String): List<JsonObject> =
        stubSdkCore.eventsWritten(Feature.RUM_FEATURE_NAME)
            .map { JsonParser.parseString(it.eventData).asJsonObject }
            .filter { it.get("type")?.asString == type }

    // endregion

    companion object {
        private const val TAKE_REQUEST_TIMEOUT_SECONDS = 5L

        private val mainLooper = MainLooperTestConfiguration()

        @TestConfigurationsProvider
        @JvmStatic
        @Suppress("Unused")
        fun getTestConfigurations(): List<TestConfiguration> {
            return listOf(mainLooper)
        }

        @JvmStatic
        fun allScenariosOnAllPaths(): List<Arguments> = InstrumentationPath.entries.flatMap { path ->
            GraphQLScenario.entries.map { scenario -> Arguments.of(scenario, path) }
        }
    }
}
