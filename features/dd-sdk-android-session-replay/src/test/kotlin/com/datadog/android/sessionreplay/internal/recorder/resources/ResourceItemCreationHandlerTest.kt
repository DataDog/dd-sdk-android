/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.recorder.resources

import com.datadog.android.sessionreplay.forge.ForgeConfigurator
import com.datadog.android.sessionreplay.internal.async.DataQueueHandler
import fr.xgouchet.elmyr.annotation.StringForgery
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
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.never
import org.mockito.kotlin.reset
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.quality.Strictness

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(ForgeConfigurator::class)
internal class ResourceItemCreationHandlerTest {
    private lateinit var testedHandler: ResourceItemCreationHandler

    @Mock
    lateinit var mockDataQueueHandler: DataQueueHandler

    @StringForgery
    lateinit var fakeResourceId: String

    @BeforeEach
    fun `set up`() {
        testedHandler = ResourceItemCreationHandler(
            recordedDataQueueHandler = mockDataQueueHandler
        )
    }

    @Test
    fun `M remember only successful registration W queueItem { delayed result }`() {
        // Given
        var complete: (Boolean) -> Unit = {}
        testedHandler = ResourceItemCreationHandler(mockDataQueueHandler, registerResource = { _, _, result ->
            complete = result
        })

        // When
        testedHandler.queueItem(fakeResourceId, byteArrayOf())

        // Then
        assertThat(testedHandler.resourceIdsSeen).isEmpty()

        // When
        complete(false)

        // Then
        assertThat(testedHandler.resourceIdsSeen).isEmpty()

        // When
        testedHandler.queueItem(fakeResourceId, byteArrayOf())
        complete(true)

        // Then
        assertThat(testedHandler.resourceIdsSeen).containsExactly(fakeResourceId)
    }

    @Test
    fun `M queue item W queueItem() { not previously seen }`() {
        // Given
        val fakeByteArray = fakeResourceId.toByteArray()

        // When
        testedHandler.queueItem(fakeResourceId, fakeByteArray)

        // Then
        verify(mockDataQueueHandler).addResourceItem(
            identifier = fakeResourceId,
            resourceData = fakeByteArray
        )
    }

    @Test
    fun `M not queue item W queueItem() { previously seen }`() {
        // Given
        val fakeByteArray = fakeResourceId.toByteArray()

        // When
        testedHandler.queueItem(fakeResourceId, fakeByteArray)
        testedHandler.queueItem(fakeResourceId, fakeByteArray)

        // Then
        verify(mockDataQueueHandler).addResourceItem(
            identifier = fakeResourceId,
            resourceData = fakeByteArray
        )
    }

    @Test
    fun `M add unique resourceId only once W queueItem()`() {
        // Given
        val fakeByteArray = fakeResourceId.toByteArray()

        // When
        testedHandler.queueItem(fakeResourceId, fakeByteArray)
        testedHandler.queueItem(fakeResourceId, fakeByteArray)

        // Then
        assertThat(testedHandler.resourceIdsSeen).hasSize(1)
    }

    @Test
    fun `M not drain the queue W queueItem() { eagerDrain disabled by default }`() {
        // Given
        val fakeByteArray = fakeResourceId.toByteArray()

        // When
        testedHandler.queueItem(fakeResourceId, fakeByteArray)

        // Then
        verify(mockDataQueueHandler, never()).tryToConsumeItems()
    }

    @Test
    fun `M eagerly drain the queue W queueItem() { new resource, eagerDrain enabled }`() {
        // Given
        val fakeByteArray = fakeResourceId.toByteArray()
        testedHandler = ResourceItemCreationHandler(
            recordedDataQueueHandler = mockDataQueueHandler,
            eagerDrain = true
        )

        // When
        testedHandler.queueItem(fakeResourceId, fakeByteArray)

        // Then
        verify(mockDataQueueHandler).addResourceItem(
            identifier = fakeResourceId,
            resourceData = fakeByteArray
        )
        verify(mockDataQueueHandler).tryToConsumeItems()
    }

    @Test
    fun `M not drain the queue W queueItem() { previously seen, eagerDrain enabled }`() {
        // Given
        val fakeByteArray = fakeResourceId.toByteArray()
        testedHandler = ResourceItemCreationHandler(
            recordedDataQueueHandler = mockDataQueueHandler,
            eagerDrain = true
        )
        testedHandler.queueItem(fakeResourceId, fakeByteArray)
        reset(mockDataQueueHandler)

        // When
        testedHandler.queueItem(fakeResourceId, fakeByteArray)

        // Then
        verifyNoInteractions(mockDataQueueHandler)
    }

    @Test
    fun `M bound recent history W queueItem() { distinct resources without consumer progress }`() {
        // Given
        val fakeBytes = byteArrayOf(1)
        val fakeCount = ResourceItemCreationHandler.MAX_RECENT_RESOURCES * 10

        // When
        repeat(fakeCount) { testedHandler.queueItem("$fakeResourceId-$it", fakeBytes) }

        // Then
        assertThat(testedHandler.resourceIdsSeen).hasSize(ResourceItemCreationHandler.MAX_RECENT_RESOURCES)
        verify(mockDataQueueHandler, times(fakeCount)).addResourceItem(any(), any(), anyOrNull())
    }

    @Test
    fun `M allow evicted resources W queueItem() { repeated fixed order larger than history }`() {
        // Given
        val fakeBytes = byteArrayOf(1)
        val fakeCount = ResourceItemCreationHandler.MAX_RECENT_RESOURCES + 1

        // When
        repeat(3) { _ ->
            repeat(fakeCount) { testedHandler.queueItem("$fakeResourceId-$it", fakeBytes) }
        }

        // Then
        assertThat(testedHandler.resourceIdsSeen).hasSize(ResourceItemCreationHandler.MAX_RECENT_RESOURCES)
        verify(mockDataQueueHandler, times(3 * fakeCount)).addResourceItem(any(), any(), anyOrNull())
    }

    @Test
    fun `M use worker registration W queueItem()`() {
        // Given
        val fakeBytes = byteArrayOf(1)
        val fakeRegistrations = mutableListOf<Pair<String, ByteArray>>()
        testedHandler = ResourceItemCreationHandler(
            mockDataQueueHandler,
            registerResource = { identifier, bytes, result ->
                fakeRegistrations += identifier to bytes
                result(true)
            }
        )

        // When
        testedHandler.queueItem(fakeResourceId, fakeBytes)

        // Then
        assertThat(fakeRegistrations).containsExactly(fakeResourceId to fakeBytes)
        verifyNoInteractions(mockDataQueueHandler)
    }

    @Test
    fun `M register again W queueItem() { seen resource expired }`() {
        // Given
        val fakeBytes = fakeResourceId.toByteArray()
        var fakeIsCurrent = true
        testedHandler = ResourceItemCreationHandler(
            mockDataQueueHandler,
            resourceIdIsCurrent = { fakeIsCurrent }
        )
        testedHandler.queueItem(fakeResourceId, fakeBytes)
        testedHandler.queueItem(fakeResourceId, fakeBytes)
        fakeIsCurrent = false

        // When
        testedHandler.queueItem(fakeResourceId, fakeBytes)

        // Then
        verify(mockDataQueueHandler, times(2)).addResourceItem(fakeResourceId, fakeBytes)
        assertThat(testedHandler.resourceIdsSeen).containsExactly(fakeResourceId)
    }
}
