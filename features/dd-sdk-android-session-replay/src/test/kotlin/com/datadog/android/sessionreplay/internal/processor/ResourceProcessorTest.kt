/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.processor

import com.datadog.android.sessionreplay.forge.ForgeConfigurator
import com.datadog.android.sessionreplay.internal.resources.ResourceDataStoreManager
import com.datadog.android.sessionreplay.internal.storage.ResourcesWriter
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
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.never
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
internal class ResourceProcessorTest {

    private lateinit var testedProcessor: DefaultResourceProcessor

    @Mock
    lateinit var mockResourceDataStoreManager: ResourceDataStoreManager

    @Mock
    lateinit var mockResourcesWriter: ResourcesWriter

    @BeforeEach
    fun `set up`() {
        whenever(mockResourcesWriter.write(any(), any())) doAnswer {
            it.getArgument<(Boolean) -> Unit>(1)(true)
        }
        testedProcessor = DefaultResourceProcessor(
            resourceDataStoreManager = mockResourceDataStoreManager,
            resourcesWriter = mockResourcesWriter
        )
    }

    @Test
    fun `M keep deferred resource eligible W tryProcess`(@Mock mockReady: () -> Unit) {
        // Given
        whenever(mockResourcesWriter.tryWrite(any(), any(), any())).thenReturn(false)

        // When
        val accepted = testedProcessor.tryProcess(FAKE_RESOURCE_ID, byteArrayOf(1), FAKE_MIME_TYPE, mockReady)

        // Then
        assertThat(accepted).isFalse()
        verify(mockResourceDataStoreManager, never()).markResourceAsSentIfNew(any())
        verifyNoInteractions(mockReady)
    }

    @Test
    fun `M mark admitted resource only after persistence W tryProcess`(@Mock mockReady: () -> Unit) {
        // Given
        var complete: (Boolean) -> Unit = {}
        whenever(mockResourcesWriter.tryWrite(any(), any(), any())).thenAnswer {
            complete = it.getArgument(1)
            true
        }

        // When
        val accepted = testedProcessor.tryProcess(FAKE_RESOURCE_ID, byteArrayOf(1), FAKE_MIME_TYPE, mockReady)

        // Then
        assertThat(accepted).isTrue()
        verify(mockResourceDataStoreManager, never()).markResourceAsSentIfNew(any())
        complete(true)
        verify(mockResourceDataStoreManager).markResourceAsSentIfNew(FAKE_RESOURCE_ID)
    }

    @Test
    fun `M consume no-op resources without waiting W tryProcess`(@Mock mockReady: () -> Unit) {
        // Given
        val testedNoOp: ResourceProcessor = NoOpResourceProcessor()

        // When
        val accepted = testedNoOp.tryProcess(FAKE_RESOURCE_ID, byteArrayOf(1), null, mockReady)

        // Then
        assertThat(accepted).isTrue()
        verifyNoInteractions(mockReady)
    }

    @Test
    fun `M drop resource W process { resource was previously sent }`() {
        // Given
        whenever(mockResourceDataStoreManager.isPreviouslySentResource(FAKE_RESOURCE_ID)).thenReturn(true)

        // When
        testedProcessor.process(FAKE_RESOURCE_ID, byteArrayOf(1, 2, 3), FAKE_MIME_TYPE)

        // Then
        verify(mockResourceDataStoreManager).isPreviouslySentResource(FAKE_RESOURCE_ID)
        verifyNoInteractions(mockResourcesWriter)
    }

    @Test
    fun `M mark and write resource W process`() {
        // Given
        val resourceData = byteArrayOf(1, 2, 3)
        whenever(mockResourceDataStoreManager.markResourceAsSentIfNew(FAKE_RESOURCE_ID))
            .thenReturn(true)

        // When
        testedProcessor.process(FAKE_RESOURCE_ID, resourceData, FAKE_MIME_TYPE)

        // Then
        verify(mockResourceDataStoreManager).markResourceAsSentIfNew(FAKE_RESOURCE_ID)
        argumentCaptor<EnrichedResource> {
            verify(mockResourcesWriter).write(capture(), any())
            assertThat(firstValue.resource).isEqualTo(resourceData)
            assertThat(firstValue.filename).isEqualTo(FAKE_RESOURCE_ID)
            assertThat(firstValue.mimeType).isEqualTo(FAKE_MIME_TYPE)
        }
    }

    @Test
    fun `M preserve null mime type W process`() {
        // Given
        val resourceData = byteArrayOf(1, 2, 3)
        whenever(mockResourceDataStoreManager.markResourceAsSentIfNew(FAKE_RESOURCE_ID))
            .thenReturn(true)

        // When
        testedProcessor.process(FAKE_RESOURCE_ID, resourceData, null)

        // Then
        argumentCaptor<EnrichedResource> {
            verify(mockResourcesWriter).write(capture(), any())
            assertThat(firstValue.mimeType).isNull()
        }
    }

    @Test
    fun `M mark only persisted resources W process() { callback delayed then succeeds }`() {
        // Given
        var complete: (Boolean) -> Unit = {}
        whenever(mockResourcesWriter.write(any(), any())) doAnswer { complete = it.getArgument(1) }

        // When
        testedProcessor.process(FAKE_RESOURCE_ID, byteArrayOf(1), null)

        // Then
        verify(mockResourceDataStoreManager, never()).markResourceAsSentIfNew(any())

        // When
        complete(true)

        // Then
        verify(mockResourceDataStoreManager).markResourceAsSentIfNew(FAKE_RESOURCE_ID)
    }

    @Test
    fun `M keep failed resources eligible W process() { write fails }`() {
        // Given
        whenever(mockResourcesWriter.write(any(), any())) doAnswer {
            it.getArgument<(Boolean) -> Unit>(1)(false)
        }

        // When
        testedProcessor.process(FAKE_RESOURCE_ID, byteArrayOf(1), null)

        // Then
        verify(mockResourceDataStoreManager, never()).markResourceAsSentIfNew(any())
    }

    @Test
    fun `M fail image completion W processImage() { processor is a no-op }`() {
        // Given
        val testedNoOp: ResourceProcessor = NoOpResourceProcessor()
        var result: Boolean? = null

        // When
        testedNoOp.processImage(FAKE_RESOURCE_ID, byteArrayOf(1), null) { result = it }

        // Then
        assertThat(result).isFalse()
    }

    private companion object {
        const val FAKE_RESOURCE_ID = "resource-id"
        const val FAKE_MIME_TYPE = "image/png"
    }
}
