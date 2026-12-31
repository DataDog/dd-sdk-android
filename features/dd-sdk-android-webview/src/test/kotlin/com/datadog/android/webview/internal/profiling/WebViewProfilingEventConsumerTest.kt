/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.webview.internal.profiling

import com.datadog.android.api.InternalLogger
import com.datadog.android.api.context.DatadogContext
import com.datadog.android.api.feature.EventWriteScope
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureScope
import com.datadog.android.api.storage.DataWriter
import com.datadog.android.api.storage.EventBatchWriter
import com.datadog.android.api.storage.EventType
import com.datadog.android.core.InternalSdkCore
import com.datadog.android.internal.rum.RumContext
import com.datadog.android.internal.rum.RumSessionState
import com.datadog.android.privacy.TrackingConsent
import com.datadog.android.utils.forge.Configurator
import com.datadog.android.utils.verifyLog
import com.datadog.android.utils.withRumContext
import com.google.gson.JsonObject
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(Configurator::class)
internal class WebViewProfilingEventConsumerTest {

    private lateinit var testedConsumer: WebViewProfilingEventConsumer

    @Forgery
    lateinit var fakeMappedEvent: WebViewProfileEvent

    @Forgery
    lateinit var fakeValidBrowserEvent: JsonObject

    @Forgery
    lateinit var fakeDatadogContext: DatadogContext

    @Forgery
    lateinit var fakeRumContext: RumContext

    @Mock
    lateinit var mockWebViewProfilingMapper: WebViewProfilingEventMapper

    @Mock
    lateinit var mockSdkCore: InternalSdkCore

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @Mock
    lateinit var mockRumFeatureScope: FeatureScope

    @Mock
    lateinit var mockWebProfilingFeatureScope: FeatureScope

    @Mock
    lateinit var mockDataWriter: DataWriter<WebViewProfileEvent>

    @Mock
    lateinit var mockEventBatchWriter: EventBatchWriter

    @Mock
    lateinit var mockEventWriteScope: EventWriteScope

    @BeforeEach
    fun `set up`(forge: Forge) {
        fakeRumContext = fakeRumContext.copy(sessionState = RumSessionState.TRACKED)
        fakeDatadogContext = fakeDatadogContext
            .copy(
                trackingConsent = forge.anElementFrom(
                    TrackingConsent.GRANTED,
                    TrackingConsent.PENDING
                )
            )
            .withRumContext(fakeRumContext)
        whenever(
            mockSdkCore.getFeature(Feature.RUM_FEATURE_NAME)
        ) doReturn mockRumFeatureScope
        whenever(
            mockSdkCore.getFeature(Feature.WEB_PROFILING_FEATURE_NAME)
        ) doReturn mockWebProfilingFeatureScope
        whenever(mockEventWriteScope.invoke(any())) doAnswer {
            val callback = it.getArgument<(EventBatchWriter) -> Unit>(0)
            callback.invoke(mockEventBatchWriter)
        }
        whenever(
            mockWebProfilingFeatureScope.withWriteContext(
                eq(setOf(Feature.RUM_FEATURE_NAME)),
                any()
            )
        ) doAnswer {
            val callback = it.getArgument<(DatadogContext, EventWriteScope) -> Unit>(it.arguments.lastIndex)
            callback.invoke(fakeDatadogContext, mockEventWriteScope)
        }
        whenever(mockSdkCore.internalLogger) doReturn mockInternalLogger

        testedConsumer = WebViewProfilingEventConsumer(
            mockSdkCore,
            mockDataWriter,
            mockWebViewProfilingMapper
        )
    }

    @Test
    fun `M notify rum feature before reading context W consume()`() {
        // Given
        whenever(
            mockWebViewProfilingMapper.mapEvent(fakeValidBrowserEvent, fakeRumContext)
        ) doReturn fakeMappedEvent

        // When
        testedConsumer.consume(fakeValidBrowserEvent)

        // Then
        inOrder(mockRumFeatureScope, mockWebProfilingFeatureScope) {
            verify(mockRumFeatureScope).sendEvent(
                mapOf("type" to "web_view_ingested_notification")
            )
            verify(mockWebProfilingFeatureScope).withWriteContext(
                eq(setOf(Feature.RUM_FEATURE_NAME)),
                any()
            )
        }
    }

    @Test
    fun `M write mapped event W consume() { tracked rum session }`() {
        // Given
        whenever(
            mockWebViewProfilingMapper.mapEvent(fakeValidBrowserEvent, fakeRumContext)
        ) doReturn fakeMappedEvent

        // When
        testedConsumer.consume(fakeValidBrowserEvent)

        // Then
        verify(mockDataWriter).write(mockEventBatchWriter, fakeMappedEvent, EventType.DEFAULT)
    }

