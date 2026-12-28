/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.rum.internal

import android.app.ApplicationExitInfo
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.context.DatadogContext
import com.datadog.android.api.context.UserInfo
import com.datadog.android.api.feature.EventWriteScope
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureScope
import com.datadog.android.api.storage.DataWriter
import com.datadog.android.api.storage.EventBatchWriter
import com.datadog.android.api.storage.EventType
import com.datadog.android.core.InternalSdkCore
import com.datadog.android.core.feature.event.ThreadDump
import com.datadog.android.core.internal.persistence.Deserializer
import com.datadog.android.internal.FeatureContextKeys
import com.datadog.android.internal.rum.RumContext
import com.datadog.android.internal.time.TimeProvider
import com.datadog.android.rum.RumErrorSource
import com.datadog.android.rum.assertj.ErrorEventAssert
import com.datadog.android.rum.assertj.ViewEventAssert
import com.datadog.android.rum.internal.anr.ANRDetectorRunnable
import com.datadog.android.rum.internal.anr.ANRException
import com.datadog.android.rum.internal.anr.AndroidTraceParser
import com.datadog.android.rum.internal.domain.scope.toErrorSchemaType
import com.datadog.android.rum.model.ErrorEvent
import com.datadog.android.rum.model.ViewEvent
import com.datadog.android.rum.utils.forge.Configurator
import com.datadog.android.utils.verifyLog
import com.google.gson.JsonObject
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.annotation.StringForgery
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
import org.mockito.Mockito.mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.isNull
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.io.IOException
import java.util.concurrent.TimeUnit

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(Configurator::class)
internal class DatadogLateCrashReporterTest {

    private lateinit var testedHandler: LateCrashReporter

    @Mock
    lateinit var mockSdkCore: InternalSdkCore

    @Mock
    lateinit var mockRumFeatureScope: FeatureScope

    @Mock
    lateinit var mockRumWriter: DataWriter<Any>

    @Mock
    lateinit var mockRumEventDeserializer: Deserializer<JsonObject, Any>

    @Mock
    lateinit var mockEventBatchWriter: EventBatchWriter

    @Mock
    lateinit var mockEventWriteScope: EventWriteScope

    @Mock
    lateinit var mockAndroidTraceParser: AndroidTraceParser

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @Mock
    lateinit var mockTimeProvider: TimeProvider

    @LongForgery(min = MIN_SERVER_TIME_MS, max = MAX_SERVER_TIME_MS)
    var fakeCurrentTimeMs: Long = 0L

    @Forgery
    lateinit var fakeDatadogContext: DatadogContext

    @BeforeEach
    fun `set up`() {
        whenever(mockSdkCore.internalLogger) doReturn mockInternalLogger
        whenever(mockTimeProvider.getServerTimestampMillis()) doReturn fakeCurrentTimeMs
        whenever(mockSdkCore.timeProvider) doReturn mockTimeProvider
        whenever(mockSdkCore.getFeature(Feature.RUM_FEATURE_NAME)) doReturn mockRumFeatureScope

        whenever(mockEventWriteScope.invoke(any())) doAnswer {
            val callback = it.getArgument<(EventBatchWriter) -> Unit>(0)
            callback.invoke(mockEventBatchWriter)
        }
        whenever(mockRumFeatureScope.withWriteContext(any(), any())) doAnswer {
            val callback = it.getArgument<(DatadogContext, EventWriteScope) -> Unit>(it.arguments.lastIndex)
            callback.invoke(fakeDatadogContext, mockEventWriteScope)
        }

        testedHandler = DatadogLateCrashReporter(
            sdkCore = mockSdkCore,
            rumEventDeserializer = mockRumEventDeserializer,
            androidTraceParser = mockAndroidTraceParser
        )
    }

    // region handleNdkCrashEvent

    @Test
    fun `M send RUM view+error W handleNdkCrashEvent()`(
        @StringForgery crashMessage: String,
        @LongForgery(min = 1) fakeTimestamp: Long,
        @LongForgery(min = 1) fakeTimeSinceAppStartMs: Long,
        @StringForgery fakeSignalName: String,
        @StringForgery fakeStacktrace: String,
        @Forgery viewEvent: ViewEvent,
        @Forgery fakeUserInfo: UserInfo,
        forge: Forge
    ) {
        // Given
        val fakeServerOffset =
            forge.aLong(min = -fakeTimestamp, max = Long.MAX_VALUE - fakeTimestamp)
        fakeDatadogContext = fakeDatadogContext.copy(
            time = fakeDatadogContext.time.copy(
                serverTimeOffsetMs = fakeServerOffset
            )
        )

        val fakeViewEvent = viewEvent.copy(
            date = fakeCurrentTimeMs - forge.aLong(
                min = 0L,
                max = DatadogLateCrashReporter.VIEW_EVENT_AVAILABILITY_TIME_THRESHOLD - 1000
            ),
            usr = ViewEvent.Usr(
                id = fakeUserInfo.id,
                name = fakeUserInfo.name,
                email = fakeUserInfo.email,
                anonymousId = fakeUserInfo.anonymousId,
                additionalProperties = fakeUserInfo.additionalProperties.toMutableMap()
            )
        )
        val fakeViewEventJson = fakeViewEvent.toJson().asJsonObject

        whenever(mockRumEventDeserializer.deserialize(fakeViewEventJson))
            .doReturn(fakeViewEvent)

        val fakeEvent = mapOf(
            "timestamp" to fakeTimestamp,
            "timeSinceAppStartMs" to fakeTimeSinceAppStartMs,
            "signalName" to fakeSignalName,
            "stacktrace" to fakeStacktrace,
            "message" to crashMessage,
            "lastViewEvent" to fakeViewEventJson
        )

        // When
        testedHandler.handleNdkCrashEvent(fakeEvent, mockRumWriter)

        // Then
        argumentCaptor<Any> {
            verify(mockRumWriter, times(2)).write(eq(mockEventBatchWriter), capture(), eq(EventType.CRASH))

            ErrorEventAssert.assertThat(firstValue as ErrorEvent)
                .hasErrorId()
                .hasApplicationId(fakeViewEvent.application.id)
                .hasSessionId(fakeViewEvent.session.id)
                .hasIsMainProcess(fakeViewEvent.session.isMainProcess)
                .hasSessionTimeseries(fakeViewEvent.session.hasTimeseries)
                .hasView(
                    fakeViewEvent.view.id,
                    fakeViewEvent.view.name,
                    fakeViewEvent.view.url
                )
                .hasBuildId(fakeDatadogContext.appBuildId)
                .hasMessage(crashMessage)
                .hasStackTrace(fakeStacktrace)
                .isCrash(true)
                .hasErrorSource(RumErrorSource.SOURCE)
                .hasErrorSourceType(ErrorEvent.SourceType.NDK)
                .hasTimestamp(fakeTimestamp + fakeServerOffset)
                .hasUserInfo(
                    UserInfo(
                        fakeViewEvent.usr?.anonymousId,
                        fakeViewEvent.usr?.id,
                        fakeViewEvent.usr?.name,
                        fakeViewEvent.usr?.email,
                        fakeViewEvent.usr?.additionalProperties.orEmpty()
                    )
                )
                .hasErrorType(fakeSignalName)
                .hasErrorCategory(ErrorEvent.Category.EXCEPTION)
                .hasTimeSinceAppStart(fakeTimeSinceAppStartMs)
                .hasDeviceInfo(
                    fakeDatadogContext.deviceInfo.deviceName,
                    fakeDatadogContext.deviceInfo.deviceModel,
                    fakeDatadogContext.deviceInfo.deviceBrand,
                    fakeDatadogContext.deviceInfo.deviceType.toErrorSchemaType(),
                    fakeDatadogContext.deviceInfo.architecture,
                    fakeDatadogContext.deviceInfo.isLowRam,
                    fakeDatadogContext.deviceInfo.logicalCpuCount,
                    fakeDatadogContext.deviceInfo.totalRam
                )
                .hasOsInfo(
                    fakeDatadogContext.deviceInfo.osName,
                    fakeDatadogContext.deviceInfo.osVersion,
                    fakeDatadogContext.deviceInfo.osMajorVersion
                )

            ViewEventAssert.assertThat(secondValue as ViewEvent)
                .hasVersion(fakeViewEvent.dd.documentVersion + 1)
                .hasCrashCount((fakeViewEvent.view.crash?.count ?: 0) + 1)
                .isActive(false)
        }
    }

    @Test
    fun `M propagate feature flags to error event W handleNdkCrashEvent()`(
        @StringForgery crashMessage: String,
        @LongForgery(min = 1) fakeTimestamp: Long,
        @LongForgery(min = 1) fakeTimeSinceAppStartMs: Long,
        @StringForgery fakeSignalName: String,
        @StringForgery fakeStacktrace: String,
        @Forgery viewEvent: ViewEvent,
        forge: Forge
    ) {
        // Given
        val fakeServerOffset =
            forge.aLong(min = -fakeTimestamp, max = Long.MAX_VALUE - fakeTimestamp)
        fakeDatadogContext = fakeDatadogContext.copy(
            time = fakeDatadogContext.time.copy(
                serverTimeOffsetMs = fakeServerOffset
            )
        )

        val fakeFeatureFlags = ViewEvent.Context(
            additionalProperties = forge.aMap { aString() to aString() }.toMutableMap()
        )
        val fakeViewEvent = viewEvent.copy(
            date = fakeCurrentTimeMs - forge.aLong(
                min = 0L,
                max = DatadogLateCrashReporter.VIEW_EVENT_AVAILABILITY_TIME_THRESHOLD - 1000
            ),
            featureFlags = fakeFeatureFlags
        )
        val fakeViewEventJson = fakeViewEvent.toJson().asJsonObject

        whenever(mockRumEventDeserializer.deserialize(fakeViewEventJson))
            .doReturn(fakeViewEvent)

        val fakeEvent = mapOf(
            "timestamp" to fakeTimestamp,
            "timeSinceAppStartMs" to fakeTimeSinceAppStartMs,
            "signalName" to fakeSignalName,
            "stacktrace" to fakeStacktrace,
            "message" to crashMessage,
            "lastViewEvent" to fakeViewEventJson
        )

        // When
        testedHandler.handleNdkCrashEvent(fakeEvent, mockRumWriter)

        // Then
        argumentCaptor<Any> {
            verify(mockRumWriter, times(2)).write(eq(mockEventBatchWriter), capture(), eq(EventType.CRASH))

            val errorEvent = firstValue as ErrorEvent
            val expectedFeatureFlags = ErrorEvent.Context(
                additionalProperties = fakeFeatureFlags.additionalProperties.toMutableMap()
            )
            ErrorEventAssert.assertThat(errorEvent)
                .hasFeatureFlags(expectedFeatureFlags)
        }
    }

