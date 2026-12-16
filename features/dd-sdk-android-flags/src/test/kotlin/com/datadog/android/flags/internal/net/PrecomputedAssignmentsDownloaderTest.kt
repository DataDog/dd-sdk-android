/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.net

import com.datadog.android.api.InternalLogger
import com.datadog.android.api.context.DatadogContext
import com.datadog.android.flags.internal.evaluation.AssignmentAuthorization
import com.datadog.android.flags.internal.model.PrecomputedAssignmentsRequest.Diagnostics
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.utils.forge.ForgeConfigurator
import com.datadog.android.utils.verifyLog
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.BoolForgery
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import okhttp3.Call
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.isA
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.io.IOException
import java.net.UnknownHostException

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(ForgeConfigurator::class)
internal class PrecomputedAssignmentsDownloaderTest {

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @Mock
    lateinit var mockRequestFactory: PrecomputedAssignmentsRequestFactory

    @Mock
    lateinit var mockCallFactory: Call.Factory

    @Mock
    lateinit var mockCall: Call

    @Forgery
    lateinit var fakeDiagnostics: Diagnostics

    private lateinit var testedDownloader: PrecomputedAssignmentsDownloader

    @Forgery
    private lateinit var fakeDatadogContext: DatadogContext

    private lateinit var fakeEvaluationContext: EvaluationContext

    @BeforeEach
    fun `set up`(forge: Forge) {
        fakeEvaluationContext = EvaluationContext(
            targetingKey = forge.anAlphabeticalString(),
            attributes = mapOf("plan" to "premium")
        )

        testedDownloader = PrecomputedAssignmentsDownloader(
            callFactory = mockCallFactory,
            internalLogger = mockInternalLogger,
            requestFactory = mockRequestFactory
        )
    }

    // region readPrecomputedFlags() - Success cases

    @Test
    fun `M return response body W readPrecomputedFlags() { successful request }`(
        @StringForgery fakeResponseBody: String,
        @StringForgery(regex = "https://[a-z]+\\.(com|net)/[a-z]+") fakeUrl: String
    ) {
        // Given
        val fakeRequest = Request.Builder()
            .url(fakeUrl)
            .build()
        val fakeResponse = createSuccessfulResponse(fakeResponseBody, fakeUrl)

        whenever(mockRequestFactory.create(fakeEvaluationContext, fakeDatadogContext, fakeDiagnostics))
            .doReturn(fakeRequest)
        whenever(mockCallFactory.newCall(fakeRequest)).doReturn(mockCall)
        whenever(mockCall.execute()).doReturn(fakeResponse)

        // When
        val result = testedDownloader.readPrecomputedFlags(fakeEvaluationContext, fakeDatadogContext, fakeDiagnostics)

        // Then
        assertThat(result).isEqualTo(PrecomputedAssignmentsResponse(fakeResponseBody, null))
        verify(mockRequestFactory).create(fakeEvaluationContext, fakeDatadogContext, fakeDiagnostics)
    }

    @Test
    fun `M return ETag W readPrecomputedFlags() { response has ETag header }`(
        @StringForgery fakeResponseBody: String,
        @StringForgery(regex = "\"[a-f0-9]{16}\"") fakeEtag: String,
        @StringForgery(regex = "https://[a-z]+\\.(com|net)/[a-z]+") fakeUrl: String
    ) {
        // Given
        val fakeRequest = Request.Builder().url(fakeUrl).build()
        val fakeResponse = createSuccessfulResponse(fakeResponseBody, fakeUrl)
            .newBuilder()
            .header("ETag", fakeEtag)
            .build()
        whenever(mockRequestFactory.create(fakeEvaluationContext, fakeDatadogContext, fakeDiagnostics))
            .doReturn(fakeRequest)
        whenever(mockCallFactory.newCall(fakeRequest)).doReturn(mockCall)
        whenever(mockCall.execute()).doReturn(fakeResponse)

        // When
        val result = testedDownloader.readPrecomputedFlags(fakeEvaluationContext, fakeDatadogContext, fakeDiagnostics)

        // Then
        assertThat(result).isEqualTo(PrecomputedAssignmentsResponse(fakeResponseBody, null, fakeEtag))
    }

