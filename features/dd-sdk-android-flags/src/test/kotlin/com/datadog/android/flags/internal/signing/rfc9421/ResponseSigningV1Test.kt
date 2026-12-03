/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing.rfc9421

import com.datadog.android.flags.utils.forge.ForgeConfigurator
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import okhttp3.Headers
import okhttp3.Request
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import java.math.BigInteger
import java.security.KeyPair
import java.security.PublicKey

/**
 * The response signing v1 rules that the shared corpus does not cover, or covers only with a fixed key
 * (see [ResponseSigningV1ConformanceTest]). The test signs with [V1TestSigner], so it does not reuse SDK encoding.
 */
@ExtendWith(ForgeExtension::class)
@ForgeConfiguration(ForgeConfigurator::class)
internal class ResponseSigningV1Test {

    private lateinit var testedVerifier: ResponseSigningV1
    private lateinit var fakeKeys: KeyPair
    private lateinit var fakeLeaf: ByteArray
    private lateinit var fakeChain: List<ByteArray>
    private var fakeNow: Long = 0L

    @BeforeEach
    fun `set up`(forge: Forge) {
        testedVerifier = ResponseSigningV1()
        fakeKeys = V1TestSigner.keyPair()
        fakeNow = forge.aLong(min = 1_700_000_000L, max = 2_000_000_000L)
        fakeLeaf = forge.aString(forge.anInt(min = 1, max = 512)).toByteArray()
        fakeChain = forge.aList(forge.anInt(min = 1, max = 4)) { aString(anInt(min = 1, max = 512)).toByteArray() }
    }

    @Test
    fun `M return the parsed proof W checkResponse() + verifySignature()`() {
        // Given
        val request = V1TestSigner.request()

        // When
        val result = verify(request, sign(request))

        // Then
        val verified = (result as ResponseResult.Accepted).value
        assertThat(verified.issuedAt).isEqualTo(fakeNow)
        assertThat(verified.expiresAt).isEqualTo(fakeNow + 300)
        assertThat(verified.coveredHeaders).isEmpty()
        assertThat(verified.leafCertificate).isEqualTo(fakeLeaf)
        assertThat(verified.chain).containsExactlyElementsOf(fakeChain)
    }

    @Test
    fun `M return covered headers only W checkResponse()`(
        @StringForgery(regex = "[a-z-]{1,32}") fakeFlag: String,
        @LongForgery(min = 0L, max = 2_000_000_000L) fakeMinimum: Long
    ) {
        // Given
        val request = V1TestSigner.request()
        val response = listOf(SELECTION_IGNORED to fakeFlag, MINIMUM_LEAF to fakeMinimum.toString())
        val uncovered = sign(request, extraResponseHeaders = response)
        val covered = sign(
            request,
            extraResponseHeaders = response,
            extraComponents = listOf("\"$SELECTION_IGNORED\"", "\"$MINIMUM_LEAF\"")
        )

        // When
        val uncoveredResult = (verify(request, uncovered) as ResponseResult.Accepted).value
        val coveredResult = (verify(request, covered) as ResponseResult.Accepted).value

        // Then
        assertThat(uncoveredResult.coveredHeaders).isEmpty()
        assertThat(coveredResult.coveredHeaders).isEqualTo(response.toMap())
    }

    @Test
    fun `M reject W verifySignature() {high-S signature}`() {
        // Given
        val request = V1TestSigner.request()
        val headers = sign(request) { raw ->
            raw.copyOf(32) + V1TestSigner.unsigned(V1TestSigner.P256_N - BigInteger(1, raw.copyOfRange(32, 64)))
        }

        // When
        val result = verify(request, headers)

        // Then
        assertRejected(result, ResponseSigningReason.INVALID_PROOF, ResponseSigningV1.SIGNATURE_HIGH_S)
    }

    @Test
    fun `M reject W checkResponse() {Accept-Signature has another member}`() {
        // Given
        val request = V1TestSigner.request(acceptSignature = V1TestSigner.acceptSignature() + ", other=(\"@status\")")

        // When
        val result = verify(request, sign(request))

        // Then
        assertRejected(result, ResponseSigningReason.UNSUPPORTED_REQUEST, ResponseSigningV1.ACCEPT_SIGNATURE)
    }

    @Test
    fun `M reject W verifySignature() {public key of another leaf}`() {
        // Given
        val request = V1TestSigner.request()
        val headers = sign(request)

        // When
        val result = verify(request, headers, leafPublicKey = V1TestSigner.keyPair().public)

        // Then
        assertRejected(result, ResponseSigningReason.INVALID_SIGNATURE, ResponseSigningV1.SIGNATURE_MISMATCH)
    }

    @Test
    fun `M reject W checkResponse() {body larger than the limit}`() {
        // Given
        val request = V1TestSigner.request()
        val body = ByteArray(ResponseSigningV1.MAX_RESPONSE_BYTES + 1)

        // When
        val result = verify(request, sign(request), body)

        // Then
        assertRejected(result, ResponseSigningReason.RESPONSE_TOO_LARGE, ResponseSigningV1.RESPONSE_TOO_LARGE)
    }

    @Test
    fun `M fail closed W verifySignature() {crypto provider missing}`(
        @StringForgery(regex = "Missing[A-Za-z]{8}") fakeProvider: String
    ) {
        // Given
        testedVerifier = ResponseSigningV1(providerName = fakeProvider)
        val request = V1TestSigner.request()

        // When
        val result = verify(request, sign(request))

        // Then
        assertRejected(result, ResponseSigningReason.UNAVAILABLE_CRYPTO, ResponseSigningV1.CRYPTO_PROVIDER)
    }

    private fun verify(
        request: Request,
        headers: Headers,
        body: ByteArray = BODY,
        leafPublicKey: PublicKey = fakeKeys.public
    ): ResponseResult<ParsedProof> =
        when (val parsed = testedVerifier.checkResponse(request, 200, headers, body, fakeNow)) {
            is ResponseResult.Accepted -> testedVerifier.verifySignature(parsed.value, leafPublicKey)
            is ResponseResult.Rejected -> parsed
        }

    private fun sign(
        request: Request,
        extraResponseHeaders: List<Pair<String, String>> = emptyList(),
        extraComponents: List<String> = emptyList(),
        signature: (ByteArray) -> ByteArray = { it }
    ): Headers = V1TestSigner.sign(
        fakeKeys,
        fakeLeaf,
        fakeChain,
        request,
        BODY,
        fakeNow,
        extraResponseHeaders,
        extraComponents,
        signature
    )

    private fun assertRejected(result: ResponseResult<ParsedProof>, reason: ResponseSigningReason, rule: String) {
        val rejected = result as ResponseResult.Rejected
        assertThat(rejected.rule).isEqualTo(rule)
        assertThat(rejected.reason).isEqualTo(reason)
    }

    companion object {
        private const val SELECTION_IGNORED = ResponseSigningV1.FLAG_SELECTION_IGNORED_HEADER
        private const val MINIMUM_LEAF = ResponseSigningV1.MINIMUM_LEAF_NOT_BEFORE_HEADER
        private val BODY = """{"data":{"attributes":{"flags":{}}}}""".toByteArray()
    }
}
