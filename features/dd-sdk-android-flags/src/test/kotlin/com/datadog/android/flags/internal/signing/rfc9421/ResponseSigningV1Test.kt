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
import okhttp3.MediaType
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PublicKey
import java.security.spec.ECGenParameterSpec
import java.util.Locale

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
    fun `M accept W checkResponse() {covered leaf floor 2^53 - 1}`() {
        // Given
        val request = V1TestSigner.request()
        val headers = sign(
            request,
            extraResponseHeaders = listOf(MINIMUM_LEAF to MAX_SAFE_INTEGER.toString()),
            extraComponents = listOf("\"$MINIMUM_LEAF\"")
        )

        // When
        val result = verify(request, headers)

        // Then
        assertThat(result).isInstanceOf(ResponseResult.Accepted::class.java)
    }

    @Test
    fun `M reject W checkResponse() {covered leaf floor 2^53}`() {
        // Given
        val request = V1TestSigner.request()
        val headers = sign(
            request,
            extraResponseHeaders = listOf(MINIMUM_LEAF to (MAX_SAFE_INTEGER + 1).toString()),
            extraComponents = listOf("\"$MINIMUM_LEAF\"")
        )

        // When
        val result = verify(request, headers)

        // Then
        assertRejected(result, ResponseSigningReason.INVALID_PROOF, ResponseSigningV1.MINIMUM_LEAF_NOT_BEFORE_SYNTAX)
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

    @Test
    fun `M check the low-s bound W verifySignature() {s is n over 2, s is n over 2 plus 1}`() {
        // Given
        val request = V1TestSigner.request()
        val half = V1TestSigner.P256_N.shiftRight(1)
        val atHalf = sign(request) { raw -> raw.copyOf(32) + V1TestSigner.unsigned(half) }
        val aboveHalf = sign(request) { raw -> raw.copyOf(32) + V1TestSigner.unsigned(half + BigInteger.ONE) }

        // When
        val atHalfResult = verify(request, atHalf)
        val aboveHalfResult = verify(request, aboveHalf)

        // Then
        assertRejected(atHalfResult, ResponseSigningReason.INVALID_SIGNATURE, ResponseSigningV1.SIGNATURE_MISMATCH)
        assertRejected(aboveHalfResult, ResponseSigningReason.INVALID_PROOF, ResponseSigningV1.SIGNATURE_HIGH_S)
    }

    @Test
    fun `M reject W checkResponse() {request outside the v1 shape}`() {
        // Given
        val valid = V1TestSigner.request()
        val requests = listOf(
            valid.newBuilder().method("PUT", valid.body).build(),
            valid.newBuilder().url("http://preview.ff-cdn.datad0g.com/precompute-assignments").build(),
            valid.newBuilder().url("https://user:pass@preview.ff-cdn.datad0g.com/precompute-assignments").build(),
            valid.newBuilder().url("https://preview.ff-cdn.datad0g.com/precompute-assignments#fragment").build(),
            V1TestSigner.request(body = "a".repeat(ResponseSigningV1.MAX_REQUEST_BYTES + 1))
        )

        // When
        val results = requests.map { verify(it, sign(it)) }

        // Then
        results.forEach {
            assertRejected(it, ResponseSigningReason.UNSUPPORTED_REQUEST, ResponseSigningV1.REQUEST_SHAPE)
        }
    }

    @Test
    fun `M reject W checkResponse() {Accept-Signature outside the profile}`() {
        // Given
        val accept = V1TestSigner.acceptSignature()
        val requests = listOf(
            accept.replace(".v1\"", ".v2\""),
            accept.replace("ecdsa-p256-sha256", "ecdsa-p384-sha384"),
            V1TestSigner.acceptSignature(nonce = V1TestSigner.NONCE.uppercase(Locale.US)),
            accept.replace("(\"@status\"", "(\"@status\" \"@status\"")
        ).map { V1TestSigner.request(acceptSignature = it) } +
            V1TestSigner.request().newBuilder().addHeader("Accept-Signature", accept).build()

        // When
        val results = requests.map { verify(it, sign(it)) }

        // Then
        results.forEach {
            assertRejected(it, ResponseSigningReason.UNSUPPORTED_REQUEST, ResponseSigningV1.ACCEPT_SIGNATURE)
        }
    }

    @Test
    fun `M reject W checkResponse() {two Content-Digest field lines}`() {
        // Given
        val valid = V1TestSigner.request()
        val request = valid.newBuilder()
            .addHeader("Content-Digest", checkNotNull(valid.header("Content-Digest")))
            .build()

        // When
        val result = verify(request, sign(request))

        // Then
        assertRejected(result, ResponseSigningReason.UNSUPPORTED_REQUEST, ResponseSigningV1.REQUEST_DIGEST)
    }

    @Test
    fun `M reject with the first rule W checkResponse() + verifySignature() {expired proof and changed body}`() {
        // Given
        val request = V1TestSigner.request()

        // When
        val result = verify(request, sign(request), body = BODY + ' '.code.toByte(), now = fakeNow + 300)

        // Then
        assertRejected(result, ResponseSigningReason.EXPIRED_PROOF, ResponseSigningV1.RESPONSE_TIME)
    }

    @Test
    fun `M accept W checkResponse() + verifySignature() {body and leaf at the size limits}`(forge: Forge) {
        // Given
        fakeLeaf = ByteArray(ResponseSigningV1.MAX_CERTIFICATE_BYTES) { forge.anInt().toByte() }
        val request = V1TestSigner.request()
        val body = ByteArray(ResponseSigningV1.MAX_RESPONSE_BYTES)
        val headers = V1TestSigner.sign(fakeKeys, fakeLeaf, fakeChain, request, body, fakeNow)

        // When
        val result = verify(request, headers, body)

        // Then
        assertThat((result as ResponseResult.Accepted).value.leafCertificate).isEqualTo(fakeLeaf)
    }

    @Test
    fun `M reject W checkResponse() {three intermediates, the last over the size limit}`() {
        // Given
        fakeChain = listOf(
            ByteArray(ResponseSigningV1.MAX_CERTIFICATE_BYTES),
            ByteArray(ResponseSigningV1.MAX_CERTIFICATE_BYTES),
            ByteArray(ResponseSigningV1.MAX_CERTIFICATE_BYTES + 3)
        )
        val request = V1TestSigner.request()

        // When
        val result = verify(request, sign(request))

        // Then
        assertRejected(result, ResponseSigningReason.INVALID_PROOF, ResponseSigningV1.CERTIFICATE_SIZE)
    }

    @Test
    fun `M reject W checkResponse() {canonical leaf of twice the size limit plus one byte}`() {
        // Given: 8,193 bytes have the same encoded length as 8,192 bytes.
        fakeLeaf = ByteArray(2 * ResponseSigningV1.MAX_CERTIFICATE_BYTES + 1)
        val request = V1TestSigner.request()

        // When
        val result = verify(request, sign(request))

        // Then
        assertRejected(result, ResponseSigningReason.INVALID_PROOF, ResponseSigningV1.CERTIFICATE_SIZE)
    }

    @Test
    fun `M reject W checkResponse() {canonical chain entry of twice the size limit plus one byte}`() {
        // Given
        fakeChain = listOf(ByteArray(2 * ResponseSigningV1.MAX_CERTIFICATE_BYTES + 1))
        val request = V1TestSigner.request()

        // When
        val result = verify(request, sign(request))

        // Then
        assertRejected(result, ResponseSigningReason.INVALID_PROOF, ResponseSigningV1.CERTIFICATE_SIZE)
    }

    @Test
    fun `M reject with the first rule W checkResponse() {one chain entry over the size limit}`() {
        // Given
        val request = V1TestSigner.request()
        val headers = sign(request).newBuilder()
            .set(V1TestSigner.PREFIX + "signing-chain", "A".repeat(17_000))
            .build()

        // When
        val result = verify(request, headers)

        // Then
        assertRejected(result, ResponseSigningReason.INVALID_PROOF, ResponseSigningV1.CERTIFICATE_SIZE)
    }

    @Test
    fun `M reject with the first rule W checkResponse() {changed request body and repeated request header}`() {
        // Given
        val valid = V1TestSigner.request()
        val request = valid.newBuilder()
            .addHeader("dd-service", "a")
            .addHeader("dd-service", "b")
            .post("{}".toRequestBody())
            .build()

        // When
        val result = verify(request, sign(valid))

        // Then
        assertRejected(result, ResponseSigningReason.UNSUPPORTED_REQUEST, ResponseSigningV1.REQUEST_DIGEST)
    }

    @Test
    fun `M reject with the first rule W checkResponse() {wrong alg and unknown parameter}`() {
        // Given
        val request = V1TestSigner.request()
        val signed = sign(request)
        val input = checkNotNull(signed["Signature-Input"])
            .replace("alg=\"ecdsa-p256-sha256\"", "alg=\"ed25519\"") + ";x=1"
        val headers = signed.newBuilder().set("Signature-Input", input).build()

        // When
        val result = verify(request, headers)

        // Then
        assertRejected(result, ResponseSigningReason.INVALID_PROOF, "parameter-alg")
    }

    @Test
    fun `M reject W checkResponse() {one-shot request body}`() {
        // Given
        val valid = V1TestSigner.request()
        val request = valid.newBuilder().post(ThrowingOneShotBody).build()

        // When
        val result = testedVerifier.checkResponse(request, 200, sign(valid), BODY, fakeNow)

        // Then
        assertRejected(result, ResponseSigningReason.UNSUPPORTED_REQUEST, ResponseSigningV1.REQUEST_SHAPE)
    }

    @Test
    fun `M reject W checkResponse() {request body of unknown length}`() {
        // Given
        val valid = V1TestSigner.request()
        val request = valid.newBuilder().post(ThrowingLengthBody(-1)).build()

        // When
        val result = testedVerifier.checkResponse(request, 200, sign(valid), BODY, fakeNow)

        // Then
        assertRejected(result, ResponseSigningReason.UNSUPPORTED_REQUEST, ResponseSigningV1.REQUEST_SHAPE)
    }

    @Test
    fun `M reject W checkResponse() {request body length over 1 MiB, before the body is read}`() {
        // Given
        val valid = V1TestSigner.request()
        val request = valid.newBuilder().post(ThrowingLengthBody(ResponseSigningV1.MAX_REQUEST_BYTES + 1L)).build()

        // When
        val result = testedVerifier.checkResponse(request, 200, sign(valid), BODY, fakeNow)

        // Then
        assertRejected(result, ResponseSigningReason.UNSUPPORTED_REQUEST, ResponseSigningV1.REQUEST_SHAPE)
    }

    @Test
    fun `M reject W verifySignature() {RSA leaf key}`() {
        // Given
        val request = V1TestSigner.request()
        val rsaKey = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().public

        // When
        val result = verify(request, sign(request), leafPublicKey = rsaKey)

        // Then
        assertRejected(result, ResponseSigningReason.INVALID_SIGNATURE, ResponseSigningV1.SIGNATURE_MISMATCH)
    }

    @Test
    fun `M reject W verifySignature() {P-384 leaf key}`() {
        // Given
        val request = V1TestSigner.request()
        val p384Key = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp384r1")) }
            .generateKeyPair().public

        // When
        val result = verify(request, sign(request), leafPublicKey = p384Key)

        // Then
        assertRejected(result, ResponseSigningReason.INVALID_SIGNATURE, ResponseSigningV1.SIGNATURE_MISMATCH)
    }

    @Test
    fun `M reject with the first rule W verifySignature() {RSA leaf key and changed body}`() {
        // Given
        val request = V1TestSigner.request()
        val rsaKey = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().public

        // When
        val result = verify(request, sign(request), body = BODY + ' '.code.toByte(), leafPublicKey = rsaKey)

        // Then
        assertRejected(result, ResponseSigningReason.INVALID_SIGNATURE, ResponseSigningV1.RESPONSE_DIGEST)
    }

    @Test
    fun `M reject W checkResponse() {Accept-Signature with another label or absent}`() {
        // Given
        val accept = V1TestSigner.acceptSignature()
        val requests = listOf(
            V1TestSigner.request(acceptSignature = accept.replaceFirst("feature-flags=", "sig1=")),
            V1TestSigner.request().newBuilder().removeHeader("Accept-Signature").build()
        )

        // When
        val results = requests.map { verify(it, sign(it)) }

        // Then
        results.forEach {
            assertRejected(it, ResponseSigningReason.UNSUPPORTED_REQUEST, ResponseSigningV1.ACCEPT_SIGNATURE)
        }
    }

    @Test
    fun `M reject W checkResponse() {now before the epoch}`() {
        // Given
        val request = V1TestSigner.request()
        val headers = V1TestSigner.sign(fakeKeys, fakeLeaf, fakeChain, request, BODY, 0L)

        // When
        val result = verify(request, headers, now = -1L)

        // Then
        assertRejected(result, ResponseSigningReason.EXPIRED_PROOF, ResponseSigningV1.RESPONSE_TIME)
    }

    @Test
    fun `M reject W checkResponse() {password only user info}`() {
        // Given
        val request = V1TestSigner.request().newBuilder()
            .url("https://:pass@preview.ff-cdn.datad0g.com/precompute-assignments")
            .build()

        // When
        val result = verify(request, sign(request))

        // Then
        assertRejected(result, ResponseSigningReason.UNSUPPORTED_REQUEST, ResponseSigningV1.REQUEST_SHAPE)
    }

    @Test
    fun `M accept W checkResponse() + verifySignature() {request body at the size limit}`() {
        // Given
        val request = V1TestSigner.request(body = "a".repeat(ResponseSigningV1.MAX_REQUEST_BYTES))

        // When
        val result = verify(request, sign(request))

        // Then
        assertThat(result).isInstanceOf(ResponseResult.Accepted::class.java)
    }

    @Test
    fun `M sign the parsed URL W checkResponse() {dot segments and a quote in the query}`() {
        // Given
        val request = V1TestSigner.request().newBuilder()
            .url("https://preview.ff-cdn.datad0g.com/a/./b/../precompute-assignments?q='x'")
            .build()

        // When
        val result = testedVerifier.checkResponse(request, 200, sign(request), BODY, fakeNow)

        // Then
        val base = (result as ResponseResult.Accepted).value.signatureBase
        assertThat(base).contains("\"@path\";req: /a/precompute-assignments\n")
        assertThat(base).contains("\"@query\";req: ?q=%27x%27\n")
    }

    private class ThrowingLengthBody(private val length: Long) : RequestBody() {
        override fun contentType(): MediaType? = null
        override fun contentLength(): Long = length
        override fun writeTo(sink: BufferedSink) {
            error("the body must not be read")
        }
    }

    private object ThrowingOneShotBody : RequestBody() {
        override fun contentType(): MediaType? = null
        override fun isOneShot(): Boolean = true
        override fun writeTo(sink: BufferedSink) {
            error("already consumed")
        }
    }

    private fun verify(
        request: Request,
        headers: Headers,
        body: ByteArray = BODY,
        leafPublicKey: PublicKey = fakeKeys.public,
        now: Long = fakeNow
    ): ResponseResult<ParsedProof> =
        when (val parsed = testedVerifier.checkResponse(request, 200, headers, body, now)) {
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
        private const val MAX_SAFE_INTEGER = 9_007_199_254_740_991L
        private val BODY = """{"data":{"attributes":{"flags":{}}}}""".toByteArray()
    }
}
