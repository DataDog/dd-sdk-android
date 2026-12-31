/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.webview.internal

import com.datadog.android.api.InternalLogger
import com.datadog.android.utils.forge.Configurator
import com.datadog.android.utils.verifyLog
import com.datadog.android.webview.internal.log.WebViewLogEventConsumer
import com.datadog.android.webview.internal.profiling.WebViewProfilingEventConsumer
import com.datadog.android.webview.internal.replay.WebViewReplayEventConsumer
import com.datadog.android.webview.internal.rum.WebViewRumEventConsumer
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.quality.Strictness
import java.util.Locale.US

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(Configurator::class)
internal class MixedWebViewEventConsumerTest {

    lateinit var testedWebViewEventConsumer: MixedWebViewEventConsumer

    @Mock
    lateinit var mockRumEventConsumer: WebViewRumEventConsumer

    @Mock
    lateinit var mockLogsEventConsumer: WebViewLogEventConsumer

    @Mock
    lateinit var mockReplayEventConsumer: WebViewReplayEventConsumer

    @Mock
    lateinit var mockProfilingEventConsumer: WebViewProfilingEventConsumer

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @BeforeEach
    fun `set up`() {
        testedWebViewEventConsumer = MixedWebViewEventConsumer(
            mockRumEventConsumer,
            mockReplayEventConsumer,
            mockLogsEventConsumer,
            mockProfilingEventConsumer,
            mockInternalLogger
        )
    }

    // region Unit Tests

    @Test
    fun `M delegate to RumEventConsumer W consume() { when RUM eventType }`(forge: Forge) {
        // Given
        val fakeBundledEvent = forge.getForgery<JsonObject>()
        val fakeRumEventType = forge.anElementFrom(WebViewRumEventConsumer.RUM_EVENT_TYPES)
        val fakeWebEvent = bundleWebEvent(fakeBundledEvent, fakeRumEventType)

        // When
        testedWebViewEventConsumer.consume(fakeWebEvent.toString())

        // Then
        argumentCaptor<JsonObject> {
            verify(mockRumEventConsumer).consume(capture())
            // toString call because of how Gson is comparing Float/Double vs LazilyParsedNumber
            // for JsonPrimitive https://github.com/google/gson/issues/1864
            assertThat(firstValue.toString()).isEqualTo(fakeBundledEvent.toString())
        }
    }

    @Test
    fun `M delegate to LogsEventConsumer W consume() { LOG eventType }`(forge: Forge) {
        // Given
        val fakeBundledEvent = forge.getForgery<JsonObject>()
        val fakeLogEventType = forge.anElementFrom(WebViewLogEventConsumer.LOG_EVENT_TYPES)
        val fakeWebEvent = bundleWebEvent(fakeBundledEvent, fakeLogEventType)

        // When
        testedWebViewEventConsumer.consume(fakeWebEvent.toString())

        // Then
        argumentCaptor<Pair<JsonObject, String>> {
            verify(mockLogsEventConsumer).consume(capture())
            // toString call because of how Gson is comparing Float/Double vs LazilyParsedNumber
            // for JsonPrimitive https://github.com/google/gson/issues/1864
            assertThat(firstValue.first.toString()).isEqualTo(fakeBundledEvent.toString())
            assertThat(firstValue.second).isEqualTo(fakeLogEventType)
        }
    }

    @Test
    fun `M delegate to ReplayEventConsumer W consume() { REPLAY eventType }`(forge: Forge) {
        // Given
        val fakeBundledEvent = forge.getForgery<JsonObject>()
        val fakeReplayEventType = forge.anElementFrom(WebViewReplayEventConsumer.REPLAY_EVENT_TYPES)
        val fakeWebEvent = bundleWebEvent(fakeBundledEvent, fakeReplayEventType)

        // When
        testedWebViewEventConsumer.consume(fakeWebEvent.toString())

        // Then
        argumentCaptor<JsonObject> {
            verify(mockReplayEventConsumer).consume(capture())
            // toString call because of how Gson is comparing Float/Double vs LazilyParsedNumber
            // for JsonPrimitive https://github.com/google/gson/issues/1864
            assertThat(firstValue.toString()).isEqualTo(fakeWebEvent.toString())
        }
    }

    @Test
    fun `M delegate to ProfilingEventConsumer W consume() { PROFILING eventType }`(forge: Forge) {
        // Given
        val fakeBundledEvent = forge.getForgery<JsonObject>()
        val fakeProfilingEventType = forge.anElementFrom(WebViewProfilingEventConsumer.PROFILING_EVENT_TYPES)
        val fakeWebEvent = bundleWebEvent(fakeBundledEvent, fakeProfilingEventType)

        // When
        testedWebViewEventConsumer.consume(fakeWebEvent.toString())

        // Then
        argumentCaptor<JsonObject> {
            verify(mockProfilingEventConsumer).consume(capture())
            // toString call because of how Gson is comparing Float/Double vs LazilyParsedNumber
            // for JsonPrimitive https://github.com/google/gson/issues/1864
            assertThat(firstValue.toString()).isEqualTo(fakeBundledEvent.toString())
        }
    }