    @Test
    fun `M return null ETag W readPrecomputedFlags() { empty ETag header }`(
        @StringForgery fakeResponseBody: String,
        @StringForgery(regex = "https://[a-z]+\\.(com|net)/[a-z]+") fakeUrl: String
    ) {
        // Given
        val fakeRequest = Request.Builder().url(fakeUrl).build()
        val fakeResponse = createSuccessfulResponse(fakeResponseBody, fakeUrl)
            .newBuilder()
            .header("ETag", "")
            .build()
        whenever(mockRequestFactory.create(fakeEvaluationContext, fakeDatadogContext, fakeDiagnostics))
            .doReturn(fakeRequest)
        whenever(mockCallFactory.newCall(fakeRequest)).doReturn(mockCall)
        whenever(mockCall.execute()).doReturn(fakeResponse)

        // When
        val result = testedDownloader.readPrecomputedFlags(fakeEvaluationContext, fakeDatadogContext, fakeDiagnostics)

        // Then
        assertThat((result as PrecomputedAssignmentsResponse).etag).isNull()
    }

    @ParameterizedTest
    @ValueSource(
        strings = ["malformed_selection", "too_many_values", "invalid_key_pattern", "invalid_tag", "tag_load_failed"]
    )
    fun `M return the known reason W readPrecomputedFlags() { selection sent, ignored header }`(
        fakeIgnoredReason: String,
        forge: Forge
    ) {
        // Given
        val fakeResponseBody = forge.anAlphabeticalString()
        val fakeUrl = "https://${forge.anAlphabeticalString()}.com/precompute"
        stubSuccessfulCall(fakeResponseBody, fakeUrl, ignoredReason = fakeIgnoredReason)
        whenever(mockRequestFactory.sendsFlagSelection) doReturn true

        // When
        val result = testedDownloader.readPrecomputedFlags(fakeEvaluationContext, fakeDatadogContext, fakeDiagnostics)

        // Then
        assertThat(result).isEqualTo(PrecomputedAssignmentsResponse(fakeResponseBody, fakeIgnoredReason))
    }

    @ParameterizedTest
    @ValueSource(strings = ["Some Future-Reason", "Too_Many_Values", "too_many_values\u0001", "too_many_values\u00E9"])
    fun `M return the fallback reason W readPrecomputedFlags() { selection sent, unknown ignored header }`(
        fakeIgnoredReason: String,
        @StringForgery fakeResponseBody: String,
        @StringForgery(regex = "https://[a-z]+\\.(com|net)/[a-z]+") fakeUrl: String
    ) {
        // Given
        val fakeRequest = Request.Builder().url(fakeUrl).build()
        val fakeResponse = createSuccessfulResponse(fakeResponseBody, fakeUrl)
            .newBuilder()
            .headers(Headers.Builder().addUnsafeNonAscii("DD-Flag-Selection-Ignored", fakeIgnoredReason).build())
            .build()
        whenever(mockRequestFactory.create(fakeEvaluationContext, fakeDatadogContext, fakeDiagnostics))
            .doReturn(fakeRequest)
        whenever(mockCallFactory.newCall(fakeRequest)).doReturn(mockCall)
        whenever(mockCall.execute()).doReturn(fakeResponse)
        whenever(mockRequestFactory.sendsFlagSelection) doReturn true

        // When
        val result = testedDownloader.readPrecomputedFlags(fakeEvaluationContext, fakeDatadogContext, fakeDiagnostics)

        // Then
        assertThat(result).isEqualTo(PrecomputedAssignmentsResponse(fakeResponseBody, "unknown"))
    }

