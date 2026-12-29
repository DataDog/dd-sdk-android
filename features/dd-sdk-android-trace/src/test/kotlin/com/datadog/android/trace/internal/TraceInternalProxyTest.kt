/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.trace.internal

import com.datadog.android.trace.ApmNetworkInstrumentationConfiguration
import com.datadog.android.trace.TracingHeaderType
import com.datadog.android.trace.api.tracer.DatadogTracer
import com.datadog.android.utils.forge.Configurator
import com.datadog.trace.core.propagation.W3CHttpCodec
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.mock
import org.mockito.quality.Strictness

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(Configurator::class)
internal class TraceInternalProxyTest {

    @Mock
    lateinit var mockCustomTracer: DatadogTracer

    private lateinit var fakeTracedHosts: Map<String, Set<TracingHeaderType>>

    @StringForgery
    lateinit var fakeInstrumentationName: String

    @BeforeEach
    fun `set up`(forge: Forge) {
        fakeTracedHosts = forge.aMap {
            aStringMatching("[a-z]+\\.[a-z]{2,3}") to forge.aList {
                aValueFrom(TracingHeaderType::class.java)
            }.toSet()
        }
    }

    @Test
    fun `M build TracingInstrumentation W createApmNetworkInstrumentation()`() {
        // Given
        val builder = ApmNetworkInstrumentationConfiguration(fakeTracedHosts)

        // When
        val result: ApmNetworkInstrumentation = _TraceInternalProxy.createApmNetworkInstrumentation(
            fakeInstrumentationName,
            builder
        )

        // Then
        assertThat(result).isNotNull
        assertThat(result.sdkInstanceName).isNull()
        assertThat(result.traceOrigin).isNull()
    }

    @Test
    fun `M build TracingInstrumentation with configured values W createApmNetworkInstrumentation()`(
        @StringForgery fakeSdkInstanceName: String,
        @StringForgery fakeTraceOrigin: String
    ) {
        // Given
        val builder = ApmNetworkInstrumentationConfiguration(fakeTracedHosts)
            .setSdkInstanceName(fakeSdkInstanceName)
            .setTraceOrigin(fakeTraceOrigin)

        // When
        val result: ApmNetworkInstrumentation =
            _TraceInternalProxy.createApmNetworkInstrumentation(
                fakeInstrumentationName,
                builder
            )

        // Then
        assertThat(result).isNotNull
        assertThat(result.sdkInstanceName).isEqualTo(fakeSdkInstanceName)
        assertThat(result.traceOrigin).isEqualTo(fakeTraceOrigin)
    }

    @Test
    fun `M return false W isDefaultTracer() {custom tracer}`() {
        assertThat(_TraceInternalProxy.isDefaultTracer(mockCustomTracer)).isFalse()
    }

    @Test
    fun `M return true W isDefaultTracer() {SDK DatadogTracerAdapter}`() {
        val sdkTracer: DatadogTracer = mock<DatadogTracerAdapter>()

        assertThat(_TraceInternalProxy.isDefaultTracer(sdkTracer)).isTrue()
    }

    @Test
    fun `M keep other vendors in order W mergeTraceState() {same trace}`(
        @StringForgery(regex = "[a-f0-9]{32}") fakeTraceId: String
    ) {
        // Given
        val fakeHeaders = mapOf(
            "TraceParent" to listOf("00-$fakeTraceId-b7ad6b7169203331-00"),
            "TraceState" to listOf("v1=a, dd=s:1;o:old", ",v2=b")
        )

        // When
        val result = _TraceInternalProxy.mergeTraceState(FAKE_DATADOG_MEMBER, fakeHeaders, fakeTraceId)

        // Then
        assertThat(result).isEqualTo("$FAKE_DATADOG_MEMBER,v1=a,v2=b")
    }

