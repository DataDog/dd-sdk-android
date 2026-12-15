/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.net

import com.datadog.android.api.InternalLogger
import com.datadog.android.api.context.DatadogContext
import com.datadog.android.flags.internal.model.PrecomputedAssignmentsRequest.Diagnostics
import com.datadog.android.flags.internal.signing.payload.Fixtures
import com.datadog.android.flags.internal.signing.payload.SignedPayloadGate
import com.datadog.android.flags.internal.signing.payload.SignedPayloadVerifier
import com.datadog.android.flags.model.EvaluationContext
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.ByteString.Companion.toByteString
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/** The signed payload hook of [PrecomputedAssignmentsDownloader], with the shared libdd-rc vectors. */
internal class PrecomputedAssignmentsDownloaderSignedPayloadTest {

    private val valid = Fixtures.case("valid")
    private val fakeRequest = Request.Builder().url("https://example.com/precompute-assignments").build()
    private val mockCallFactory: Call.Factory = mock()
    private val mockCall: Call = mock()
    private val mockRequestFactory: PrecomputedAssignmentsRequestFactory = mock()
    private val mockLogger: InternalLogger = mock()
    private val mockContext: DatadogContext = mock()
    private val fakeEvaluationContext = EvaluationContext(targetingKey = "user-1", attributes = emptyMap())
    private val fakeDiagnostics: Diagnostics = mock()

    @BeforeEach
    fun `set up`() {
        whenever(mockRequestFactory.create(any(), any(), any(), anyOrNull())).doReturn(fakeRequest)
        whenever(mockCallFactory.newCall(fakeRequest)).doReturn(mockCall)
    }

    private fun downloader(gate: SignedPayloadGate?) =
        PrecomputedAssignmentsDownloader(mockCallFactory, mockLogger, mockRequestFactory, gate)

    private fun gate() = SignedPayloadGate(
        SignedPayloadVerifier(Fixtures.trustedRoots, valid.endpointHostname, { Fixtures.verificationTimeMillis })
    )

    private fun response(body: ByteArray, signature: ByteArray?, certificates: List<ByteArray>): Response {
        val builder = Response.Builder()
            .request(fakeRequest)
            .protocol(Protocol.HTTP_2)
            .code(200)
            .message("OK")
            .body(body.toResponseBody("application/vnd.api+json".toMediaType()))
        signature?.let { builder.addHeader(SignedPayloadGate.HEADER_SIGNATURE, it.toByteString().base64()) }
        certificates.forEach { builder.addHeader(SignedPayloadGate.HEADER_CERTIFICATE, it.toByteString().base64()) }
        return builder.build()
    }

    private fun read(gate: SignedPayloadGate?, response: Response): PrecomputedAssignmentsResult? {
        whenever(mockCall.execute()).doReturn(response)
        return downloader(gate).readPrecomputedFlags(fakeEvaluationContext, mockContext, fakeDiagnostics)
    }

    @Test
    fun `M return the body W readPrecomputedFlags() { valid signature }`() {
        val result = read(gate(), response(valid.payload, valid.envelope, valid.certs))
        assertThat(result).isEqualTo(PrecomputedAssignmentsResponse(String(valid.payload, Charsets.UTF_8), null))
    }

    @Test
    fun `M return null W readPrecomputedFlags() { tampered body }`() {
        val tampered = Fixtures.read("payloads/ffe_precomputed_tampered.json")
        assertThat(read(gate(), response(tampered, valid.envelope, valid.certs))).isNull()
    }

    @Test
    fun `M return null W readPrecomputedFlags() { no signature header }`() {
        assertThat(read(gate(), response(valid.payload, null, valid.certs))).isNull()
    }

    @Test
    fun `M return null W readPrecomputedFlags() { no certificates }`() {
        assertThat(read(gate(), response(valid.payload, valid.envelope, emptyList()))).isNull()
    }

    @Test
    fun `M return null W readPrecomputedFlags() { every shared reject vector }`() {
        for (case in Fixtures.cases.filter { !it.expectedAccept }) {
            val g = SignedPayloadGate(
                SignedPayloadVerifier(Fixtures.trustedRoots, case.endpointHostname, { Fixtures.verificationTimeMillis })
            )
            assertThat(read(g, response(case.payload, case.envelope, case.certs))).describedAs(case.name).isNull()
        }
    }

    @Test
    fun `M not check W readPrecomputedFlags() { no gate }`() {
        val tampered = Fixtures.read("payloads/ffe_precomputed_tampered.json")
        val result = read(null, response(tampered, null, emptyList()))
        assertThat(result).isEqualTo(PrecomputedAssignmentsResponse(String(tampered, Charsets.UTF_8), null))
    }
}