    @Test
    fun `M send RUM view+error W handleNdkCrashEvent() {source_type set}`(
        @StringForgery crashMessage: String,
        @LongForgery(min = 1) fakeTimestamp: Long,
        @LongForgery(min = 1) fakeTimeSinceAppStartMs: Long,
        @StringForgery fakeSignalName: String,
        @StringForgery fakeStacktrace: String,
        @Forgery viewEvent: ViewEvent,
        @Forgery fakeUserInfo: UserInfo,
        forge: Forge
    ) {
        // Given
        val fakeServerOffset =
            forge.aLong(min = -fakeTimestamp, max = Long.MAX_VALUE - fakeTimestamp)
        fakeDatadogContext = fakeDatadogContext.copy(
            time = fakeDatadogContext.time.copy(
                serverTimeOffsetMs = fakeServerOffset
            )
        )

        val fakeViewEvent = viewEvent.copy(
            date = fakeCurrentTimeMs - forge.aLong(
                min = 0L,
                max = DatadogLateCrashReporter.VIEW_EVENT_AVAILABILITY_TIME_THRESHOLD - 1000
            ),
            usr = ViewEvent.Usr(
                id = fakeUserInfo.id,
                name = fakeUserInfo.name,
                email = fakeUserInfo.email,
                anonymousId = fakeUserInfo.anonymousId,
                additionalProperties = fakeUserInfo.additionalProperties.toMutableMap()
            )
        )
        val fakeViewEventJson = fakeViewEvent.toJson().asJsonObject

        whenever(mockRumEventDeserializer.deserialize(fakeViewEventJson))
            .doReturn(fakeViewEvent)

        val fakeEvent = mapOf(
            "sourceType" to "ndk+il2cpp",
            "timestamp" to fakeTimestamp,
            "timeSinceAppStartMs" to fakeTimeSinceAppStartMs,
            "signalName" to fakeSignalName,
            "stacktrace" to fakeStacktrace,
            "message" to crashMessage,
            "lastViewEvent" to fakeViewEventJson
        )

        // When
        testedHandler.handleNdkCrashEvent(fakeEvent, mockRumWriter)

        // Then
        argumentCaptor<Any> {
            verify(mockRumWriter, times(2)).write(eq(mockEventBatchWriter), capture(), eq(EventType.CRASH))

            ErrorEventAssert.assertThat(firstValue as ErrorEvent)
                .hasErrorId()
                .hasApplicationId(fakeViewEvent.application.id)
                .hasSessionId(fakeViewEvent.session.id)
                .hasView(
                    fakeViewEvent.view.id,
                    fakeViewEvent.view.name,
                    fakeViewEvent.view.url
                )
                .hasBuildId(fakeDatadogContext.appBuildId)
                .hasMessage(crashMessage)
                .hasStackTrace(fakeStacktrace)
                .isCrash(true)
                .hasErrorSource(RumErrorSource.SOURCE)
                .hasErrorSourceType(ErrorEvent.SourceType.NDK_IL2CPP)
                .hasTimestamp(fakeTimestamp + fakeServerOffset)
                .hasUserInfo(
                    UserInfo(
                        fakeViewEvent.usr?.anonymousId,
                        fakeViewEvent.usr?.id,
                        fakeViewEvent.usr?.name,
                        fakeViewEvent.usr?.email,
                        fakeViewEvent.usr?.additionalProperties.orEmpty()
                    )
                )
                .hasErrorType(fakeSignalName)
                .hasErrorCategory(ErrorEvent.Category.EXCEPTION)
                .hasTimeSinceAppStart(fakeTimeSinceAppStartMs)
                .hasDeviceInfo(
                    fakeDatadogContext.deviceInfo.deviceName,
                    fakeDatadogContext.deviceInfo.deviceModel,
                    fakeDatadogContext.deviceInfo.deviceBrand,
                    fakeDatadogContext.deviceInfo.deviceType.toErrorSchemaType(),
                    fakeDatadogContext.deviceInfo.architecture,
                    fakeDatadogContext.deviceInfo.isLowRam,
                    fakeDatadogContext.deviceInfo.logicalCpuCount,
                    fakeDatadogContext.deviceInfo.totalRam
                )
                .hasOsInfo(
                    fakeDatadogContext.deviceInfo.osName,
                    fakeDatadogContext.deviceInfo.osVersion,
                    fakeDatadogContext.deviceInfo.osMajorVersion
                )

            ViewEventAssert.assertThat(secondValue as ViewEvent)
                .hasVersion(fakeViewEvent.dd.documentVersion + 1)
                .hasCrashCount((fakeViewEvent.view.crash?.count ?: 0) + 1)
                .isActive(false)
        }
    }

    @Test
    fun `M send RUM view+error W handleNdkCrashEvent() {invalid source_type set}`(
        @StringForgery crashMessage: String,
        @LongForgery(min = 1) fakeTimestamp: Long,
        @LongForgery(min = 1) fakeTimeSinceAppStartMs: Long,
        @StringForgery fakeSignalName: String,
        @StringForgery fakeStacktrace: String,
        @Forgery viewEvent: ViewEvent,
        @Forgery fakeUserInfo: UserInfo,
        forge: Forge
    ) {
        // Given
        val fakeServerOffset =
            forge.aLong(min = -fakeTimestamp, max = Long.MAX_VALUE - fakeTimestamp)
        fakeDatadogContext = fakeDatadogContext.copy(
            time = fakeDatadogContext.time.copy(
                serverTimeOffsetMs = fakeServerOffset
            )
        )

        val fakeViewEvent = viewEvent.copy(
            date = fakeCurrentTimeMs - forge.aLong(
                min = 0L,
                max = DatadogLateCrashReporter.VIEW_EVENT_AVAILABILITY_TIME_THRESHOLD - 1000
            ),
            usr = ViewEvent.Usr(
                id = fakeUserInfo.id,
                name = fakeUserInfo.name,
                email = fakeUserInfo.email,
                anonymousId = fakeUserInfo.anonymousId,
                additionalProperties = fakeUserInfo.additionalProperties.toMutableMap()
            )
        )
        val fakeViewEventJson = fakeViewEvent.toJson().asJsonObject

        whenever(mockRumEventDeserializer.deserialize(fakeViewEventJson))
            .doReturn(fakeViewEvent)

        val fakeEvent = mapOf(
            "sourceType" to "invalid",
            "timestamp" to fakeTimestamp,
            "fakeTimeSinceAppStartMs" to fakeTimeSinceAppStartMs,
            "signalName" to fakeSignalName,
            "stacktrace" to fakeStacktrace,
            "message" to crashMessage,
            "lastViewEvent" to fakeViewEventJson
        )

        // When
        testedHandler.handleNdkCrashEvent(fakeEvent, mockRumWriter)

        // Then
        argumentCaptor<Any> {
            verify(mockRumWriter, times(2)).write(eq(mockEventBatchWriter), capture(), eq(EventType.CRASH))

            ErrorEventAssert.assertThat(firstValue as ErrorEvent)
                .hasErrorId()
                .hasErrorSourceType(ErrorEvent.SourceType.NDK)
        }
    }

    @Test
    fun `M send RUM view+error W handleNdkCrashEvent() {view without usr}`(
        @StringForgery crashMessage: String,
        @LongForgery(min = 1) fakeTimestamp: Long,
        @LongForgery(min = 1) fakeTimeSinceAppStartMs: Long,
        @StringForgery fakeSignalName: String,
        @StringForgery fakeStacktrace: String,
        @Forgery viewEvent: ViewEvent,
        forge: Forge
    ) {
        // Given
        val fakeServerOffset =
            forge.aLong(min = -fakeTimestamp, max = Long.MAX_VALUE - fakeTimestamp)
        fakeDatadogContext = fakeDatadogContext.copy(
            time = fakeDatadogContext.time.copy(
                serverTimeOffsetMs = fakeServerOffset
            )
        )

        val fakeViewEvent = viewEvent.copy(
            date = fakeCurrentTimeMs - forge.aLong(
                min = 0L,
                max = DatadogLateCrashReporter.VIEW_EVENT_AVAILABILITY_TIME_THRESHOLD - 1000
            ),
            usr = null
        )
        val fakeViewEventJson = fakeViewEvent.toJson().asJsonObject
        val fakeEvent = mapOf(
            "timestamp" to fakeTimestamp,
            "timeSinceAppStartMs" to fakeTimeSinceAppStartMs,
            "signalName" to fakeSignalName,
            "stacktrace" to fakeStacktrace,
            "message" to crashMessage,
            "lastViewEvent" to fakeViewEventJson
        )

        whenever(mockRumEventDeserializer.deserialize(fakeViewEventJson))
            .doReturn(fakeViewEvent)

        // When
        testedHandler.handleNdkCrashEvent(fakeEvent, mockRumWriter)

        // Then
        argumentCaptor<Any> {
            verify(mockRumWriter, times(2)).write(eq(mockEventBatchWriter), capture(), eq(EventType.CRASH))

            ErrorEventAssert.assertThat(firstValue as ErrorEvent)
                .hasErrorId()
                .hasApplicationId(fakeViewEvent.application.id)
                .hasSessionId(fakeViewEvent.session.id)
                .hasView(
                    fakeViewEvent.view.id,
                    fakeViewEvent.view.name,
                    fakeViewEvent.view.url
                )
                .hasBuildId(fakeDatadogContext.appBuildId)
                .hasMessage(crashMessage)
                .hasStackTrace(fakeStacktrace)
                .isCrash(true)
                .hasErrorSource(RumErrorSource.SOURCE)
                .hasErrorSourceType(ErrorEvent.SourceType.NDK)
                .hasTimestamp(fakeTimestamp + fakeServerOffset)
                .hasNoUserInfo()
                .hasErrorType(fakeSignalName)
                .hasErrorCategory(ErrorEvent.Category.EXCEPTION)
                .hasTimeSinceAppStart(fakeTimeSinceAppStartMs)
                .hasDeviceInfo(
                    fakeDatadogContext.deviceInfo.deviceName,
                    fakeDatadogContext.deviceInfo.deviceModel,
                    fakeDatadogContext.deviceInfo.deviceBrand,
                    fakeDatadogContext.deviceInfo.deviceType.toErrorSchemaType(),
                    fakeDatadogContext.deviceInfo.architecture,
                    fakeDatadogContext.deviceInfo.isLowRam,
                    fakeDatadogContext.deviceInfo.logicalCpuCount,
                    fakeDatadogContext.deviceInfo.totalRam
                )
                .hasOsInfo(
                    fakeDatadogContext.deviceInfo.osName,
                    fakeDatadogContext.deviceInfo.osVersion,
                    fakeDatadogContext.deviceInfo.osMajorVersion
                )

            ViewEventAssert.assertThat(secondValue as ViewEvent)
                .hasVersion(fakeViewEvent.dd.documentVersion + 1)
                .hasCrashCount((fakeViewEvent.view.crash?.count ?: 0) + 1)
                .isActive(false)
        }
    }

