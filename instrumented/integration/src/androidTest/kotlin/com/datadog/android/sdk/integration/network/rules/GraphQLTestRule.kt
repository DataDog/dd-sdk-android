/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sdk.integration.network.rules

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import com.datadog.android.Datadog
import com.datadog.android._InternalProxy
import com.datadog.android.core.configuration.Configuration
import com.datadog.android.cronet.configureDatadogInstrumentation
import com.datadog.android.internal.network.GraphQLHeaders
import com.datadog.android.internal.network.HttpSpec
import com.datadog.android.privacy.TrackingConsent
import com.datadog.android.rum.ExperimentalRumApi
import com.datadog.android.rum.GlobalRumMonitor
import com.datadog.android.rum.Rum
import com.datadog.android.rum.RumConfiguration
import com.datadog.android.rum.configuration.RumNetworkInstrumentationConfiguration
import com.datadog.android.rum.model.ErrorEvent
import com.datadog.android.rum.model.ResourceEvent
import com.datadog.android.rum.utils.graphql.GraphQLExchange
import com.datadog.android.trace.ApmNetworkInstrumentationConfiguration
import com.datadog.android.trace.ExperimentalTraceApi
import com.datadog.android.trace.GlobalDatadogTracer
import com.datadog.android.trace.Trace
import com.datadog.android.trace.TraceConfiguration
import com.google.android.gms.net.CronetProviderInstaller
import com.google.android.gms.tasks.Tasks
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import okio.GzipSink
import okio.buffer
import org.assertj.core.api.Assertions.assertThat
import org.chromium.net.CronetEngine
import org.junit.rules.ExternalResource
import java.util.concurrent.BlockingQueue
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Runs a [MockWebServer] with an SDK which tracks the requests with RUM and samples all the traces. */
@OptIn(ExperimentalRumApi::class, ExperimentalTraceApi::class)
internal class GraphQLTestRule : ExternalResource() {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val resourceEvents = LinkedBlockingQueue<ResourceEvent>()
    private val errorEvents = LinkedBlockingQueue<ErrorEvent>()

    val executor: ExecutorService = Executors.newSingleThreadExecutor()
    val mockServer = MockWebServer()
    val url: String get() = mockServer.url("/graphql").toString()

    private val lazyCronetEngine = lazy {
        Tasks.await(
            CronetProviderInstaller.installProvider(context),
            PROVIDER_INSTALL_TIMEOUT_SECONDS,
            TimeUnit.SECONDS
        )
        CronetEngine.Builder(context)
            .enableQuic(false)
            .enableHttp2(false)
            .configureDatadogInstrumentation(newRumConfiguration(), newApmConfiguration())
            .build()
    }
    val cronetEngine: CronetEngine by lazyCronetEngine

    override fun before() {
        mockServer.start()
        val sdkConfiguration = Configuration.Builder(clientToken = FAKE_CLIENT_TOKEN, env = FAKE_ENV)
            .apply { _InternalProxy.allowClearTextHttp(this) }
            .build()
        val sdkCore = checkNotNull(Datadog.initialize(context, sdkConfiguration, TrackingConsent.GRANTED)) {
            "Failed to initialize Datadog SDK"
        }
        val rumConfiguration = RumConfiguration.Builder(FAKE_APPLICATION_ID)
            .trackNonFatalAnrs(false)
            .setResourceEventMapper { event -> event.also { resourceEvents.add(it) } }
            .setErrorEventMapper { event -> event.also { errorEvents.add(it) } }
            .build()
        Rum.enable(rumConfiguration, sdkCore)
        Trace.enable(TraceConfiguration.Builder().build(), sdkCore)
        GlobalRumMonitor.get(sdkCore).startView(VIEW_KEY, VIEW_NAME)
    }

    override fun after() {
        try {
            if (lazyCronetEngine.isInitialized()) cronetEngine.shutdown()
        } finally {
            executor.shutdown()
            mockServer.shutdown()
            GlobalDatadogTracer.clear()
            Datadog.stopInstance()
            context.cacheDir.deleteRecursively()
        }
    }

    fun newRumConfiguration() = RumNetworkInstrumentationConfiguration()

    fun newApmConfiguration() = ApmNetworkInstrumentationConfiguration(tracedHosts)
        .setTraceSampleRate(ALL_TRACES)
        .setHeaderPropagationOnly()

    val tracedHosts: List<String> get() = listOf(mockServer.hostName)

    fun enqueue(exchange: GraphQLExchange) {
        val response = MockResponse()
            .setResponseCode(exchange.statusCode)
            .setHeader(HttpSpec.Header.CONTENT_TYPE, exchange.contentType)
        if (exchange.isGzipped) {
            val compressed = Buffer()
            GzipSink(compressed).buffer().use { it.writeUtf8(exchange.responseBody) }
            response.setHeader("Content-Encoding", "gzip").setBody(compressed)
        } else {
            response.setBody(exchange.responseBody)
        }
        mockServer.enqueue(response)
    }

    fun assertNoGraphQLHeadersReceived() {
        repeat(mockServer.requestCount) {
            val request = checkNotNull(mockServer.takeRequest(EVENTS_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                "Expected a request"
            }
            assertThat(request.headers.names())
                .doesNotContainAnyElementsOf(GraphQLHeaders.entries.map { header -> header.headerValue })
        }
    }

    fun awaitResources(count: Int): List<ResourceEvent.Resource> = resourceEvents.await(count).map { it.resource }

    fun awaitSingleResource(): ResourceEvent.Resource = awaitResources(count = 1).single()

    fun awaitSingleError(): ErrorEvent = errorEvents.await(count = 1).single()

    /** Also waits a little for the events which must not be there. */
    private fun <T> BlockingQueue<T>.await(count: Int): List<T> {
        val events = List(count) { index ->
            checkNotNull(poll(EVENTS_TIMEOUT_SECONDS, TimeUnit.SECONDS)) { "Expected $count events, got $index" }
        }
        assertThat(poll(UNEXPECTED_EVENTS_TIMEOUT_MS, TimeUnit.MILLISECONDS)).isNull()
        return events
    }

    fun assertNoResources() {
        assertThat(resourceEvents).isEmpty()
    }

    companion object {
        private const val FAKE_CLIENT_TOKEN = "fake-token"
        private const val FAKE_ENV = "integration-test"
        private const val FAKE_APPLICATION_ID = "00000000-0000-0000-0000-000000000000"
        private const val VIEW_KEY = "fake-view"
        private const val VIEW_NAME = "FakeView"
        private const val ALL_TRACES = 100f
        private const val PROVIDER_INSTALL_TIMEOUT_SECONDS = 60L
        private const val EVENTS_TIMEOUT_SECONDS = 15L
        private const val UNEXPECTED_EVENTS_TIMEOUT_MS = 100L
    }
}
