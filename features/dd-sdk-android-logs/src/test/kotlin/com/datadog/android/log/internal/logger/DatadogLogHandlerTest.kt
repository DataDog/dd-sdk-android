/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.log.internal.logger

import com.datadog.android.api.InternalLogger
import com.datadog.android.api.context.DatadogContext
import com.datadog.android.api.feature.EventWriteScope
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureScope
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.api.storage.DataWriter
import com.datadog.android.api.storage.EventBatchWriter
import com.datadog.android.api.storage.EventType
import com.datadog.android.core.sampling.Sampler
import com.datadog.android.internal.FeatureContextKeys
import com.datadog.android.internal.rum.RumContext
import com.datadog.android.internal.time.TimeProvider
import com.datadog.android.log.LogAttributes
import com.datadog.android.log.LogLevel
import com.datadog.android.log.assertj.LogEventAssert.Companion.assertThat
import com.datadog.android.log.internal.LogsFeature
import com.datadog.android.log.internal.domain.DatadogLogGenerator
import com.datadog.android.log.model.LogEvent
import com.datadog.android.utils.extension.asLogStatus
import com.datadog.android.utils.extension.toIsoFormattedTimestamp
import com.datadog.android.utils.forge.Configurator
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.annotation.StringForgeryType
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(Configurator::class)
internal class DatadogLogHandlerTest {

    private lateinit var testedHandler: LogHandler

    private lateinit var fakeServiceName: String
    private lateinit var fakeLoggerName: String
    private lateinit var fakeMessage: String
    private lateinit var fakeTags: Set<String>
    private lateinit var fakeAttributes: Map<String, Any?>
    private lateinit var fakeLevel: LogLevel

    private var fakeTimestamp: Long = 0L

    @Forgery
    lateinit var fakeThrowable: Throwable

    @Forgery
    lateinit var fakeDatadogContext: DatadogContext

    @Forgery
    lateinit var fakeRumContext: RumContext

    @Mock
    lateinit var mockSdkCore: FeatureSdkCore

    @Mock
    lateinit var mockTimeProvider: TimeProvider

    @Mock
    lateinit var mockLogsFeatureScope: FeatureScope

    @Mock
    lateinit var mockLogsFeature: LogsFeature

    @Mock
    lateinit var mockRumFeature: FeatureScope

    @Mock
    lateinit var mockEventWriteScope: EventWriteScope

    @Mock
    lateinit var mockEventBatchWriter: EventBatchWriter

    @Mock
    lateinit var mockWriter: DataWriter<LogEvent>

    @Mock
    lateinit var mockSampler: Sampler<Unit>

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @BeforeEach
    fun `set up`(forge: Forge) {
        fakeServiceName = forge.anAlphabeticalString()
        fakeLoggerName = forge.anAlphabeticalString()
        fakeMessage = forge.anAlphabeticalString()
        fakeLevel = forge.getForgery()
        fakeTimestamp = forge.aLong(min = 0L)
        fakeAttributes = forge.aMap { anAlphabeticalString() to anInt() }
        fakeTags = forge.aList { anAlphabeticalString() }.toSet()
        fakeDatadogContext = fakeDatadogContext.copy(
            service = fakeServiceName,
            time = fakeDatadogContext.time.copy(
                serverTimeOffsetMs = 0L
            ),
            featuresContext = fakeDatadogContext.featuresContext.toMutableMap().apply {
                put(
                    Feature.RUM_FEATURE_NAME,
                    mapOf(
                        FeatureContextKeys.RUM_CONTEXT to fakeRumContext
                    )
                )
            }
        )

        whenever(
            mockSdkCore.getFeature(Feature.LOGS_FEATURE_NAME)
        ) doReturn mockLogsFeatureScope
        whenever(mockLogsFeatureScope.unwrap<LogsFeature>()) doReturn mockLogsFeature
        whenever(mockEventWriteScope.invoke(any())) doAnswer {
            val callback = it.getArgument<(EventBatchWriter) -> Unit>(0)
            callback.invoke(mockEventBatchWriter)
        }
        whenever(mockLogsFeatureScope.withWriteContext(any(), any())) doAnswer {
            val callback = it.getArgument<(DatadogContext, EventWriteScope) -> Unit>(it.arguments.lastIndex)
            callback.invoke(fakeDatadogContext, mockEventWriteScope)
        }

        whenever(
            mockSdkCore.getFeature(Feature.RUM_FEATURE_NAME)
        ) doReturn mockRumFeature

        whenever(mockSdkCore.timeProvider) doReturn mockTimeProvider
        whenever(mockTimeProvider.getDeviceTimestampMillis()) doReturn fakeTimestamp

        testedHandler = DatadogLogHandler(
            loggerName = fakeLoggerName,
            logGenerator = DatadogLogGenerator(
                fakeServiceName,
                mockInternalLogger
            ),
            sdkCore = mockSdkCore,
            writer = mockWriter,
            attachNetworkInfo = true
        )
    }

