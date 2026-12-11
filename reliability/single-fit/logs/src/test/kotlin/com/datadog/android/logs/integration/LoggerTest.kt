/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.logs.integration

import android.util.Log
import com.datadog.android.api.context.NetworkInfo
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.StorageBackedFeature
import com.datadog.android.api.net.RequestExecutionContext
import com.datadog.android.api.storage.RawBatchEvent
import com.datadog.android.core.stub.StubSDKCore
import com.datadog.android.event.EventMapper
import com.datadog.android.internal.FeatureContextKeys
import com.datadog.android.internal.rum.RumContext
import com.datadog.android.log.LogAttributes
import com.datadog.android.log.LogLevel
import com.datadog.android.log.Logger
import com.datadog.android.log.Logs
import com.datadog.android.log.LogsConfiguration
import com.datadog.android.log.model.LogEvent
import com.datadog.android.logs.integration.tests.elmyr.LogsIntegrationForgeConfigurator
import com.datadog.android.tests.ktx.getString
import com.datadog.tools.unit.extensions.TestConfigurationExtension
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.FloatForgery
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.annotation.IntForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.data.Offset.offset
import org.junit.jupiter.api.AutoClose
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.RepeatedTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.mockito.Mockito.mockStatic
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness
import java.util.Locale

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class),
    ExtendWith(TestConfigurationExtension::class)
)
@ForgeConfiguration(LogsIntegrationForgeConfigurator::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LoggerTest {

    @AutoClose
    private lateinit var stubSdkCore: StubSDKCore

    @Forgery
    private lateinit var fakeExecutionContext: RequestExecutionContext

    @BeforeEach
    fun `set up`(forge: Forge) {
        stubSdkCore = StubSDKCore(forge)

        val fakeLogsConfiguration = LogsConfiguration.Builder().build()
        Logs.enable(fakeLogsConfiguration, stubSdkCore)
    }

    // region Feature Init

    @RepeatedTest(16)
    fun `M show Log feature enabled W Logs#enable()`() {
        // Given

        // When
        val result = Logs.isEnabled(stubSdkCore)

        // Then
        assertThat(result).isTrue()
    }

    // endregion

    // region RequestFactory

    @RepeatedTest(16)
    fun `M createRequest to core site W LogsConfiguration#Builder#useCustomEndpoint()`(
        @Forgery fakeBatch: List<RawBatchEvent>,
        @StringForgery fakeMetadata: String
    ) {
        // Given
        val expectedSite = stubSdkCore.getDatadogContext().site
        val expectedClientToken = stubSdkCore.getDatadogContext().clientToken
        val expectedSource = stubSdkCore.getDatadogContext().source
        val expectedSdkVersion = stubSdkCore.getDatadogContext().sdkVersion

        // When
        val logsFeature = stubSdkCore.getFeature(Feature.LOGS_FEATURE_NAME)?.unwrap<StorageBackedFeature>()
        val requestFactory = logsFeature?.requestFactory
        val request = requestFactory?.create(
            stubSdkCore.getDatadogContext(),
            fakeExecutionContext,
            fakeBatch,
            fakeMetadata.toByteArray()
        )

        // Then
        checkNotNull(request)
        assertThat(request.url).isEqualTo("${expectedSite.intakeEndpoint}/api/v2/logs?ddsource=$expectedSource")
        assertThat(request.headers).containsEntry("DD-API-KEY", expectedClientToken)
        assertThat(request.headers).containsEntry("DD-EVP-ORIGIN", expectedSource)
        assertThat(request.headers).containsEntry("DD-EVP-ORIGIN-VERSION", expectedSdkVersion)
        assertThat(request.contentType).isEqualTo("application/json")
    }

    @RepeatedTest(16)
    fun `M createRequest to custom endpoint W LogsConfiguration#Builder#useCustomEndpoint()`(
        @StringForgery fakeEndpoint: String,
        @Forgery fakeBatch: List<RawBatchEvent>,
        @StringForgery fakeMetadata: String
    ) {
        // Given
        val expectedClientToken = stubSdkCore.getDatadogContext().clientToken
        val expectedSource = stubSdkCore.getDatadogContext().source
        val expectedSdkVersion = stubSdkCore.getDatadogContext().sdkVersion
        val fakeLogsConfiguration = LogsConfiguration.Builder()
            .useCustomEndpoint(fakeEndpoint)
            .build()
        Logs.enable(fakeLogsConfiguration, stubSdkCore)

        // When
        val logsFeature = stubSdkCore.getFeature(Feature.LOGS_FEATURE_NAME)?.unwrap<StorageBackedFeature>()
        val requestFactory = logsFeature?.requestFactory
        val request = requestFactory?.create(
            stubSdkCore.getDatadogContext(),
            fakeExecutionContext,
            fakeBatch,
            fakeMetadata.toByteArray()
        )

        // Then
        checkNotNull(request)
        assertThat(request.url).isEqualTo("$fakeEndpoint?ddsource=$expectedSource")
        assertThat(request.headers).containsEntry("DD-API-KEY", expectedClientToken)
        assertThat(request.headers).containsEntry("DD-EVP-ORIGIN", expectedSource)
        assertThat(request.headers).containsEntry("DD-EVP-ORIGIN-VERSION", expectedSdkVersion)
        assertThat(request.contentType).isEqualTo("application/json")
    }

    // endregion

    // region Main functionality

    @RepeatedTest(16)
    fun `M send log with defaults W Logger#log()`(
        @StringForgery fakeMessage: String,
        @IntForgery(Log.VERBOSE, 10) fakeLevel: Int
    ) {
        // Given
        val logger = Logger.Builder(stubSdkCore).build()

        // When
        logger.log(fakeLevel, fakeMessage)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        assertThat(eventsWritten).hasSize(1)
        val event0 = JsonParser.parseString(eventsWritten[0].eventData) as JsonObject
        assertThat(event0.getString("ddtags")).contains("env:" + stubSdkCore.getDatadogContext().env)
        assertThat(event0.getString("ddtags")).contains("version:" + stubSdkCore.getDatadogContext().version)
        assertThat(event0.getString("ddtags")).contains("variant:" + stubSdkCore.getDatadogContext().variant)
        assertThat(event0.getString("ddtags")).contains("service:" + stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("service")).isEqualTo(stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("message")).isEqualTo(fakeMessage)
        assertThat(event0.getString("status")).isEqualTo(LEVEL_NAMES[fakeLevel])
    }

    @ParameterizedTest
    @MethodSource("logLevels")
    fun `M send typed severity W Logger#log()`(
        level: LogLevel,
        expectedStatus: String,
        @StringForgery nativeMessage: String,
        @StringForgery bridgeMessage: String,
        @StringForgery errorStack: String
    ) {
        // Given
        val testedLogger = Logger.Builder(stubSdkCore).build()

        // When
        testedLogger.log(level, nativeMessage)
        testedLogger.log(level, bridgeMessage, errorKind = null, errorMessage = null, errorStacktrace = errorStack)

        // Then
        val events = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME).map {
            JsonParser.parseString(it.eventData) as JsonObject
        }
        assertThat(events.map { it.getString("status") }).containsExactly(expectedStatus, expectedStatus)
        assertThat(events.map { it.getString("message") }).containsExactly(nativeMessage, bridgeMessage)
        assertThat(events[1].getString("error.stack")).isEqualTo(errorStack)
    }

    @ParameterizedTest
    @MethodSource("androidLogLevels")
    fun `M preserve Android severity and threshold W Logger#log()`(
        priority: Int,
        expectedStatus: String,
        @StringForgery nativeMessage: String,
        @StringForgery bridgeMessage: String
    ) {
        // Given
        val testedLogger = Logger.Builder(stubSdkCore).setRemoteLogThreshold(priority).build()

        // When
        testedLogger.log(priority, nativeMessage)
        testedLogger.log(priority, bridgeMessage, errorKind = null, errorMessage = null, errorStacktrace = null)

        // Then
        val events = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME).map {
            JsonParser.parseString(it.eventData) as JsonObject
        }
        assertThat(events.map { it.getString("status") }).containsExactly(expectedStatus, expectedStatus)
        assertThat(events.map { it.getString("message") }).containsExactly(nativeMessage, bridgeMessage)
    }

    @Test
    fun `M allow Trace W Logger#Builder#setRemoteLogThreshold(-1)`(@StringForgery fakeMessage: String) {
        // Given
        val testedLogger = Logger.Builder(stubSdkCore).setRemoteLogThreshold(-1).build()

        // When
        testedLogger.log(LogLevel.TRACE, fakeMessage)

        // Then
        val events = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        assertThat(events).hasSize(1)
        val event = JsonParser.parseString(events[0].eventData) as JsonObject
        assertThat(event.getString("status")).isEqualTo("trace")
    }

    @Test
    fun `M disable remote logs W Logger#Builder#setRemoteLogThreshold(Int MAX_VALUE)`(
        @StringForgery fakeMessage: String
    ) {
        // Given
        val testedLogger = Logger.Builder(stubSdkCore).setRemoteLogThreshold(Int.MAX_VALUE).build()

        // When
        testedLogger.log(LogLevel.EMERGENCY, fakeMessage)

        // Then
        assertThat(stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)).isEmpty()
    }

    @Test
    fun `M send Notice and Warn W the remote threshold is Notice`(
        @StringForgery infoMessage: String,
        @StringForgery noticeMessage: String,
        @StringForgery warnMessage: String
    ) {
        // Given
        val logger = Logger.Builder(stubSdkCore).setRemoteLogThreshold(LogLevel.NOTICE).build()

        // When
        logger.i(infoMessage)
        logger.notice(noticeMessage)
        logger.w(warnMessage)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        val statuses = eventsWritten.map {
            val event = JsonParser.parseString(it.eventData) as JsonObject
            event.getString("message") to event.getString("status")
        }
        assertThat(statuses).containsExactly(noticeMessage to "notice", warnMessage to "warn")
    }

    @Test
    fun `M drop Notice W the remote threshold is Warn`(
        @StringForgery noticeMessage: String,
        @StringForgery warnMessage: String
    ) {
        // Given
        val logger = Logger.Builder(stubSdkCore).setRemoteLogThreshold(LogLevel.WARN).build()

        // When
        logger.notice(noticeMessage)
        logger.w(warnMessage)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        assertThat(eventsWritten).hasSize(1)
        val event = JsonParser.parseString(eventsWritten[0].eventData) as JsonObject
        assertThat(event.getString("status")).isEqualTo("warn")
        assertThat(event.getString("message")).isEqualTo(warnMessage)
    }

    @Test
    fun `M preserve error details W logging Notice with error strings`(
        @StringForgery message: String,
        @StringForgery errorKind: String,
        @StringForgery errorMessage: String,
        @StringForgery errorStack: String
    ) {
        // Given
        val logger = Logger.Builder(stubSdkCore).build()

        // When
        logger.log(
            LogLevel.NOTICE,
            message,
            errorKind = errorKind,
            errorMessage = errorMessage,
            errorStacktrace = errorStack
        )

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        assertThat(eventsWritten).hasSize(1)
        val event = JsonParser.parseString(eventsWritten[0].eventData) as JsonObject
        assertThat(event.getString("status")).isEqualTo("notice")
        assertThat(event.getString("message")).isEqualTo(message)
        assertThat(event.getString("error.kind")).isEqualTo(errorKind)
        assertThat(event.getString("error.message")).isEqualTo(errorMessage)
        assertThat(event.getString("error.stack")).isEqualTo(errorStack)
    }

    @Test
    fun `M send verbose log with defaults W Logger#v()`(
        @StringForgery fakeMessage: String
    ) {
        // Given
        val logger = Logger.Builder(stubSdkCore).build()

        // When
        logger.v(fakeMessage)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        assertThat(eventsWritten).hasSize(1)
        val event0 = JsonParser.parseString(eventsWritten[0].eventData) as JsonObject
        assertThat(event0.getString("ddtags")).contains("env:" + stubSdkCore.getDatadogContext().env)
        assertThat(event0.getString("ddtags")).contains("version:" + stubSdkCore.getDatadogContext().version)
        assertThat(event0.getString("ddtags")).contains("variant:" + stubSdkCore.getDatadogContext().variant)
        assertThat(event0.getString("ddtags")).contains("service:" + stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("service")).isEqualTo(stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("message")).isEqualTo(fakeMessage)
        assertThat(event0.getString("status")).isEqualTo("trace")
    }

    @Test
    fun `M send debug log with defaults W Logger#d()`(
        @StringForgery fakeMessage: String
    ) {
        // Given
        val logger = Logger.Builder(stubSdkCore).build()

        // When
        logger.d(fakeMessage)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        assertThat(eventsWritten).hasSize(1)
        val event0 = JsonParser.parseString(eventsWritten[0].eventData) as JsonObject
        assertThat(event0.getString("ddtags")).contains("env:" + stubSdkCore.getDatadogContext().env)
        assertThat(event0.getString("ddtags")).contains("version:" + stubSdkCore.getDatadogContext().version)
        assertThat(event0.getString("ddtags")).contains("variant:" + stubSdkCore.getDatadogContext().variant)
        assertThat(event0.getString("ddtags")).contains("service:" + stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("service")).isEqualTo(stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("message")).isEqualTo(fakeMessage)
        assertThat(event0.getString("status")).isEqualTo("debug")
    }

    @Test
    fun `M send info log with defaults W Logger#i()`(
        @StringForgery fakeMessage: String
    ) {
        // Given
        val logger = Logger.Builder(stubSdkCore).build()

        // When
        logger.i(fakeMessage)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        assertThat(eventsWritten).hasSize(1)
        val event0 = JsonParser.parseString(eventsWritten[0].eventData) as JsonObject
        assertThat(event0.getString("ddtags")).contains("env:" + stubSdkCore.getDatadogContext().env)
        assertThat(event0.getString("ddtags")).contains("version:" + stubSdkCore.getDatadogContext().version)
        assertThat(event0.getString("ddtags")).contains("variant:" + stubSdkCore.getDatadogContext().variant)
        assertThat(event0.getString("ddtags")).contains("service:" + stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("service")).isEqualTo(stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("message")).isEqualTo(fakeMessage)
        assertThat(event0.getString("status")).isEqualTo("info")
    }

    @Test
    fun `M send warning log with defaults W Logger#w()`(
        @StringForgery fakeMessage: String
    ) {
        // Given
        val logger = Logger.Builder(stubSdkCore).build()

        // When
        logger.w(fakeMessage)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        assertThat(eventsWritten).hasSize(1)
        val event0 = JsonParser.parseString(eventsWritten[0].eventData) as JsonObject
        assertThat(event0.getString("ddtags")).contains("env:" + stubSdkCore.getDatadogContext().env)
        assertThat(event0.getString("ddtags")).contains("version:" + stubSdkCore.getDatadogContext().version)
        assertThat(event0.getString("ddtags")).contains("variant:" + stubSdkCore.getDatadogContext().variant)
        assertThat(event0.getString("ddtags")).contains("service:" + stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("service")).isEqualTo(stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("message")).isEqualTo(fakeMessage)
        assertThat(event0.getString("status")).isEqualTo("warn")
    }

    @Test
    fun `M send error log with defaults W Logger#e()`(
        @StringForgery fakeMessage: String
    ) {
        // Given
        val logger = Logger.Builder(stubSdkCore).build()

        // When
        logger.e(fakeMessage)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        assertThat(eventsWritten).hasSize(1)
        val event0 = JsonParser.parseString(eventsWritten[0].eventData) as JsonObject
        assertThat(event0.getString("ddtags")).contains("env:" + stubSdkCore.getDatadogContext().env)
        assertThat(event0.getString("ddtags")).contains("version:" + stubSdkCore.getDatadogContext().version)
        assertThat(event0.getString("ddtags")).contains("variant:" + stubSdkCore.getDatadogContext().variant)
        assertThat(event0.getString("ddtags")).contains("service:" + stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("service")).isEqualTo(stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("message")).isEqualTo(fakeMessage)
        assertThat(event0.getString("status")).isEqualTo("error")
    }

    @Test
    fun `M send assert log with defaults W Logger#wtf()`(
        @StringForgery fakeMessage: String
    ) {
        // Given
        val logger = Logger.Builder(stubSdkCore).build()

        // When
        logger.wtf(fakeMessage)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        assertThat(eventsWritten).hasSize(1)
        val event0 = JsonParser.parseString(eventsWritten[0].eventData) as JsonObject
        assertThat(event0.getString("ddtags")).contains("env:" + stubSdkCore.getDatadogContext().env)
        assertThat(event0.getString("ddtags")).contains("version:" + stubSdkCore.getDatadogContext().version)
        assertThat(event0.getString("ddtags")).contains("variant:" + stubSdkCore.getDatadogContext().variant)
        assertThat(event0.getString("ddtags")).contains("service:" + stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("service")).isEqualTo(stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("message")).isEqualTo(fakeMessage)
        assertThat(event0.getString("status")).isEqualTo("critical")
    }

    // endregion

    // region Builder

    @RepeatedTest(16)
    fun `M send log with custom service W Logger#Builder#setService() + Logger#log()`(
        @StringForgery fakeServiceName: String,
        @StringForgery fakeMessage: String,
        @IntForgery(Log.VERBOSE, 10) fakeLevel: Int
    ) {
        // Given
        val testedLogger = Logger.Builder(stubSdkCore).setService(fakeServiceName).build()

        // When
        testedLogger.log(fakeLevel, fakeMessage)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        assertThat(eventsWritten).hasSize(1)
        val event0 = JsonParser.parseString(eventsWritten[0].eventData) as JsonObject
        assertThat(event0.getString("ddtags")).contains("env:" + stubSdkCore.getDatadogContext().env)
        assertThat(event0.getString("ddtags")).contains("version:" + stubSdkCore.getDatadogContext().version)
        assertThat(event0.getString("ddtags")).contains("variant:" + stubSdkCore.getDatadogContext().variant)
        assertThat(event0.getString("ddtags")).contains("service:" + fakeServiceName.lowercase(Locale.US))
        assertThat(event0.getString("service")).isEqualTo(fakeServiceName)
        assertThat(event0.getString("message")).isEqualTo(fakeMessage)
        assertThat(event0.getString("status")).isEqualTo(LEVEL_NAMES[fakeLevel])
    }

    @RepeatedTest(16)
    fun `M send log with custom logger name W Logger#Builder#setName() + Logger#log()`(
        @StringForgery fakeLoggerName: String,
        @StringForgery fakeMessage: String,
        @IntForgery(Log.VERBOSE, 10) fakeLevel: Int
    ) {
        // Given
        val testedLogger = Logger.Builder(stubSdkCore).setName(fakeLoggerName).build()

        // When
        testedLogger.log(fakeLevel, fakeMessage)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        assertThat(eventsWritten).hasSize(1)
        val event0 = JsonParser.parseString(eventsWritten[0].eventData) as JsonObject
        assertThat(event0.getString("ddtags")).contains("env:" + stubSdkCore.getDatadogContext().env)
        assertThat(event0.getString("ddtags")).contains("version:" + stubSdkCore.getDatadogContext().version)
        assertThat(event0.getString("ddtags")).contains("variant:" + stubSdkCore.getDatadogContext().variant)
        assertThat(event0.getString("ddtags")).contains("service:" + stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("service")).isEqualTo(stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("message")).isEqualTo(fakeMessage)
        assertThat(event0.getString("status")).isEqualTo(LEVEL_NAMES[fakeLevel])
        assertThat(event0.getString("logger.name")).isEqualTo(fakeLoggerName)
    }

    @RepeatedTest(16)
    fun `M send log with base user info W SDKCore#setUserInfo() + Logger#log()`(
        @StringForgery fakeMessage: String,
        @StringForgery fakeUserId: String,
        @StringForgery fakeUserName: String,
        @StringForgery fakeUserEmail: String,
        @IntForgery(Log.VERBOSE, 10) fakeLevel: Int
    ) {
        // Given
        stubSdkCore.setUserInfo(fakeUserId, fakeUserName, fakeUserEmail)
        val testedLogger = Logger.Builder(stubSdkCore).build()

        // When
        testedLogger.log(fakeLevel, fakeMessage)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        assertThat(eventsWritten).hasSize(1)
        val event0 = JsonParser.parseString(eventsWritten[0].eventData) as JsonObject
        assertThat(event0.getString("ddtags")).contains("env:" + stubSdkCore.getDatadogContext().env)
        assertThat(event0.getString("ddtags")).contains("version:" + stubSdkCore.getDatadogContext().version)
        assertThat(event0.getString("ddtags")).contains("variant:" + stubSdkCore.getDatadogContext().variant)
        assertThat(event0.getString("ddtags")).contains("service:" + stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("service")).isEqualTo(stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("message")).isEqualTo(fakeMessage)
        assertThat(event0.getString("status")).isEqualTo(LEVEL_NAMES[fakeLevel])
        assertThat(event0.getString("usr.id")).isEqualTo(fakeUserId)
        assertThat(event0.getString("usr.name")).isEqualTo(fakeUserName)
        assertThat(event0.getString("usr.email")).isEqualTo(fakeUserEmail)
    }

    @RepeatedTest(16)
    fun `M send log with custom user info W SDKCore#setUserInfo() + Logger#log()`(
        @StringForgery fakeUserId: String,
        @StringForgery fakeMessage: String,
        @StringForgery fakeUserKey: String,
        @StringForgery fakeUserValue: String,
        @IntForgery(Log.VERBOSE, 10) fakeLevel: Int
    ) {
        // Given
        stubSdkCore.setUserInfo(id = fakeUserId, extraInfo = mapOf(fakeUserKey to fakeUserValue))
        val testedLogger = Logger.Builder(stubSdkCore).build()

        // When
        testedLogger.log(fakeLevel, fakeMessage)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        assertThat(eventsWritten).hasSize(1)
        val event0 = JsonParser.parseString(eventsWritten[0].eventData) as JsonObject
        assertThat(event0.getString("ddtags")).contains("env:" + stubSdkCore.getDatadogContext().env)
        assertThat(event0.getString("ddtags")).contains("version:" + stubSdkCore.getDatadogContext().version)
        assertThat(event0.getString("ddtags")).contains("variant:" + stubSdkCore.getDatadogContext().variant)
        assertThat(event0.getString("ddtags")).contains("service:" + stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("service")).isEqualTo(stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("message")).isEqualTo(fakeMessage)
        assertThat(event0.getString("status")).isEqualTo(LEVEL_NAMES[fakeLevel])
        assertThat(event0.getString("usr.$fakeUserKey")).isEqualTo(fakeUserValue)
    }

    @Test
    fun `M send log with base account info W SDKCore#setAccountInfo() + Logger#log()`(
        @StringForgery fakeMessage: String,
        @StringForgery fakeAccountId: String,
        @StringForgery fakeAccountName: String,
        @IntForgery(Log.VERBOSE, 10) fakeLevel: Int
    ) {
        // Given
        stubSdkCore.setAccountInfo(fakeAccountId, fakeAccountName)
        val testedLogger = Logger.Builder(stubSdkCore).build()

        // When
        testedLogger.log(fakeLevel, fakeMessage)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        assertThat(eventsWritten).hasSize(1)
        val event0 = JsonParser.parseString(eventsWritten[0].eventData) as JsonObject
        assertThat(event0.getString("ddtags")).contains("env:" + stubSdkCore.getDatadogContext().env)
        assertThat(event0.getString("ddtags")).contains("version:" + stubSdkCore.getDatadogContext().version)
        assertThat(event0.getString("ddtags")).contains("variant:" + stubSdkCore.getDatadogContext().variant)
        assertThat(event0.getString("ddtags")).contains("service:" + stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("service")).isEqualTo(stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("message")).isEqualTo(fakeMessage)
        assertThat(event0.getString("status")).isEqualTo(LEVEL_NAMES[fakeLevel])
        assertThat(event0.getString("account.id")).isEqualTo(fakeAccountId)
        assertThat(event0.getString("account.name")).isEqualTo(fakeAccountName)
    }

    @Test
    fun `M send log with custom account info W SDKCore#setAccountInfo() + Logger#log()`(
        @StringForgery fakeMessage: String,
        @StringForgery fakeAccountId: String,
        @StringForgery fakeAccountKey: String,
        @StringForgery fakeAccountValue: String,
        @IntForgery(Log.VERBOSE, 10) fakeLevel: Int
    ) {
        // Given
        stubSdkCore.setAccountInfo(
            id = fakeAccountId,
            extraInfo = mapOf(fakeAccountKey to fakeAccountValue)
        )
        val testedLogger = Logger.Builder(stubSdkCore).build()

        // When
        testedLogger.log(fakeLevel, fakeMessage)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        assertThat(eventsWritten).hasSize(1)
        val event0 = JsonParser.parseString(eventsWritten[0].eventData) as JsonObject
        assertThat(event0.getString("ddtags")).contains("env:" + stubSdkCore.getDatadogContext().env)
        assertThat(event0.getString("ddtags")).contains("version:" + stubSdkCore.getDatadogContext().version)
        assertThat(event0.getString("ddtags")).contains("variant:" + stubSdkCore.getDatadogContext().variant)
        assertThat(event0.getString("ddtags")).contains("service:" + stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("service")).isEqualTo(stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("message")).isEqualTo(fakeMessage)
        assertThat(event0.getString("status")).isEqualTo(LEVEL_NAMES[fakeLevel])
        assertThat(event0.getString("account.$fakeAccountKey")).isEqualTo(fakeAccountValue)
    }

    @RepeatedTest(16)
    fun `M send log with network info W Logger#Builder#setNetworkInfoEnabled(true) + Logger#log()`(
        @Forgery fakeNetworkInfo: NetworkInfo,
        @StringForgery fakeMessage: String,
        @IntForgery(Log.VERBOSE, 10) fakeLevel: Int
    ) {
        // Given
        val testedLogger = Logger.Builder(stubSdkCore).setNetworkInfoEnabled(true).build()

        // When
        stubSdkCore.stubNetworkInfo(fakeNetworkInfo)
        testedLogger.log(fakeLevel, fakeMessage)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        assertThat(eventsWritten).hasSize(1)
        val event0 = JsonParser.parseString(eventsWritten[0].eventData) as JsonObject
        assertThat(event0.getString("ddtags")).contains("env:" + stubSdkCore.getDatadogContext().env)
        assertThat(event0.getString("ddtags")).contains("version:" + stubSdkCore.getDatadogContext().version)
        assertThat(event0.getString("ddtags")).contains("variant:" + stubSdkCore.getDatadogContext().variant)
        assertThat(event0.getString("ddtags")).contains("service:" + stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("service")).isEqualTo(stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("message")).isEqualTo(fakeMessage)
        assertThat(event0.getString("status")).isEqualTo(LEVEL_NAMES[fakeLevel])
        assertThat(event0.getString("network.client.connectivity"))
            .isEqualTo(fakeNetworkInfo.connectivity.name)
        assertThat(event0.getString("network.client.downlink_kbps"))
            .isEqualTo(fakeNetworkInfo.downKbps?.toString())
        assertThat(event0.getString("network.client.uplink_kbps"))
            .isEqualTo(fakeNetworkInfo.upKbps?.toString())
    }

    @RepeatedTest(16)
    fun `M send log without network info W Logger#Builder#setNetworkInfoEnabled(false) + Logger#log()`(
        @StringForgery fakeMessage: String,
        @IntForgery(Log.VERBOSE, 10) fakeLevel: Int
    ) {
        // Given
        val testedLogger = Logger.Builder(stubSdkCore).setNetworkInfoEnabled(false).build()

        // When
        testedLogger.log(fakeLevel, fakeMessage)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        assertThat(eventsWritten).hasSize(1)
        val event0 = JsonParser.parseString(eventsWritten[0].eventData) as JsonObject
        assertThat(event0.getString("ddtags")).contains("env:" + stubSdkCore.getDatadogContext().env)
        assertThat(event0.getString("ddtags")).contains("version:" + stubSdkCore.getDatadogContext().version)
        assertThat(event0.getString("ddtags")).contains("variant:" + stubSdkCore.getDatadogContext().variant)
        assertThat(event0.getString("ddtags")).contains("service:" + stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("service")).isEqualTo(stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("message")).isEqualTo(fakeMessage)
        assertThat(event0.getString("status")).isEqualTo(LEVEL_NAMES[fakeLevel])
        assertThat(event0.getString("network.client.connectivity")).isNull()
        assertThat(event0.getString("network.client.uplink_kbps")).isNull()
        assertThat(event0.getString("network.client.downlink_kbps")).isNull()
    }

    @RepeatedTest(16)
    fun `M send log above threshold W Logger#Builder#setRemoteLogThreshold() + Logger#log()`(
        @StringForgery fakeMessage: String,
        @Forgery fakeThreshold: LogLevel,
        forge: Forge
    ) {
        // Given
        val fakeLevel = forge.anElementFrom(LogLevel.entries.filter { it >= fakeThreshold })
        val testedLogger = Logger.Builder(stubSdkCore).setRemoteLogThreshold(fakeThreshold).build()

        // When
        testedLogger.log(fakeLevel, fakeMessage)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        assertThat(eventsWritten).hasSize(1)
        val event0 = JsonParser.parseString(eventsWritten[0].eventData) as JsonObject
        assertThat(event0.getString("ddtags")).contains("env:" + stubSdkCore.getDatadogContext().env)
        assertThat(event0.getString("ddtags")).contains("version:" + stubSdkCore.getDatadogContext().version)
        assertThat(event0.getString("ddtags")).contains("variant:" + stubSdkCore.getDatadogContext().variant)
        assertThat(event0.getString("ddtags")).contains("service:" + stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("service")).isEqualTo(stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("message")).isEqualTo(fakeMessage)
        assertThat(event0.getString("status")).isEqualTo(fakeLevel.name.lowercase(Locale.US))
    }

    @RepeatedTest(16)
    fun `M ignore log below threshold W Logger#Builder#setRemoteLogThreshold() + Logger#log()`(
        @StringForgery fakeMessage: String,
        forge: Forge
    ) {
        // Given
        val fakeThreshold = forge.anElementFrom(LogLevel.entries.drop(1))
        val fakeLevel = forge.anElementFrom(LogLevel.entries.filter { it < fakeThreshold })
        val testedLogger = Logger.Builder(stubSdkCore).setRemoteLogThreshold(fakeThreshold).build()

        // When
        testedLogger.log(fakeLevel, fakeMessage)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        assertThat(eventsWritten).isEmpty()
    }

    @RepeatedTest(16)
    fun `M send sampled log W Logger#Builder#setRemoteSampleRate() + Logger#log()`(
        @StringForgery fakeMessage: String,
        @IntForgery(Log.VERBOSE, 10) fakeLevel: Int,
        @FloatForgery(0f, 100f) fakeSampleRate: Float
    ) {
        // Given
        val repeatCount = 1024
        val offsetMargin = repeatCount / 10 // allow 10% margin
        val testedLogger = Logger.Builder(stubSdkCore).setRemoteSampleRate(fakeSampleRate).build()

        // When
        repeat(repeatCount) {
            testedLogger.log(fakeLevel, fakeMessage)
        }

        // Then
        val expectedCount = (repeatCount * fakeSampleRate / 100f).toInt()
        val eventsWritten = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        assertThat(eventsWritten.size).isCloseTo(expectedCount, offset(offsetMargin))
    }

    @RepeatedTest(16)
    fun `M send log with rum context W Logger#Builder#setBundleWithRumEnabled(true) + Logger#log()`(
        @StringForgery fakeRumApplicationId: String,
        @StringForgery fakeRumSessionId: String,
        @StringForgery fakeRumViewId: String,
        @StringForgery fakeRumActionId: String,
        @StringForgery fakeMessage: String,
        @IntForgery(Log.VERBOSE, 10) fakeLevel: Int
    ) {
        // Given
        val testedLogger = Logger.Builder(stubSdkCore).setBundleWithRumEnabled(true).build()
        stubSdkCore.updateFeatureContext(Feature.RUM_FEATURE_NAME) {
            it[FeatureContextKeys.RUM_CONTEXT] = RumContext(
                applicationId = fakeRumApplicationId,
                sessionId = fakeRumSessionId,
                viewId = fakeRumViewId,
                actionId = fakeRumActionId
            )
        }

        // When
        testedLogger.log(fakeLevel, fakeMessage)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        assertThat(eventsWritten).hasSize(1)
        val event0 = JsonParser.parseString(eventsWritten[0].eventData) as JsonObject
        assertThat(event0.getString("ddtags")).contains("env:" + stubSdkCore.getDatadogContext().env)
        assertThat(event0.getString("ddtags")).contains("version:" + stubSdkCore.getDatadogContext().version)
        assertThat(event0.getString("ddtags")).contains("variant:" + stubSdkCore.getDatadogContext().variant)
        assertThat(event0.getString("ddtags")).contains("service:" + stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("service")).isEqualTo(stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("message")).isEqualTo(fakeMessage)
        assertThat(event0.getString("status")).isEqualTo(LEVEL_NAMES[fakeLevel])
        assertThat(event0.getString("application_id")).isEqualTo(fakeRumApplicationId)
        assertThat(event0.getString("session_id")).isEqualTo(fakeRumSessionId)
        assertThat(event0.getString("view.id")).isEqualTo(fakeRumViewId)
        assertThat(event0.getString("user_action.id")).isEqualTo(fakeRumActionId)
    }

    @RepeatedTest(16)
    fun `M send log with trace context W Logger#Builder#setBundleWithTraceEnabled(true) + Logger#log()`(
        @StringForgery fakeTraceId: String,
        @StringForgery fakeSpanId: String,
        @StringForgery fakeMessage: String,
        @IntForgery(Log.VERBOSE, 10) fakeLevel: Int
    ) {
        // Given
        val testedLogger = Logger.Builder(stubSdkCore).setBundleWithTraceEnabled(true).build()
        stubSdkCore.updateFeatureContext(Feature.TRACING_FEATURE_NAME) {
            it["context@${Thread.currentThread().name}"] = mapOf<String, Any>(
                "trace_id" to fakeTraceId,
                "span_id" to fakeSpanId
            )
        }

        // When
        testedLogger.log(fakeLevel, fakeMessage)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        assertThat(eventsWritten).hasSize(1)
        val event0 = JsonParser.parseString(eventsWritten[0].eventData) as JsonObject
        assertThat(event0.getString("ddtags")).contains("env:" + stubSdkCore.getDatadogContext().env)
        assertThat(event0.getString("ddtags")).contains("version:" + stubSdkCore.getDatadogContext().version)
        assertThat(event0.getString("ddtags")).contains("variant:" + stubSdkCore.getDatadogContext().variant)
        assertThat(event0.getString("ddtags")).contains("service:" + stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("service")).isEqualTo(stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("message")).isEqualTo(fakeMessage)
        assertThat(event0.getString("status")).isEqualTo(LEVEL_NAMES[fakeLevel])
        assertThat(event0.getString("dd.trace_id")).isEqualTo(fakeTraceId)
        assertThat(event0.getString("dd.span_id")).isEqualTo(fakeSpanId)
    }

    @RepeatedTest(16)
    fun `M forward logs to logcat W Logger#Builder#setLogcatLogsEnabled() + Logger#log()`(
        @StringForgery fakeMessage: String,
        @IntForgery(Log.VERBOSE, Log.ASSERT + 1) fakeLevel: Int
    ) {
        mockStatic(Log::class.java).use {
            // Given
            val testedLogger = Logger.Builder(stubSdkCore).setLogcatLogsEnabled(true).build()

            // When
            testedLogger.log(fakeLevel, fakeMessage)

            // Then
            val serviceName = stubSdkCore.getDatadogContext().service
            it.verify { Log.println(fakeLevel, serviceName, fakeMessage) }
        }
    }

    // endregion

    // region Attributes / Tags

    @RepeatedTest(16)
    fun `M send log with custom attributes W Logger#log()`(
        @StringForgery fakeMessage: String,
        @StringForgery fakeKey: String,
        @StringForgery fakeValue: String,
        @IntForgery(Log.VERBOSE, 10) fakeLevel: Int
    ) {
        // Given
        val testedLogger = Logger.Builder(stubSdkCore).build()

        // When
        testedLogger.log(fakeLevel, fakeMessage, null, mapOf(fakeKey to fakeValue))

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        assertThat(eventsWritten).hasSize(1)
        val event0 = JsonParser.parseString(eventsWritten[0].eventData) as JsonObject
        assertThat(event0.getString("ddtags")).contains("env:" + stubSdkCore.getDatadogContext().env)
        assertThat(event0.getString("ddtags")).contains("version:" + stubSdkCore.getDatadogContext().version)
        assertThat(event0.getString("ddtags")).contains("variant:" + stubSdkCore.getDatadogContext().variant)
        assertThat(event0.getString("ddtags")).contains("service:" + stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("service")).isEqualTo(stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("message")).isEqualTo(fakeMessage)
        assertThat(event0.getString("status")).isEqualTo(LEVEL_NAMES[fakeLevel])
        assertThat(event0.getString(fakeKey)).isEqualTo(fakeValue)
    }

    @RepeatedTest(16)
    fun `M send log with exception W Logger#log()`(
        @Forgery fakeException: Exception,
        @StringForgery fakeMessage: String,
        @IntForgery(Log.VERBOSE, 10) fakeLevel: Int
    ) {
        // Given
        val testedLogger = Logger.Builder(stubSdkCore).build()

        // When
        testedLogger.log(fakeLevel, fakeMessage, fakeException)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        assertThat(eventsWritten).hasSize(1)
        val event0 = JsonParser.parseString(eventsWritten[0].eventData) as JsonObject
        assertThat(event0.getString("ddtags")).contains("env:" + stubSdkCore.getDatadogContext().env)
        assertThat(event0.getString("ddtags")).contains("version:" + stubSdkCore.getDatadogContext().version)
        assertThat(event0.getString("ddtags")).contains("variant:" + stubSdkCore.getDatadogContext().variant)
        assertThat(event0.getString("ddtags")).contains("service:" + stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("service")).isEqualTo(stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("message")).isEqualTo(fakeMessage)
        assertThat(event0.getString("status")).isEqualTo(LEVEL_NAMES[fakeLevel])
        assertThat(event0.getString("error.kind")).isEqualTo(fakeException.javaClass.canonicalName)
        assertThat(event0.getString("error.message")).isEqualTo(fakeException.message)
        assertThat(event0.getString("error.stack"))
            .contains("\tat com.datadog.tools.unit.forge.ThrowableKt.anException")
    }

    @RepeatedTest(16)
    fun `M send log with custom exception W Logger#log()`(
        @StringForgery fakeErrorKind: String,
        @StringForgery fakeErrorMessage: String,
        @StringForgery fakeErrorStack: String,
        @StringForgery fakeMessage: String,
        @IntForgery(Log.VERBOSE, 10) fakeLevel: Int
    ) {
        // Given
        val testedLogger = Logger.Builder(stubSdkCore).build()

        // When
        testedLogger.log(fakeLevel, fakeMessage, fakeErrorKind, fakeErrorMessage, fakeErrorStack)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        assertThat(eventsWritten).hasSize(1)
        val event0 = JsonParser.parseString(eventsWritten[0].eventData) as JsonObject
        assertThat(event0.getString("ddtags")).contains("env:" + stubSdkCore.getDatadogContext().env)
        assertThat(event0.getString("ddtags")).contains("version:" + stubSdkCore.getDatadogContext().version)
        assertThat(event0.getString("ddtags")).contains("variant:" + stubSdkCore.getDatadogContext().variant)
        assertThat(event0.getString("ddtags")).contains("service:" + stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("service")).isEqualTo(stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("message")).isEqualTo(fakeMessage)
        assertThat(event0.getString("status")).isEqualTo(LEVEL_NAMES[fakeLevel])
        assertThat(event0.getString("error.kind")).isEqualTo(fakeErrorKind)
        assertThat(event0.getString("error.message")).isEqualTo(fakeErrorMessage)
        assertThat(event0.getString("error.stack")).isEqualTo(fakeErrorStack)
    }

    @RepeatedTest(16)
    fun `M send log with custom error fingerprint W Logger#log()`(
        @StringForgery fakeErrorKind: String,
        @StringForgery fakeErrorMessage: String,
        @StringForgery fakeErrorStack: String,
        @StringForgery fakeMessage: String,
        @StringForgery fakeFingerprint: String,
        @IntForgery(Log.VERBOSE, 10) fakeLevel: Int
    ) {
        // Given
        val testedLogger = Logger.Builder(stubSdkCore).build()

        // When
        val attributes = mapOf(LogAttributes.ERROR_FINGERPRINT to fakeFingerprint)
        testedLogger.log(fakeLevel, fakeMessage, fakeErrorKind, fakeErrorMessage, fakeErrorStack, attributes)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        assertThat(eventsWritten).hasSize(1)
        val event0 = JsonParser.parseString(eventsWritten[0].eventData) as JsonObject
        assertThat(event0.getString("ddtags")).contains("env:" + stubSdkCore.getDatadogContext().env)
        assertThat(event0.getString("ddtags")).contains("version:" + stubSdkCore.getDatadogContext().version)
        assertThat(event0.getString("ddtags")).contains("variant:" + stubSdkCore.getDatadogContext().variant)
        assertThat(event0.getString("ddtags")).contains("service:" + stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("service")).isEqualTo(stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("message")).isEqualTo(fakeMessage)
        assertThat(event0.getString("status")).isEqualTo(LEVEL_NAMES[fakeLevel])
        assertThat(event0.getString("error.kind")).isEqualTo(fakeErrorKind)
        assertThat(event0.getString("error.message")).isEqualTo(fakeErrorMessage)
        assertThat(event0.getString("error.stack")).isEqualTo(fakeErrorStack)
        assertThat(event0.getString("error.fingerprint")).isEqualTo(fakeFingerprint)
    }

    @RepeatedTest(16)
    fun `M send log with custom attribute W Logger#addAttribute() + Logger#log()`(
        @StringForgery fakeAttributeKey: String,
        @StringForgery fakeAttributeValue: String,
        @StringForgery fakeMessage: String,
        @IntForgery(Log.VERBOSE, 10) fakeLevel: Int
    ) {
        // Given
        val testedLogger = Logger.Builder(stubSdkCore).build()

        // When
        testedLogger.addAttribute(fakeAttributeKey, fakeAttributeValue)
        testedLogger.log(fakeLevel, fakeMessage)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        assertThat(eventsWritten).hasSize(1)
        val event0 = JsonParser.parseString(eventsWritten[0].eventData) as JsonObject
        assertThat(event0.getString("ddtags")).contains("env:" + stubSdkCore.getDatadogContext().env)
        assertThat(event0.getString("ddtags")).contains("version:" + stubSdkCore.getDatadogContext().version)
        assertThat(event0.getString("ddtags")).contains("variant:" + stubSdkCore.getDatadogContext().variant)
        assertThat(event0.getString("ddtags")).contains("service:" + stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("service")).isEqualTo(stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("message")).isEqualTo(fakeMessage)
        assertThat(event0.getString("status")).isEqualTo(LEVEL_NAMES[fakeLevel])
        assertThat(event0.getString(fakeAttributeKey)).isEqualTo(fakeAttributeValue)
    }

    @RepeatedTest(16)
    fun `M send log with updated custom attribute W Logger#addAttribute() + Logger#addAttribute() + Logger#log()`(
        @StringForgery fakeAttributeKey: String,
        @StringForgery fakeAttributeValue: String,
        @StringForgery fakeAttributeValue2: String,
        @StringForgery fakeMessage: String,
        @IntForgery(Log.VERBOSE, 10) fakeLevel: Int
    ) {
        // Given
        val testedLogger = Logger.Builder(stubSdkCore).build()

        // When
        testedLogger.addAttribute(fakeAttributeKey, fakeAttributeValue)
        testedLogger.addAttribute(fakeAttributeKey, fakeAttributeValue2)
        testedLogger.log(fakeLevel, fakeMessage)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        assertThat(eventsWritten).hasSize(1)
        val event0 = JsonParser.parseString(eventsWritten[0].eventData) as JsonObject
        assertThat(event0.getString("ddtags")).contains("env:" + stubSdkCore.getDatadogContext().env)
        assertThat(event0.getString("ddtags")).contains("version:" + stubSdkCore.getDatadogContext().version)
        assertThat(event0.getString("ddtags")).contains("variant:" + stubSdkCore.getDatadogContext().variant)
        assertThat(event0.getString("ddtags")).contains("service:" + stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("service")).isEqualTo(stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("message")).isEqualTo(fakeMessage)
        assertThat(event0.getString("status")).isEqualTo(LEVEL_NAMES[fakeLevel])
        assertThat(event0.getString(fakeAttributeKey)).isEqualTo(fakeAttributeValue2)
    }

    @RepeatedTest(16)
    fun `M send log with custom attribute W Logs#addAttribute() + Logger#log()`(
        @StringForgery fakeAttributeKey: String,
        @StringForgery fakeAttributeValue: String,
        @StringForgery fakeMessage: String,
        @IntForgery(Log.VERBOSE, 10) fakeLevel: Int
    ) {
        // Given
        val testedLogger = Logger.Builder(stubSdkCore).build()

        // When
        Logs.addAttribute(fakeAttributeKey, fakeAttributeValue, sdkCore = stubSdkCore)
        testedLogger.log(fakeLevel, fakeMessage)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        assertThat(eventsWritten).hasSize(1)
        val event0 = JsonParser.parseString(eventsWritten[0].eventData) as JsonObject
        assertThat(event0.getString("ddtags")).contains("env:" + stubSdkCore.getDatadogContext().env)
        assertThat(event0.getString("ddtags")).contains("version:" + stubSdkCore.getDatadogContext().version)
        assertThat(event0.getString("ddtags")).contains("variant:" + stubSdkCore.getDatadogContext().variant)
        assertThat(event0.getString("ddtags")).contains("service:" + stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("service")).isEqualTo(stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("message")).isEqualTo(fakeMessage)
        assertThat(event0.getString("status")).isEqualTo(LEVEL_NAMES[fakeLevel])
        assertThat(event0.getString(fakeAttributeKey)).isEqualTo(fakeAttributeValue)
    }

    @RepeatedTest(16)
    fun `M send log with updated custom attribute W Logs#addAttribute() + Logs#addAttribute() + Logger#log()`(
        @StringForgery fakeAttributeKey: String,
        @StringForgery fakeAttributeValue: String,
        @StringForgery fakeAttributeValue2: String,
        @StringForgery fakeMessage: String,
        @IntForgery(Log.VERBOSE, 10) fakeLevel: Int
    ) {
        // Given
        val testedLogger = Logger.Builder(stubSdkCore).build()

        // When
        Logs.addAttribute(fakeAttributeKey, fakeAttributeValue, stubSdkCore)
        Logs.addAttribute(fakeAttributeKey, fakeAttributeValue2, stubSdkCore)
        testedLogger.log(fakeLevel, fakeMessage)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        assertThat(eventsWritten).hasSize(1)
        val event0 = JsonParser.parseString(eventsWritten[0].eventData) as JsonObject
        assertThat(event0.getString("ddtags")).contains("env:" + stubSdkCore.getDatadogContext().env)
        assertThat(event0.getString("ddtags")).contains("version:" + stubSdkCore.getDatadogContext().version)
        assertThat(event0.getString("ddtags")).contains("variant:" + stubSdkCore.getDatadogContext().variant)
        assertThat(event0.getString("ddtags")).contains("service:" + stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("service")).isEqualTo(stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("message")).isEqualTo(fakeMessage)
        assertThat(event0.getString("status")).isEqualTo(LEVEL_NAMES[fakeLevel])
        assertThat(event0.getString(fakeAttributeKey)).isEqualTo(fakeAttributeValue2)
    }

    @RepeatedTest(16)
    fun `M send log without attribute W Logs#addAttribute() + Logs#removeAttribute() + Logger#log()`(
        @StringForgery fakeAttributeKey: String,
        @StringForgery fakeAttributeValue: String,
        @StringForgery fakeMessage: String,
        @IntForgery(Log.VERBOSE, 10) fakeLevel: Int
    ) {
        // Given
        val testedLogger = Logger.Builder(stubSdkCore).build()

        // When
        Logs.addAttribute(fakeAttributeKey, fakeAttributeValue, stubSdkCore)
        Logs.removeAttribute(fakeAttributeKey, stubSdkCore)
        testedLogger.log(fakeLevel, fakeMessage)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        assertThat(eventsWritten).hasSize(1)
        val event0 = JsonParser.parseString(eventsWritten[0].eventData) as JsonObject
        assertThat(event0.getString("ddtags")).contains("env:" + stubSdkCore.getDatadogContext().env)
        assertThat(event0.getString("ddtags")).contains("version:" + stubSdkCore.getDatadogContext().version)
        assertThat(event0.getString("ddtags")).contains("variant:" + stubSdkCore.getDatadogContext().variant)
        assertThat(event0.getString("ddtags")).contains("service:" + stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("service")).isEqualTo(stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("message")).isEqualTo(fakeMessage)
        assertThat(event0.getString("status")).isEqualTo(LEVEL_NAMES[fakeLevel])
        assertThat(event0.getString(fakeAttributeKey)).isNull()
    }

    @RepeatedTest(16)
    fun `M send log with overridden custom attribute W Logs#addAttribute() + Logger#addAttribute() + Logger#log()`(
        @StringForgery fakeAttributeKey: String,
        @StringForgery fakeAttributeValue: String,
        @StringForgery fakeAttributeValue2: String,
        @StringForgery fakeMessage: String,
        @IntForgery(Log.VERBOSE, 10) fakeLevel: Int
    ) {
        // Given
        val testedLogger = Logger.Builder(stubSdkCore).build()

        // When
        Logs.addAttribute(fakeAttributeKey, fakeAttributeValue, stubSdkCore)
        testedLogger.addAttribute(fakeAttributeKey, fakeAttributeValue2)
        testedLogger.log(fakeLevel, fakeMessage)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        assertThat(eventsWritten).hasSize(1)
        val event0 = JsonParser.parseString(eventsWritten[0].eventData) as JsonObject
        assertThat(event0.getString("ddtags")).contains("env:" + stubSdkCore.getDatadogContext().env)
        assertThat(event0.getString("ddtags")).contains("version:" + stubSdkCore.getDatadogContext().version)
        assertThat(event0.getString("ddtags")).contains("variant:" + stubSdkCore.getDatadogContext().variant)
        assertThat(event0.getString("ddtags")).contains("service:" + stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("service")).isEqualTo(stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("message")).isEqualTo(fakeMessage)
        assertThat(event0.getString("status")).isEqualTo(LEVEL_NAMES[fakeLevel])
        assertThat(event0.getString(fakeAttributeKey)).isEqualTo(fakeAttributeValue2)
    }

    @RepeatedTest(16)
    fun `M send log with overridden custom attribute W Logs#addAttribute() + Logger#log()`(
        @StringForgery fakeAttributeKey: String,
        @StringForgery fakeAttributeValue: String,
        @StringForgery fakeAttributeValue2: String,
        @StringForgery fakeMessage: String,
        @IntForgery(Log.VERBOSE, 10) fakeLevel: Int
    ) {
        // Given
        val testedLogger = Logger.Builder(stubSdkCore).build()

        // When
        Logs.addAttribute(fakeAttributeKey, fakeAttributeValue, stubSdkCore)
        testedLogger.log(fakeLevel, fakeMessage, attributes = mapOf(fakeAttributeKey to fakeAttributeValue2))

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        assertThat(eventsWritten).hasSize(1)
        val event0 = JsonParser.parseString(eventsWritten[0].eventData) as JsonObject
        assertThat(event0.getString("ddtags")).contains("env:" + stubSdkCore.getDatadogContext().env)
        assertThat(event0.getString("ddtags")).contains("version:" + stubSdkCore.getDatadogContext().version)
        assertThat(event0.getString("ddtags")).contains("variant:" + stubSdkCore.getDatadogContext().variant)
        assertThat(event0.getString("ddtags")).contains("service:" + stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("service")).isEqualTo(stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("message")).isEqualTo(fakeMessage)
        assertThat(event0.getString("status")).isEqualTo(LEVEL_NAMES[fakeLevel])
        assertThat(event0.getString(fakeAttributeKey)).isEqualTo(fakeAttributeValue2)
    }

    @RepeatedTest(16)
    fun `M send log without attribute W Logger#addAttribute() + Logger#removeAttribute() + Logger#log()`(
        @StringForgery fakeAttributeKey: String,
        @StringForgery fakeAttributeValue: String,
        @StringForgery fakeMessage: String,
        @IntForgery(Log.VERBOSE, 10) fakeLevel: Int
    ) {
        // Given
        val testedLogger = Logger.Builder(stubSdkCore).build()

        // When
        testedLogger.addAttribute(fakeAttributeKey, fakeAttributeValue)
        testedLogger.removeAttribute(fakeAttributeKey)
        testedLogger.log(fakeLevel, fakeMessage)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        assertThat(eventsWritten).hasSize(1)
        val event0 = JsonParser.parseString(eventsWritten[0].eventData) as JsonObject
        assertThat(event0.getString("ddtags")).contains("env:" + stubSdkCore.getDatadogContext().env)
        assertThat(event0.getString("ddtags")).contains("version:" + stubSdkCore.getDatadogContext().version)
        assertThat(event0.getString("ddtags")).contains("variant:" + stubSdkCore.getDatadogContext().variant)
        assertThat(event0.getString("ddtags")).contains("service:" + stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("service")).isEqualTo(stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("message")).isEqualTo(fakeMessage)
        assertThat(event0.getString("status")).isEqualTo(LEVEL_NAMES[fakeLevel])
        assertThat(event0.getString(fakeAttributeKey)).isNull()
    }

    @RepeatedTest(16)
    fun `M send log with custom tag W Logger#addTag() + Logger#log()`(
        @StringForgery fakeTagKey: String,
        @StringForgery fakeTagValue: String,
        @StringForgery fakeMessage: String,
        @IntForgery(Log.VERBOSE, 10) fakeLevel: Int
    ) {
        // Given
        val testedLogger = Logger.Builder(stubSdkCore).build()

        // When
        testedLogger.addTag(fakeTagKey, fakeTagValue)
        testedLogger.log(fakeLevel, fakeMessage)

        // Then
        val expectedTag = "${fakeTagKey.lowercase()}:${fakeTagValue.lowercase()}"
        val eventsWritten = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        assertThat(eventsWritten).hasSize(1)
        val event0 = JsonParser.parseString(eventsWritten[0].eventData) as JsonObject
        assertThat(event0.getString("ddtags")).contains("env:" + stubSdkCore.getDatadogContext().env)
        assertThat(event0.getString("ddtags")).contains("version:" + stubSdkCore.getDatadogContext().version)
        assertThat(event0.getString("ddtags")).contains("variant:" + stubSdkCore.getDatadogContext().variant)
        assertThat(event0.getString("ddtags")).contains("service:" + stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("service")).isEqualTo(stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("message")).isEqualTo(fakeMessage)
        assertThat(event0.getString("status")).isEqualTo(LEVEL_NAMES[fakeLevel])
        assertThat(event0.getString("ddtags")).contains(expectedTag)
    }

    @RepeatedTest(16)
    fun `M send log with all custom tag W Logger#addTag() + Logger#addTag() + Logger#log()`(
        @StringForgery fakeTagKey: String,
        @StringForgery fakeTagValue: String,
        @StringForgery fakeTagValue2: String,
        @StringForgery fakeMessage: String,
        @IntForgery(Log.VERBOSE, 10) fakeLevel: Int
    ) {
        // Given
        val testedLogger = Logger.Builder(stubSdkCore).build()

        // When
        testedLogger.addTag(fakeTagKey, fakeTagValue)
        testedLogger.addTag(fakeTagKey, fakeTagValue2)
        testedLogger.log(fakeLevel, fakeMessage)

        // Then
        val expectedTag = "${fakeTagKey.lowercase()}:${fakeTagValue.lowercase()}"
        val expectedTag2 = "${fakeTagKey.lowercase()}:${fakeTagValue2.lowercase()}"
        val eventsWritten = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        assertThat(eventsWritten).hasSize(1)
        val event0 = JsonParser.parseString(eventsWritten[0].eventData) as JsonObject
        assertThat(event0.getString("ddtags")).contains("env:" + stubSdkCore.getDatadogContext().env)
        assertThat(event0.getString("ddtags")).contains("version:" + stubSdkCore.getDatadogContext().version)
        assertThat(event0.getString("ddtags")).contains("variant:" + stubSdkCore.getDatadogContext().variant)
        assertThat(event0.getString("ddtags")).contains("service:" + stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("service")).isEqualTo(stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("message")).isEqualTo(fakeMessage)
        assertThat(event0.getString("status")).isEqualTo(LEVEL_NAMES[fakeLevel])
        assertThat(event0.getString("ddtags")).contains(expectedTag)
        assertThat(event0.getString("ddtags")).contains(expectedTag2)
    }

    @RepeatedTest(16)
    fun `M send log with custom tag W Logger#addTag() + Logger#log() {dd format}`(
        @StringForgery fakeTagKey: String,
        @StringForgery fakeTagValue: String,
        @StringForgery fakeMessage: String,
        @IntForgery(Log.VERBOSE, 10) fakeLevel: Int
    ) {
        // Given
        val testedLogger = Logger.Builder(stubSdkCore).build()

        // When
        testedLogger.addTag("$fakeTagKey:$fakeTagValue")
        testedLogger.log(fakeLevel, fakeMessage)

        // Then
        val expectedTag = "${fakeTagKey.lowercase()}:${fakeTagValue.lowercase()}"
        val eventsWritten = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        assertThat(eventsWritten).hasSize(1)
        val event0 = JsonParser.parseString(eventsWritten[0].eventData) as JsonObject
        assertThat(event0.getString("ddtags")).contains("env:" + stubSdkCore.getDatadogContext().env)
        assertThat(event0.getString("ddtags")).contains("version:" + stubSdkCore.getDatadogContext().version)
        assertThat(event0.getString("ddtags")).contains("variant:" + stubSdkCore.getDatadogContext().variant)
        assertThat(event0.getString("ddtags")).contains("service:" + stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("service")).isEqualTo(stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("message")).isEqualTo(fakeMessage)
        assertThat(event0.getString("status")).isEqualTo(LEVEL_NAMES[fakeLevel])
        assertThat(event0.getString("ddtags")).contains(expectedTag)
    }

    @RepeatedTest(16)
    fun `M send log with both custom tag W Logger#addTag() + Logger#addTag() + Logger#log() {dd format}`(
        @StringForgery fakeTagKey: String,
        @StringForgery fakeTagValue: String,
        @StringForgery fakeTagValue2: String,
        @StringForgery fakeMessage: String,
        @IntForgery(Log.VERBOSE, 10) fakeLevel: Int
    ) {
        // Given
        val testedLogger = Logger.Builder(stubSdkCore).build()

        // When
        testedLogger.addTag("$fakeTagKey:$fakeTagValue")
        testedLogger.addTag("$fakeTagKey:$fakeTagValue2")
        testedLogger.log(fakeLevel, fakeMessage)

        // Then
        val expectedTag = "${fakeTagKey.lowercase()}:${fakeTagValue.lowercase()}"
        val expectedTag2 = "${fakeTagKey.lowercase()}:${fakeTagValue2.lowercase()}"
        val eventsWritten = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        assertThat(eventsWritten).hasSize(1)
        val event0 = JsonParser.parseString(eventsWritten[0].eventData) as JsonObject
        assertThat(event0.getString("ddtags")).contains("env:" + stubSdkCore.getDatadogContext().env)
        assertThat(event0.getString("ddtags")).contains("version:" + stubSdkCore.getDatadogContext().version)
        assertThat(event0.getString("ddtags")).contains("variant:" + stubSdkCore.getDatadogContext().variant)
        assertThat(event0.getString("ddtags")).contains("service:" + stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("service")).isEqualTo(stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("message")).isEqualTo(fakeMessage)
        assertThat(event0.getString("status")).isEqualTo(LEVEL_NAMES[fakeLevel])
        assertThat(event0.getString("ddtags")).contains(expectedTag)
        assertThat(event0.getString("ddtags")).contains(expectedTag2)
    }

    @RepeatedTest(16)
    fun `M send log with updated custom tag W Logger#addTag() + Logger#removeTag() + Logger#log()`(
        @StringForgery(regex = "fake[a-zA-Z0-9]{1,}") fakeTagKey: String,
        @StringForgery fakeTagValue: String,
        @StringForgery fakeMessage: String,
        @IntForgery(Log.VERBOSE, 10) fakeLevel: Int
    ) {
        // Given
        val testedLogger = Logger.Builder(stubSdkCore).build()

        // When
        testedLogger.addTag(fakeTagKey, fakeTagValue)
        testedLogger.removeTag("$fakeTagKey:$fakeTagValue")
        testedLogger.log(fakeLevel, fakeMessage)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        assertThat(eventsWritten).hasSize(1)
        val event0 = JsonParser.parseString(eventsWritten[0].eventData) as JsonObject
        assertThat(event0.getString("ddtags")).contains("env:" + stubSdkCore.getDatadogContext().env)
        assertThat(event0.getString("ddtags")).contains("version:" + stubSdkCore.getDatadogContext().version)
        assertThat(event0.getString("ddtags")).contains("variant:" + stubSdkCore.getDatadogContext().variant)
        assertThat(event0.getString("ddtags")).contains("service:" + stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("service")).isEqualTo(stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("message")).isEqualTo(fakeMessage)
        assertThat(event0.getString("status")).isEqualTo(LEVEL_NAMES[fakeLevel])
        assertThat(event0.getString("ddtags")).doesNotContain("${fakeTagKey.lowercase()}:")
    }

    @RepeatedTest(16)
    fun `M send log with updated custom tag W Logger#addTag() + Logger#removeTagsWithKey() + Logger#log()`(
        @StringForgery(regex = "fake[a-zA-Z0-9]{1,}") fakeTagKey: String,
        @StringForgery fakeTagValue: String,
        @StringForgery fakeTagValue2: String,
        @StringForgery fakeMessage: String,
        @IntForgery(Log.VERBOSE, 10) fakeLevel: Int
    ) {
        // Given
        val testedLogger = Logger.Builder(stubSdkCore).build()

        // When
        testedLogger.addTag(fakeTagKey, fakeTagValue)
        testedLogger.addTag(fakeTagKey, fakeTagValue2)
        testedLogger.removeTagsWithKey(fakeTagKey)
        testedLogger.log(fakeLevel, fakeMessage)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        assertThat(eventsWritten).hasSize(1)
        val event0 = JsonParser.parseString(eventsWritten[0].eventData) as JsonObject
        assertThat(event0.getString("ddtags")).contains("env:" + stubSdkCore.getDatadogContext().env)
        assertThat(event0.getString("ddtags")).contains("version:" + stubSdkCore.getDatadogContext().version)
        assertThat(event0.getString("ddtags")).contains("variant:" + stubSdkCore.getDatadogContext().variant)
        assertThat(event0.getString("ddtags")).contains("service:" + stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("service")).isEqualTo(stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("message")).isEqualTo(fakeMessage)
        assertThat(event0.getString("status")).isEqualTo(LEVEL_NAMES[fakeLevel])
        assertThat(event0.getString("ddtags")).doesNotContain("${fakeTagKey.lowercase()}:")
    }

    @RepeatedTest(16)
    fun `M send log with updated custom tag W Logger#addTag() + Logger#removeTag() + Logger#log() {dd format}`(
        @StringForgery(regex = "fake[a-zA-Z0-9]{1,}") fakeTagKey: String,
        @StringForgery fakeTagValue: String,
        @StringForgery fakeMessage: String,
        @IntForgery(Log.VERBOSE, 10) fakeLevel: Int
    ) {
        // Given
        val testedLogger = Logger.Builder(stubSdkCore).build()

        // When
        testedLogger.addTag("$fakeTagKey:$fakeTagValue")
        testedLogger.removeTag("$fakeTagKey:$fakeTagValue")
        testedLogger.log(fakeLevel, fakeMessage)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        assertThat(eventsWritten).hasSize(1)
        val event0 = JsonParser.parseString(eventsWritten[0].eventData) as JsonObject
        assertThat(event0.getString("ddtags")).contains("env:" + stubSdkCore.getDatadogContext().env)
        assertThat(event0.getString("ddtags")).contains("version:" + stubSdkCore.getDatadogContext().version)
        assertThat(event0.getString("ddtags")).contains("variant:" + stubSdkCore.getDatadogContext().variant)
        assertThat(event0.getString("ddtags")).contains("service:" + stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("service")).isEqualTo(stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("message")).isEqualTo(fakeMessage)
        assertThat(event0.getString("status")).isEqualTo(LEVEL_NAMES[fakeLevel])
        assertThat(event0.getString("ddtags")).doesNotContain("${fakeTagKey.lowercase()}:")
    }

    @RepeatedTest(16)
    fun `M send log with both custom tag W Logger#addTag() + Logger#removeTagsWithKey() + Logger#log() {dd format}`(
        @StringForgery(regex = "fake[a-zA-Z0-9]{1,}") fakeTagKey: String,
        @StringForgery fakeTagValue: String,
        @StringForgery fakeTagValue2: String,
        @StringForgery fakeMessage: String,
        @IntForgery(Log.VERBOSE, 10) fakeLevel: Int
    ) {
        // Given
        val testedLogger = Logger.Builder(stubSdkCore).build()

        // When
        testedLogger.addTag("$fakeTagKey:$fakeTagValue")
        testedLogger.addTag("$fakeTagKey:$fakeTagValue2")
        testedLogger.removeTagsWithKey(fakeTagKey)
        testedLogger.log(fakeLevel, fakeMessage)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        assertThat(eventsWritten).hasSize(1)
        val event0 = JsonParser.parseString(eventsWritten[0].eventData) as JsonObject
        assertThat(event0.getString("ddtags")).contains("env:" + stubSdkCore.getDatadogContext().env)
        assertThat(event0.getString("ddtags")).contains("version:" + stubSdkCore.getDatadogContext().version)
        assertThat(event0.getString("ddtags")).contains("variant:" + stubSdkCore.getDatadogContext().variant)
        assertThat(event0.getString("ddtags")).contains("service:" + stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("service")).isEqualTo(stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("message")).isEqualTo(fakeMessage)
        assertThat(event0.getString("status")).isEqualTo(LEVEL_NAMES[fakeLevel])
        assertThat(event0.getString("ddtags")).doesNotContain("${fakeTagKey.lowercase()}:")
    }

    // endregion

    // region Event Mapper

    @RepeatedTest(16)
    fun `M send mapped log W LogsConfiguration#Builder#setEventMapper() + Logger#log()`(
        @StringForgery fakeMessage: String,
        @StringForgery fakeMappedMessage: String,
        @IntForgery(Log.VERBOSE, 10) fakeLevel: Int,
        @IntForgery(Log.VERBOSE, 10) fakeMappedLevel: Int
    ) {
        // Given
        val stubMapper = EventMapper<LogEvent> { event ->
            event.message = fakeMappedMessage
            event.status = LogEvent.Status.fromJson(LEVEL_NAMES[fakeMappedLevel])
            event
        }
        val fakeLogsConfiguration = LogsConfiguration.Builder()
            .setEventMapper(stubMapper)
            .build()
        Logs.enable(fakeLogsConfiguration, stubSdkCore)
        val testedLogger = Logger.Builder(stubSdkCore).build()

        // When
        testedLogger.log(fakeLevel, fakeMessage)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.LOGS_FEATURE_NAME)
        assertThat(eventsWritten).hasSize(1)
        val event0 = JsonParser.parseString(eventsWritten[0].eventData) as JsonObject
        assertThat(event0.getString("service")).isEqualTo(stubSdkCore.getDatadogContext().service)
        assertThat(event0.getString("message")).isEqualTo(fakeMappedMessage)
        assertThat(event0.getString("status")).isEqualTo(LEVEL_NAMES[fakeMappedLevel])
    }

    // endregion

    companion object {
        @JvmStatic
        fun logLevels(): List<Arguments> = listOf(
            Arguments.of(LogLevel.TRACE, "trace"),
            Arguments.of(LogLevel.DEBUG, "debug"),
            Arguments.of(LogLevel.INFO, "info"),
            Arguments.of(LogLevel.NOTICE, "notice"),
            Arguments.of(LogLevel.WARN, "warn"),
            Arguments.of(LogLevel.ERROR, "error"),
            Arguments.of(LogLevel.CRITICAL, "critical"),
            Arguments.of(LogLevel.EMERGENCY, "emergency")
        )

        @JvmStatic
        fun androidLogLevels(): List<Arguments> = listOf(
            Arguments.of(Log.VERBOSE, "trace"),
            Arguments.of(Log.DEBUG, "debug"),
            Arguments.of(Log.INFO, "info"),
            Arguments.of(Log.WARN, "warn"),
            Arguments.of(Log.ERROR, "error"),
            Arguments.of(Log.ASSERT, "critical")
        )

        val LEVEL_NAMES = listOf(
            "debug",
            "debug",
            "trace",
            "debug",
            "info",
            "warn",
            "error",
            "critical",
            "debug",
            "emergency"
        )
    }
}
