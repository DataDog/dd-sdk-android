/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
package com.datadog.android.cronet.internal

import fr.xgouchet.elmyr.annotation.IntForgery
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.chromium.net.UrlRequest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.inOrder
import org.mockito.quality.Strictness
import java.nio.ByteBuffer

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
internal class CronetBodyCapturingRequestWrapperTest {

    @Mock
    lateinit var mockDelegate: UrlRequest

    @Mock
    lateinit var mockResponseBody: CronetResponseBodyCapture

    @Test
    fun `M record the read before requesting it W read()`(@IntForgery(min = 0, max = 1024) fakeBufferSize: Int) {
        // Given
        val fakeBuffer = ByteBuffer.allocate(fakeBufferSize)
        val testedWrapper = CronetBodyCapturingRequestWrapper(mockDelegate, mockResponseBody)

        // When
        testedWrapper.read(fakeBuffer)

        // Then
        inOrder(mockResponseBody, mockDelegate) {
            verify(mockResponseBody).onRead(fakeBuffer)
            verify(mockDelegate).read(fakeBuffer)
        }
    }
}
