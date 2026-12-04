/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

@file:OptIn(ExperimentalFlagsApi::class)

package com.datadog.android.flags.internal.signing

import com.datadog.android.flags.ExperimentalFlagsApi
import com.datadog.android.flags.ResponseSigningFailureReason
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.Headers
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.toByteString
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.math.BigInteger
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec

/**
 * Response signing v1 verifier rules 1 to 12 of the ffe-system-test-data response-signing `PROFILE.md`.
 *
 * The test signs responses with its own signature base builder and its own raw `r || s` encoder, so it does not reuse
 * SDK encoding. The key is the test-only `response-signing-chain/one-intermediate.json` credential under `root-a`.
 */
internal class ResponseSigningV1Test {

    private lateinit var testedVerifier: ResponseSigningVerifier
    private lateinit var store: InMemoryMinimumNotBeforeStore
    private var now = 0L

    @BeforeEach
    fun `set up`() {
        store = InMemoryMinimumNotBeforeStore()
        testedVerifier = ResponseSigningVerifier(listOf(root()), store)
        now = chainResource("manifest.json")["now"].asLong
    }

    // region Accepted responses

    @Test
    fun `M accept a signed response W verification()`() {
        // Given
        val request = request()

        // When
        val result = verify(request, sign(request))

        // Then
        val proof = checkNotNull(result.proof) { "rule ${result.rule}" }
        assertThat(proof.issuedAt).isEqualTo(now)
        assertThat(proof.expiresAt).isEqualTo(now + 300)
        assertThat(proof.scope).isEqualTo(ResponseSigningVerifier.scope(request))
        assertThat(proof.responseHeaders).isEmpty()
    }

    @Test
    fun `M fail closed without a fallback W verification() {RUST, no Rust core}`() {
        // Given
        val request = request()
        testedVerifier = ResponseSigningVerifier(listOf(root()), store, rust = { null })

        // When
        val result = verify(request, sign(request))

        // Then
        assertFailure(result, ResponseSigningFailureReason.UNAVAILABLE_CRYPTO, ResponseSigningV1.CRYPTO_PROVIDER)
        assertThat(result.proof).isNull()
    }

    @Test
    fun `M reject a high-S signature W verification()`() {
        // Given
        val request = request()
        val headers = sign(
            request,
            signature = { raw -> raw.copyOf(32) + unsigned(P256_N - BigInteger(1, raw.copyOfRange(32, 64))) }
        )

        // When
        val result = verify(request, headers)

        // Then
        assertFailure(result, ResponseSigningFailureReason.INVALID_PROOF, ResponseSigningV1.SIGNATURE_HIGH_S)
    }

    // endregion

    // region Rule 1: required set

    @Test
    fun `M reject the request W verification() {Accept-Signature has another member}`() {
        // Given
        val request = request(acceptSignature = ResponseSigningV1.acceptSignature(NONCE) + ", other=(\"@status\")")

        // When
        val result = verify(request, sign(request))

        // Then
        assertFailure(result, ResponseSigningFailureReason.UNSUPPORTED_REQUEST, ResponseSigningV1.ACCEPT_SIGNATURE)
    }

    // endregion

    // region Rule 4: bind what you act on

    @Test
    fun `M act on covered headers only W verification()`() {
        // Given
        val request = request()
        val response = listOf(SELECTION_IGNORED to "unknown-flag", MINIMUM_LEAF to "1")
        val uncovered = sign(request, extraResponseHeaders = response)
        val covered = sign(
            request,
            components = defaultComponents(request) + "\"$SELECTION_IGNORED\"" + "\"$MINIMUM_LEAF\"",
            extraResponseHeaders = response
        )

        // When
        val uncoveredProof = checkNotNull(verify(request, uncovered).proof)
        val floorAfterUncovered = store.get(uncoveredProof.anchorId)
        val coveredProof = checkNotNull(verify(request, covered).proof)

        // Then
        assertThat(uncoveredProof.responseHeaders).isEmpty()
        assertThat(floorAfterUncovered).isNull()
        assertThat(coveredProof.responseHeaders)
            .isEqualTo(mapOf(SELECTION_IGNORED to "unknown-flag", MINIMUM_LEAF to "1"))
        assertThat(store.get(coveredProof.anchorId)).isEqualTo(1L)
    }