    @Test
    fun `M drop last members W mergeTraceState() {too many members}`(
        @StringForgery(regex = "[a-f0-9]{32}") fakeTraceId: String
    ) {
        // Given
        val fakeMembers = List(_TraceInternalProxy.W3C_TRACE_STATE_MAX_MEMBERS) { "v$it=a" }
        val fakeHeaders = mapOf(
            W3CHttpCodec.TRACE_PARENT_KEY to listOf("00-$fakeTraceId-b7ad6b7169203331-00"),
            W3CHttpCodec.TRACE_STATE_KEY to listOf(fakeMembers.joinToString(","))
        )

        // When
        val result = _TraceInternalProxy.mergeTraceState(FAKE_DATADOG_MEMBER, fakeHeaders, fakeTraceId)

        // Then
        assertThat(result.split(",")).isEqualTo(listOf(FAKE_DATADOG_MEMBER) + fakeMembers.dropLast(1))
    }

    @Test
    fun `M return only Datadog member W mergeTraceState() {different trace}`(
        @StringForgery(regex = "a[a-f0-9]{31}") fakeTraceId: String,
        @StringForgery(regex = "b[a-f0-9]{31}") fakeOtherTraceId: String
    ) {
        // Given
        val fakeHeaders = mapOf(
            W3CHttpCodec.TRACE_PARENT_KEY to listOf("00-$fakeOtherTraceId-b7ad6b7169203331-00"),
            W3CHttpCodec.TRACE_STATE_KEY to listOf("v1=a")
        )

        // When
        val result = _TraceInternalProxy.mergeTraceState(FAKE_DATADOG_MEMBER, fakeHeaders, fakeTraceId)

        // Then
        assertThat(result).isEqualTo(FAKE_DATADOG_MEMBER)
    }

    @Test
    fun `M return only Datadog member W mergeTraceState() {no traceparent}`(
        @StringForgery(regex = "[a-f0-9]{32}") fakeTraceId: String
    ) {
        // Given
        val fakeHeaders = mapOf(W3CHttpCodec.TRACE_STATE_KEY to listOf("v1=a"))

        // When
        val result = _TraceInternalProxy.mergeTraceState(FAKE_DATADOG_MEMBER, fakeHeaders, fakeTraceId)

        // Then
        assertThat(result).isEqualTo(FAKE_DATADOG_MEMBER)
    }

    @Test
    fun `M return only Datadog member W mergeTraceState() {several traceparent values}`(
        @StringForgery(regex = "[a-f0-9]{32}") fakeTraceId: String
    ) {
        // Given
        val fakeTraceParent = "00-$fakeTraceId-b7ad6b7169203331-00"
        val fakeHeaders = mapOf(
            W3CHttpCodec.TRACE_PARENT_KEY to listOf(fakeTraceParent, fakeTraceParent),
            W3CHttpCodec.TRACE_STATE_KEY to listOf("v1=a")
        )

        // When
        val result = _TraceInternalProxy.mergeTraceState(FAKE_DATADOG_MEMBER, fakeHeaders, fakeTraceId)

        // Then
        assertThat(result).isEqualTo(FAKE_DATADOG_MEMBER)
    }

    @ParameterizedTest
    @ValueSource(strings = ["v2=\u00e9", "BAD KEY=b", "v2"])
    fun `M return only Datadog member W mergeTraceState() {invalid member}`(
        fakeInvalidMember: String,
        @StringForgery(regex = "[a-f0-9]{32}") fakeTraceId: String
    ) {
        // Given
        val fakeHeaders = mapOf(
            W3CHttpCodec.TRACE_PARENT_KEY to listOf("00-$fakeTraceId-b7ad6b7169203331-00"),
            W3CHttpCodec.TRACE_STATE_KEY to listOf("v1=a", fakeInvalidMember)
        )

        // When
        val result = _TraceInternalProxy.mergeTraceState(FAKE_DATADOG_MEMBER, fakeHeaders, fakeTraceId)

        // Then
        assertThat(result).isEqualTo(FAKE_DATADOG_MEMBER)
    }

    companion object {
        private const val FAKE_DATADOG_MEMBER = "dd=p:00f067aa0ba902b7;s:0"
    }
}
