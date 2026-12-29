/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
package com.datadog.android.okhttp

import com.datadog.android.Datadog
import com.datadog.android.core.stub.StubSDKCore
import com.datadog.android.okhttp.tests.elmyr.OkHttpConfigurator
import com.datadog.android.okhttp.trace.TracingInterceptor
import com.datadog.android.trace.DatadogTracing
import com.datadog.android.trace.GlobalDatadogTracer
import com.datadog.android.trace.Trace
import com.datadog.android.trace.TraceConfiguration
import com.datadog.android.trace.TraceContextInjection
import com.datadog.android.trace.TracingHeaderType
import com.datadog.android.utils.registerInstance
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.AutoClose
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions

@Extensions(ExtendWith(ForgeExtension::class))
@ForgeConfiguration(OkHttpConfigurator::class)
class TraceStatePropagationTest {

    @StringForgery(regex = "[1-9a-f][0-9a-f]{15}[1-9a-f][0-9a-f]{15}")
    lateinit var fakeTraceId: String

    @StringForgery(regex = "[1-9a-f][0-9a-f]{15}")
    lateinit var fakeParentId: String

    @AutoClose
    private lateinit var stubSdkCore: StubSDKCore

    @AutoClose
    private lateinit var mockServer: MockWebServer

    @BeforeEach
    fun `set up`(forge: Forge) {
        stubSdkCore = StubSDKCore(forge)
        Datadog.registerInstance(stubSdkCore.name, stubSdkCore)

        mockServer = MockWebServer()
        mockServer.enqueue(MockResponse())
        mockServer.start()

        Trace.enable(TraceConfiguration.Builder().build(), stubSdkCore)
    }

    @AfterEach
    fun `tear down`() {
        GlobalDatadogTracer.clear()
        Datadog.stopInstance(stubSdkCore.name)
    }

    @Test
    fun `M keep vendor tracestate W call is made { sampled, single header }`() {
        // When
        val traceState = executeAndGetTraceState(isSampled = true, "v1=a,dd=s:1;o:old,v2=b")

        // Then
        assertThat(traceState).matches("dd=[^,]+,v1=a,v2=b")
    }

    @Test
    fun `M keep vendor tracestate W call is made { sampled, multiple headers }`() {
        // When
        val traceState = executeAndGetTraceState(isSampled = true, "v1=a", "v2=b")

        // Then
        assertThat(traceState).matches("dd=[^,]+,v1=a,v2=b")
    }

    @Test
    fun `M keep vendor tracestate W call is made { not sampled, single header }`() {
        // When
        val traceState = executeAndGetTraceState(isSampled = false, "v1=a,dd=s:0;o:old,v2=b")

        // Then
        assertThat(traceState).matches("dd=p:[0-9a-f]{16};s:0,v1=a,v2=b")
    }

    @Test
    fun `M keep vendor tracestate W call is made { not sampled, multiple headers }`() {
        // When
        val traceState = executeAndGetTraceState(isSampled = false, "v1=a", "v2=b")

        // Then
        assertThat(traceState).matches("dd=p:[0-9a-f]{16};s:0,v1=a,v2=b")
    }

    @Test
    fun `M drop vendor tracestate W call is made { not sampled, non-ASCII value }`() {
        // When
        val traceState = executeAndGetTraceState(isSampled = false, "v1=\u00e9")

        // Then
        assertThat(traceState).matches("dd=p:[0-9a-f]{16};s:0")
    }

    // region utilities

    private fun executeAndGetTraceState(isSampled: Boolean, vararg traceStates: String): String {
        val headerTypes = setOf(TracingHeaderType.DATADOG, TracingHeaderType.TRACECONTEXT)
        GlobalDatadogTracer.registerIfAbsent(
            DatadogTracing.newTracerBuilder(stubSdkCore)
                .withTracingHeadersTypes(headerTypes)
                .build()
        )
        val client = OkHttpClient.Builder()
            .addInterceptor(
                TracingInterceptor.Builder(mapOf(mockServer.hostName to headerTypes))
                    .setTraceContextInjection(TraceContextInjection.ALL)
                    .setSdkInstanceName(stubSdkCore.name)
                    .build()
            )
            .build()
        val headers = Headers.Builder()
            .add(HEADER_TRACEPARENT, "00-$fakeTraceId-$fakeParentId-${if (isSampled) "01" else "00"}")
            .apply { traceStates.forEach { addUnsafeNonAscii(HEADER_TRACESTATE, it) } }
            .build()
        val request = Request.Builder()
            .url(mockServer.url("/"))
            .headers(headers)
            .build()

        client.newCall(request).execute().close()

        return mockServer.takeRequest().headers.values(HEADER_TRACESTATE).single()
    }

    // endregion

    companion object {
        private const val HEADER_TRACEPARENT = "traceparent"
        private const val HEADER_TRACESTATE = "tracestate"
    }
}