    @Test
    fun `M return the ignored reason W readPrecomputedFlags() { selection sent, lowercase header name }`(
        @StringForgery fakeResponseBody: String,
        @StringForgery(regex = "https://[a-z]+\\.(com|net)/[a-z]+") fakeUrl: String
    ) {
        // Given
        stubSuccessfulCall(
            fakeResponseBody,
            fakeUrl,
            ignoredReason = "too_many_values",
            headerName = "dd-flag-selection-ignored"
        )
        whenever(mockRequestFactory.sendsFlagSelection) doReturn true

        // When
        val result = testedDownloader.readPrecomputedFlags(fakeEvaluationContext, fakeDatadogContext, fakeDiagnostics)

        // Then
        assertThat(result).isEqualTo(PrecomputedAssignmentsResponse(fakeResponseBody, "too_many_values"))
    }

    @Test
    fun `M return no ignored reason W readPrecomputedFlags() { selection sent, empty ignored header }`(
        @StringForgery fakeResponseBody: String,
        @StringForgery(regex = "https://[a-z]+\\.(com|net)/[a-z]+") fakeUrl: String
    ) {
        // Given
        stubSuccessfulCall(fakeResponseBody, fakeUrl, ignoredReason = "")
        whenever(mockRequestFactory.sendsFlagSelection) doReturn true

        // When
        val result = testedDownloader.readPrecomputedFlags(fakeEvaluationContext, fakeDatadogContext, fakeDiagnostics)

        // Then
        assertThat(result).isEqualTo(PrecomputedAssignmentsResponse(fakeResponseBody, null))
    }

    @Test
    fun `M return no ignored reason W readPrecomputedFlags() { no selection sent, ignored header }`(
        @StringForgery fakeResponseBody: String,
        @StringForgery(regex = "[a-z_]+") fakeIgnoredReason: String,
        @StringForgery(regex = "https://[a-z]+\\.(com|net)/[a-z]+") fakeUrl: String
    ) {
        // Given
        stubSuccessfulCall(fakeResponseBody, fakeUrl, ignoredReason = fakeIgnoredReason)
        whenever(mockRequestFactory.sendsFlagSelection) doReturn false

        // When
        val result = testedDownloader.readPrecomputedFlags(fakeEvaluationContext, fakeDatadogContext, fakeDiagnostics)

        // Then
        assertThat(result).isEqualTo(PrecomputedAssignmentsResponse(fakeResponseBody, null))
    }

    @Test
    fun `M redact ignored reason W readPrecomputedFlags() {assignment token supplied}`(
        @StringForgery fakeResponseBody: String,
        @StringForgery(regex = "https://[a-z]+\\.(com|net)/[a-z]+") fakeUrl: String
    ) {
        // Given
        val token = "header.payload.signature"
        val fakeRequest = Request.Builder().url(fakeUrl).build()
        val fakeResponse = createSuccessfulResponse(fakeResponseBody, fakeUrl)
            .newBuilder()
            .header("DD-Flag-Selection-Ignored", "reflected-$token")
            .build()
        whenever(mockRequestFactory.create(fakeEvaluationContext, fakeDatadogContext, fakeDiagnostics, token))
            .doReturn(fakeRequest)
        whenever(mockRequestFactory.sendsFlagSelection) doReturn true
        whenever(mockCallFactory.newCall(fakeRequest)) doReturn mockCall
        whenever(mockCall.execute()) doReturn fakeResponse

        // When
        val result = testedDownloader.readPrecomputedFlags(
            fakeEvaluationContext,
            fakeDatadogContext,
            fakeDiagnostics,
            token
        )

        // Then
        assertThat(result).isEqualTo(PrecomputedAssignmentsResponse(fakeResponseBody, "redacted"))
    }

    @Test
    fun `M call factory with correct parameters W readPrecomputedFlags()`(
        @StringForgery fakeResponseBody: String,
        @Forgery fakeDiagnostics: Diagnostics,
        @StringForgery(regex = "https://[a-z]+\\.(com|net)/[a-z]+") fakeUrl: String
    ) {
        // Given
        val fakeRequest = Request.Builder()
            .url(fakeUrl)
            .build()
        val fakeResponse = createSuccessfulResponse(fakeResponseBody, fakeUrl)

        whenever(mockRequestFactory.create(fakeEvaluationContext, fakeDatadogContext, fakeDiagnostics))
            .doReturn(fakeRequest)
        whenever(mockCallFactory.newCall(fakeRequest)).doReturn(mockCall)
        whenever(mockCall.execute()).doReturn(fakeResponse)

        // When
        testedDownloader.readPrecomputedFlags(fakeEvaluationContext, fakeDatadogContext, fakeDiagnostics)

        // Then
        verify(mockRequestFactory).create(fakeEvaluationContext, fakeDatadogContext, fakeDiagnostics)
    }

