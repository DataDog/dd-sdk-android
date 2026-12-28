/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.storage

import com.datadog.android.api.InternalLogger
import com.datadog.android.api.context.DatadogContext
import com.datadog.android.api.feature.EventWriteScope
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureScope
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.api.feature.RejectionAwareCallback
import com.datadog.android.api.storage.EventBatchWriter
import com.datadog.android.api.storage.EventType
import com.datadog.android.api.storage.RawBatchEvent
import com.datadog.android.internal.rum.RumContext
import com.datadog.android.sessionreplay.forge.ForgeConfigurator
import com.datadog.android.sessionreplay.internal.processor.EnrichedResource
import com.datadog.android.sessionreplay.internal.processor.asBinaryMetadata
import com.datadog.android.sessionreplay.internal.recorder.resources.ImageWorkExecutor
import com.datadog.android.utils.withRumContext
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(ForgeConfigurator::class)
internal class SessionReplayResourcesWriterTest {
    private lateinit var testedWriter: SessionReplayResourcesWriter

    @Mock
    lateinit var mockFeatureSdkCore: FeatureSdkCore

    @Mock
    lateinit var mockResourcesFeature: FeatureScope

    @Mock
    lateinit var mockEventBatchWriter: EventBatchWriter

    @Mock
    lateinit var mockEventWriteScope: EventWriteScope

    @Mock lateinit var mockImageWorkExecutor: ImageWorkExecutor

    @Mock lateinit var mockOwner: ImageWorkExecutor.Owner

    @Mock lateinit var mockReservation: ImageWorkExecutor.Reservation

    @Mock lateinit var mockEncodedReservation: ImageWorkExecutor.EncodedReservation

    @Mock lateinit var mockLogger: InternalLogger

    @Mock lateinit var mockResult: (Boolean) -> Unit

    @Mock lateinit var mockOtherResult: (Boolean) -> Unit

    @Forgery
    lateinit var fakeEnrichedResource: EnrichedResource

    @Forgery
    lateinit var fakeDatadogContext: DatadogContext

    @BeforeEach
    fun setup() {
        whenever(mockFeatureSdkCore.internalLogger).thenReturn(mockLogger)
        whenever(mockEncodedReservation.tryStart(any())).thenReturn(true)
        whenever(mockImageWorkExecutor.owner()).thenReturn(mockOwner)
        whenever(mockOwner.reserve()).thenReturn(mockReservation)
        whenever(mockOwner.reserveEncodedResource(any())).thenReturn(mockEncodedReservation)
        whenever(mockImageWorkExecutor.maxResourceBytes).thenReturn(10L * 1024 * 1024)
        whenever(mockImageWorkExecutor.reserveEncodedResource(any(), any())).thenReturn(mockEncodedReservation)
        whenever(mockEventBatchWriter.write(anyOrNull(), anyOrNull(), any()))
            .thenReturn(true)

        whenever(mockFeatureSdkCore.getFeature(Feature.SESSION_REPLAY_RESOURCES_FEATURE_NAME))
            .thenReturn(mockResourcesFeature)

        testedWriter = SessionReplayResourcesWriter(
            sdkCore = mockFeatureSdkCore,
            imageWorkExecutor = mockImageWorkExecutor
        )
    }

    @AfterEach
    fun tearDown() { testedWriter.stop() }

    @Test
    fun `M persist admitted images W writeImage { image executor draining }`() {
        // Given
        whenever(mockImageWorkExecutor.isShutdown).thenReturn(true)

        // When
        testedWriter.writeImage(fakeEnrichedResource, mockResult)
        val context = argumentCaptor<(DatadogContext, EventWriteScope) -> Unit>()
        verify(mockResourcesFeature).withWriteContext(any(), context.capture())
        context.firstValue(fakeDatadogContext, mockEventWriteScope)
        val write = argumentCaptor<(EventBatchWriter) -> Unit>()
        verify(mockEventWriteScope).invoke(write.capture())
        write.firstValue(mockEventBatchWriter)

        // Then
        verify(mockResult).invoke(true)
        verify(mockEncodedReservation).release()
        verify(mockOwner, never()).reserve()
    }

    @Test
    fun `M finish an active write W invoke { stop during storage write }`() {
        // Given
        testedWriter.write(fakeEnrichedResource, mockResult)
        val context = argumentCaptor<(DatadogContext, EventWriteScope) -> Unit>()
        verify(mockResourcesFeature).withWriteContext(any(), context.capture())
        context.firstValue(fakeDatadogContext, mockEventWriteScope)
        val write = argumentCaptor<(EventBatchWriter) -> Unit>()
        verify(mockEventWriteScope).invoke(write.capture())
        whenever(mockEventBatchWriter.write(any(), anyOrNull(), any())) doAnswer {
            testedWriter.stop()
            verifyNoInteractions(mockResult)
            true
        }

        // When
        write.firstValue(mockEventBatchWriter)

        // Then
        verify(mockResult).invoke(true)
        verify(mockEncodedReservation).release()
    }

