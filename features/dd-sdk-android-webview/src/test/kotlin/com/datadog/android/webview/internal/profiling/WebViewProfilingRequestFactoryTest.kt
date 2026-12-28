/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.webview.internal.profiling

import com.datadog.android.api.InternalLogger
import com.datadog.android.api.context.DatadogContext
import com.datadog.android.api.net.Request
import com.datadog.android.api.net.RequestExecutionContext
import com.datadog.android.api.net.RequestFactory
import com.datadog.android.api.storage.RawBatchEvent
import com.datadog.android.utils.forge.Configurator
import com.datadog.android.utils.verifyLog
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import okhttp3.MultipartReader
import okio.Buffer
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.quality.Strictness
import java.util.Locale

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(Configurator::class)
internal class WebViewProfilingRequestFactoryTest {

    private lateinit var testedFactory: WebViewProfilingRequestFactory

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @Forgery
    lateinit var fakeDatadogContext: DatadogContext

    @Forgery
    lateinit var fakeExecutionContext: RequestExecutionContext

    @BeforeEach
    fun `set up`() {
        testedFactory = WebViewProfilingRequestFactory(mockInternalLogger)
    }

    @Test
    fun `M build multipart profile request W create()`(
        @Forgery fakeEvent: RawBatchEvent,
        forge: Forge
    ) {
        // Given
        val batchData = listOf(fakeEvent)
        val batchMetadata = forge.aNullable { forge.aString().toByteArray() }

        // When
        val request = testedFactory.create(
            fakeDatadogContext,
            fakeExecutionContext,
            batchData,
            batchMetadata
        )

        // Then
        assertThat(request.url).isEqualTo("${fakeDatadogContext.site.intakeEndpoint}/api/v2/profile")
        assertThat(request.contentType).startsWith("multipart/form-data; boundary=")
        assertThat(request.description)
            .isEqualTo(WebViewProfilingRequestFactory.PROFILING_REQUEST_DESCRIPTION)
        assertThat(request.headers.minus(RequestFactory.HEADER_REQUEST_ID)).isEqualTo(
            mapOf(
                RequestFactory.HEADER_API_KEY to fakeDatadogContext.clientToken,
                RequestFactory.HEADER_EVP_ORIGIN to fakeDatadogContext.source,
                RequestFactory.HEADER_EVP_ORIGIN_VERSION to fakeDatadogContext.sdkVersion
            )
        )
        assertThat(request.headers[RequestFactory.HEADER_REQUEST_ID]).isNotEmpty()
        assertThat(request.id).isEqualTo(request.headers[RequestFactory.HEADER_REQUEST_ID])

        val parts = request.parseParts()
        assertThat(parts).hasSize(2)
        assertThat(parts[0].contentDisposition)
            .isEqualTo("form-data; name=\"event\"; filename=\"event.json\"")
        assertThat(parts[0].contentType).isEqualTo("application/json")
        assertThat(parts[0].body).isEqualTo(fakeEvent.data)
        assertThat(parts[1].contentDisposition)
            .isEqualTo("form-data; name=\"wall-time.json\"; filename=\"wall-time.json\"")
        assertThat(parts[1].contentType).isEqualTo("application/octet-stream")
        assertThat(parts[1].body).isEqualTo(fakeEvent.metadata)
        verifyNoInteractions(mockInternalLogger)
    }

    @Test
    fun `M throw IllegalStateException W create() { empty batchData }`() {
        // When / Then
        assertThatThrownBy {
            testedFactory.create(fakeDatadogContext, fakeExecutionContext, emptyList(), null)
        }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessage(WebViewProfilingRequestFactory.EMPTY_BATCH_DATA_ERROR_MESSAGE)
    }

    @Test
    fun `M log warning and upload first event W create() { multiple batchData events }`(
        @Forgery fakeFirstEvent: RawBatchEvent,
        @Forgery fakeSecondEvent: RawBatchEvent
    ) {
        // Given
        val batchData = listOf(fakeFirstEvent, fakeSecondEvent)

        // When
        val request = testedFactory.create(fakeDatadogContext, fakeExecutionContext, batchData, null)

        // Then
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.MAINTAINER,
            WebViewProfilingRequestFactory.MULTIPLE_BATCH_EVENTS_WARNING_MESSAGE.format(
                Locale.US,
                batchData.size
            )
        )
        val parts = request.parseParts()
        assertThat(parts).hasSize(2)
        assertThat(parts[0].body).isEqualTo(fakeFirstEvent.data)
        assertThat(parts[1].body).isEqualTo(fakeFirstEvent.metadata)
    }

    private data class ParsedPart(
        val contentDisposition: String,
        val contentType: String?,
        val body: ByteArray
    )

    private fun Request.parseParts(): List<ParsedPart> {
        val rawContentType = checkNotNull(contentType) { "Missing request content type" }
        val boundary = rawContentType.substringAfter("boundary=")
        val parsed = mutableListOf<ParsedPart>()
        MultipartReader(Buffer().write(body), boundary).use { reader ->
            while (true) {
                val part = reader.nextPart() ?: break
                val disposition = checkNotNull(part.headers["Content-Disposition"]) {
                    "Missing Content-Disposition header"
                }
                parsed.add(
                    ParsedPart(
                        contentDisposition = disposition,
                        contentType = part.headers["Content-Type"],
                        body = part.body.readByteArray()
                    )
                )
            }
        }
        return parsed
    }
}