    @Test
    fun `M write mapped event W consume() { tracking consent is PENDING }`() {
        // Given
        fakeDatadogContext = fakeDatadogContext.copy(
            trackingConsent = TrackingConsent.PENDING
        )
        whenever(
            mockWebViewProfilingMapper.mapEvent(fakeValidBrowserEvent, fakeRumContext)
        ) doReturn fakeMappedEvent

        // When
        testedConsumer.consume(fakeValidBrowserEvent)

        // Then
        verify(mockDataWriter).write(mockEventBatchWriter, fakeMappedEvent, EventType.DEFAULT)
    }

    @Test
    fun `M do nothing W consume() { tracking consent is NOT_GRANTED }`() {
        // Given
        fakeDatadogContext = fakeDatadogContext.copy(
            trackingConsent = TrackingConsent.NOT_GRANTED
        )

        // When
        testedConsumer.consume(fakeValidBrowserEvent)

        // Then
        verifyNoInteractions(mockEventWriteScope, mockDataWriter, mockWebViewProfilingMapper)
    }

    @Test
    fun `M do nothing W consume() { web profiling feature not registered }`() {
        // Given
        whenever(
            mockSdkCore.getFeature(Feature.WEB_PROFILING_FEATURE_NAME)
        ) doReturn null

        // When
        testedConsumer.consume(fakeValidBrowserEvent)

        // Then
        verifyNoInteractions(mockRumFeatureScope, mockDataWriter, mockWebViewProfilingMapper)
    }

    @Test
    fun `M do nothing W consume() { rum context is missing or invalid }`(forge: Forge) {
        // Given
        val invalidRumContext = forge.anElementFrom(
            null,
            fakeRumContext.copy(applicationId = RumContext.NULL_UUID),
            fakeRumContext.copy(sessionId = RumContext.NULL_UUID)
        )
        fakeDatadogContext = fakeDatadogContext.withRumContext(invalidRumContext)

        // When
        testedConsumer.consume(fakeValidBrowserEvent)

        // Then
        verifyNoInteractions(mockEventWriteScope, mockDataWriter, mockWebViewProfilingMapper)
    }

    @Test
    fun `M write mapped event W consume() { invalid rum context followed by valid tracked context }`(
        forge: Forge
    ) {
        // Given
        val invalidRumContext = forge.anElementFrom(
            null,
            fakeRumContext.copy(applicationId = RumContext.NULL_UUID),
            fakeRumContext.copy(sessionId = RumContext.NULL_UUID)
        )
        val validContext = fakeDatadogContext
        fakeDatadogContext = fakeDatadogContext.withRumContext(invalidRumContext)
        whenever(
            mockWebViewProfilingMapper.mapEvent(fakeValidBrowserEvent, fakeRumContext)
        ) doReturn fakeMappedEvent

        // When
        testedConsumer.consume(fakeValidBrowserEvent)
        fakeDatadogContext = validContext
        testedConsumer.consume(fakeValidBrowserEvent)

        // Then
        verify(mockDataWriter).write(mockEventBatchWriter, fakeMappedEvent, EventType.DEFAULT)
    }

    @Test
    fun `M do nothing W consume() { rum session is not tracked }`(forge: Forge) {
        // Given
        val nonTrackedState = forge.anElementFrom(
            RumSessionState.NOT_TRACKED,
            RumSessionState.EXPIRED
        )
        fakeDatadogContext = fakeDatadogContext.withRumContext(
            fakeRumContext.copy(sessionState = nonTrackedState)
        )

        // When
        testedConsumer.consume(fakeValidBrowserEvent)

        // Then
        verifyNoInteractions(mockEventWriteScope, mockDataWriter, mockWebViewProfilingMapper)
    }

    @Test
    fun `M do nothing W consume() { mapper returns null }`() {
        // Given
        whenever(
            mockWebViewProfilingMapper.mapEvent(fakeValidBrowserEvent, fakeRumContext)
        ) doReturn null

        // When
        testedConsumer.consume(fakeValidBrowserEvent)

        // Then
        verifyNoInteractions(mockDataWriter)
    }

    @Test
    fun `M log error without throwing W consume() { mapper throws }`(forge: Forge) {
        // Given
        val fakeException = forge.anElementFrom(
            ClassCastException(),
            IllegalStateException(),
            UnsupportedOperationException()
        )
        whenever(
            mockWebViewProfilingMapper.mapEvent(fakeValidBrowserEvent, fakeRumContext)
        ) doThrow fakeException

        // When
        assertDoesNotThrow {
            testedConsumer.consume(fakeValidBrowserEvent)
        }

        // Then
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            listOf(InternalLogger.Target.MAINTAINER, InternalLogger.Target.TELEMETRY),
            WebViewProfilingEventConsumer.JSON_PARSING_ERROR_MESSAGE,
            throwable = fakeException,
            onlyOnce = true
        )
        verifyNoInteractions(mockDataWriter)
    }
}