    @Test
    fun `M send only RUM error W handleNdkCrashEvent() {view is too old}`(
        @StringForgery crashMessage: String,
        @LongForgery(min = 1) fakeTimestamp: Long,
        @LongForgery(min = 1) fakeTimeSinceAppStartMs: Long,
        @StringForgery fakeSignalName: String,
        @StringForgery fakeStacktrace: String,
        @Forgery viewEvent: ViewEvent,
        @Forgery fakeUserInfo: UserInfo,
        forge: Forge
    ) {
        // Given
        val fakeServerOffset =
            forge.aLong(min = -fakeTimestamp, max = Long.MAX_VALUE - fakeTimestamp)
        fakeDatadogContext = fakeDatadogContext.copy(
            time = fakeDatadogContext.time.copy(
                serverTimeOffsetMs = fakeServerOffset
            )
        )
        val fakeViewEvent = viewEvent.copy(
            date = fakeCurrentTimeMs - forge.aLong(
                min = DatadogLateCrashReporter.VIEW_EVENT_AVAILABILITY_TIME_THRESHOLD + 1,
                max = DatadogLateCrashReporter.VIEW_EVENT_AVAILABILITY_TIME_THRESHOLD * 2
            ),
            usr = ViewEvent.Usr(
                id = fakeUserInfo.id,
                name = fakeUserInfo.name,
                email = fakeUserInfo.email,
                anonymousId = fakeUserInfo.anonymousId,
                additionalProperties = fakeUserInfo.additionalProperties.toMutableMap()
            )
        )
        val fakeViewEventJson = fakeViewEvent.toJson().asJsonObject
        whenever(mockRumEventDeserializer.deserialize(fakeViewEventJson))
            .doReturn(fakeViewEvent)
        val expectedErrorEventSource = with(fakeViewEvent.source) {
            if (this != null) {
                ErrorEvent.ErrorEventSource.fromJson(this.toJson().asString)
            } else {
                null
            }
        }
        val fakeEvent = mapOf(
            "timestamp" to fakeTimestamp,
            "timeSinceAppStartMs" to fakeTimeSinceAppStartMs,
            "signalName" to fakeSignalName,
            "stacktrace" to fakeStacktrace,
            "message" to crashMessage,
            "lastViewEvent" to fakeViewEventJson
        )

        // When
        testedHandler.handleNdkCrashEvent(fakeEvent, mockRumWriter)

        // Then
        argumentCaptor<Any> {
            verify(mockRumWriter, times(1)).write(eq(mockEventBatchWriter), capture(), eq(EventType.CRASH))

            ErrorEventAssert.assertThat(firstValue as ErrorEvent)
                .hasErrorId()
                .hasApplicationId(fakeViewEvent.application.id)
                .hasSessionId(fakeViewEvent.session.id)
                .hasBuildId(fakeDatadogContext.appBuildId)
                .hasView(
                    fakeViewEvent.view.id,
                    fakeViewEvent.view.name,
                    fakeViewEvent.view.url
                )
                .hasMessage(crashMessage)
                .hasStackTrace(fakeStacktrace)
                .isCrash(true)
                .hasErrorSource(RumErrorSource.SOURCE)
                .hasErrorSourceType(ErrorEvent.SourceType.NDK)
                .hasTimestamp(fakeTimestamp + fakeServerOffset)
                .hasUserInfo(
                    UserInfo(
                        fakeViewEvent.usr?.anonymousId,
                        fakeViewEvent.usr?.id,
                        fakeViewEvent.usr?.name,
                        fakeViewEvent.usr?.email,
                        fakeViewEvent.usr?.additionalProperties.orEmpty()
                    )
                )
                .hasErrorType(fakeSignalName)
                .hasErrorCategory(ErrorEvent.Category.EXCEPTION)
                .hasTimeSinceAppStart(fakeTimeSinceAppStartMs)
                .hasSource(expectedErrorEventSource)
                .hasDeviceInfo(
                    fakeDatadogContext.deviceInfo.deviceName,
                    fakeDatadogContext.deviceInfo.deviceModel,
                    fakeDatadogContext.deviceInfo.deviceBrand,
                    fakeDatadogContext.deviceInfo.deviceType.toErrorSchemaType(),
                    fakeDatadogContext.deviceInfo.architecture,
                    fakeDatadogContext.deviceInfo.isLowRam,
                    fakeDatadogContext.deviceInfo.logicalCpuCount,
                    fakeDatadogContext.deviceInfo.totalRam
                )
                .hasOsInfo(
                    fakeDatadogContext.deviceInfo.osName,
                    fakeDatadogContext.deviceInfo.osVersion,
                    fakeDatadogContext.deviceInfo.osMajorVersion
                )
        }
    }

    @Test
    fun `M not send RUM event W handleNdkCrashEvent() { RUM feature is not registered }`(
        @StringForgery crashMessage: String,
        @LongForgery(min = 1) fakeTimestamp: Long,
        @LongForgery(min = 1) fakeTimeSinceAppStartMs: Long,
        @StringForgery fakeSignalName: String,
        @StringForgery fakeStacktrace: String,
        @Forgery viewEvent: ViewEvent
    ) {
        // Given
        val fakeViewEventJson = viewEvent.toJson().asJsonObject
        whenever(mockSdkCore.getFeature(Feature.RUM_FEATURE_NAME)) doReturn null
        val fakeEvent = mapOf(
            "timestamp" to fakeTimestamp,
            "timeSinceAppStartMs" to fakeTimeSinceAppStartMs,
            "signalName" to fakeSignalName,
            "stacktrace" to fakeStacktrace,
            "message" to crashMessage,
            "lastViewEvent" to fakeViewEventJson
        )

        // When
        testedHandler.handleNdkCrashEvent(fakeEvent, mockRumWriter)

        // Then
        verifyNoInteractions(mockRumWriter, mockEventBatchWriter)
        mockInternalLogger.verifyLog(
            InternalLogger.Level.INFO,
            InternalLogger.Target.USER,
            DatadogLateCrashReporter.INFO_RUM_FEATURE_NOT_REGISTERED
        )
    }