    @Test
    fun `M refuse without queueing W write { encoded byte capacity unavailable }`() {
        // Given
        whenever(mockOwner.reserveEncodedResource(any())).thenReturn(null)

        // When
        testedWriter.write(fakeEnrichedResource, mockResult)

        // Then
        verify(mockResult).invoke(false)
        verifyNoInteractions(mockResourcesFeature)
    }

    @Test
    fun `M resume buffered payload once W write + capacity callback`() {
        // Given
        whenever(mockOwner.reserveEncodedResource(any())).thenReturn(null)
        whenever(mockOwner.reserveBufferedResource(any())).thenReturn(mockEncodedReservation)
        whenever(mockEncodedReservation.tryStart(mockOwner)).thenReturn(false, false, false, true)

        // When
        testedWriter.write(fakeEnrichedResource, mockResult)
        testedWriter.write(fakeEnrichedResource, mockOtherResult)

        // Then
        verifyNoInteractions(mockResourcesFeature, mockResult)
        verify(mockOtherResult).invoke(false)
        verify(mockOwner, never()).reserve()
        val capacity = argumentCaptor<() -> Unit>()
        verify(mockOwner, times(2)).awaitResourceCompletion(any(), capacity.capture())

        // When
        capacity.lastValue()
        capacity.lastValue()
        val context = argumentCaptor<(DatadogContext, EventWriteScope) -> Unit>()
        verify(mockResourcesFeature).withWriteContext(any(), context.capture())
        (context.firstValue as RejectionAwareCallback).onRejected()
        (context.firstValue as RejectionAwareCallback).onRejected()

        // Then
        verify(mockResult).invoke(false)
        verify(mockEncodedReservation).release()
    }

    @Test
    fun `M promote buffered leader W writeImage { image already owns a job }`() {
        // Given
        whenever(mockOwner.reserveEncodedResource(any())).thenReturn(null)
        whenever(mockOwner.reserveBufferedResource(any())).thenReturn(mockEncodedReservation)
        whenever(mockEncodedReservation.tryStart(mockOwner)).thenReturn(false)
        testedWriter.write(fakeEnrichedResource, mockResult)

        // When
        testedWriter.writeImage(fakeEnrichedResource, mockOtherResult)
        val context = argumentCaptor<(DatadogContext, EventWriteScope) -> Unit>()
        verify(mockResourcesFeature).withWriteContext(any(), context.capture())
        (context.firstValue as RejectionAwareCallback).onRejected()

        // Then
        verify(mockEncodedReservation).startFromImage()
        verify(mockOwner, never()).reserve()
        verify(mockResult).invoke(false)
        verify(mockOtherResult).invoke(false)
        verify(mockEncodedReservation).release()
    }

    @Test
    fun `M fail buffered payload once W stop + capacity callback`() {
        // Given
        whenever(mockOwner.reserveEncodedResource(any())).thenReturn(null)
        whenever(mockOwner.reserveBufferedResource(any())).thenReturn(mockEncodedReservation)
        whenever(mockEncodedReservation.tryStart(mockOwner)).thenReturn(false)
        testedWriter.write(fakeEnrichedResource, mockResult)
        val capacity = argumentCaptor<() -> Unit>()
        verify(mockOwner).awaitResourceCompletion(any(), capacity.capture())

        // When
        testedWriter.stop()
        capacity.firstValue()
        testedWriter.stop()

        // Then
        verify(mockResult).invoke(false)
        verify(mockEncodedReservation).release()
        verifyNoInteractions(mockResourcesFeature)
    }

    @Test
    fun `M wait for persistence W write() { context and persistence delayed }`() {
        // When
        testedWriter.write(fakeEnrichedResource, mockResult)
        val context = argumentCaptor<(DatadogContext, EventWriteScope) -> Unit>()
        verify(mockResourcesFeature).withWriteContext(any(), context.capture())

        // Then
        verifyNoInteractions(mockResult)

        // When
        context.firstValue(fakeDatadogContext, mockEventWriteScope)
        val write = argumentCaptor<(EventBatchWriter) -> Unit>()
        verify(mockEventWriteScope).invoke(write.capture())

        // Then
        verifyNoInteractions(mockResult)

        // When
        write.firstValue(mockEventBatchWriter)
        (write.firstValue as RejectionAwareCallback).onRejected()
        (context.firstValue as RejectionAwareCallback).onRejected()

        // Then
        verify(mockResult).invoke(true)
    }

    @Test
    fun `M release rejected context once W onRejected() + invoke() { context callback }`() {
        // Given
        testedWriter.write(fakeEnrichedResource, mockResult)
        val context = argumentCaptor<(DatadogContext, EventWriteScope) -> Unit>()
        verify(mockResourcesFeature).withWriteContext(any(), context.capture())

        // When
        (context.firstValue as RejectionAwareCallback).onRejected()
        (context.firstValue as RejectionAwareCallback).onRejected()
        context.firstValue(fakeDatadogContext, mockEventWriteScope)

        // Then
        verify(mockResult).invoke(false)
        verifyNoInteractions(mockEventWriteScope, mockEventBatchWriter)
    }

