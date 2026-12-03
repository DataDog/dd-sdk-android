/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.profiling.internal.trigger

import com.datadog.android.internal.profiling.ProfilingRumContext
import com.datadog.android.profiling.forge.Configurator
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mockito
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(Configurator::class)
internal class PendingOomGatingEventTest {

    @Test
    fun `M preserve every field W toJson() then fromJson()`(
        @StringForgery fakeRumErrorId: String,
        @LongForgery fakeTimestampMs: Long,
        @Forgery fakeRumContext: ProfilingRumContext,
        @LongForgery fakeBootNtpOffsetNs: Long
    ) {
        // Given
        val original = PendingOomGatingEvent(
            rumErrorId = fakeRumErrorId,
            timestampMs = fakeTimestampMs,
            rumContext = fakeRumContext,
            bootNtpOffsetNs = fakeBootNtpOffsetNs
        )

        // When
        val restored = PendingOomGatingEvent.fromJson(original.toJson())

        // Then
        assertThat(restored).isEqualTo(original)
    }

    @Test
    fun `M read the documented wire format W fromJson()`(
        @StringForgery fakeErrorId: String,
        @LongForgery fakeTimestampMs: Long,
        @StringForgery fakeApplicationId: String,
        @StringForgery fakeSessionId: String,
        @StringForgery fakeViewId: String,
        @StringForgery fakeViewName: String,
        @LongForgery fakeBootNtpOffsetNs: Long
    ) {
        // Given
        // The gating event is written by the process that received it and read by
        // the one that eventually receives the deferred trigger result, so these key names are a
        // compatibility contract across an app launch.
        val serialized = """
            {
              "error_id": "$fakeErrorId",
              "timestamp": $fakeTimestampMs,
              "application_id": "$fakeApplicationId",
              "session_id": "$fakeSessionId",
              "view_id": "$fakeViewId",
              "view_name": "$fakeViewName",
              "boot_ntp": $fakeBootNtpOffsetNs
            }
        """.trimIndent()

        // When
        val restored = PendingOomGatingEvent.fromJson(serialized)

        // Then
        assertThat(restored).isEqualTo(
            PendingOomGatingEvent(
                rumErrorId = fakeErrorId,
                timestampMs = fakeTimestampMs,
                rumContext = ProfilingRumContext(
                    applicationId = fakeApplicationId,
                    sessionId = fakeSessionId,
                    viewId = fakeViewId,
                    viewName = fakeViewName
                ),
                bootNtpOffsetNs = fakeBootNtpOffsetNs
            )
        )
    }

    @Test
    fun `M keep the view absent W toJson() then fromJson() {no view in rum context}`(
        @StringForgery fakeRumErrorId: String,
        @LongForgery fakeTimestampMs: Long,
        @StringForgery fakeApplicationId: String,
        @StringForgery fakeSessionId: String,
        @LongForgery fakeBootNtpOffsetNs: Long
    ) {
        // Given
        val original = PendingOomGatingEvent(
            rumErrorId = fakeRumErrorId,
            timestampMs = fakeTimestampMs,
            rumContext = ProfilingRumContext(
                applicationId = fakeApplicationId,
                sessionId = fakeSessionId,
                viewId = null,
                viewName = null
            ),
            bootNtpOffsetNs = fakeBootNtpOffsetNs
        )

        // When
        val restored = PendingOomGatingEvent.fromJson(original.toJson())

        // Then
        assertThat(restored?.rumContext?.viewId).isNull()
        assertThat(restored?.rumContext?.viewName).isNull()
    }

    @Test
    fun `M return null W fromJson() {not json}`(
        @StringForgery fakeRaw: String
    ) {
        // When
        val restored = PendingOomGatingEvent.fromJson(fakeRaw)

        // Then
        assertThat(restored).isNull()
    }

    @Test
    fun `M return null W fromJson() {mandatory field missing}`(
        @LongForgery fakeBootNtpOffsetNs: Long
    ) {
        // Given
        val serialized = """
            {
              "timestamp": 1700000000000,
              "application_id": "app-1",
              "session_id": "sess-1",
              "boot_ntp": $fakeBootNtpOffsetNs
            }
        """.trimIndent()

        // When
        val restored = PendingOomGatingEvent.fromJson(serialized)

        // Then
        assertThat(restored).isNull()
    }