    // endregion

    // region Rules 8 to 10: v1 chain, time and client state

    @Test
    fun `M report an expired proof W verification() {root not yet valid}`() {
        // Given
        now = rootNotBefore() - 60
        val request = request()

        // When
        val result = verify(request, sign(request))

        // Then
        assertFailure(result, ResponseSigningFailureReason.EXPIRED_PROOF, ResponseSigningV1.CERTIFICATE_TIME)
    }

    @Test
    fun `M raise the high-water mark W verification() {newer response, then an older one}`() {
        // Given
        val request = request()
        val newer = sign(request, parameters = Parameters(created = now + 30, expires = now + 330))
        val older = sign(request, parameters = Parameters(created = now - 280, expires = now + 20))

        // When
        val newerResult = verify(request, newer)
        val olderResult = verify(request, older)

        // Then
        assertThat(newerResult.failure).isNull()
        assertFailure(olderResult, ResponseSigningFailureReason.EXPIRED_PROOF, ResponseSigningV1.RESPONSE_TIME)
    }

    @Test
    fun `M verify only on the table origin W verification() {verifier for one endpoint origin}`() {
        // Given
        val request = request()
        val headers = sign(request)
        val staging = ResponseSigningVerifier(listOf(root()), origin = ResponseSigningTrustRoots.STAGING.origin)
        val other = ResponseSigningVerifier(listOf(root()), origin = "https://proxy.example.com")

        // When
        val accepted = staging.verification(request, 200, headers, BODY, now)
        val rejected = other.verification(request, 200, headers, BODY, now)

        // Then
        assertThat(accepted.failure).isNull()
        assertThat(rejected.failure).isEqualTo(ResponseSigningFailureReason.MISSING_ANCHOR)
    }

    // endregion

    // region Rules 11 and 12: signature and body

    @Test
    fun `M reject W verification() {body larger than the limit}`() {
        // Given
        val request = request()
        val body = ByteArray(ResponseSigningVerifier.MAX_RESPONSE_BYTES + 1)

        // When
        val result = testedVerifier.verification(request, 200, sign(request), body, now)

        // Then
        assertThat(result.failure).isEqualTo(ResponseSigningFailureReason.RESPONSE_TOO_LARGE)
    }

    // endregion

    // region Request

    @Test
    fun `M send Accept-Signature and Content-Digest W prepare()`() {
        // Given
        val original = baseRequest().build()

        // When
        val prepared = ResponseSigningV1.prepare(original, NONCE)

        // Then
        assertThat(prepared.header("Accept-Signature")).isEqualTo(ResponseSigningV1.acceptSignature(NONCE))
        assertThat(
            prepared.header("Content-Digest")
        ).isEqualTo("sha-256=:${sha(REQUEST_BODY).toByteString().base64()}:")
        assertThat(ResponseSigningV1.signedRequest(prepared).nonce).isEqualTo(NONCE)
    }

    @Test
    fun `M build the exact x-dd-feature-flags-signing value W signingHeaderValue() {staging root}`() {
        // When
        val value = ResponseSigningTrustRoots.signingHeaderValue(ResponseSigningTrustRoots.STAGING.roots)

        // Then
        assertThat(value).isEqualTo("profiles=(\"ffe-v1\"), anchors=(:$STAGING_PIN:)")
    }

    @Test
    fun `M list one pin per root in pin order W signingHeaderValue() {two roots}`() {
        // When
        val value = ResponseSigningTrustRoots.signingHeaderValue(
            listOf(root(), ResponseSigningTrustRoots.STAGING_ROOT)
        )

        // Then
        val testPin = checkNotNull(ResponseSigningTrustRoots.anchorPin(root()))
        assertThat(value).isEqualTo("profiles=(\"ffe-v1\"), anchors=(:$testPin: :$STAGING_PIN:)")
    }