    @Test
    fun `M do nothing W consume() { unknown event type }`(forge: Forge) {
        // Given
        val fakeBundledEvent = forge.getForgery<JsonObject>()
        val fakeUnknownEventType = forgeUnknownEventType(forge)
        val fakeWebEvent = bundleWebEvent(fakeBundledEvent, fakeUnknownEventType)

        // When
        testedWebViewEventConsumer.consume(fakeWebEvent.toString())

        // Then
        verifyNoInteractions(
            mockLogsEventConsumer,
            mockRumEventConsumer,
            mockReplayEventConsumer,
            mockProfilingEventConsumer
        )
    }

    @Test
    fun `M log internal error event W consume() { unknown event type }`(forge: Forge) {
        // Given
        val fakeBundledEvent = forge.getForgery<JsonObject>()
        val fakeUnknownEventType = forgeUnknownEventType(forge)
        val fakeWebEvent = bundleWebEvent(fakeBundledEvent, fakeUnknownEventType)

        // When
        testedWebViewEventConsumer.consume(fakeWebEvent.toString())

        // Then
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            InternalLogger.Target.MAINTAINER,
            MixedWebViewEventConsumer.WRONG_EVENT_TYPE_ERROR_MESSAGE.format(
                US,
                fakeUnknownEventType
            )
        )
    }

    @Test
    fun `M do nothing W consume() { no event type }`(forge: Forge) {
        // Given
        val fakeBundledEvent = forge.getForgery<JsonObject>()
        val fakeWebEvent = bundleWebEvent(fakeBundledEvent, null)

        // When
        testedWebViewEventConsumer.consume(fakeWebEvent.toString())

        // Then
        verifyNoInteractions(mockLogsEventConsumer)
        verifyNoInteractions(mockRumEventConsumer)
    }

    @Test
    fun `M log internal error event W consume() { no event type }`(forge: Forge) {
        // Given
        val fakeBundledEvent = forge.getForgery<JsonObject>()
        val fakeWebEvent = bundleWebEvent(fakeBundledEvent, null)

        // When
        testedWebViewEventConsumer.consume(fakeWebEvent.toString())

        // Then
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            listOf(InternalLogger.Target.MAINTAINER, InternalLogger.Target.TELEMETRY),
            MixedWebViewEventConsumer.WEB_EVENT_MISSING_TYPE_ERROR_MESSAGE,
            onlyOnce = true,
            additionalProperties = mapOf(
                MixedWebViewEventConsumer.EVENT_KEYS_TELEMETRY_KEY to fakeWebEvent.keySet().joinToString()
            )
        )
    }

    @Test
    fun `M do nothing W consume() { no event }`(forge: Forge) {
        // Given
        val fakeEventType = forge.anAlphabeticalString()
        val fakeWebEvent = bundleWebEvent(null, fakeEventType)

        // When
        testedWebViewEventConsumer.consume(fakeWebEvent.toString())

        // Then
        verifyNoInteractions(mockLogsEventConsumer)
        verifyNoInteractions(mockRumEventConsumer)
    }

    @Test
    fun `M log internal error event W consume() { no event }`(forge: Forge) {
        // Given
        val fakeEventType = forge.anAlphabeticalString()
        val fakeWebEvent = bundleWebEvent(null, fakeEventType)

        // When
        testedWebViewEventConsumer.consume(fakeWebEvent.toString())

        // Then
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            targets = listOf(InternalLogger.Target.MAINTAINER, InternalLogger.Target.TELEMETRY),
            MixedWebViewEventConsumer.WEB_EVENT_MISSING_WRAPPED_EVENT,
            onlyOnce = true,
            additionalProperties = mapOf(
                MixedWebViewEventConsumer.EVENT_KEYS_TELEMETRY_KEY to fakeWebEvent.keySet().joinToString()
            )
        )
    }

    @Test
    fun `M do nothing W consume(){ bad json format }`(forge: Forge) {
        // Given
        val fakeBundledEvent = forge.getForgery<JsonObject>()
        var fakeEventType = forge.anAlphabeticalString()
        while (fakeEventType == MixedWebViewEventConsumer.LOG_EVENT_TYPE) {
            fakeEventType = forge.anAlphabeticalString()
        }
        val fakeWebEvent = bundleWebEvent(fakeBundledEvent, fakeEventType)
        val fakeBadJsonFormatEvent = fakeWebEvent.toString() + forge.anAlphabeticalString()

        // When
        testedWebViewEventConsumer.consume(fakeBadJsonFormatEvent)

        // Then
        verifyNoInteractions(mockLogsEventConsumer)
        verifyNoInteractions(mockRumEventConsumer)
    }

    @Test
    fun `M log internal error W consume(){ bad json format }`(forge: Forge) {
        // Given
        val fakeBundledEvent = forge.getForgery<JsonObject>()
        var fakeEventType = forge.anAlphabeticalString()
        while (fakeEventType == MixedWebViewEventConsumer.LOG_EVENT_TYPE) {
            fakeEventType = forge.anAlphabeticalString()
        }
        val fakeWebEvent = bundleWebEvent(fakeBundledEvent, fakeEventType)
        val fakeBadJsonFormatEvent = fakeWebEvent.toString() + forge.anAlphabeticalString()

        // When
        testedWebViewEventConsumer.consume(fakeBadJsonFormatEvent)

        // Then
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            listOf(InternalLogger.Target.MAINTAINER, InternalLogger.Target.TELEMETRY),
            MixedWebViewEventConsumer.WEB_EVENT_PARSING_ERROR_MESSAGE,
            JsonParseException::class.java,
            onlyOnce = true,
            additionalProperties = mapOf(
                MixedWebViewEventConsumer.EVENT_SIZE_TELEMETRY_KEY to fakeBadJsonFormatEvent.length
            )
        )
    }

    @Test
    fun `M log internal error W consume() { web event is not an object }`(forge: Forge) {
        // Given
        val fakeWebEvent = JsonArray().apply { add(forge.anAlphabeticalString()) }.toString()

        // When
        testedWebViewEventConsumer.consume(fakeWebEvent)

        // Then
        verifyParsingErrorLogged(fakeWebEvent, IllegalStateException::class.java)
    }

    @Test
    fun `M log internal error W consume() { event type is not a string }`(forge: Forge) {
        // Given
        val fakeWebEvent = bundleWebEvent(forge.getForgery<JsonObject>(), null)
        fakeWebEvent.add(MixedWebViewEventConsumer.EVENT_TYPE_KEY, forge.getForgery<JsonObject>())

        // When
        testedWebViewEventConsumer.consume(fakeWebEvent.toString())

        // Then
        verifyParsingErrorLogged(fakeWebEvent.toString(), UnsupportedOperationException::class.java)
    }

    @Test
    fun `M log internal error W consume() { wrapped event is not an object }`(forge: Forge) {
        // Given
        val fakeEventType = forge.anElementFrom(WebViewRumEventConsumer.RUM_EVENT_TYPES)
        val fakeWebEvent = bundleWebEvent(null, fakeEventType)
        fakeWebEvent.add(MixedWebViewEventConsumer.EVENT_KEY, JsonArray().apply { add(forge.anInt()) })

        // When
        testedWebViewEventConsumer.consume(fakeWebEvent.toString())

        // Then
        verifyParsingErrorLogged(fakeWebEvent.toString(), IllegalStateException::class.java)
    }

    // endregion

    // region Internal

    private fun forgeUnknownEventType(forge: Forge): String {
        val knownEventTypes = WebViewRumEventConsumer.RUM_EVENT_TYPES +
            WebViewLogEventConsumer.LOG_EVENT_TYPES +
            WebViewReplayEventConsumer.REPLAY_EVENT_TYPES +
            WebViewProfilingEventConsumer.PROFILING_EVENT_TYPES
        var fakeUnknownEventType = forge.anAlphabeticalString()
        while (fakeUnknownEventType in knownEventTypes) {
            fakeUnknownEventType = forge.anAlphabeticalString()
        }
        return fakeUnknownEventType
    }

    private fun bundleWebEvent(
        fakeBundledEvent: JsonObject?,
        eventType: String?
    ): JsonObject {
        val fakeWebEvent = JsonObject()
        fakeBundledEvent?.let {
            fakeWebEvent.add(MixedWebViewEventConsumer.EVENT_KEY, it)
        }
        eventType?.let {
            fakeWebEvent.addProperty(MixedWebViewEventConsumer.EVENT_TYPE_KEY, it)
        }
        return fakeWebEvent
    }

    private fun verifyParsingErrorLogged(fakeWebEvent: String, throwableClass: Class<out Throwable>) {
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            listOf(InternalLogger.Target.MAINTAINER, InternalLogger.Target.TELEMETRY),
            MixedWebViewEventConsumer.WEB_EVENT_PARSING_ERROR_MESSAGE,
            throwableClass,
            onlyOnce = true,
            additionalProperties = mapOf(MixedWebViewEventConsumer.EVENT_SIZE_TELEMETRY_KEY to fakeWebEvent.length)
        )
        verifyNoInteractions(
            mockRumEventConsumer,
            mockLogsEventConsumer,
            mockReplayEventConsumer,
            mockProfilingEventConsumer
        )
    }

    // endregion
}