    @Test
    fun `M return null W fromJson() {timestamp is not a number}`(
        @LongForgery fakeBootNtpOffsetNs: Long
    ) {
        // Given
        val serialized = """
            {
              "error_id": "err-1",
              "timestamp": "not-a-number",
              "application_id": "app-1",
              "session_id": "sess-1",
              "boot_ntp": $fakeBootNtpOffsetNs
            }
        """.trimIndent()

        // When
        val restored = PendingOomGatingEvent.fromJson(serialized)

        // Then
        assertThat(restored).isNull()
    }

    @Test
    fun `M return null W fromJson() {boot ntp offset missing}`(
        @StringForgery fakeErrorId: String,
        @LongForgery fakeTimestampMs: Long,
        @StringForgery fakeApplicationId: String,
        @StringForgery fakeSessionId: String
    ) {
        // Given
        val serialized = """
            {
              "error_id": "$fakeErrorId",
              "timestamp": $fakeTimestampMs,
              "application_id": "$fakeApplicationId",
              "session_id": "$fakeSessionId"
            }
        """.trimIndent()

        // When
        val restored = PendingOomGatingEvent.fromJson(serialized)

        // Then
        assertThat(restored).isNull()
    }

    @Test
    fun `M return null W fromJson() {malformed json}`(
        @Forgery fakeGatingEvent: PendingOomGatingEvent
    ) {
        // Given
        val serialized = fakeGatingEvent.toJson()
        val truncated = serialized.substring(0, serialized.length / 2)

        // When
        val restored = PendingOomGatingEvent.fromJson(truncated)

        // Then
        assertThat(restored).isNull()
    }

    @Test
    fun `M return null W fromJson() {string field has unexpected json type}`(
        @Forgery fakeGatingEvent: PendingOomGatingEvent,
        forge: Forge
    ) {
        // Given
        val wrongValue: JsonElement = forge.anElementFrom(
            JsonNull.INSTANCE,
            JsonObject(),
            JsonArray(),
            JsonPrimitive(forge.aLong()),
            JsonPrimitive(forge.aBool())
        )
        val json = JsonParser.parseString(fakeGatingEvent.toJson()).asJsonObject
        json.add(PendingOomGatingEvent.KEY_ERROR_ID, wrongValue)

        // When
        val restored = PendingOomGatingEvent.fromJson(json.toString())

        // Then
        assertThat(restored).isNull()
    }

    @Test
    fun `M return null W fromJson() {long field has unexpected json type}`(
        @Forgery fakeGatingEvent: PendingOomGatingEvent,
        forge: Forge
    ) {
        // Given
        val wrongValue: JsonElement = forge.anElementFrom(
            JsonNull.INSTANCE,
            JsonObject(),
            JsonArray(),
            JsonPrimitive(forge.anAlphabeticalString()),
            JsonPrimitive(forge.aBool())
        )
        val json = JsonParser.parseString(fakeGatingEvent.toJson()).asJsonObject
        json.add(PendingOomGatingEvent.KEY_TIMESTAMP, wrongValue)

        // When
        val restored = PendingOomGatingEvent.fromJson(json.toString())

        // Then
        assertThat(restored).isNull()
    }

    @Test
    fun `M propagate fatal error W fromJson() {fatal VM error}`(
        @StringForgery fakeRaw: String,
        forge: Forge
    ) {
        // Given
        @Suppress("DEPRECATION")
        val fakeError: Error = forge.anElementFrom(
            OutOfMemoryError(forge.anAlphabeticalString()),
            StackOverflowError(forge.anAlphabeticalString()),
            ThreadDeath()
        )
        Mockito.mockStatic(JsonParser::class.java).use { mockedParser ->
            mockedParser.`when`<JsonElement> { JsonParser.parseString(fakeRaw) }.thenThrow(fakeError)

            // When / Then
            assertThatThrownBy { PendingOomGatingEvent.fromJson(fakeRaw) }
                .isSameAs(fakeError)
        }
    }
}