    @Test
    fun `M send x-dd-feature-flags-signing as an unbound header W prepare() {signing hint}`() {
        // Given
        val original = baseRequest().build()
        val hint = ResponseSigningTrustRoots.signingHeaderValue(listOf(root()))

        // When
        val prepared = ResponseSigningV1.prepare(original, NONCE, hint)
        val proof = verify(prepared, sign(prepared)).proof

        // Then
        assertThat(prepared.header(ResponseSigningTrustRoots.SIGNING_HEADER)).isEqualTo(hint)
        assertThat(ResponseSigningV1.prepare(original, NONCE).header(ResponseSigningTrustRoots.SIGNING_HEADER)).isNull()
        assertThat(ResponseSigningV1.signedRequest(prepared).nonce).isEqualTo(NONCE)
        assertThat(checkNotNull(proof).anchorPin).isEqualTo(ResponseSigningTrustRoots.anchorPin(root()))
    }

    @Test
    fun `M match only the same request W matchesRequest()`() {
        // Given
        val prepared = request()
        val changed = prepared.newBuilder().header("dd-service", "other").build()

        // When / Then
        assertThat(ResponseSigningVerifier.matchesRequest(prepared, prepared.newBuilder().build())).isTrue()
        assertThat(ResponseSigningVerifier.matchesRequest(prepared, changed)).isFalse()
    }

    @Test
    fun `M share the unverified scope W scope() {signed request}`() {
        // Given
        val original = baseRequest().build()

        // When
        val scope = ResponseSigningVerifier.scope(ResponseSigningV1.prepare(original, NONCE))

        // Then
        assertThat(scope).isEqualTo(ResponseSigningVerifier.unverifiedScope(original))
    }

    // endregion

    private class Parameters(
        val created: Long? = Long.MIN_VALUE,
        val expires: Long? = Long.MIN_VALUE,
        val nonce: String = NONCE,
        val keyid: String? = null,
        val alg: String = ALG,
        val tag: String = ResponseSigningV1.TAG
    )

    private fun verify(request: Request, headers: Headers): ResponseSigningVerifier.Verification =
        testedVerifier.verification(request, 200, headers, BODY, now)

    private fun assertFailure(
        result: ResponseSigningVerifier.Verification,
        reason: ResponseSigningFailureReason,
        rule: String
    ) {
        assertThat(result.rule).isEqualTo(rule)
        assertThat(result.failure).isEqualTo(reason)
    }

    private fun baseRequest(): Request.Builder = Request.Builder()
        .url("https://preview.ff-cdn.datad0g.com/precompute-assignments")
        .header("dd-client-token", "fake-client-token")
        .header("content-type", "application/vnd.api+json")
        .header("x-dd-feature-flags-capabilities", "a,b")
        .post(REQUEST_BODY.toRequestBody(null))

    private fun request(acceptSignature: String = ResponseSigningV1.acceptSignature(NONCE)): Request =
        baseRequest()
            .header("Accept-Signature", acceptSignature)
            .header("Content-Digest", "sha-256=:${sha(REQUEST_BODY).toByteString().base64()}:")
            .build()

    /** The profile required set, then each sent request header of the allowed set. */
    private fun defaultComponents(request: Request): List<String> = listOf(
        "\"@status\"",
        "\"content-type\"",
        "\"x-datadog-feature-flags-content-digest\"",
        "\"x-datadog-feature-flags-signing-certificate\"",
        "\"x-datadog-feature-flags-signing-chain\"",
        "\"@method\";req",
        "\"@authority\";req",
        "\"@path\";req",
        "\"@query\";req",
        "\"content-digest\";req",
        "\"dd-client-token\";req"
    ) + listOf("content-type", "dd-assignment-token", "dd-service", "x-dd-feature-flags-capabilities")
        .filter { request.header(it) != null }
        .map { "\"$it\";req" }