    @Test
    fun `M release rejected persistence once W onRejected() + invoke() { persistence callback }`() {
        // Given
        testedWriter.write(fakeEnrichedResource, mockResult)
        val context = argumentCaptor<(DatadogContext, EventWriteScope) -> Unit>()
        verify(mockResourcesFeature).withWriteContext(any(), context.capture())
        context.firstValue(fakeDatadogContext, mockEventWriteScope)
        val write = argumentCaptor<(EventBatchWriter) -> Unit>()
        verify(mockEventWriteScope).invoke(write.capture())

        // When
        (write.firstValue as RejectionAwareCallback).onRejected()
        write.firstValue(mockEventBatchWriter)

        // Then
        verify(mockResult).invoke(false)
        verifyNoInteractions(mockEventBatchWriter)
    }

    @Test
    fun `M join pending IDs W write() { resource still pending }`() {
        // When
        testedWriter.write(fakeEnrichedResource, mockResult)
        testedWriter.write(fakeEnrichedResource, mockOtherResult)
        val context = argumentCaptor<(DatadogContext, EventWriteScope) -> Unit>()
        verify(mockResourcesFeature).withWriteContext(any(), context.capture())
        context.firstValue(fakeDatadogContext, mockEventWriteScope)
        val write = argumentCaptor<(EventBatchWriter) -> Unit>()
        verify(mockEventWriteScope).invoke(write.capture())
        write.firstValue(mockEventBatchWriter)

        // Then
        verify(mockEventBatchWriter).write(any(), anyOrNull(), any())
        verify(mockResult).invoke(true)
        verify(mockOtherResult).invoke(true)
        verify(mockReservation).release()
    }

    @Test
    fun `M keep successful ID joinable during delivery W writeImage() { callback registers the same ID }`() {
        // When
        testedWriter.writeImage(fakeEnrichedResource) {
            testedWriter.writeImage(fakeEnrichedResource, mockResult)
        }
        val context = argumentCaptor<(DatadogContext, EventWriteScope) -> Unit>()
        verify(mockResourcesFeature).withWriteContext(any(), context.capture())
        context.firstValue(fakeDatadogContext, mockEventWriteScope)
        val write = argumentCaptor<(EventBatchWriter) -> Unit>()
        verify(mockEventWriteScope).invoke(write.capture())
        write.firstValue(mockEventBatchWriter)

        // Then
        verify(mockResourcesFeature).withWriteContext(any(), any())
        verify(mockResult).invoke(true)
        verify(mockOwner, never()).reserve()
    }

    @Test
    fun `M release queued payload W stop() { context is pending }`() {
        // Given
        testedWriter.write(fakeEnrichedResource, mockResult)
        val context = argumentCaptor<(DatadogContext, EventWriteScope) -> Unit>()
        verify(mockResourcesFeature).withWriteContext(any(), context.capture())

        // When
        testedWriter.stop()
        context.firstValue(fakeDatadogContext, mockEventWriteScope)

        // Then
        verify(mockResult).invoke(false)
        verifyNoInteractions(mockEventWriteScope)
    }

    @Test
    fun `M reject queued write W write() { stop during submission }`() {
        // Given
        whenever(mockResourcesFeature.withWriteContext(any(), any())) doAnswer {
            testedWriter.stop()
            it.getArgument<(DatadogContext, EventWriteScope) -> Unit>(1)(fakeDatadogContext, mockEventWriteScope)
        }

        // When
        testedWriter.write(fakeEnrichedResource, mockResult)

        // Then
        verify(mockResult).invoke(false)
        verifyNoInteractions(mockEventWriteScope)
    }

    @Test
    fun `M write the resource W write()`(@Forgery fakeRumContext: RumContext) {
        // Given
        whenever(mockEventWriteScope.invoke(any())) doAnswer {
            val callback = it.getArgument<(EventBatchWriter) -> Unit>(0)
            callback.invoke(mockEventBatchWriter)
        }
        whenever(mockResourcesFeature.withWriteContext(eq(setOf(Feature.RUM_FEATURE_NAME)), any())) doAnswer {
            val callback = it.getArgument<(DatadogContext, EventWriteScope) -> Unit>(it.arguments.lastIndex)
            callback.invoke(fakeDatadogContext, mockEventWriteScope)
        }
        fakeDatadogContext = fakeDatadogContext.withRumContext(fakeRumContext)

        // When
        testedWriter.write(fakeEnrichedResource)

        // Then
        val metadataBytearray = fakeEnrichedResource.asBinaryMetadata(fakeRumContext.applicationId)
        verify(mockEventBatchWriter).write(
            event = RawBatchEvent(data = fakeEnrichedResource.resource, metadata = metadataBytearray),
            batchMetadata = null,
            eventType = EventType.DEFAULT
        )
    }
}
