/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.webview.internal.profiling

import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.rum.RumContext
import com.datadog.android.utils.forge.Configurator
import com.datadog.android.utils.verifyLog
import com.google.gson.JsonArray
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.quality.Strictness

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(Configurator::class)
internal class WebViewProfilingEventMapperTest {

    private lateinit var testedMapper: WebViewProfilingEventMapper

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @Forgery
    lateinit var fakeRumContext: RumContext

    @BeforeEach
    fun `set up`() {
        testedMapper = WebViewProfilingEventMapper(mockInternalLogger)
    }

    @Test
    fun `M replace application and session ids and preserve other fields W mapEvent()`(
        @StringForgery fakeBrowserAppId: String,
        @StringForgery fakeBrowserSessionId: String,
        @StringForgery fakeExtraAppField: String,
        @StringForgery fakeExtraSessionField: String,
        @LongForgery fakeClockDrift: Long,
        @Forgery fakeTrace: JsonObject
    ) {
        // Given
        val expectedTrace = fakeTrace.deepCopy()
        val fakeProfile = JsonObject().apply {
            add(
                WebViewProfilingEventMapper.APPLICATION_KEY_NAME,
                JsonObject().apply {
                    addProperty(WebViewProfilingEventMapper.ID_KEY_NAME, fakeBrowserAppId)
                    addProperty("extra_app_key", fakeExtraAppField)
                }
            )
            add(
                WebViewProfilingEventMapper.SESSION_KEY_NAME,
                JsonObject().apply {
                    addProperty(WebViewProfilingEventMapper.ID_KEY_NAME, fakeBrowserSessionId)
                    addProperty("extra_session_key", fakeExtraSessionField)
                }
            )
            add(
                "_dd",
                JsonObject().apply {
                    addProperty("clock_drift", fakeClockDrift)
                }
            )
        }
        val fakeWrappedEvent = JsonObject().apply {
            add(WebViewProfilingEventMapper.PROFILE_KEY_NAME, fakeProfile)
            add(WebViewProfilingEventMapper.TRACE_KEY_NAME, fakeTrace)
        }

        // When
        val mapped = testedMapper.mapEvent(fakeWrappedEvent, fakeRumContext)

        // Then
        val result = checkNotNull(mapped) { "Expected a mapped WebViewProfileEvent" }
        val mappedApplication = result.profile.getAsJsonObject(WebViewProfilingEventMapper.APPLICATION_KEY_NAME)
        val mappedSession = result.profile.getAsJsonObject(WebViewProfilingEventMapper.SESSION_KEY_NAME)
        assertThat(mappedApplication.get(WebViewProfilingEventMapper.ID_KEY_NAME).asString)
            .isEqualTo(fakeRumContext.applicationId)
        assertThat(mappedApplication.get("extra_app_key").asString)
            .isEqualTo(fakeExtraAppField)
        assertThat(mappedSession.get(WebViewProfilingEventMapper.ID_KEY_NAME).asString)
            .isEqualTo(fakeRumContext.sessionId)
        assertThat(mappedSession.get("extra_session_key").asString)
            .isEqualTo(fakeExtraSessionField)
        assertThat(result.profile.getAsJsonObject("_dd").get("clock_drift").asLong)
            .isEqualTo(fakeClockDrift)
        assertThat(result.trace.toString()).isEqualTo(expectedTrace.toString())
        verifyNoInteractions(mockInternalLogger)
    }

    @Test
    fun `M create application and session objects W mapEvent() { missing application and session }`(
        @Forgery fakeTrace: JsonObject
    ) {
        // Given
        val fakeWrappedEvent = JsonObject().apply {
            add(WebViewProfilingEventMapper.PROFILE_KEY_NAME, JsonObject())
            add(WebViewProfilingEventMapper.TRACE_KEY_NAME, fakeTrace)
        }

        // When
        val mapped = testedMapper.mapEvent(fakeWrappedEvent, fakeRumContext)

        // Then
        val result = checkNotNull(mapped) { "Expected a mapped WebViewProfileEvent" }
        assertThat(
            result.profile
                .getAsJsonObject(WebViewProfilingEventMapper.APPLICATION_KEY_NAME)
                .get(WebViewProfilingEventMapper.ID_KEY_NAME)
                .asString
        ).isEqualTo(fakeRumContext.applicationId)
        assertThat(
            result.profile
                .getAsJsonObject(WebViewProfilingEventMapper.SESSION_KEY_NAME)
                .get(WebViewProfilingEventMapper.ID_KEY_NAME)
                .asString
        ).isEqualTo(fakeRumContext.sessionId)
        verifyNoInteractions(mockInternalLogger)
    }

