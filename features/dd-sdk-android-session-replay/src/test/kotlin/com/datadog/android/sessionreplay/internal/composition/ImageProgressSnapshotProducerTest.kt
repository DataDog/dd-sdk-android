/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import com.datadog.android.sessionreplay.internal.recorder.resources.DefaultImageWireframeHelper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@ExtendWith(MockitoExtension::class)
internal class ImageProgressSnapshotProducerTest {
    @Mock lateinit var mockDelegate: CapturedSnapshotProducer

    @Mock lateinit var mockImages: DefaultImageWireframeHelper

    @Mock lateinit var mockTime: CaptureTimeProvider

    @Mock lateinit var mockRetry: RecaptureTrigger

    @Mock lateinit var mockSnapshot: CapturedSnapshotInput

    @Test
    fun `M bracket the complete native capture W capture { shared automatic retry scope }`() {
        // Given
        val tested = ImageProgressSnapshotProducer(mockDelegate, mockImages, mockTime, mockRetry)
        val context = CaptureGenerationContext(1, 0, 100, mockTime).apply { imageRetryScope = Any() }
        whenever(mockDelegate.capture(context)).thenReturn(mockSnapshot)
        whenever(mockTime.elapsedRealtimeNanos()).thenReturn(42)
        val clock = argumentCaptor<() -> Long>()
        val retry = argumentCaptor<() -> Unit>()

        // When
        val result = tested.capture(context)

        // Then
        assertThat(result).isSameAs(mockSnapshot)
        inOrder(mockImages, mockDelegate) {
            verify(
                mockImages
            ).beginImageSnapshot(eq(checkNotNull(context.imageRetryScope)), eq(100), clock.capture(), retry.capture())
            verify(mockDelegate).capture(context)
            verify(mockImages).finishImageSnapshot()
        }
        assertThat(clock.firstValue()).isEqualTo(42)
        retry.firstValue()
        verify(mockRetry).requestRecapture()
    }

    @Test
    fun `M finish an interrupted pass W capture { delegate throws }`() {
        // Given
        val tested = ImageProgressSnapshotProducer(mockDelegate, mockImages, mockTime, mockRetry)
        val context = CaptureGenerationContext(1, 0, 100, mockTime)
        val failure = IllegalStateException("capture interrupted")
        whenever(mockDelegate.capture(context)).thenThrow(failure)

        // When
        val thrown = assertThrows<IllegalStateException> { tested.capture(context) }

        // Then
        assertThat(thrown).isSameAs(failure)
        inOrder(mockImages, mockDelegate) {
            verify(mockImages).beginImageSnapshot(eq(context), eq(100), any(), any())
            verify(mockDelegate).capture(context)
            verify(mockImages).finishImageSnapshot()
        }
    }
}