    // endregion

    // region readPrecomputedFlags() - Factory errors

    @Test
    fun `M return null W readPrecomputedFlags() { factory returns null }`() {
        // Given
        whenever(mockRequestFactory.create(fakeEvaluationContext, fakeDatadogContext, fakeDiagnostics))
            .doReturn(null)

        // When
        val result = testedDownloader.readPrecomputedFlags(fakeEvaluationContext, fakeDatadogContext, fakeDiagnostics)

        // Then
        assertThat(result).isNull()
    }

    // endregion

    // region readPrecomputedFlags() - Network errors

    @Test
    fun `M return null and log error W readPrecomputedFlags() { UnknownHostException }`(
        @StringForgery(regex = "https://[a-z]+\\.(com|net)/[a-z]+") fakeUrl: String,
        @StringForgery fakeExceptionMessage: String
    ) {
        // Given
        val fakeRequest = Request.Builder()
            .url(fakeUrl)
            .build()
        val exception = UnknownHostException(fakeExceptionMessage)

        whenever(mockRequestFactory.create(fakeEvaluationContext, fakeDatadogContext, fakeDiagnostics))
            .doReturn(fakeRequest)
        whenever(mockCallFactory.newCall(fakeRequest)).doReturn(mockCall)
        whenever(mockCall.execute()).doThrow(exception)

        // When
        val result = testedDownloader.readPrecomputedFlags(fakeEvaluationContext, fakeDatadogContext, fakeDiagnostics)

        // Then
        assertThat(result).isNull()
        val messageCaptor = argumentCaptor<() -> String>()
        verify(mockInternalLogger).log(
            eq(InternalLogger.Level.ERROR),
            eq(InternalLogger.Target.MAINTAINER),
            messageCaptor.capture(),
            isA<UnknownHostException>(),
            eq(false),
            eq(null)
        )
        assertThat(messageCaptor.firstValue.invoke())
            .isEqualTo("Unexpected error while downloading flags")
    }

    @Test
    fun `M return null and log error W readPrecomputedFlags() { IOException }`(
        @StringForgery(regex = "https://[a-z]+\\.(com|net)/[a-z]+") fakeUrl: String,
        @StringForgery fakeExceptionMessage: String
    ) {
        // Given
        val fakeRequest = Request.Builder()
            .url(fakeUrl)
            .build()
        val exception = IOException(fakeExceptionMessage)

        whenever(mockRequestFactory.create(fakeEvaluationContext, fakeDatadogContext, fakeDiagnostics))
            .doReturn(fakeRequest)
        whenever(mockCallFactory.newCall(fakeRequest)).doReturn(mockCall)
        whenever(mockCall.execute()).doThrow(exception)

        // When
        val result = testedDownloader.readPrecomputedFlags(fakeEvaluationContext, fakeDatadogContext, fakeDiagnostics)

        // Then
        assertThat(result).isNull()
        val messageCaptor = argumentCaptor<() -> String>()
        verify(mockInternalLogger).log(
            eq(InternalLogger.Level.ERROR),
            eq(InternalLogger.Target.MAINTAINER),
            messageCaptor.capture(),
            isA<IOException>(),
            eq(false),
            eq(null)
        )
        assertThat(messageCaptor.firstValue.invoke())
            .isEqualTo("Unexpected error while downloading flags")
    }