    @Suppress("LongParameterList")
    private fun sign(
        request: Request,
        components: List<String> = defaultComponents(request),
        parameters: Parameters = Parameters(),
        extraResponseHeaders: List<Pair<String, String>> = emptyList(),
        signature: (ByteArray) -> ByteArray = { it }
    ): Headers {
        val credential = chainResource("one-intermediate.json")
        val leaf = credential["certificate_der_base64"].asString
        val chain = credential.getAsJsonArray("intermediates_der_base64").joinToString(",") { it.asString }
        val response = linkedMapOf(
            "content-type" to "application/json",
            "x-datadog-feature-flags-content-digest" to "sha-256=:${sha(BODY).toByteString().base64()}:",
            "x-datadog-feature-flags-signing-certificate" to leaf,
            "x-datadog-feature-flags-signing-chain" to chain
        ) + extraResponseHeaders
        val keyid = parameters.keyid ?: sha(bytes(leaf)).toByteString().hex()
        val created = parameters.created.takeIf { it != Long.MIN_VALUE } ?: now
        val expires = parameters.expires.takeIf { it != Long.MIN_VALUE } ?: (now + 300)
        val signatureParams = "(" + components.joinToString(" ") + ")" +
            (if (parameters.created != null) ";created=$created" else "") +
            (if (parameters.expires != null) ";expires=$expires" else "") +
            ";nonce=\"${parameters.nonce}\";keyid=\"$keyid\";alg=\"${parameters.alg}\";tag=\"${parameters.tag}\""
        val base = components.map { component ->
            val name = component.substringAfter('"').substringBefore('"')
            val value = when {
                name == "@status" -> "200"
                name == "@method" -> request.method
                name == "@authority" -> request.url.host
                name == "@path" -> request.url.encodedPath
                name == "@query" -> "?" + (request.url.encodedQuery ?: "")
                ";req" in component -> request.header(name)
                else -> response[name]
            }
            "$component: $value"
        } + "\"@signature-params\": $signatureParams"
        val key = KeyFactory.getInstance("EC")
            .generatePrivate(PKCS8EncodedKeySpec(bytes(credential["private_key_pkcs8_der_base64"].asString)))
        val raw = signature(raw(sign(key, base.joinToString("\n").toByteArray(Charsets.US_ASCII))))
        return Headers.Builder().apply {
            response.forEach { (name, value) -> addUnsafeNonAscii(name, value) }
            add("Signature-Input", "ffe=$signatureParams")
            add("Signature", "ffe=:${raw.toByteString().base64()}:")
        }.build()
    }

    private fun sign(key: PrivateKey, base: ByteArray): ByteArray = Signature.getInstance("SHA256withECDSA").apply {
        initSign(key)
        update(base)
    }.sign()

    /** DER `SEQUENCE { INTEGER r, INTEGER s }` to raw low-s `r || s`. */
    private fun raw(der: ByteArray): ByteArray {
        val rLength = der[3].toInt()
        val r = BigInteger(der.copyOfRange(4, 4 + rLength))
        val s = BigInteger(der.copyOfRange(6 + rLength, der.size))
        return unsigned(r) + unsigned(if (s > P256_N.shiftRight(1)) P256_N - s else s)
    }

    private fun unsigned(value: BigInteger): ByteArray {
        val bytes = value.toByteArray().dropWhile { it == 0.toByte() }.toByteArray()
        return ByteArray(32 - bytes.size) + bytes
    }

    private fun root(): String =
        chainBytes("root-a.pem").toString(Charsets.US_ASCII).lines()
            .filter { it.isNotBlank() && !it.startsWith("-----") }.joinToString("")

    private fun rootNotBefore(): Long = (
        CertificateFactory.getInstance("X.509").generateCertificate(chainBytes("root-a.pem").inputStream())
            as X509Certificate
        ).notBefore.time / 1000

    private fun chainResource(name: String): JsonObject =
        JsonParser.parseString(chainBytes(name).toString(Charsets.UTF_8)).asJsonObject

    private fun chainBytes(name: String): ByteArray = checkNotNull(javaClass.classLoader)
        .getResourceAsStream("response-signing-chain/$name").let { checkNotNull(it) }.use { it.readBytes() }

    private fun bytes(value: String): ByteArray = checkNotNull(value.decodeBase64()).toByteArray()

    private fun sha(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    companion object {
        private const val NONCE = "00112233445566778899aabbccddeeff"

        // Base64 SHA-256 of the DER SubjectPublicKeyInfo of the staging root, from openssl.
        private const val STAGING_PIN = "3ujO5rUEw4vgI4KKr00NYc9q4ZJJszrtzCNUt9HQzQc="

        private const val ALG = "ecdsa-p256-sha256"
        private const val SELECTION_IGNORED = "dd-flag-selection-ignored"
        private const val MINIMUM_LEAF = "x-datadog-feature-flags-minimum-leaf-not-before"
        private val BODY = """{"data":{"attributes":{"flags":{}}}}""".toByteArray()
        private val REQUEST_BODY = """{"subject":{"id":"fake-user"}}""".toByteArray()
        private val P256_N = BigInteger("ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551", 16)
    }
}