    @Test
    fun `forward log to LogWriter`() {
        // When
        testedHandler.handleLog(
            fakeLevel,
            fakeMessage,
            null,
            fakeAttributes,
            fakeTags
        )

        // Then
        verify(mockLogsFeatureScope).withWriteContext(
            eq(setOf(Feature.RUM_FEATURE_NAME, Feature.TRACING_FEATURE_NAME)),
            any()
        )
        argumentCaptor<LogEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))

            assertThat(lastValue)
                .hasServiceName(fakeServiceName)
                .hasLoggerName(fakeLoggerName)
                .hasThreadName(Thread.currentThread().name)
                .hasStatus(fakeLevel.asLogStatus())
                .hasMessage(fakeMessage)
                .hasDate(fakeTimestamp.toIsoFormattedTimestamp())
                .hasNetworkInfo(fakeDatadogContext.networkInfo)
                .hasUserInfo(fakeDatadogContext.userInfo)
                .hasBuildId(fakeDatadogContext.appBuildId)
                .hasBuildVersion(fakeDatadogContext.versionCode)
                .hasExactlyAttributes(
                    fakeAttributes + mapOf(
                        LogAttributes.RUM_APPLICATION_ID to fakeRumContext.applicationId,
                        LogAttributes.RUM_SESSION_ID to fakeRumContext.sessionId,
                        LogAttributes.RUM_VIEW_ID to fakeRumContext.viewId,
                        LogAttributes.RUM_ACTION_ID to fakeRumContext.actionId
                    )
                )
                .hasExactlyTags(
                    fakeTags + setOf(
                        "${LogAttributes.ENV}:${fakeDatadogContext.env}",
                        "${LogAttributes.APPLICATION_VERSION}:${fakeDatadogContext.version}",
                        "${LogAttributes.VARIANT}:${fakeDatadogContext.variant}",
                        "${LogAttributes.SERVICE}:$fakeServiceName"
                    )
                )
                .doesNotHaveError()
        }
    }

    @Test
    fun `M not forward log to LogWriter W level is below the min supported`(
        forge: Forge
    ) {
        // Given
        fakeLevel = forge.anElementFrom(LogLevel.entries.dropLast(1))
        testedHandler = DatadogLogHandler(
            loggerName = fakeLoggerName,
            logGenerator = DatadogLogGenerator(
                fakeServiceName,
                mockInternalLogger
            ),
            sdkCore = mockSdkCore,
            writer = mockWriter,
            attachNetworkInfo = true,
            minLogLevel = forge.anElementFrom(LogLevel.entries.filter { it > fakeLevel })
        )

        // When
        testedHandler.handleLog(
            fakeLevel,
            fakeMessage,
            forge.aNullable { fakeThrowable },
            fakeAttributes,
            fakeTags
        )

        // Then
        verifyNoInteractions(mockWriter, mockSampler)
    }

    @Test
    fun `forward log to LogWriter with throwable`() {
        // When
        testedHandler.handleLog(
            fakeLevel,
            fakeMessage,
            fakeThrowable,
            fakeAttributes,
            fakeTags
        )

        // Then
        verify(mockLogsFeatureScope).withWriteContext(
            eq(setOf(Feature.RUM_FEATURE_NAME, Feature.TRACING_FEATURE_NAME)),
            any()
        )
        argumentCaptor<LogEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))

            assertThat(lastValue)
                .hasServiceName(fakeServiceName)
                .hasLoggerName(fakeLoggerName)
                .hasThreadName(Thread.currentThread().name)
                .hasStatus(fakeLevel.asLogStatus())
                .hasMessage(fakeMessage)
                .hasDate(fakeTimestamp.toIsoFormattedTimestamp())
                .hasNetworkInfo(fakeDatadogContext.networkInfo)
                .hasUserInfo(fakeDatadogContext.userInfo)
                .hasAccountInfo(fakeDatadogContext.accountInfo)
                .hasBuildId(fakeDatadogContext.appBuildId)
                .hasBuildVersion(fakeDatadogContext.versionCode)
                .hasExactlyAttributes(
                    fakeAttributes + mapOf(
                        LogAttributes.RUM_APPLICATION_ID to fakeRumContext.applicationId,
                        LogAttributes.RUM_SESSION_ID to fakeRumContext.sessionId,
                        LogAttributes.RUM_VIEW_ID to fakeRumContext.viewId,
                        LogAttributes.RUM_ACTION_ID to fakeRumContext.actionId
                    )
                )
                .hasExactlyTags(
                    fakeTags + setOf(
                        "${LogAttributes.ENV}:${fakeDatadogContext.env}",
                        "${LogAttributes.APPLICATION_VERSION}:${fakeDatadogContext.version}",
                        "${LogAttributes.VARIANT}:${fakeDatadogContext.variant}",
                        "${LogAttributes.SERVICE}:$fakeServiceName"
                    )
                )
                .hasError(
                    LogEvent.Error(
                        kind = fakeThrowable.javaClass.canonicalName,
                        message = fakeThrowable.message,
                        stack = fakeThrowable.stackTraceToString(),
                        threads = null
                    )
                )
        }
    }

    @Test
    fun `forward log to LogWriter with error strings`(
        @StringForgery errorKind: String,
        @StringForgery errorMessage: String,
        @StringForgery errorStack: String
    ) {
        // When
        testedHandler.handleLog(
            fakeLevel,
            fakeMessage,
            errorKind,
            errorMessage,
            errorStack,
            fakeAttributes,
            fakeTags
        )

        // Then
        verify(mockLogsFeatureScope).withWriteContext(
            eq(setOf(Feature.RUM_FEATURE_NAME, Feature.TRACING_FEATURE_NAME)),
            any()
        )
        argumentCaptor<LogEvent>().apply {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))

            assertThat(lastValue)
                .hasServiceName(fakeServiceName)
                .hasLoggerName(fakeLoggerName)
                .hasThreadName(Thread.currentThread().name)
                .hasStatus(fakeLevel.asLogStatus())
                .hasMessage(fakeMessage)
                .hasDate(fakeTimestamp.toIsoFormattedTimestamp())
                .hasNetworkInfo(fakeDatadogContext.networkInfo)
                .hasUserInfo(fakeDatadogContext.userInfo)
                .hasAccountInfo(fakeDatadogContext.accountInfo)
                .hasBuildId(fakeDatadogContext.appBuildId)
                .hasBuildVersion(fakeDatadogContext.versionCode)
                .hasExactlyAttributes(
                    fakeAttributes + mapOf(
                        LogAttributes.RUM_APPLICATION_ID to fakeRumContext.applicationId,
                        LogAttributes.RUM_SESSION_ID to fakeRumContext.sessionId,
                        LogAttributes.RUM_VIEW_ID to fakeRumContext.viewId,
                        LogAttributes.RUM_ACTION_ID to fakeRumContext.actionId
                    )
                )
                .hasExactlyTags(
                    fakeTags + setOf(
                        "${LogAttributes.ENV}:${fakeDatadogContext.env}",
                        "${LogAttributes.APPLICATION_VERSION}:${fakeDatadogContext.version}",
                        "${LogAttributes.VARIANT}:${fakeDatadogContext.variant}",
                        "${LogAttributes.SERVICE}:$fakeServiceName"
                    )
                )
                .hasError(
                    LogEvent.Error(
                        kind = errorKind,
                        message = errorMessage,
                        stack = errorStack
                    )
                )
        }
    }

    // region Forwarding to RUM

    @Test
    fun `doesn't forward low level log to RumMonitor`(forge: Forge) {
        // Given
        fakeLevel = forge.anElementFrom(LogLevel.entries.filter { it < LogLevel.ERROR })

        // When
        testedHandler.handleLog(
            fakeLevel,
            fakeMessage,
            fakeThrowable,
            fakeAttributes,
            fakeTags
        )

        // Then
        verifyNoInteractions(mockRumFeature)
    }

    @Test
    fun `M skip RUM error forwarding W logging Notice with error details`(
        @StringForgery errorKind: String,
        @StringForgery errorMessage: String,
        @StringForgery errorStack: String
    ) {
        // When
        testedHandler.handleLog(LogLevel.NOTICE, fakeMessage, fakeThrowable, fakeAttributes, fakeTags)
        testedHandler.handleLog(
            LogLevel.NOTICE,
            fakeMessage,
            errorKind,
            errorMessage,
            errorStack,
            fakeAttributes,
            fakeTags
        )

        // Then
        argumentCaptor<LogEvent> {
            verify(mockWriter, times(2)).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))
            assertThat(firstValue).hasStatus(LogEvent.Status.NOTICE)
            assertThat(secondValue).hasStatus(LogEvent.Status.NOTICE)
        }
        verifyNoInteractions(mockRumFeature)
    }

    @ParameterizedTest
    @EnumSource(value = LogLevel::class, names = ["ERROR", "CRITICAL", "EMERGENCY"])
    fun `forward error log to RumMonitor`(logLevel: LogLevel) {
        // When
        testedHandler.handleLog(
            logLevel,
            fakeMessage,
            null,
            fakeAttributes,
            fakeTags
        )

        // Then
        verify(mockRumFeature).sendEvent(
            mapOf(
                "type" to "logger_error",
                "message" to fakeMessage,
                "throwable" to null,
                "attributes" to fakeAttributes
            )
        )
    }

    @ParameterizedTest
    @EnumSource(value = LogLevel::class, names = ["ERROR", "CRITICAL", "EMERGENCY"])
    fun `forward error log to RumMonitor with throwable`(logLevel: LogLevel) {
        // When
        testedHandler.handleLog(
            logLevel,
            fakeMessage,
            fakeThrowable,
            fakeAttributes,
            fakeTags
        )

        // Then
        verify(mockRumFeature).sendEvent(
            mapOf(
                "type" to "logger_error",
                "message" to fakeMessage,
                "throwable" to fakeThrowable,
                "attributes" to fakeAttributes
            )
        )
    }

    @Test
    fun `doesn't forward low level log with string errors to RumMonitor`(
        forge: Forge,
        @StringForgery errorKind: String,
        @StringForgery errorMessage: String,
        @StringForgery errorStack: String
    ) {
        // Given
        fakeLevel = forge.anElementFrom(LogLevel.entries.filter { it < LogLevel.ERROR })

        // When
        testedHandler.handleLog(
            fakeLevel,
            fakeMessage,
            errorKind,
            errorMessage,
            errorStack,
            fakeAttributes,
            fakeTags
        )

        // Then
        verifyNoInteractions(mockRumFeature)
    }

    @ParameterizedTest
    @EnumSource(value = LogLevel::class, names = ["ERROR", "CRITICAL", "EMERGENCY"])
    fun `forward error log with error strings to RumMonitor`(
        logLevel: LogLevel,
        @StringForgery errorKind: String,
        @StringForgery errorMessage: String,
        @StringForgery errorStack: String
    ) {
        // When
        testedHandler.handleLog(
            logLevel,
            fakeMessage,
            errorKind,
            errorMessage,
            errorStack,
            fakeAttributes,
            fakeTags
        )

        // Then
        verify(mockRumFeature).sendEvent(
            mapOf(
                "type" to "logger_error_with_stacktrace",
                "message" to fakeMessage,
                "stacktrace" to errorStack,
                "attributes" to fakeAttributes
            )
        )
    }

    @ParameterizedTest
    @EnumSource(value = LogLevel::class, names = ["ERROR", "CRITICAL", "EMERGENCY"])
    fun `forward error log with feature attributes to RumMonitor`(
        logLevel: LogLevel,
        @StringForgery(regex = "feature\\.[a-z]+") key: String,
        @StringForgery value: String
    ) {
        // Given
        whenever(mockLogsFeature.getAttributes()) doReturn mapOf(
            key to value
        )

        // When
        testedHandler.handleLog(
            logLevel,
            fakeMessage,
            fakeThrowable,
            fakeAttributes,
            fakeTags
        )

        // Then
        argumentCaptor<Map<String, Any?>> {
            verify(mockRumFeature).sendEvent(
                capture()
            )
            @Suppress("UNCHECKED_CAST")
            assertThat(lastValue["attributes"] as Map<String, *>)
                .containsEntry(key, value)
                .containsAllEntriesOf(fakeAttributes)
        }
    }

    @ParameterizedTest
    @EnumSource(value = LogLevel::class, names = ["ERROR", "CRITICAL", "EMERGENCY"])
    fun `forward error log with feature attributes and error strings to RumMonitor`(
        logLevel: LogLevel,
        @StringForgery errorKind: String,
        @StringForgery errorMessage: String,
        @StringForgery errorStack: String,
        @StringForgery(regex = "feature\\.[a-z]+") key: String,
        @StringForgery value: String
    ) {
        // Given
        whenever(mockLogsFeature.getAttributes()) doReturn mapOf(
            key to value
        )

        // When
        testedHandler.handleLog(
            logLevel,
            fakeMessage,
            errorKind,
            errorMessage,
            errorStack,
            fakeAttributes,
            fakeTags
        )

        // Then
        argumentCaptor<Map<String, Any?>> {
            verify(mockRumFeature).sendEvent(
                capture()
            )
            @Suppress("UNCHECKED_CAST")
            assertThat(lastValue["attributes"] as Map<String, *>)
                .containsEntry(key, value)
                .containsAllEntriesOf(fakeAttributes)
        }
    }

    // endregion

    @Test
    fun `forward log with custom timestamp to LogWriter`(forge: Forge) {
        // Given
        val customTimestamp = forge.aPositiveLong()
        val serverTimeOffsetMs = forge.aLong(min = -10000L, max = 10000L)
        fakeDatadogContext = fakeDatadogContext.copy(
            time = fakeDatadogContext.time.copy(
                serverTimeOffsetMs = serverTimeOffsetMs
            )
        )

        // When
        testedHandler.handleLog(
            fakeLevel,
            fakeMessage,
            fakeThrowable,
            fakeAttributes,
            fakeTags,
            customTimestamp
        )

        // Then
        verify(mockLogsFeatureScope).withWriteContext(
            eq(setOf(Feature.RUM_FEATURE_NAME, Feature.TRACING_FEATURE_NAME)),
            any()
        )
        argumentCaptor<LogEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))

            assertThat(lastValue)
                .hasServiceName(fakeServiceName)
                .hasLoggerName(fakeLoggerName)
                .hasThreadName(Thread.currentThread().name)
                .hasStatus(fakeLevel.asLogStatus())
                .hasMessage(fakeMessage)
                .hasDate((customTimestamp + serverTimeOffsetMs).toIsoFormattedTimestamp())
                .hasNetworkInfo(fakeDatadogContext.networkInfo)
                .hasUserInfo(fakeDatadogContext.userInfo)
                .hasAccountInfo(fakeDatadogContext.accountInfo)
                .hasBuildId(fakeDatadogContext.appBuildId)
                .hasBuildVersion(fakeDatadogContext.versionCode)
                .hasExactlyAttributes(
                    fakeAttributes + mapOf(
                        LogAttributes.RUM_APPLICATION_ID to fakeRumContext.applicationId,
                        LogAttributes.RUM_SESSION_ID to fakeRumContext.sessionId,
                        LogAttributes.RUM_VIEW_ID to fakeRumContext.viewId,
                        LogAttributes.RUM_ACTION_ID to fakeRumContext.actionId
                    )
                )
                .hasExactlyTags(
                    fakeTags + setOf(
                        "${LogAttributes.ENV}:${fakeDatadogContext.env}",
                        "${LogAttributes.APPLICATION_VERSION}:${fakeDatadogContext.version}",
                        "${LogAttributes.VARIANT}:${fakeDatadogContext.variant}",
                        "${LogAttributes.SERVICE}:$fakeServiceName"
                    )
                )
        }
    }

    @Test
    fun `forward log to LogWriter on background thread`(forge: Forge) {
        // Given
        val threadName = forge.anAlphabeticalString()
        val countDownLatch = CountDownLatch(1)

        // When
        val thread = Thread(
            {
                testedHandler.handleLog(
                    fakeLevel,
                    fakeMessage,
                    fakeThrowable,
                    fakeAttributes,
                    fakeTags
                )
                countDownLatch.countDown()
            },
            threadName
        )

        thread.start()
        countDownLatch.await(1, TimeUnit.SECONDS)

        // Then
        verify(mockLogsFeatureScope).withWriteContext(
            eq(setOf(Feature.RUM_FEATURE_NAME, Feature.TRACING_FEATURE_NAME)),
            any()
        )
        argumentCaptor<LogEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))

            assertThat(lastValue)
                .hasServiceName(fakeServiceName)
                .hasLoggerName(fakeLoggerName)
                .hasThreadName(threadName)
                .hasStatus(fakeLevel.asLogStatus())
                .hasMessage(fakeMessage)
                .hasDate(fakeTimestamp.toIsoFormattedTimestamp())
                .hasNetworkInfo(fakeDatadogContext.networkInfo)
                .hasUserInfo(fakeDatadogContext.userInfo)
                .hasAccountInfo(fakeDatadogContext.accountInfo)
                .hasBuildId(fakeDatadogContext.appBuildId)
                .hasBuildVersion(fakeDatadogContext.versionCode)
                .hasExactlyAttributes(
                    fakeAttributes + mapOf(
                        LogAttributes.RUM_APPLICATION_ID to fakeRumContext.applicationId,
                        LogAttributes.RUM_SESSION_ID to fakeRumContext.sessionId,
                        LogAttributes.RUM_VIEW_ID to fakeRumContext.viewId,
                        LogAttributes.RUM_ACTION_ID to fakeRumContext.actionId
                    )
                )
                .hasExactlyTags(
                    fakeTags + setOf(
                        "${LogAttributes.ENV}:${fakeDatadogContext.env}",
                        "${LogAttributes.APPLICATION_VERSION}:${fakeDatadogContext.version}",
                        "${LogAttributes.VARIANT}:${fakeDatadogContext.variant}",
                        "${LogAttributes.SERVICE}:$fakeServiceName"
                    )
                )
        }
    }

    @Test
    fun `forward log to LogWriter without network info`() {
        // Given
        testedHandler = DatadogLogHandler(
            loggerName = fakeLoggerName,
            logGenerator = DatadogLogGenerator(
                fakeServiceName,
                mockInternalLogger
            ),
            sdkCore = mockSdkCore,
            writer = mockWriter,
            attachNetworkInfo = false
        )

        // When
        testedHandler.handleLog(
            fakeLevel,
            fakeMessage,
            fakeThrowable,
            fakeAttributes,
            fakeTags
        )

        // Then
        verify(mockLogsFeatureScope).withWriteContext(
            eq(setOf(Feature.RUM_FEATURE_NAME, Feature.TRACING_FEATURE_NAME)),
            any()
        )
        argumentCaptor<LogEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))

            assertThat(lastValue)
                .hasServiceName(fakeServiceName)
                .hasLoggerName(fakeLoggerName)
                .hasThreadName(Thread.currentThread().name)
                .hasStatus(fakeLevel.asLogStatus())
                .hasMessage(fakeMessage)
                .hasDate(fakeTimestamp.toIsoFormattedTimestamp())
                .doesNotHaveNetworkInfo()
                .hasUserInfo(fakeDatadogContext.userInfo)
                .hasAccountInfo(fakeDatadogContext.accountInfo)
                .hasBuildId(fakeDatadogContext.appBuildId)
                .hasBuildVersion(fakeDatadogContext.versionCode)
                .hasExactlyAttributes(
                    fakeAttributes + mapOf(
                        LogAttributes.RUM_APPLICATION_ID to fakeRumContext.applicationId,
                        LogAttributes.RUM_SESSION_ID to fakeRumContext.sessionId,
                        LogAttributes.RUM_VIEW_ID to fakeRumContext.viewId,
                        LogAttributes.RUM_ACTION_ID to fakeRumContext.actionId
                    )
                )
                .hasExactlyTags(
                    fakeTags + setOf(
                        "${LogAttributes.ENV}:${fakeDatadogContext.env}",
                        "${LogAttributes.APPLICATION_VERSION}:${fakeDatadogContext.version}",
                        "${LogAttributes.VARIANT}:${fakeDatadogContext.variant}",
                        "${LogAttributes.SERVICE}:$fakeServiceName"
                    )
                )
        }
    }

    @Test
    fun `forward minimal log to LogWriter`() {
        // Given
        fakeDatadogContext = fakeDatadogContext.copy(
            featuresContext = fakeDatadogContext.featuresContext.toMutableMap().apply {
                remove(Feature.RUM_FEATURE_NAME)
            }
        )
        testedHandler = DatadogLogHandler(
            loggerName = fakeLoggerName,
            logGenerator = DatadogLogGenerator(
                fakeServiceName,
                mockInternalLogger
            ),
            sdkCore = mockSdkCore,
            writer = mockWriter,
            attachNetworkInfo = false
        )

        // When
        testedHandler.handleLog(
            fakeLevel,
            fakeMessage,
            null,
            emptyMap(),
            emptySet()
        )

        // Then
        verify(mockLogsFeatureScope).withWriteContext(
            eq(setOf(Feature.RUM_FEATURE_NAME, Feature.TRACING_FEATURE_NAME)),
            any()
        )
        argumentCaptor<LogEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))

            assertThat(lastValue)
                .hasServiceName(fakeServiceName)
                .hasLoggerName(fakeLoggerName)
                .hasThreadName(Thread.currentThread().name)
                .hasStatus(fakeLevel.asLogStatus())
                .hasMessage(fakeMessage)
                .hasDate(fakeTimestamp.toIsoFormattedTimestamp())
                .doesNotHaveNetworkInfo()
                .hasUserInfo(fakeDatadogContext.userInfo)
                .hasAccountInfo(fakeDatadogContext.accountInfo)
                .hasBuildId(fakeDatadogContext.appBuildId)
                .hasBuildVersion(fakeDatadogContext.versionCode)
                .hasExactlyAttributes(emptyMap())
                .hasExactlyTags(
                    setOf(
                        "${LogAttributes.ENV}:${fakeDatadogContext.env}",
                        "${LogAttributes.APPLICATION_VERSION}:${fakeDatadogContext.version}",
                        "${LogAttributes.VARIANT}:${fakeDatadogContext.variant}",
                        "${LogAttributes.SERVICE}:$fakeServiceName"
                    )
                )
                .doesNotHaveError()
        }
    }

    // region Attributes

    @Test
    fun `M add feature attributes W handleLog`(
        @StringForgery key: String,
        @StringForgery value: String
    ) {
        // Given
        whenever(mockLogsFeature.getAttributes()) doReturn mapOf(
            key to value
        )

        // When
        testedHandler.handleLog(
            fakeLevel,
            fakeMessage,
            fakeThrowable,
            emptyMap(),
            fakeTags
        )

        // Then
        argumentCaptor<LogEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))

            assertThat(lastValue.additionalProperties)
                .containsEntry(key, value)
        }
    }

    @Test
    fun `M combine feature attributes with logged attributes W handleLog`(
        @StringForgery(regex = "feature\\.[a-z]+") key: String,
        @StringForgery value: String,
        @StringForgery(regex = "logger\\.[a-z]+") loggerKey: String,
        @StringForgery loggerValue: String
    ) {
        // Given
        whenever(mockLogsFeature.getAttributes()) doReturn mapOf(
            key to value
        )

        // When
        testedHandler.handleLog(
            fakeLevel,
            fakeMessage,
            fakeThrowable,
            mapOf(loggerKey to loggerValue),
            fakeTags
        )

        // Then
        argumentCaptor<LogEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))

            assertThat(lastValue.additionalProperties)
                .containsEntry(key, value)
                .containsEntry(loggerKey, loggerValue)
        }
    }

    @Test
    fun `M overwrite attributes with logged attributes W handleLog`(
        @StringForgery key: String,
        @StringForgery value: String,
        @StringForgery loggerValue: String
    ) {
        // Given
        whenever(mockLogsFeature.getAttributes()) doReturn mapOf(
            key to value
        )

        // When
        testedHandler.handleLog(
            fakeLevel,
            fakeMessage,
            fakeThrowable,
            mapOf(key to loggerValue),
            fakeTags
        )

        // Then
        argumentCaptor<LogEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))

            assertThat(lastValue.additionalProperties)
                .containsEntry(key, loggerValue)
        }
    }

    // endregion

    @Test
    fun `it will add the span id and trace id if we active an active tracer`(
        @StringForgery(type = StringForgeryType.HEXADECIMAL) fakeSpanId: String,
        @StringForgery(type = StringForgeryType.HEXADECIMAL) fakeTraceId: String
    ) {
        // Given
        val threadName = Thread.currentThread().name

        val tracingContext = mapOf(
            "context@$threadName" to mapOf(
                "span_id" to fakeSpanId,
                "trace_id" to fakeTraceId
            )
        )
        fakeDatadogContext = fakeDatadogContext.copy(
            featuresContext = fakeDatadogContext.featuresContext.toMutableMap().apply {
                put(Feature.TRACING_FEATURE_NAME, tracingContext)
            }
        )

        // When
        testedHandler.handleLog(
            fakeLevel,
            fakeMessage,
            fakeThrowable,
            fakeAttributes,
            fakeTags
        )

        // Then
        verify(mockLogsFeatureScope).withWriteContext(
            eq(setOf(Feature.RUM_FEATURE_NAME, Feature.TRACING_FEATURE_NAME)),
            any()
        )
        argumentCaptor<LogEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))

            assertThat(lastValue.additionalProperties)
                .containsEntry(LogAttributes.DD_TRACE_ID, fakeTraceId)
                .containsEntry(LogAttributes.DD_SPAN_ID, fakeSpanId)
        }
    }

    @Test
    fun `it will not add trace deps if we do not have active an active tracer`() {
        // When
        testedHandler.handleLog(
            fakeLevel,
            fakeMessage,
            fakeThrowable,
            fakeAttributes,
            fakeTags
        )

        // Then
        argumentCaptor<LogEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))

            assertThat(lastValue.additionalProperties)
                .doesNotContainKey(LogAttributes.DD_TRACE_ID)
                .doesNotContainKey(LogAttributes.DD_SPAN_ID)
        }
    }

    @Test
    fun `it will add the Rum context`() {
        // When
        testedHandler.handleLog(
            fakeLevel,
            fakeMessage,
            null,
            fakeAttributes,
            fakeTags
        )

        // Then
        verify(mockLogsFeatureScope).withWriteContext(
            eq(setOf(Feature.RUM_FEATURE_NAME, Feature.TRACING_FEATURE_NAME)),
            any()
        )
        argumentCaptor<LogEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))

            assertThat(lastValue.additionalProperties)
                .containsEntry(
                    LogAttributes.RUM_APPLICATION_ID,
                    fakeRumContext.applicationId
                )
                .containsEntry(LogAttributes.RUM_SESSION_ID, fakeRumContext.sessionId)
                .containsEntry(LogAttributes.RUM_VIEW_ID, fakeRumContext.viewId)
                .containsEntry(LogAttributes.RUM_ACTION_ID, fakeRumContext.actionId)
        }
    }

    @Test
    fun `it will not add trace deps if the flag was set to false`() {
        // Given
        testedHandler = DatadogLogHandler(
            loggerName = fakeLoggerName,
            logGenerator = DatadogLogGenerator(
                fakeServiceName,
                mockInternalLogger
            ),
            sdkCore = mockSdkCore,
            writer = mockWriter,
            attachNetworkInfo = true,
            bundleWithTraces = false
        )
        // When
        testedHandler.handleLog(
            fakeLevel,
            fakeMessage,
            fakeThrowable,
            fakeAttributes,
            fakeTags
        )

        // Then
        verify(mockLogsFeatureScope).withWriteContext(
            eq(setOf(Feature.RUM_FEATURE_NAME)),
            any()
        )
        argumentCaptor<LogEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))

            assertThat(lastValue.additionalProperties)
                .doesNotContainKey(LogAttributes.DD_TRACE_ID)
                .doesNotContainKey(LogAttributes.DD_SPAN_ID)
        }
    }

    @Test
    fun `it will sample out the logs when required`() {
        // Given
        whenever(mockSampler.sample(Unit)).thenReturn(false)
        testedHandler = DatadogLogHandler(
            loggerName = fakeLoggerName,
            logGenerator = DatadogLogGenerator(
                fakeServiceName,
                mockInternalLogger
            ),
            sdkCore = mockSdkCore,
            writer = mockWriter,
            attachNetworkInfo = true,
            bundleWithTraces = false,
            sampler = mockSampler
        )

        // When
        testedHandler.handleLog(
            fakeLevel,
            fakeMessage,
            fakeThrowable,
            fakeAttributes,
            fakeTags
        )

        // Then
        verifyNoInteractions(mockWriter)
    }

    @Test
    fun `it will sample in the logs when required`() {
        // Given
        whenever(mockSampler.sample(Unit)).thenReturn(true)
        testedHandler = DatadogLogHandler(
            loggerName = fakeLoggerName,
            logGenerator = DatadogLogGenerator(
                fakeServiceName,
                mockInternalLogger
            ),
            sdkCore = mockSdkCore,
            writer = mockWriter,
            attachNetworkInfo = true,
            bundleWithTraces = false,
            sampler = mockSampler
        )

        // When
        testedHandler.handleLog(
            fakeLevel,
            fakeMessage,
            fakeThrowable,
            fakeAttributes,
            fakeTags
        )

        // Then
        argumentCaptor<LogEvent> {
            verify(mockWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.DEFAULT))

            assertThat(lastValue)
                .hasServiceName(fakeServiceName)
                .hasLoggerName(fakeLoggerName)
                .hasStatus(fakeLevel.asLogStatus())
                .hasMessage(fakeMessage)
                .hasDate(fakeTimestamp.toIsoFormattedTimestamp())
                .hasNetworkInfo(fakeDatadogContext.networkInfo)
                .hasUserInfo(fakeDatadogContext.userInfo)
                .hasAccountInfo(fakeDatadogContext.accountInfo)
                .hasBuildId(fakeDatadogContext.appBuildId)
                .hasBuildVersion(fakeDatadogContext.versionCode)
                .hasExactlyAttributes(
                    fakeAttributes + mapOf(
                        LogAttributes.RUM_APPLICATION_ID to fakeRumContext.applicationId,
                        LogAttributes.RUM_SESSION_ID to fakeRumContext.sessionId,
                        LogAttributes.RUM_VIEW_ID to fakeRumContext.viewId,
                        LogAttributes.RUM_ACTION_ID to fakeRumContext.actionId
                    )
                )
                .hasExactlyTags(
                    fakeTags + setOf(
                        "${LogAttributes.ENV}:${fakeDatadogContext.env}",
                        "${LogAttributes.APPLICATION_VERSION}:${fakeDatadogContext.version}",
                        "${LogAttributes.VARIANT}:${fakeDatadogContext.variant}",
                        "${LogAttributes.SERVICE}:$fakeServiceName"
                    )
                )
        }
    }
}