    @Test
    fun `M return null and log error W mapEvent() { missing profile }`(
        @Forgery fakeTrace: JsonObject
    ) {
        // Given
        val fakeWrappedEvent = JsonObject().apply {
            add(WebViewProfilingEventMapper.TRACE_KEY_NAME, fakeTrace)
        }

        // When
        val mapped = testedMapper.mapEvent(fakeWrappedEvent, fakeRumContext)

        // Then
        assertThat(mapped).isNull()
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            listOf(InternalLogger.Target.MAINTAINER, InternalLogger.Target.TELEMETRY),
            WebViewProfilingEventMapper.MISSING_PROFILE_ERROR_MESSAGE,
            onlyOnce = true
        )
    }

    @Test
    fun `M return null and log error W mapEvent() { profile is not a json object }`(
        @Forgery fakeTrace: JsonObject,
        forge: Forge
    ) {
        // Given
        val invalidProfile = forge.anElementFrom(
            JsonPrimitive(forge.aString()),
            JsonArray(),
            JsonNull.INSTANCE
        )
        val fakeWrappedEvent = JsonObject().apply {
            add(WebViewProfilingEventMapper.PROFILE_KEY_NAME, invalidProfile)
            add(WebViewProfilingEventMapper.TRACE_KEY_NAME, fakeTrace)
        }

        // When
        val mapped = testedMapper.mapEvent(fakeWrappedEvent, fakeRumContext)

        // Then
        assertThat(mapped).isNull()
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            listOf(InternalLogger.Target.MAINTAINER, InternalLogger.Target.TELEMETRY),
            WebViewProfilingEventMapper.MISSING_PROFILE_ERROR_MESSAGE,
            onlyOnce = true
        )
    }

    @Test
    fun `M return null and log error W mapEvent() { missing trace }`() {
        // Given
        val fakeWrappedEvent = JsonObject().apply {
            add(WebViewProfilingEventMapper.PROFILE_KEY_NAME, JsonObject())
        }

        // When
        val mapped = testedMapper.mapEvent(fakeWrappedEvent, fakeRumContext)

        // Then
        assertThat(mapped).isNull()
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            listOf(InternalLogger.Target.MAINTAINER, InternalLogger.Target.TELEMETRY),
            WebViewProfilingEventMapper.MISSING_TRACE_ERROR_MESSAGE,
            onlyOnce = true
        )
    }

    @Test
    fun `M return null and log error W mapEvent() { trace is not a json object }`(
        forge: Forge
    ) {
        // Given
        val invalidTrace = forge.anElementFrom(
            JsonPrimitive(forge.aString()),
            JsonArray(),
            JsonNull.INSTANCE
        )
        val fakeWrappedEvent = JsonObject().apply {
            add(WebViewProfilingEventMapper.PROFILE_KEY_NAME, JsonObject())
            add(WebViewProfilingEventMapper.TRACE_KEY_NAME, invalidTrace)
        }

        // When
        val mapped = testedMapper.mapEvent(fakeWrappedEvent, fakeRumContext)

        // Then
        assertThat(mapped).isNull()
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            listOf(InternalLogger.Target.MAINTAINER, InternalLogger.Target.TELEMETRY),
            WebViewProfilingEventMapper.MISSING_TRACE_ERROR_MESSAGE,
            onlyOnce = true
        )
    }

    @Test
    fun `M throw ClassCastException W mapEvent() { application or session is not a json object }`(
        @StringForgery fakeInvalidValue: String,
        @Forgery fakeTrace: JsonObject,
        forge: Forge
    ) {
        // Given
        val invalidKey = forge.anElementFrom(
            WebViewProfilingEventMapper.APPLICATION_KEY_NAME,
            WebViewProfilingEventMapper.SESSION_KEY_NAME
        )
        val fakeProfile = JsonObject().apply {
            addProperty(invalidKey, fakeInvalidValue)
        }
        val fakeWrappedEvent = JsonObject().apply {
            add(WebViewProfilingEventMapper.PROFILE_KEY_NAME, fakeProfile)
            add(WebViewProfilingEventMapper.TRACE_KEY_NAME, fakeTrace)
        }

        // When / Then
        assertThatThrownBy {
            testedMapper.mapEvent(fakeWrappedEvent, fakeRumContext)
        }.isInstanceOf(ClassCastException::class.java)
    }
}