    @Test
    fun `M return null and log error W readPrecomputedFlags() { SecurityException }`(
        @StringForgery(regex = "https://[a-z]+\\.(com|net)/[a-z]+") fakeUrl: String,
        @StringForgery fakeExceptionMessage: String
    ) {
        // Given
        val fakeRequest = Request.Builder()
            .url(fakeUrl)
            .build()
        val exception = SecurityException(fakeExceptionMessage)

        whenever(mockRequestFactory.create(fakeEvaluationContext, fakeDatadogContext, fakeDiagnostics))
            .doReturn(fakeRequest)
        whenever(mockCallFactory.newCall(fakeRequest)).doReturn(mockCall)
        whenever(mockCall.execute()).doThrow(exception)

        // When
        val result = testedDownloader.readPrecomputedFlags(fakeEvaluationContext, fakeDatadogContext, fakeDiagnostics)

        // Then
        assertThat(result).isNull()
        val messageCaptor = argumentCaptor<() -> String>()
        verify(mockInternalLogger).log(
            eq(InternalLogger.Level.ERROR),
            eq(InternalLogger.Target.MAINTAINER),
            messageCaptor.capture(),
            isA<SecurityException>(),
            eq(false),
            eq(null)
        )
        assertThat(messageCaptor.firstValue.invoke())
            .isEqualTo("Unexpected error while downloading flags")
    }

    @Test
    fun `M return null and log error W readPrecomputedFlags() { generic exception }`(
        @StringForgery(regex = "https://[a-z]+\\.(com|net)/[a-z]+") fakeUrl: String,
        @StringForgery fakeExceptionMessage: String
    ) {
        // Given
        val fakeRequest = Request.Builder()
            .url(fakeUrl)
            .build()
        val exception = RuntimeException(fakeExceptionMessage)

        whenever(mockRequestFactory.create(fakeEvaluationContext, fakeDatadogContext, fakeDiagnostics))
            .doReturn(fakeRequest)
        whenever(mockCallFactory.newCall(fakeRequest)).doReturn(mockCall)
        whenever(mockCall.execute()).doThrow(exception)

        // When
        val result = testedDownloader.readPrecomputedFlags(fakeEvaluationContext, fakeDatadogContext, fakeDiagnostics)

        // Then
        assertThat(result).isNull()
        val messageCaptor = argumentCaptor<() -> String>()
        verify(mockInternalLogger).log(
            eq(InternalLogger.Level.ERROR),
            eq(InternalLogger.Target.MAINTAINER),
            messageCaptor.capture(),
            isA<RuntimeException>(),
            eq(false),
            eq(null)
        )
        assertThat(messageCaptor.firstValue.invoke())
            .isEqualTo("Unexpected error while downloading flags")
    }

    // endregion

    // region readPrecomputedFlags() - Response handling

    @Test
    fun `M return null and log error W readPrecomputedFlags() { unsuccessful response }`(
        @StringForgery(regex = "https://[a-z]+\\.(com|net)/[a-z]+") fakeUrl: String
    ) {
        // Given
        val fakeRequest = Request.Builder()
            .url(fakeUrl)
            .build()
        val fakeResponse = createUnsuccessfulResponse(404, fakeUrl)

        whenever(mockRequestFactory.create(fakeEvaluationContext, fakeDatadogContext, fakeDiagnostics))
            .doReturn(fakeRequest)
        whenever(mockCallFactory.newCall(fakeRequest)).doReturn(mockCall)
        whenever(mockCall.execute()).doReturn(fakeResponse)

        // When
        val result = testedDownloader.readPrecomputedFlags(fakeEvaluationContext, fakeDatadogContext, fakeDiagnostics)

        // Then
        assertThat(result).isNull()
        val messageCaptor = argumentCaptor<() -> String>()
        verify(mockInternalLogger).log(
            eq(InternalLogger.Level.ERROR),
            eq(InternalLogger.Target.MAINTAINER),
            messageCaptor.capture(),
            eq(null),
            eq(false),
            eq(null)
        )
        assertThat(messageCaptor.firstValue.invoke())
            .isEqualTo("Failed to download flags: 404")

        val telemetryMessageCaptor = argumentCaptor<() -> String>()
        verify(mockInternalLogger).log(
            eq(InternalLogger.Level.ERROR),
            eq(InternalLogger.Target.TELEMETRY),
            telemetryMessageCaptor.capture(),
            eq(null),
            eq(true),
            eq(null)
        )
        assertThat(telemetryMessageCaptor.firstValue.invoke())
            .isEqualTo("Flag assignment server returned error (404)")
    }

