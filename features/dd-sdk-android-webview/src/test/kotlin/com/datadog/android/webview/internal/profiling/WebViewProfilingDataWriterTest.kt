/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.webview.internal.profiling

import com.datadog.android.api.storage.EventBatchWriter
import com.datadog.android.api.storage.EventType
import com.datadog.android.api.storage.RawBatchEvent
import com.datadog.android.utils.forge.Configurator
import fr.xgouchet.elmyr.annotation.BoolForgery
import fr.xgouchet.elmyr.annotation.Forgery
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
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.isNull
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(Configurator::class)
internal class WebViewProfilingDataWriterTest {

    private lateinit var testedWriter: WebViewProfilingDataWriter

    @Mock
    lateinit var mockTraceCompressor: WebViewTraceCompressor

    @Mock
    lateinit var mockEventBatchWriter: EventBatchWriter

    @Forgery
    lateinit var fakeEventType: EventType

    @BeforeEach
    fun `set up`() {
        testedWriter = WebViewProfilingDataWriter(mockTraceCompressor)
    }

    @Test
    fun `M write serialized profile and compressed trace W write()`(
        @Forgery fakeProfileEvent: WebViewProfileEvent,
        @StringForgery fakeCompressedString: String,
        @BoolForgery fakeWriteResult: Boolean
    ) {
        // Given
        val expectedProfileBytes = fakeProfileEvent.profile.toString().toByteArray(Charsets.UTF_8)
        val rawTraceBytes = fakeProfileEvent.trace.toString().toByteArray(Charsets.UTF_8)
        val fakeCompressedBytes = fakeCompressedString.toByteArray(Charsets.UTF_8)
        whenever(mockTraceCompressor.compress(rawTraceBytes)) doReturn fakeCompressedBytes
        whenever(mockEventBatchWriter.write(any(), isNull(), eq(fakeEventType))) doReturn fakeWriteResult

        // When
        val result = testedWriter.write(mockEventBatchWriter, fakeProfileEvent, fakeEventType)

        // Then
        assertThat(result).isEqualTo(fakeWriteResult)
        argumentCaptor<RawBatchEvent> {
            verify(mockEventBatchWriter).write(capture(), isNull(), eq(fakeEventType))
            assertThat(firstValue.data).isEqualTo(expectedProfileBytes)
            assertThat(firstValue.metadata).isEqualTo(fakeCompressedBytes)
        }
    }
}