    @Test
    fun `M not send RUM event W handleNdkCrashEvent() { corrupted event, view json deserialization fails }`(
        @StringForgery crashMessage: String,
        @LongForgery(min = 1) fakeTimestamp: Long,
        @LongForgery(min = 1) fakeTimeSinceAppStartMs: Long,
        @StringForgery fakeSignalName: String,
        @StringForgery fakeStacktrace: String,
        @Forgery fakeViewEventJson: JsonObject
    ) {
        // Given
        val fakeEvent = mutableMapOf(
            "timestamp" to fakeTimestamp,
            "timeSinceAppStartMs" to fakeTimeSinceAppStartMs,
            "signalName" to fakeSignalName,
            "stacktrace" to fakeStacktrace,
            "message" to crashMessage,
            "lastViewEvent" to fakeViewEventJson
        )
        whenever(mockRumEventDeserializer.deserialize(fakeViewEventJson)) doReturn null

        // When
        testedHandler.handleNdkCrashEvent(fakeEvent, mockRumWriter)

        // Then
        verifyNoInteractions(mockRumWriter, mockEventBatchWriter)
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.USER,
            DatadogLateCrashReporter.NDK_CRASH_EVENT_MISSING_MANDATORY_FIELDS
        )
    }

    @ParameterizedTest
    @EnumSource(ValueMissingType::class)
    fun `M not send RUM event W handleNdkCrashEvent() { corrupted event }`(
        missingType: ValueMissingType,
        @StringForgery crashMessage: String,
        @LongForgery(min = 1) fakeTimestamp: Long,
        @StringForgery fakeSignalName: String,
        @StringForgery fakeStacktrace: String,
        @Forgery viewEvent: ViewEvent,
        forge: Forge
    ) {
        // Given
        val fakeViewEventJson = viewEvent.toJson().asJsonObject
        val fakeEvent = mutableMapOf(
            "timestamp" to fakeTimestamp,
            "signalName" to fakeSignalName,
            "stacktrace" to fakeStacktrace,
            "message" to crashMessage,
            "lastViewEvent" to fakeViewEventJson
        )

        when (missingType) {
            ValueMissingType.MISSING -> fakeEvent.remove(forge.anElementFrom(fakeEvent.keys))
            ValueMissingType.NULL -> fakeEvent[forge.anElementFrom(fakeEvent.keys)] = null
            ValueMissingType.WRONG_TYPE -> fakeEvent[forge.anElementFrom(fakeEvent.keys)] = Any()
        }

        // When
        testedHandler.handleNdkCrashEvent(fakeEvent, mockRumWriter)

        // Then
        verifyNoInteractions(mockRumWriter, mockEventBatchWriter)
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.USER,
            DatadogLateCrashReporter.NDK_CRASH_EVENT_MISSING_MANDATORY_FIELDS
        )
    }

    @Test
    fun `M send RUM view+error W handleNdkCrashEvent() { device clock ahead beyond availability threshold }`(
        @StringForgery crashMessage: String,
        @LongForgery(min = 1) fakeTimestamp: Long,
        @LongForgery(min = 1) fakeTimeSinceAppStartMs: Long,
        @StringForgery fakeSignalName: String,
        @StringForgery fakeStacktrace: String,
        @Forgery viewEvent: ViewEvent,
        forge: Forge
    ) {
        // Given
        val fakeClockLeadMs = DatadogLateCrashReporter.VIEW_EVENT_AVAILABILITY_TIME_THRESHOLD +
            forge.aLong(min = TimeUnit.MINUTES.toMillis(1), max = TimeUnit.HOURS.toMillis(2))
        val fakeServerOffsetMs = -fakeClockLeadMs
        val fakeCurrentDeviceTimeMs = fakeCurrentTimeMs + fakeClockLeadMs
        whenever(mockTimeProvider.getDeviceTimestampMillis()) doReturn fakeCurrentDeviceTimeMs
        whenever(mockTimeProvider.getServerTimestampMillis()) doReturn fakeCurrentTimeMs
        fakeDatadogContext = fakeDatadogContext.copy(
            time = fakeDatadogContext.time.copy(
                serverTimeOffsetMs = fakeServerOffsetMs
            )
        )
        val fakeViewEvent = viewEvent.copy(
            date = fakeCurrentTimeMs - forge.aLong(
                min = TimeUnit.SECONDS.toMillis(1),
                max = DatadogLateCrashReporter.VIEW_EVENT_AVAILABILITY_TIME_THRESHOLD - TimeUnit.MINUTES.toMillis(1)
            )
        )
        val fakeViewEventJson = fakeViewEvent.toJson().asJsonObject
        whenever(mockRumEventDeserializer.deserialize(fakeViewEventJson)) doReturn fakeViewEvent
        val fakeEvent = mapOf(
            "timestamp" to fakeTimestamp,
            "timeSinceAppStartMs" to fakeTimeSinceAppStartMs,
            "signalName" to fakeSignalName,
            "stacktrace" to fakeStacktrace,
            "message" to crashMessage,
            "lastViewEvent" to fakeViewEventJson
        )

        // When
        testedHandler.handleNdkCrashEvent(fakeEvent, mockRumWriter)

        // Then
        argumentCaptor<Any> {
            verify(mockRumWriter, times(2)).write(eq(mockEventBatchWriter), capture(), eq(EventType.CRASH))
            ErrorEventAssert.assertThat(firstValue as ErrorEvent)
                .hasTimestamp(fakeTimestamp + fakeServerOffsetMs)
            ViewEventAssert.assertThat(secondValue as ViewEvent)
                .hasVersion(fakeViewEvent.dd.documentVersion + 1)
                .hasCrashCount((fakeViewEvent.view.crash?.count ?: 0) + 1)
                .isActive(false)
        }
    }

    @Test
    fun `M send only RUM error W handleNdkCrashEvent() { device clock lags beyond availability threshold }`(
        @StringForgery crashMessage: String,
        @LongForgery(min = 1) fakeTimestamp: Long,
        @LongForgery(min = 1) fakeTimeSinceAppStartMs: Long,
        @StringForgery fakeSignalName: String,
        @StringForgery fakeStacktrace: String,
        @Forgery viewEvent: ViewEvent,
        forge: Forge
    ) {
        // Given
        val fakeServerOffsetMs = DatadogLateCrashReporter.VIEW_EVENT_AVAILABILITY_TIME_THRESHOLD +
            forge.aLong(min = TimeUnit.MINUTES.toMillis(1), max = TimeUnit.HOURS.toMillis(2))
        val fakeCurrentDeviceTimeMs = fakeCurrentTimeMs - fakeServerOffsetMs
        whenever(mockTimeProvider.getDeviceTimestampMillis()) doReturn fakeCurrentDeviceTimeMs
        whenever(mockTimeProvider.getServerTimestampMillis()) doReturn fakeCurrentTimeMs
        fakeDatadogContext = fakeDatadogContext.copy(
            time = fakeDatadogContext.time.copy(
                serverTimeOffsetMs = fakeServerOffsetMs
            )
        )
        val fakeViewEvent = viewEvent.copy(
            date = fakeCurrentTimeMs - (
                DatadogLateCrashReporter.VIEW_EVENT_AVAILABILITY_TIME_THRESHOLD +
                    forge.aLong(min = TimeUnit.SECONDS.toMillis(1), max = TimeUnit.HOURS.toMillis(1))
                )
        )
        val fakeViewEventJson = fakeViewEvent.toJson().asJsonObject
        whenever(mockRumEventDeserializer.deserialize(fakeViewEventJson)) doReturn fakeViewEvent
        val fakeEvent = mapOf(
            "timestamp" to fakeTimestamp,
            "timeSinceAppStartMs" to fakeTimeSinceAppStartMs,
            "signalName" to fakeSignalName,
            "stacktrace" to fakeStacktrace,
            "message" to crashMessage,
            "lastViewEvent" to fakeViewEventJson
        )

        // When
        testedHandler.handleNdkCrashEvent(fakeEvent, mockRumWriter)

        // Then
        argumentCaptor<Any> {
            verify(mockRumWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.CRASH))
            ErrorEventAssert.assertThat(firstValue as ErrorEvent)
                .hasTimestamp(fakeTimestamp + fakeServerOffsetMs)
        }
    }

    //endregion

    // region handleAnrCrash

    @Test
    fun `M send RUM view+error W handleAnrCrash()`(
        @Forgery viewEvent: ViewEvent,
        @Forgery fakeUserInfo: UserInfo,
        forge: Forge
    ) {
        // Given
        val fakeViewEvent = viewEvent.copy(
            date = fakeCurrentTimeMs - forge.aLong(
                min = 0L,
                max = DatadogLateCrashReporter.VIEW_EVENT_AVAILABILITY_TIME_THRESHOLD - 1000
            ),
            usr = ViewEvent.Usr(
                id = fakeUserInfo.id,
                name = fakeUserInfo.name,
                email = fakeUserInfo.email,
                anonymousId = fakeUserInfo.anonymousId,
                additionalProperties = fakeUserInfo.additionalProperties.toMutableMap()
            )
        )
        val fakeServerOffset = forge.aLong(min = -MAX_SERVER_OFFSET_MS, max = MAX_SERVER_OFFSET_MS)
        val fakeTimestamp = fakeViewEvent.date - fakeServerOffset + forge.aLong(min = 1L, max = 1000000L)
        fakeDatadogContext = fakeDatadogContext.copy(
            time = fakeDatadogContext.time.copy(
                serverTimeOffsetMs = fakeServerOffset
            )
        )

        val fakeViewEventJson = fakeViewEvent.toJson().asJsonObject

        whenever(mockRumEventDeserializer.deserialize(fakeViewEventJson)) doReturn fakeViewEvent

        val fakeThreadsDump = forge.anrCrashThreadDump()
        whenever(mockAndroidTraceParser.parse(any())) doReturn fakeThreadsDump
        val mockAnrExitInfo = mock<ApplicationExitInfo>().apply {
            whenever(traceInputStream) doReturn mock()
            whenever(timestamp) doReturn fakeTimestamp
        }

        // When
        testedHandler.handleAnrCrash(mockAnrExitInfo, fakeViewEventJson, mockRumWriter)

        // Then
        verify(mockRumFeatureScope).withWriteContext(eq(setOf(Feature.RUM_FEATURE_NAME)), any())
        argumentCaptor<Any> {
            inOrder(mockSdkCore, mockRumWriter) {
                verify(mockSdkCore).writeLastFatalAnrSent(fakeTimestamp)
                verify(mockRumWriter, times(2)).write(eq(mockEventBatchWriter), capture(), eq(EventType.CRASH))
            }

            ErrorEventAssert.assertThat(firstValue as ErrorEvent)
                .hasErrorId()
                .hasApplicationId(fakeViewEvent.application.id)
                .hasSessionId(fakeViewEvent.session.id)
                .hasView(
                    fakeViewEvent.view.id,
                    fakeViewEvent.view.name,
                    fakeViewEvent.view.url
                )
                .hasBuildId(fakeDatadogContext.appBuildId)
                .hasMessage(ANRDetectorRunnable.ANR_MESSAGE)
                .hasStackTrace(fakeThreadsDump.first { it.name == "main" }.stack)
                .isCrash(true)
                .hasErrorSource(RumErrorSource.SOURCE)
                .hasErrorSourceType(ErrorEvent.SourceType.ANDROID)
                .hasTimestamp(fakeTimestamp + fakeServerOffset)
                .hasUserInfo(
                    UserInfo(
                        fakeViewEvent.usr?.anonymousId,
                        fakeViewEvent.usr?.id,
                        fakeViewEvent.usr?.name,
                        fakeViewEvent.usr?.email,
                        fakeViewEvent.usr?.additionalProperties.orEmpty()
                    )
                )
                .hasErrorType(ANRException::class.java.canonicalName)
                .hasErrorCategory(ErrorEvent.Category.ANR)
                .hasTimeSinceAppStart(null)
                .hasDeviceInfo(
                    fakeDatadogContext.deviceInfo.deviceName,
                    fakeDatadogContext.deviceInfo.deviceModel,
                    fakeDatadogContext.deviceInfo.deviceBrand,
                    fakeDatadogContext.deviceInfo.deviceType.toErrorSchemaType(),
                    fakeDatadogContext.deviceInfo.architecture,
                    fakeDatadogContext.deviceInfo.isLowRam,
                    fakeDatadogContext.deviceInfo.logicalCpuCount,
                    fakeDatadogContext.deviceInfo.totalRam
                )
                .hasOsInfo(
                    fakeDatadogContext.deviceInfo.osName,
                    fakeDatadogContext.deviceInfo.osVersion,
                    fakeDatadogContext.deviceInfo.osMajorVersion
                )
                .hasThreads(fakeThreadsDump)

            ViewEventAssert.assertThat(secondValue as ViewEvent)
                .hasVersion(fakeViewEvent.dd.documentVersion + 1)
                .hasCrashCount((fakeViewEvent.view.crash?.count ?: 0) + 1)
                .isActive(false)
        }
    }

    @Test
    fun `M propagate feature flags to error event W handleAnrCrash()`(
        @Forgery viewEvent: ViewEvent,
        forge: Forge
    ) {
        // Given
        val fakeFeatureFlags = ViewEvent.Context(
            additionalProperties = forge.aMap { aString() to aString() }.toMutableMap()
        )
        val fakeViewEvent = viewEvent.copy(
            date = fakeCurrentTimeMs - forge.aLong(
                min = 0L,
                max = DatadogLateCrashReporter.VIEW_EVENT_AVAILABILITY_TIME_THRESHOLD - 1000
            ),
            featureFlags = fakeFeatureFlags
        )
        val fakeServerOffset = forge.aLong(min = -MAX_SERVER_OFFSET_MS, max = MAX_SERVER_OFFSET_MS)
        val fakeTimestamp = fakeViewEvent.date - fakeServerOffset + forge.aLong(min = 1L, max = 1000000L)
        fakeDatadogContext = fakeDatadogContext.copy(
            time = fakeDatadogContext.time.copy(
                serverTimeOffsetMs = fakeServerOffset
            )
        )

        val fakeViewEventJson = fakeViewEvent.toJson().asJsonObject

        whenever(mockRumEventDeserializer.deserialize(fakeViewEventJson)) doReturn fakeViewEvent

        val fakeThreadsDump = forge.anrCrashThreadDump()
        whenever(mockAndroidTraceParser.parse(any())) doReturn fakeThreadsDump
        val mockAnrExitInfo = mock<ApplicationExitInfo>().apply {
            whenever(traceInputStream) doReturn mock()
            whenever(timestamp) doReturn fakeTimestamp
        }

        // When
        testedHandler.handleAnrCrash(mockAnrExitInfo, fakeViewEventJson, mockRumWriter)

        // Then
        argumentCaptor<Any> {
            verify(mockRumWriter, times(2)).write(eq(mockEventBatchWriter), capture(), eq(EventType.CRASH))

            val errorEvent = firstValue as ErrorEvent
            val expectedFeatureFlags = ErrorEvent.Context(
                additionalProperties = fakeFeatureFlags.additionalProperties.toMutableMap()
            )
            ErrorEventAssert.assertThat(errorEvent)
                .hasFeatureFlags(expectedFeatureFlags)
        }
    }

    @Test
    fun `M send RUM view+error W handleAnrCrash() { view without user }`(
        @Forgery viewEvent: ViewEvent,
        forge: Forge
    ) {
        // Given
        val fakeViewEvent = viewEvent.copy(
            date = fakeCurrentTimeMs - forge.aLong(
                min = 0L,
                max = DatadogLateCrashReporter.VIEW_EVENT_AVAILABILITY_TIME_THRESHOLD - 1000
            ),
            usr = null
        )
        val fakeServerOffset = forge.aLong(min = -MAX_SERVER_OFFSET_MS, max = MAX_SERVER_OFFSET_MS)
        val fakeTimestamp = fakeViewEvent.date - fakeServerOffset + forge.aLong(min = 1L, max = 1000000L)
        fakeDatadogContext = fakeDatadogContext.copy(
            time = fakeDatadogContext.time.copy(
                serverTimeOffsetMs = fakeServerOffset
            )
        )

        val fakeViewEventJson = fakeViewEvent.toJson().asJsonObject

        whenever(mockRumEventDeserializer.deserialize(fakeViewEventJson)) doReturn fakeViewEvent

        val fakeThreadsDump = forge.anrCrashThreadDump()
        whenever(mockAndroidTraceParser.parse(any())) doReturn fakeThreadsDump
        val mockAnrExitInfo = mock<ApplicationExitInfo>().apply {
            whenever(traceInputStream) doReturn mock()
            whenever(timestamp) doReturn fakeTimestamp
        }

        // When
        testedHandler.handleAnrCrash(mockAnrExitInfo, fakeViewEventJson, mockRumWriter)

        // Then
        verify(mockRumFeatureScope).withWriteContext(eq(setOf(Feature.RUM_FEATURE_NAME)), any())
        argumentCaptor<Any> {
            inOrder(mockSdkCore, mockRumWriter) {
                verify(mockSdkCore).writeLastFatalAnrSent(fakeTimestamp)
                verify(mockRumWriter, times(2)).write(eq(mockEventBatchWriter), capture(), eq(EventType.CRASH))
            }

            ErrorEventAssert.assertThat(firstValue as ErrorEvent)
                .hasErrorId()
                .hasApplicationId(fakeViewEvent.application.id)
                .hasSessionId(fakeViewEvent.session.id)
                .hasView(
                    fakeViewEvent.view.id,
                    fakeViewEvent.view.name,
                    fakeViewEvent.view.url
                )
                .hasBuildId(fakeDatadogContext.appBuildId)
                .hasMessage(ANRDetectorRunnable.ANR_MESSAGE)
                .hasStackTrace(fakeThreadsDump.first { it.name == "main" }.stack)
                .isCrash(true)
                .hasErrorSource(RumErrorSource.SOURCE)
                .hasErrorSourceType(ErrorEvent.SourceType.ANDROID)
                .hasTimestamp(fakeTimestamp + fakeServerOffset)
                .hasNoUserInfo()
                .hasErrorType(ANRException::class.java.canonicalName)
                .hasErrorCategory(ErrorEvent.Category.ANR)
                .hasTimeSinceAppStart(null)
                .hasDeviceInfo(
                    fakeDatadogContext.deviceInfo.deviceName,
                    fakeDatadogContext.deviceInfo.deviceModel,
                    fakeDatadogContext.deviceInfo.deviceBrand,
                    fakeDatadogContext.deviceInfo.deviceType.toErrorSchemaType(),
                    fakeDatadogContext.deviceInfo.architecture,
                    fakeDatadogContext.deviceInfo.isLowRam,
                    fakeDatadogContext.deviceInfo.logicalCpuCount,
                    fakeDatadogContext.deviceInfo.totalRam
                )
                .hasOsInfo(
                    fakeDatadogContext.deviceInfo.osName,
                    fakeDatadogContext.deviceInfo.osVersion,
                    fakeDatadogContext.deviceInfo.osMajorVersion
                )
                .hasThreads(fakeThreadsDump)

            ViewEventAssert.assertThat(secondValue as ViewEvent)
                .hasVersion(fakeViewEvent.dd.documentVersion + 1)
                .hasCrashCount((fakeViewEvent.view.crash?.count ?: 0) + 1)
                .isActive(false)
        }
    }

    @Test
    fun `M send only RUM error W handleAnrCrash() { view is too old }`(
        @Forgery viewEvent: ViewEvent,
        @Forgery fakeUserInfo: UserInfo,
        forge: Forge
    ) {
        // Given
        val fakeViewEvent = viewEvent.copy(
            date = fakeCurrentTimeMs - forge.aLong(
                min = DatadogLateCrashReporter.VIEW_EVENT_AVAILABILITY_TIME_THRESHOLD + 1,
                max = DatadogLateCrashReporter.VIEW_EVENT_AVAILABILITY_TIME_THRESHOLD * 2
            ),
            usr = ViewEvent.Usr(
                id = fakeUserInfo.id,
                name = fakeUserInfo.name,
                email = fakeUserInfo.email,
                anonymousId = fakeUserInfo.anonymousId,
                additionalProperties = fakeUserInfo.additionalProperties.toMutableMap()
            )
        )
        val fakeServerOffset = forge.aLong(min = -MAX_SERVER_OFFSET_MS, max = MAX_SERVER_OFFSET_MS)
        val fakeTimestamp = fakeViewEvent.date - fakeServerOffset + forge.aLong(min = 1L, max = 1000000L)
        fakeDatadogContext = fakeDatadogContext.copy(
            time = fakeDatadogContext.time.copy(
                serverTimeOffsetMs = fakeServerOffset
            )
        )

        val fakeViewEventJson = fakeViewEvent.toJson().asJsonObject

        whenever(mockRumEventDeserializer.deserialize(fakeViewEventJson)) doReturn fakeViewEvent

        val fakeThreadsDump = forge.anrCrashThreadDump()
        whenever(mockAndroidTraceParser.parse(any())) doReturn fakeThreadsDump
        val mockAnrExitInfo = mock<ApplicationExitInfo>().apply {
            whenever(traceInputStream) doReturn mock()
            whenever(timestamp) doReturn fakeTimestamp
        }

        // When
        testedHandler.handleAnrCrash(mockAnrExitInfo, fakeViewEventJson, mockRumWriter)

        // Then
        verify(mockRumFeatureScope).withWriteContext(eq(setOf(Feature.RUM_FEATURE_NAME)), any())
        argumentCaptor<Any> {
            inOrder(mockSdkCore, mockRumWriter) {
                verify(mockSdkCore).writeLastFatalAnrSent(fakeTimestamp)
                verify(mockRumWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.CRASH))
            }

            ErrorEventAssert.assertThat(firstValue as ErrorEvent)
                .hasErrorId()
                .hasApplicationId(fakeViewEvent.application.id)
                .hasSessionId(fakeViewEvent.session.id)
                .hasView(
                    fakeViewEvent.view.id,
                    fakeViewEvent.view.name,
                    fakeViewEvent.view.url
                )
                .hasBuildId(fakeDatadogContext.appBuildId)
                .hasMessage(ANRDetectorRunnable.ANR_MESSAGE)
                .hasStackTrace(fakeThreadsDump.first { it.name == "main" }.stack)
                .isCrash(true)
                .hasErrorSource(RumErrorSource.SOURCE)
                .hasErrorSourceType(ErrorEvent.SourceType.ANDROID)
                .hasTimestamp(fakeTimestamp + fakeServerOffset)
                .hasUserInfo(
                    UserInfo(
                        fakeViewEvent.usr?.anonymousId,
                        fakeViewEvent.usr?.id,
                        fakeViewEvent.usr?.name,
                        fakeViewEvent.usr?.email,
                        fakeViewEvent.usr?.additionalProperties.orEmpty()
                    )
                )
                .hasErrorType(ANRException::class.java.canonicalName)
                .hasErrorCategory(ErrorEvent.Category.ANR)
                .hasTimeSinceAppStart(null)
                .hasDeviceInfo(
                    fakeDatadogContext.deviceInfo.deviceName,
                    fakeDatadogContext.deviceInfo.deviceModel,
                    fakeDatadogContext.deviceInfo.deviceBrand,
                    fakeDatadogContext.deviceInfo.deviceType.toErrorSchemaType(),
                    fakeDatadogContext.deviceInfo.architecture,
                    fakeDatadogContext.deviceInfo.isLowRam,
                    fakeDatadogContext.deviceInfo.logicalCpuCount,
                    fakeDatadogContext.deviceInfo.totalRam
                )
                .hasOsInfo(
                    fakeDatadogContext.deviceInfo.osName,
                    fakeDatadogContext.deviceInfo.osVersion,
                    fakeDatadogContext.deviceInfo.osMajorVersion
                )
                .hasThreads(fakeThreadsDump)
        }
    }

    @Test
    fun `M log warning and not send anything W handleAnrCrash() { RUM feature not registered }`(
        @Forgery viewEvent: ViewEvent,
        forge: Forge
    ) {
        // Given
        val fakeViewEvent = viewEvent.copy(
            date = fakeCurrentTimeMs - forge.aLong(
                min = 0L,
                max = DatadogLateCrashReporter.VIEW_EVENT_AVAILABILITY_TIME_THRESHOLD - 1000
            )
        )
        val fakeServerOffset = forge.aLong(min = -MAX_SERVER_OFFSET_MS, max = MAX_SERVER_OFFSET_MS)
        val fakeTimestamp = fakeViewEvent.date - fakeServerOffset + forge.aLong(min = 1L, max = 1000000L)
        fakeDatadogContext = fakeDatadogContext.copy(
            time = fakeDatadogContext.time.copy(
                serverTimeOffsetMs = fakeServerOffset
            )
        )

        val fakeViewEventJson = fakeViewEvent.toJson().asJsonObject

        whenever(mockRumEventDeserializer.deserialize(fakeViewEventJson)) doReturn fakeViewEvent

        val mockAnrExitInfo = mock<ApplicationExitInfo>().apply {
            whenever(traceInputStream) doReturn mock()
            whenever(timestamp) doReturn fakeTimestamp
        }

        whenever(mockSdkCore.getFeature(Feature.RUM_FEATURE_NAME)) doReturn null

        // When
        testedHandler.handleAnrCrash(mockAnrExitInfo, fakeViewEventJson, mockRumWriter)

        // Then
        verifyNoInteractions(mockRumWriter)
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.USER,
            DatadogLateCrashReporter.INFO_RUM_FEATURE_NOT_REGISTERED
        )
    }

    @Test
    fun `M not send anything W handleAnrCrash() { view deserialization fails }`(
        @LongForgery(min = 1) fakeTimestamp: Long,
        @Forgery viewEvent: ViewEvent
    ) {
        // Given
        val fakeViewEventJson = viewEvent.toJson().asJsonObject

        whenever(mockRumEventDeserializer.deserialize(fakeViewEventJson)) doReturn null

        val mockAnrExitInfo = mock<ApplicationExitInfo>().apply {
            whenever(traceInputStream) doReturn mock()
            whenever(timestamp) doReturn fakeTimestamp
        }

        // When
        testedHandler.handleAnrCrash(mockAnrExitInfo, fakeViewEventJson, mockRumWriter)

        // Then
        verifyNoInteractions(mockRumWriter, mockAndroidTraceParser)
    }

    @Test
    fun `M not send anything W handleAnrCrash() { Crash timestamp is before last RUM view }`(
        @Forgery viewEvent: ViewEvent,
        forge: Forge
    ) {
        // Given
        val fakeViewEvent = viewEvent.copy(
            date = fakeCurrentTimeMs - forge.aLong(
                min = 0L,
                max = DatadogLateCrashReporter.VIEW_EVENT_AVAILABILITY_TIME_THRESHOLD - 1000
            )
        )
        val fakeServerOffset = forge.aLong(min = -MAX_SERVER_OFFSET_MS, max = MAX_SERVER_OFFSET_MS)
        fakeDatadogContext = fakeDatadogContext.copy(
            time = fakeDatadogContext.time.copy(
                serverTimeOffsetMs = fakeServerOffset
            )
        )
        val fakeViewEventJson = fakeViewEvent.toJson().asJsonObject

        whenever(mockRumEventDeserializer.deserialize(fakeViewEventJson)) doReturn fakeViewEvent

        val mockAnrExitInfo = mock<ApplicationExitInfo>().apply {
            whenever(traceInputStream) doReturn mock()
            whenever(timestamp) doReturn (fakeViewEvent.date - fakeServerOffset - 1L)
        }

        // When
        testedHandler.handleAnrCrash(mockAnrExitInfo, fakeViewEventJson, mockRumWriter)

        // Then
        verifyNoInteractions(mockRumWriter, mockAndroidTraceParser, mockInternalLogger)
        verify(mockSdkCore, never()).writeLastFatalAnrSent(any())
    }

    @Test
    fun `M not send anything W handleAnrCrash() { last view event belongs to the current session }`(
        @Forgery viewEvent: ViewEvent,
        forge: Forge
    ) {
        // Given
        val fakeViewEvent = viewEvent.copy(
            date = fakeCurrentTimeMs - forge.aLong(
                min = 0L,
                max = DatadogLateCrashReporter.VIEW_EVENT_AVAILABILITY_TIME_THRESHOLD - 1000
            )
        )
        val fakeServerOffset = forge.aLong(min = -MAX_SERVER_OFFSET_MS, max = MAX_SERVER_OFFSET_MS)
        val fakeTimestamp = fakeViewEvent.date - fakeServerOffset + forge.aLong(min = 1L, max = 1000000L)
        fakeDatadogContext = fakeDatadogContext.copy(
            time = fakeDatadogContext.time.copy(
                serverTimeOffsetMs = fakeServerOffset
            ),
            featuresContext = mapOf(
                Feature.RUM_FEATURE_NAME to
                    mapOf(FeatureContextKeys.RUM_CONTEXT to RumContext(sessionId = viewEvent.session.id))
            )
        )

        val fakeViewEventJson = fakeViewEvent.toJson().asJsonObject

        whenever(mockRumEventDeserializer.deserialize(fakeViewEventJson)) doReturn fakeViewEvent

        val mockAnrExitInfo = mock<ApplicationExitInfo>().apply {
            whenever(traceInputStream) doReturn mock()
            whenever(timestamp) doReturn fakeTimestamp
        }

        // When
        testedHandler.handleAnrCrash(mockAnrExitInfo, fakeViewEventJson, mockRumWriter)

        // Then
        verifyNoInteractions(mockRumWriter)
    }

    @Test
    fun `M not send anything W handleAnrCrash() { ANR was already sent, exact match }`(
        @Forgery viewEvent: ViewEvent,
        forge: Forge
    ) {
        // Given
        val fakeViewEvent = viewEvent.copy(
            date = fakeCurrentTimeMs - forge.aLong(
                min = 0L,
                max = DatadogLateCrashReporter.VIEW_EVENT_AVAILABILITY_TIME_THRESHOLD - 1000
            )
        )
        val fakeServerOffset = forge.aLong(min = -MAX_SERVER_OFFSET_MS, max = MAX_SERVER_OFFSET_MS)
        val fakeTimestamp = fakeViewEvent.date - fakeServerOffset + forge.aLong(min = 1L, max = 1000000L)
        fakeDatadogContext = fakeDatadogContext.copy(
            time = fakeDatadogContext.time.copy(
                serverTimeOffsetMs = fakeServerOffset
            )
        )

        val fakeViewEventJson = fakeViewEvent.toJson().asJsonObject

        whenever(mockRumEventDeserializer.deserialize(fakeViewEventJson)) doReturn fakeViewEvent

        val mockAnrExitInfo = mock<ApplicationExitInfo>().apply {
            whenever(traceInputStream) doReturn mock()
            whenever(timestamp) doReturn fakeTimestamp
        }
        whenever(mockSdkCore.lastFatalAnrSent) doReturn fakeTimestamp

        // When
        testedHandler.handleAnrCrash(mockAnrExitInfo, fakeViewEventJson, mockRumWriter)

        // Then
        verifyNoInteractions(mockRumWriter)
    }

    @Test
    fun `M not send anything W handleAnrCrash() { marker within dedup tolerance }`(
        @Forgery viewEvent: ViewEvent,
        forge: Forge
    ) {
        // Given
        val fakeViewEvent = viewEvent.copy(
            date = fakeCurrentTimeMs - forge.aLong(
                min = 0L,
                max = DatadogLateCrashReporter.VIEW_EVENT_AVAILABILITY_TIME_THRESHOLD - 1000
            )
        )
        val fakeServerOffset = forge.aLong(min = -MAX_SERVER_OFFSET_MS, max = MAX_SERVER_OFFSET_MS)
        val fakeTimestamp = fakeViewEvent.date - fakeServerOffset + forge.aLong(min = 1L, max = 1000000L)
        fakeDatadogContext = fakeDatadogContext.copy(
            time = fakeDatadogContext.time.copy(
                serverTimeOffsetMs = fakeServerOffset
            )
        )

        val fakeViewEventJson = fakeViewEvent.toJson().asJsonObject

        whenever(mockRumEventDeserializer.deserialize(fakeViewEventJson)) doReturn fakeViewEvent

        // stub a non-empty threads dump so that dedup is the only thing that can suppress the write
        val fakeThreadsDump = forge.anrCrashThreadDump()
        whenever(mockAndroidTraceParser.parse(any())) doReturn fakeThreadsDump
        val mockAnrExitInfo = mock<ApplicationExitInfo>().apply {
            whenever(traceInputStream) doReturn mock()
            whenever(timestamp) doReturn fakeTimestamp
        }
        // marker is offset by a positive or negative delta within (and including) the tolerance
        val fakeDelta = forge.aLong(
            min = -DatadogLateCrashReporter.FATAL_ANR_DEDUP_TOLERANCE_MS,
            max = DatadogLateCrashReporter.FATAL_ANR_DEDUP_TOLERANCE_MS
        )
        whenever(mockSdkCore.lastFatalAnrSent) doReturn (fakeTimestamp + fakeDelta)

        // When
        testedHandler.handleAnrCrash(mockAnrExitInfo, fakeViewEventJson, mockRumWriter)

        // Then
        verifyNoInteractions(mockRumWriter)
    }

    @Test
    fun `M send RUM view+error W handleAnrCrash() { marker outside dedup tolerance }`(
        @Forgery viewEvent: ViewEvent,
        forge: Forge
    ) {
        // Given
        val fakeViewEvent = viewEvent.copy(
            date = fakeCurrentTimeMs - forge.aLong(
                min = 0L,
                max = DatadogLateCrashReporter.VIEW_EVENT_AVAILABILITY_TIME_THRESHOLD - 1000
            )
        )
        val fakeServerOffset = forge.aLong(min = -MAX_SERVER_OFFSET_MS, max = MAX_SERVER_OFFSET_MS)
        val fakeTimestamp = fakeViewEvent.date - fakeServerOffset + forge.aLong(
            min = DatadogLateCrashReporter.FATAL_ANR_DEDUP_TOLERANCE_MS + 1L,
            max = 1000000L
        )
        fakeDatadogContext = fakeDatadogContext.copy(
            time = fakeDatadogContext.time.copy(
                serverTimeOffsetMs = fakeServerOffset
            )
        )

        val fakeViewEventJson = fakeViewEvent.toJson().asJsonObject

        whenever(mockRumEventDeserializer.deserialize(fakeViewEventJson)) doReturn fakeViewEvent

        val fakeThreadsDump = forge.anrCrashThreadDump()
        whenever(mockAndroidTraceParser.parse(any())) doReturn fakeThreadsDump
        val mockAnrExitInfo = mock<ApplicationExitInfo>().apply {
            whenever(traceInputStream) doReturn mock()
            whenever(timestamp) doReturn fakeTimestamp
        }
        // marker is strictly outside the tolerance window
        val fakeOutsideMarker = fakeTimestamp -
            forge.aLong(
                min = DatadogLateCrashReporter.FATAL_ANR_DEDUP_TOLERANCE_MS + 1L,
                max = DatadogLateCrashReporter.FATAL_ANR_DEDUP_TOLERANCE_MS + 1000L
            )
        whenever(mockSdkCore.lastFatalAnrSent) doReturn fakeOutsideMarker

        // When
        testedHandler.handleAnrCrash(mockAnrExitInfo, fakeViewEventJson, mockRumWriter)

        // Then
        verify(mockSdkCore).writeLastFatalAnrSent(fakeTimestamp)
        verify(mockRumWriter, times(2)).write(eq(mockEventBatchWriter), any(), eq(EventType.CRASH))
    }

    @Test
    fun `M send RUM view+error W handleAnrCrash() { lastFatalAnrSent is null }`(
        @Forgery viewEvent: ViewEvent,
        forge: Forge
    ) {
        // Given
        val fakeViewEvent = viewEvent.copy(
            date = fakeCurrentTimeMs - forge.aLong(
                min = 0L,
                max = DatadogLateCrashReporter.VIEW_EVENT_AVAILABILITY_TIME_THRESHOLD - 1000
            )
        )
        val fakeServerOffset = forge.aLong(min = -MAX_SERVER_OFFSET_MS, max = MAX_SERVER_OFFSET_MS)
        val fakeTimestamp = fakeViewEvent.date - fakeServerOffset + forge.aLong(min = 1L, max = 1000000L)
        fakeDatadogContext = fakeDatadogContext.copy(
            time = fakeDatadogContext.time.copy(
                serverTimeOffsetMs = fakeServerOffset
            )
        )

        val fakeViewEventJson = fakeViewEvent.toJson().asJsonObject

        whenever(mockRumEventDeserializer.deserialize(fakeViewEventJson)) doReturn fakeViewEvent

        val fakeThreadsDump = forge.anrCrashThreadDump()
        whenever(mockAndroidTraceParser.parse(any())) doReturn fakeThreadsDump
        val mockAnrExitInfo = mock<ApplicationExitInfo>().apply {
            whenever(traceInputStream) doReturn mock()
            whenever(timestamp) doReturn fakeTimestamp
        }
        whenever(mockSdkCore.lastFatalAnrSent) doReturn null

        // When
        testedHandler.handleAnrCrash(mockAnrExitInfo, fakeViewEventJson, mockRumWriter)

        // Then
        verify(mockSdkCore).writeLastFatalAnrSent(fakeTimestamp)
        verify(mockRumWriter, times(2)).write(eq(mockEventBatchWriter), any(), eq(EventType.CRASH))
    }

    @Test
    fun `M use the crashed thread stack W handleAnrCrash() { main thread not named main }`(
        @Forgery viewEvent: ViewEvent,
        forge: Forge
    ) {
        // Given
        val fakeViewEvent = viewEvent.copy(
            date = fakeCurrentTimeMs - forge.aLong(
                min = 0L,
                max = DatadogLateCrashReporter.VIEW_EVENT_AVAILABILITY_TIME_THRESHOLD - 1000
            )
        )
        val fakeServerOffset = forge.aLong(min = -MAX_SERVER_OFFSET_MS, max = MAX_SERVER_OFFSET_MS)
        val fakeTimestamp = fakeViewEvent.date - fakeServerOffset + forge.aLong(min = 1L, max = 1000000L)
        fakeDatadogContext = fakeDatadogContext.copy(
            time = fakeDatadogContext.time.copy(
                serverTimeOffsetMs = fakeServerOffset
            )
        )
        val fakeViewEventJson = fakeViewEvent.toJson().asJsonObject
        whenever(mockRumEventDeserializer.deserialize(fakeViewEventJson)) doReturn fakeViewEvent

        // debuggerd native-only traces name the main thread after the process, not "main"
        val otherThreads = forge.aList { getForgery<ThreadDump>() }
            .map { it.copy(name = forge.anAlphabeticalString(), crashed = false) }
        val crashedThread = forge.getForgery<ThreadDump>()
            .copy(name = forge.anAlphabeticalString(), crashed = true)
        val fakeThreadsDump = forge.shuffle(otherThreads + crashedThread)
        whenever(mockAndroidTraceParser.parse(any())) doReturn fakeThreadsDump
        val mockAnrExitInfo = mock<ApplicationExitInfo>().apply {
            whenever(traceInputStream) doReturn mock()
            whenever(timestamp) doReturn fakeTimestamp
        }

        // When
        testedHandler.handleAnrCrash(mockAnrExitInfo, fakeViewEventJson, mockRumWriter)

        // Then
        argumentCaptor<Any> {
            verify(mockRumWriter, times(2)).write(eq(mockEventBatchWriter), capture(), eq(EventType.CRASH))
            ErrorEventAssert.assertThat(firstValue as ErrorEvent)
                .hasStackTrace(crashedThread.stack)
                .hasThreads(fakeThreadsDump)
        }
    }

    @Test
    fun `M send RUM error without threads W handleAnrCrash() { empty threads dump }`(
        @Forgery viewEvent: ViewEvent,
        forge: Forge
    ) {
        // Given
        val fakeViewEvent = viewEvent.copy(
            date = fakeCurrentTimeMs - forge.aLong(
                min = 0L,
                max = DatadogLateCrashReporter.VIEW_EVENT_AVAILABILITY_TIME_THRESHOLD - 1000
            )
        )
        val fakeServerOffset = forge.aLong(min = -MAX_SERVER_OFFSET_MS, max = MAX_SERVER_OFFSET_MS)
        val fakeTimestamp = fakeViewEvent.date - fakeServerOffset + forge.aLong(min = 1L, max = 1000000L)
        fakeDatadogContext = fakeDatadogContext.copy(
            time = fakeDatadogContext.time.copy(
                serverTimeOffsetMs = fakeServerOffset
            )
        )

        val fakeViewEventJson = fakeViewEvent.toJson().asJsonObject

        whenever(mockRumEventDeserializer.deserialize(fakeViewEventJson)) doReturn fakeViewEvent

        val mockAnrExitInfo = mock<ApplicationExitInfo>().apply {
            whenever(traceInputStream) doReturn mock()
            whenever(timestamp) doReturn fakeTimestamp
        }
        whenever(mockAndroidTraceParser.parse(any())) doReturn emptyList()

        // When
        testedHandler.handleAnrCrash(mockAnrExitInfo, fakeViewEventJson, mockRumWriter)

        // Then
        verify(mockSdkCore).writeLastFatalAnrSent(fakeTimestamp)
        argumentCaptor<Any> {
            // error event + updated view event, the view being recent
            verify(mockRumWriter, times(2)).write(eq(mockEventBatchWriter), capture(), eq(EventType.CRASH))
            val errorEvent = firstValue as ErrorEvent
            assertThat(errorEvent.error.category).isEqualTo(ErrorEvent.Category.ANR)
            assertThat(errorEvent.error.isCrash).isTrue()
            assertThat(errorEvent.error.stack).isEmpty()
            assertThat(errorEvent.error.threads).isNull()
            assertThat(secondValue).isInstanceOf(ViewEvent::class.java)
        }
    }

    @Test
    fun `M send RUM error without threads W handleAnrCrash() { opening trace throws }`(
        @Forgery viewEvent: ViewEvent,
        forge: Forge
    ) {
        // Given
        val fakeViewEvent = viewEvent.copy(
            date = fakeCurrentTimeMs - forge.aLong(
                min = 0L,
                max = DatadogLateCrashReporter.VIEW_EVENT_AVAILABILITY_TIME_THRESHOLD - 1000
            )
        )
        val fakeServerOffset = forge.aLong(min = -MAX_SERVER_OFFSET_MS, max = MAX_SERVER_OFFSET_MS)
        val fakeTimestamp = fakeViewEvent.date - fakeServerOffset + forge.aLong(min = 1L, max = 1000000L)
        fakeDatadogContext = fakeDatadogContext.copy(
            time = fakeDatadogContext.time.copy(
                serverTimeOffsetMs = fakeServerOffset
            )
        )
        val fakeViewEventJson = fakeViewEvent.toJson().asJsonObject

        whenever(mockRumEventDeserializer.deserialize(fakeViewEventJson)) doReturn fakeViewEvent

        val fakeException = forge.anElementFrom(
            IOException(),
            IllegalArgumentException(),
            SecurityException()
        )
        val mockAnrExitInfo = mock<ApplicationExitInfo>().apply {
            whenever(traceInputStream) doThrow fakeException
            whenever(timestamp) doReturn fakeTimestamp
        }

        // When
        testedHandler.handleAnrCrash(mockAnrExitInfo, fakeViewEventJson, mockRumWriter)

        // Then
        verify(mockSdkCore).writeLastFatalAnrSent(fakeTimestamp)
        argumentCaptor<Any> {
            // error event + updated view event, the view being recent
            verify(mockRumWriter, times(2)).write(eq(mockEventBatchWriter), capture(), eq(EventType.CRASH))
            val errorEvent = firstValue as ErrorEvent
            assertThat(errorEvent.error.category).isEqualTo(ErrorEvent.Category.ANR)
            assertThat(errorEvent.error.isCrash).isTrue()
            assertThat(errorEvent.error.stack).isEmpty()
            assertThat(errorEvent.error.threads).isNull()
            assertThat(secondValue).isInstanceOf(ViewEvent::class.java)
        }

        argumentCaptor<() -> String> {
            verify(mockInternalLogger).log(
                level = eq(InternalLogger.Level.ERROR),
                target = eq(InternalLogger.Target.USER),
                messageBuilder = capture(),
                throwable = eq(fakeException),
                onlyOnce = eq(false),
                additionalProperties = isNull()
            )
            assertThat(firstValue()).isEqualTo(DatadogLateCrashReporter.OPEN_ANR_TRACE_ERROR)
        }
    }

    @Test
    fun `M send RUM error without threads W handleAnrCrash() { cannot open trace information, null }`(
        @Forgery viewEvent: ViewEvent,
        forge: Forge
    ) {
        // Given
        val fakeViewEvent = viewEvent.copy(
            date = fakeCurrentTimeMs - forge.aLong(
                min = 0L,
                max = DatadogLateCrashReporter.VIEW_EVENT_AVAILABILITY_TIME_THRESHOLD - 1000
            )
        )
        val fakeServerOffset = forge.aLong(min = -MAX_SERVER_OFFSET_MS, max = MAX_SERVER_OFFSET_MS)
        val fakeTimestamp = fakeViewEvent.date - fakeServerOffset + forge.aLong(min = 1L, max = 1000000L)
        fakeDatadogContext = fakeDatadogContext.copy(
            time = fakeDatadogContext.time.copy(
                serverTimeOffsetMs = fakeServerOffset
            )
        )
        val fakeViewEventJson = fakeViewEvent.toJson().asJsonObject

        whenever(mockRumEventDeserializer.deserialize(fakeViewEventJson)) doReturn fakeViewEvent

        val mockAnrExitInfo = mock<ApplicationExitInfo>().apply {
            whenever(traceInputStream) doReturn null
            whenever(timestamp) doReturn fakeTimestamp
        }

        // When
        testedHandler.handleAnrCrash(mockAnrExitInfo, fakeViewEventJson, mockRumWriter)

        // Then
        verify(mockSdkCore).writeLastFatalAnrSent(fakeTimestamp)
        argumentCaptor<Any> {
            // error event + updated view event, the view being recent
            verify(mockRumWriter, times(2)).write(eq(mockEventBatchWriter), capture(), eq(EventType.CRASH))
            val errorEvent = firstValue as ErrorEvent
            assertThat(errorEvent.error.category).isEqualTo(ErrorEvent.Category.ANR)
            assertThat(errorEvent.error.isCrash).isTrue()
            assertThat(errorEvent.error.stack).isEmpty()
            assertThat(errorEvent.error.threads).isNull()
            assertThat(secondValue).isInstanceOf(ViewEvent::class.java)
        }

        argumentCaptor<() -> String> {
            verify(mockInternalLogger).log(
                level = eq(InternalLogger.Level.WARN),
                target = eq(InternalLogger.Target.USER),
                messageBuilder = capture(),
                throwable = eq(null),
                onlyOnce = eq(false),
                additionalProperties = isNull()
            )
            assertThat(firstValue()).isEqualTo(DatadogLateCrashReporter.MISSING_ANR_TRACE)
        }
    }

    @Test
    fun `M send RUM view+error W handleAnrCrash() { device clock lags behind server time }`(
        @Forgery viewEvent: ViewEvent,
        forge: Forge
    ) {
        // Given
        val fakeServerOffsetMs = forge.aLong(
            min = TimeUnit.MINUTES.toMillis(15),
            max = TimeUnit.HOURS.toMillis(2)
        )
        val fakeViewLifetimeMs = forge.aLong(
            min = TimeUnit.SECONDS.toMillis(1),
            max = TimeUnit.MINUTES.toMillis(5)
        )
        val fakeCurrentDeviceTimeMs = fakeCurrentTimeMs - fakeServerOffsetMs
        whenever(mockTimeProvider.getDeviceTimestampMillis()) doReturn fakeCurrentDeviceTimeMs
        whenever(mockTimeProvider.getServerTimestampMillis()) doReturn fakeCurrentTimeMs
        fakeDatadogContext = fakeDatadogContext.copy(
            time = fakeDatadogContext.time.copy(
                serverTimeOffsetMs = fakeServerOffsetMs
            )
        )
        val fakeViewStartDeviceMs = fakeCurrentDeviceTimeMs - TimeUnit.MINUTES.toMillis(10)
        val fakeViewEvent = viewEvent.copy(
            date = fakeViewStartDeviceMs + fakeServerOffsetMs
        )
        val fakeAnrDeviceTimestampMs = fakeViewStartDeviceMs + fakeViewLifetimeMs
        val fakeViewEventJson = fakeViewEvent.toJson().asJsonObject
        whenever(mockRumEventDeserializer.deserialize(fakeViewEventJson)) doReturn fakeViewEvent
        val fakeThreadsDump = forge.anrCrashThreadDump()
        whenever(mockAndroidTraceParser.parse(any())) doReturn fakeThreadsDump
        val mockAnrExitInfo = mock<ApplicationExitInfo>().apply {
            whenever(traceInputStream) doReturn mock()
            whenever(timestamp) doReturn fakeAnrDeviceTimestampMs
        }

        // When
        testedHandler.handleAnrCrash(mockAnrExitInfo, fakeViewEventJson, mockRumWriter)

        // Then
        assertThat(fakeAnrDeviceTimestampMs).isLessThan(fakeViewEvent.date)
        argumentCaptor<Any> {
            inOrder(mockSdkCore, mockRumWriter) {
                verify(mockSdkCore).writeLastFatalAnrSent(fakeAnrDeviceTimestampMs)
                verify(mockRumWriter, times(2)).write(eq(mockEventBatchWriter), capture(), eq(EventType.CRASH))
            }
            ErrorEventAssert.assertThat(firstValue as ErrorEvent)
                .hasTimestamp(fakeAnrDeviceTimestampMs + fakeServerOffsetMs)
                .hasThreads(fakeThreadsDump)
            ViewEventAssert.assertThat(secondValue as ViewEvent)
                .hasVersion(fakeViewEvent.dd.documentVersion + 1)
                .hasCrashCount((fakeViewEvent.view.crash?.count ?: 0) + 1)
                .isActive(false)
        }
    }

    @Test
    fun `M not send anything W handleAnrCrash() { device clock ahead of server time, crash before view }`(
        @Forgery viewEvent: ViewEvent,
        forge: Forge
    ) {
        // Given
        val fakeClockLeadMs = forge.aLong(
            min = TimeUnit.MINUTES.toMillis(15),
            max = TimeUnit.HOURS.toMillis(2)
        )
        val fakeServerOffsetMs = -fakeClockLeadMs
        val fakeBeforeViewMs = forge.aLong(
            min = TimeUnit.SECONDS.toMillis(1),
            max = TimeUnit.MINUTES.toMillis(5)
        )
        val fakeCurrentDeviceTimeMs = fakeCurrentTimeMs + fakeClockLeadMs
        whenever(mockTimeProvider.getDeviceTimestampMillis()) doReturn fakeCurrentDeviceTimeMs
        whenever(mockTimeProvider.getServerTimestampMillis()) doReturn fakeCurrentTimeMs
        fakeDatadogContext = fakeDatadogContext.copy(
            time = fakeDatadogContext.time.copy(
                serverTimeOffsetMs = fakeServerOffsetMs
            )
        )
        val fakeViewStartDeviceMs = fakeCurrentDeviceTimeMs - TimeUnit.MINUTES.toMillis(10)
        val fakeViewEvent = viewEvent.copy(
            date = fakeViewStartDeviceMs + fakeServerOffsetMs
        )
        val fakeAnrDeviceTimestampMs = fakeViewStartDeviceMs - fakeBeforeViewMs
        val fakeViewEventJson = fakeViewEvent.toJson().asJsonObject
        whenever(mockRumEventDeserializer.deserialize(fakeViewEventJson)) doReturn fakeViewEvent
        val mockAnrExitInfo = mock<ApplicationExitInfo>().apply {
            whenever(traceInputStream) doReturn mock()
            whenever(timestamp) doReturn fakeAnrDeviceTimestampMs
        }

        // When
        testedHandler.handleAnrCrash(mockAnrExitInfo, fakeViewEventJson, mockRumWriter)

        // Then
        assertThat(fakeAnrDeviceTimestampMs).isGreaterThan(fakeViewEvent.date)
        verifyNoInteractions(mockRumWriter, mockAndroidTraceParser, mockInternalLogger)
        verify(mockSdkCore, never()).writeLastFatalAnrSent(any())
    }

    @Test
    fun `M send RUM view+error W handleAnrCrash() { zero server time offset }`(
        @Forgery viewEvent: ViewEvent,
        forge: Forge
    ) {
        // Given
        whenever(mockTimeProvider.getDeviceTimestampMillis()) doReturn fakeCurrentTimeMs
        whenever(mockTimeProvider.getServerTimestampMillis()) doReturn fakeCurrentTimeMs
        fakeDatadogContext = fakeDatadogContext.copy(
            time = fakeDatadogContext.time.copy(
                serverTimeOffsetMs = 0L
            )
        )
        val fakeViewEvent = viewEvent.copy(
            date = fakeCurrentTimeMs - forge.aLong(
                min = TimeUnit.SECONDS.toMillis(10),
                max = DatadogLateCrashReporter.VIEW_EVENT_AVAILABILITY_TIME_THRESHOLD - TimeUnit.MINUTES.toMillis(1)
            )
        )
        val fakeAnrTimestampMs = fakeViewEvent.date + forge.aLong(min = 1L, max = TimeUnit.SECONDS.toMillis(9))
        val fakeViewEventJson = fakeViewEvent.toJson().asJsonObject
        whenever(mockRumEventDeserializer.deserialize(fakeViewEventJson)) doReturn fakeViewEvent
        val fakeThreadsDump = forge.anrCrashThreadDump()
        whenever(mockAndroidTraceParser.parse(any())) doReturn fakeThreadsDump
        val mockAnrExitInfo = mock<ApplicationExitInfo>().apply {
            whenever(traceInputStream) doReturn mock()
            whenever(timestamp) doReturn fakeAnrTimestampMs
        }

        // When
        testedHandler.handleAnrCrash(mockAnrExitInfo, fakeViewEventJson, mockRumWriter)

        // Then
        argumentCaptor<Any> {
            inOrder(mockSdkCore, mockRumWriter) {
                verify(mockSdkCore).writeLastFatalAnrSent(fakeAnrTimestampMs)
                verify(mockRumWriter, times(2)).write(eq(mockEventBatchWriter), capture(), eq(EventType.CRASH))
            }
            ErrorEventAssert.assertThat(firstValue as ErrorEvent)
                .hasTimestamp(fakeAnrTimestampMs)
            ViewEventAssert.assertThat(secondValue as ViewEvent)
                .hasVersion(fakeViewEvent.dd.documentVersion + 1)
                .hasCrashCount((fakeViewEvent.view.crash?.count ?: 0) + 1)
                .isActive(false)
        }
    }

    @Test
    fun `M not send anything W handleAnrCrash() { crash timestamp equals view start }`(
        @Forgery viewEvent: ViewEvent,
        forge: Forge
    ) {
        // Given
        val fakeServerOffsetMs = forge.aLong(min = -MAX_SERVER_OFFSET_MS, max = MAX_SERVER_OFFSET_MS)
        fakeDatadogContext = fakeDatadogContext.copy(
            time = fakeDatadogContext.time.copy(
                serverTimeOffsetMs = fakeServerOffsetMs
            )
        )
        val fakeViewEvent = viewEvent.copy(
            date = fakeCurrentTimeMs - forge.aLong(
                min = 0L,
                max = DatadogLateCrashReporter.VIEW_EVENT_AVAILABILITY_TIME_THRESHOLD - 1000
            )
        )
        val fakeViewEventJson = fakeViewEvent.toJson().asJsonObject
        whenever(mockRumEventDeserializer.deserialize(fakeViewEventJson)) doReturn fakeViewEvent
        val mockAnrExitInfo = mock<ApplicationExitInfo>().apply {
            whenever(traceInputStream) doReturn mock()
            whenever(timestamp) doReturn (fakeViewEvent.date - fakeServerOffsetMs)
        }

        // When
        testedHandler.handleAnrCrash(mockAnrExitInfo, fakeViewEventJson, mockRumWriter)

        // Then
        verifyNoInteractions(mockRumWriter, mockAndroidTraceParser, mockInternalLogger)
        verify(mockSdkCore, never()).writeLastFatalAnrSent(any())
    }

    @Test
    fun `M send RUM view+error W handleAnrCrash() { device clock ahead beyond availability threshold }`(
        @Forgery viewEvent: ViewEvent,
        forge: Forge
    ) {
        // Given
        val fakeClockLeadMs = DatadogLateCrashReporter.VIEW_EVENT_AVAILABILITY_TIME_THRESHOLD +
            forge.aLong(min = TimeUnit.MINUTES.toMillis(1), max = TimeUnit.HOURS.toMillis(2))
        val fakeServerOffsetMs = -fakeClockLeadMs
        val fakeCurrentDeviceTimeMs = fakeCurrentTimeMs + fakeClockLeadMs
        whenever(mockTimeProvider.getDeviceTimestampMillis()) doReturn fakeCurrentDeviceTimeMs
        whenever(mockTimeProvider.getServerTimestampMillis()) doReturn fakeCurrentTimeMs
        fakeDatadogContext = fakeDatadogContext.copy(
            time = fakeDatadogContext.time.copy(
                serverTimeOffsetMs = fakeServerOffsetMs
            )
        )
        val fakeViewEvent = viewEvent.copy(
            date = fakeCurrentTimeMs - forge.aLong(
                min = TimeUnit.SECONDS.toMillis(10),
                max = DatadogLateCrashReporter.VIEW_EVENT_AVAILABILITY_TIME_THRESHOLD - TimeUnit.MINUTES.toMillis(1)
            )
        )
        val fakeAnrDeviceTimestampMs = fakeViewEvent.date - fakeServerOffsetMs +
            forge.aLong(min = 1L, max = TimeUnit.SECONDS.toMillis(9))
        val fakeViewEventJson = fakeViewEvent.toJson().asJsonObject
        whenever(mockRumEventDeserializer.deserialize(fakeViewEventJson)) doReturn fakeViewEvent
        val fakeThreadsDump = forge.anrCrashThreadDump()
        whenever(mockAndroidTraceParser.parse(any())) doReturn fakeThreadsDump
        val mockAnrExitInfo = mock<ApplicationExitInfo>().apply {
            whenever(traceInputStream) doReturn mock()
            whenever(timestamp) doReturn fakeAnrDeviceTimestampMs
        }

        // When
        testedHandler.handleAnrCrash(mockAnrExitInfo, fakeViewEventJson, mockRumWriter)

        // Then
        argumentCaptor<Any> {
            inOrder(mockSdkCore, mockRumWriter) {
                verify(mockSdkCore).writeLastFatalAnrSent(fakeAnrDeviceTimestampMs)
                verify(mockRumWriter, times(2)).write(eq(mockEventBatchWriter), capture(), eq(EventType.CRASH))
            }
            ErrorEventAssert.assertThat(firstValue as ErrorEvent)
                .hasTimestamp(fakeAnrDeviceTimestampMs + fakeServerOffsetMs)
            ViewEventAssert.assertThat(secondValue as ViewEvent)
                .hasVersion(fakeViewEvent.dd.documentVersion + 1)
                .hasCrashCount((fakeViewEvent.view.crash?.count ?: 0) + 1)
                .isActive(false)
        }
    }

    @Test
    fun `M send only RUM error W handleAnrCrash() { device clock lags beyond availability threshold }`(
        @Forgery viewEvent: ViewEvent,
        forge: Forge
    ) {
        // Given
        val fakeServerOffsetMs = DatadogLateCrashReporter.VIEW_EVENT_AVAILABILITY_TIME_THRESHOLD +
            forge.aLong(min = TimeUnit.MINUTES.toMillis(1), max = TimeUnit.HOURS.toMillis(2))
        val fakeCurrentDeviceTimeMs = fakeCurrentTimeMs - fakeServerOffsetMs
        whenever(mockTimeProvider.getDeviceTimestampMillis()) doReturn fakeCurrentDeviceTimeMs
        whenever(mockTimeProvider.getServerTimestampMillis()) doReturn fakeCurrentTimeMs
        fakeDatadogContext = fakeDatadogContext.copy(
            time = fakeDatadogContext.time.copy(
                serverTimeOffsetMs = fakeServerOffsetMs
            )
        )
        val fakeViewEvent = viewEvent.copy(
            date = fakeCurrentTimeMs - (
                DatadogLateCrashReporter.VIEW_EVENT_AVAILABILITY_TIME_THRESHOLD +
                    forge.aLong(min = TimeUnit.SECONDS.toMillis(1), max = TimeUnit.HOURS.toMillis(1))
                )
        )
        val fakeAnrDeviceTimestampMs = fakeViewEvent.date - fakeServerOffsetMs +
            forge.aLong(min = 1L, max = TimeUnit.MINUTES.toMillis(5))
        val fakeViewEventJson = fakeViewEvent.toJson().asJsonObject
        whenever(mockRumEventDeserializer.deserialize(fakeViewEventJson)) doReturn fakeViewEvent
        val fakeThreadsDump = forge.anrCrashThreadDump()
        whenever(mockAndroidTraceParser.parse(any())) doReturn fakeThreadsDump
        val mockAnrExitInfo = mock<ApplicationExitInfo>().apply {
            whenever(traceInputStream) doReturn mock()
            whenever(timestamp) doReturn fakeAnrDeviceTimestampMs
        }

        // When
        testedHandler.handleAnrCrash(mockAnrExitInfo, fakeViewEventJson, mockRumWriter)

        // Then
        argumentCaptor<Any> {
            inOrder(mockSdkCore, mockRumWriter) {
                verify(mockSdkCore).writeLastFatalAnrSent(fakeAnrDeviceTimestampMs)
                verify(mockRumWriter).write(eq(mockEventBatchWriter), capture(), eq(EventType.CRASH))
            }
            ErrorEventAssert.assertThat(firstValue as ErrorEvent)
                .hasTimestamp(fakeAnrDeviceTimestampMs + fakeServerOffsetMs)
        }
    }

    // endregion

    private fun Forge.anrCrashThreadDump(): List<ThreadDump> {
        val otherThreads = aList { getForgery<ThreadDump>() }.map { it.copy(crashed = false) }
        val mainThread = getForgery<ThreadDump>().copy(name = "main", crashed = true)
        return shuffle(otherThreads + mainThread)
    }

    enum class ValueMissingType {
        MISSING,
        NULL,
        WRONG_TYPE
    }

    companion object {
        private const val MIN_SERVER_TIME_MS = 1_000_000_000_000L
        private const val MAX_SERVER_TIME_MS = 2_000_000_000_000L
        private val MAX_SERVER_OFFSET_MS = TimeUnit.HOURS.toMillis(24)
    }
}