    @Test
    fun `M return authorization rejection W readPrecomputedFlags() {typed 401}`(
        @StringForgery(regex = "https://[a-z]+\\.(com|net)/[a-z]+") fakeUrl: String
    ) {
        // Given
        val token = "header.payload.signature"
        val fakeRequest = Request.Builder().url(fakeUrl).build()
        val body = """{"errors":[{"code":"${AssignmentAuthorization.AUTHORIZATION_FAILED}"}]}"""
        val fakeResponse = createUnsuccessfulResponse(401, fakeUrl, body)
        whenever(mockRequestFactory.create(fakeEvaluationContext, fakeDatadogContext, fakeDiagnostics, token))
            .doReturn(fakeRequest)
        whenever(mockCallFactory.newCall(fakeRequest)).doReturn(mockCall)
        whenever(mockCall.execute()).doReturn(fakeResponse)

        // When
        val result = testedDownloader.readPrecomputedFlags(
            fakeEvaluationContext,
            fakeDatadogContext,
            fakeDiagnostics,
            token
        )

        // Then
        assertThat(result).isEqualTo(PrecomputedAssignmentsResult.AuthorizationRejected)
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            InternalLogger.Target.MAINTAINER,
            "Assignment download failed: ${AssignmentAuthorization.AUTHORIZATION_FAILED}"
        )
        assertThat(body).doesNotContain(token)
    }

    @Test
    fun `M retain ordinary failure W readPrecomputedFlags() {untyped 401}`(
        @StringForgery(regex = "https://[a-z]+\\.(com|net)/[a-z]+") fakeUrl: String
    ) {
        // Given
        val fakeRequest = Request.Builder().url(fakeUrl).build()
        val fakeResponse = createUnsuccessfulResponse(401, fakeUrl, """{"errors":[{"code":"OTHER"}]}""")
        whenever(mockRequestFactory.create(fakeEvaluationContext, fakeDatadogContext, fakeDiagnostics))
            .doReturn(fakeRequest)
        whenever(mockCallFactory.newCall(fakeRequest)).doReturn(mockCall)
        whenever(mockCall.execute()).doReturn(fakeResponse)

        // When
        val result = testedDownloader.readPrecomputedFlags(fakeEvaluationContext, fakeDatadogContext, fakeDiagnostics)

        // Then
        assertThat(result).isNull()
    }

    @Test
    fun `M retain ordinary failure W readPrecomputedFlags() {malformed 401}`(
        @StringForgery(regex = "https://[a-z]+\\.(com|net)/[a-z]+") fakeUrl: String,
        @StringForgery(regex = "[a-z]{1,20}") fakeMalformedBody: String
    ) {
        // Given
        val fakeRequest = Request.Builder().url(fakeUrl).build()
        val fakeResponse = createUnsuccessfulResponse(401, fakeUrl, fakeMalformedBody)
        whenever(mockRequestFactory.create(fakeEvaluationContext, fakeDatadogContext, fakeDiagnostics))
            .doReturn(fakeRequest)
        whenever(mockCallFactory.newCall(fakeRequest)).doReturn(mockCall)
        whenever(mockCall.execute()).doReturn(fakeResponse)

        // When
        val result = testedDownloader.readPrecomputedFlags(fakeEvaluationContext, fakeDatadogContext, fakeDiagnostics)

        // Then
        assertThat(result).isNull()
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            InternalLogger.Target.MAINTAINER,
            "Failed to download flags: 401"
        )
    }

    @Test
    fun `M retain ordinary failure W readPrecomputedFlags() {typed error without 401}`(
        @StringForgery(regex = "https://[a-z]+\\.(com|net)/[a-z]+") fakeUrl: String
    ) {
        // Given
        val fakeRequest = Request.Builder().url(fakeUrl).build()
        val body = """{"errors":[{"code":"${AssignmentAuthorization.AUTHORIZATION_FAILED}"}]}"""
        val fakeResponse = createUnsuccessfulResponse(403, fakeUrl, body)
        whenever(mockRequestFactory.create(fakeEvaluationContext, fakeDatadogContext, fakeDiagnostics))
            .doReturn(fakeRequest)
        whenever(mockCallFactory.newCall(fakeRequest)).doReturn(mockCall)
        whenever(mockCall.execute()).doReturn(fakeResponse)

        // When
        val result = testedDownloader.readPrecomputedFlags(fakeEvaluationContext, fakeDatadogContext, fakeDiagnostics)

        // Then
        assertThat(result).isNull()
    }

    @Test
    fun `M return the message without the error detail W readPrecomputedFlags() {token supplied, typed values}`(
        @StringForgery(regex = "https://[a-z]+\\.(com|net)/[a-z]+") fakeUrl: String
    ) {
        // Given
        // A proxy can reflect the token in the error detail, and the caller can log the message.
        val token = "header.payload.signature"
        val attributeValues = mapOf<String, Any?>("plan" to "pro")
        val fakeRequest = Request.Builder().url(fakeUrl).build()
        val fakeResponse = createUnsuccessfulResponse(500, fakeUrl, """{"errors":[{"detail":"bad token $token"}]}""")
            .newBuilder().header("Content-Type", "application/json").build()
        whenever(
            mockRequestFactory.create(
                fakeEvaluationContext,
                fakeDatadogContext,
                fakeDiagnostics,
                token,
                attributeValues
            )
        ).doReturn(fakeRequest)
        whenever(mockCallFactory.newCall(fakeRequest)).doReturn(mockCall)
        whenever(mockCall.execute()).doReturn(fakeResponse)

        // When
        val result = testedDownloader.readPrecomputedFlags(
            fakeEvaluationContext,
            fakeDatadogContext,
            fakeDiagnostics,
            token,
            attributeValues
        )

        // Then
        assertThat(result).isEqualTo(PrecomputedAssignmentsResult.Rejected("Failed to fetch flag configuration"))
    }

    @Test
    fun `M not read the error body W readPrecomputedFlags() {native refresh, unsuccessful response}`(
        @StringForgery(regex = "https://[a-z]+\\.(com|net)/[a-z]+") fakeUrl: String
    ) {
        // Given
        // The native refresh drops the message, so a body that never arrives must not delay the failure.
        var reads = 0
        val source = object : Source {
            override fun read(sink: Buffer, byteCount: Long): Long {
                reads++
                return -1L
            }

            override fun timeout(): Timeout = Timeout.NONE

            override fun close() = Unit
        }.buffer()
        val fakeRequest = Request.Builder().url(fakeUrl).build()
        val fakeResponse = createUnsuccessfulResponse(500, fakeUrl).newBuilder()
            .header("Content-Type", "application/json")
            .body(source.asResponseBody("application/json".toMediaType()))
            .build()
        whenever(mockRequestFactory.create(fakeEvaluationContext, fakeDatadogContext, fakeDiagnostics))
            .doReturn(fakeRequest)
        whenever(mockCallFactory.newCall(fakeRequest)).doReturn(mockCall)
        whenever(mockCall.execute()).doReturn(fakeResponse)

        // When
        val result = testedDownloader.readPrecomputedFlags(fakeEvaluationContext, fakeDatadogContext, fakeDiagnostics)

        // Then
        assertThat(result).isNull()
        assertThat(reads).isZero()
    }

    @Test
    fun `M redact transport throwable W readPrecomputedFlags() {token supplied}`(
        @StringForgery(regex = "https://[a-z]+\\.(com|net)/[a-z]+") fakeUrl: String
    ) {
        // Given
        val token = "header.payload.signature"
        val fakeRequest = Request.Builder().url(fakeUrl).build()
        val exception = IOException("request header ${AssignmentAuthorization.HEADER}: $token")
        whenever(mockRequestFactory.create(fakeEvaluationContext, fakeDatadogContext, fakeDiagnostics, token))
            .doReturn(fakeRequest)
        whenever(mockCallFactory.newCall(fakeRequest)).doReturn(mockCall)
        whenever(mockCall.execute()).doThrow(exception)

        // When
        val result = testedDownloader.readPrecomputedFlags(
            fakeEvaluationContext,
            fakeDatadogContext,
            fakeDiagnostics,
            token
        )

        // Then
        assertThat(result).isNull()
        mockInternalLogger.verifyLog(
            InternalLogger.Level.ERROR,
            InternalLogger.Target.MAINTAINER,
            "Unexpected error while downloading flags with assignment authorization"
        )
    }

    @Test
    fun `M return null W readPrecomputedFlags() { null response body }`(
        @StringForgery(regex = "https://[a-z]+\\.(com|net)/[a-z]+") fakeUrl: String
    ) {
        // Given
        val fakeRequest = Request.Builder()
            .url(fakeUrl)
            .build()
        val fakeResponse = createSuccessfulResponseWithNullBody(fakeUrl)

        whenever(mockRequestFactory.create(fakeEvaluationContext, fakeDatadogContext, fakeDiagnostics))
            .doReturn(fakeRequest)
        whenever(mockCallFactory.newCall(fakeRequest)).doReturn(mockCall)
        whenever(mockCall.execute()).doReturn(fakeResponse)

        // When
        val result = testedDownloader.readPrecomputedFlags(fakeEvaluationContext, fakeDatadogContext, fakeDiagnostics)

        // Then
        assertThat(result).isNull()
    }

    @Test
    fun `M close response body W readPrecomputedFlags()`(
        @StringForgery(regex = "https://[a-z]+\\.(com|net)/[a-z]+") fakeUrl: String,
        @BoolForgery fakeIsSuccessfulResponse: Boolean
    ) {
        // Given
        val fakeRequest = Request.Builder()
            .url(fakeUrl)
            .build()

        val fakeResponseBody = mock<ResponseBody>()
        val fakeResponse = mock<Response> {
            on { isSuccessful } doReturn fakeIsSuccessfulResponse
            on { body } doReturn fakeResponseBody
        }

        whenever(mockRequestFactory.create(fakeEvaluationContext, fakeDatadogContext, fakeDiagnostics))
            .doReturn(fakeRequest)
        whenever(mockCallFactory.newCall(fakeRequest)).doReturn(mockCall)
        whenever(mockCall.execute()).doReturn(fakeResponse)

        // When
        testedDownloader.readPrecomputedFlags(fakeEvaluationContext, fakeDatadogContext, fakeDiagnostics)

        // Then
        verify(fakeResponseBody).close()
    }

    // endregion

    // region Helper methods

    private fun stubSuccessfulCall(
        body: String,
        url: String,
        ignoredReason: String,
        headerName: String = "DD-Flag-Selection-Ignored"
    ) {
        val fakeRequest = Request.Builder().url(url).build()
        val fakeResponse = createSuccessfulResponse(body, url)
            .newBuilder()
            .header(headerName, ignoredReason)
            .build()
        whenever(mockRequestFactory.create(fakeEvaluationContext, fakeDatadogContext, fakeDiagnostics))
            .doReturn(fakeRequest)
        whenever(mockCallFactory.newCall(fakeRequest)) doReturn mockCall
        whenever(mockCall.execute()) doReturn fakeResponse
    }

    private fun createSuccessfulResponse(body: String, url: String): Response = Response.Builder()
        .request(Request.Builder().url(url).build())
        .protocol(Protocol.HTTP_1_1)
        .code(200)
        .message("OK")
        .body(body.toResponseBody("application/json".toMediaType()))
        .build()

    private fun createSuccessfulResponseWithNullBody(url: String): Response = Response.Builder()
        .request(Request.Builder().url(url).build())
        .protocol(Protocol.HTTP_1_1)
        .code(200)
        .message("OK")
        .body(null)
        .build()

    private fun createUnsuccessfulResponse(code: Int, url: String, body: String = ""): Response = Response.Builder()
        .request(Request.Builder().url(url).build())
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("Error")
        .body(body.toResponseBody("application/json".toMediaType()))
        .build()

    // endregion
}
