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
import java.security.spec.PKCS8EncodedKeySpec

/**
 * Response signing v2 verifier rules 1 to 12 of ffe-system-test-data `response-signing/v2/PROFILE.md`.
 *
 * The test signs responses with its own signature base builder and its own raw `r || s` encoder, so it does not reuse
 * SDK encoding. The key is the test-only `response-signing-chain/one-intermediate.json` credential under `root-a`.
 */
internal class ResponseSigningV2Test {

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
    fun `M accept components in any order W verification()`() {
        // Given
        val request = request()
        val covered = defaultComponents(request).reversed().map { it.replace(";req", ";req=?1") }

        // When
        val result = verify(request, sign(request, components = covered))

        // Then
        assertThat(result.failure).describedAs("rule ${result.rule}").isNull()
    }

    @Test
    fun `M reject W verification() {an unknown signature parameter}`() {
        // Given
        val request = request()

        // When
        val result = verify(request, sign(request, extraParameters = ";x-extra=:AQI=:"))

        // Then
        assertFailure(result, ResponseSigningFailureReason.INVALID_PROOF, ResponseSigningV2.PARAMETER_UNKNOWN)
    }

    @Test
    fun `M reject W verification() {a parameter on the signature member}`() {
        // Given
        val request = request()
        val signed = sign(request)
        val headers = signed.newBuilder().set("Signature", checkNotNull(signed["Signature"]) + ";p=1").build()

        // When
        val result = verify(request, headers)

        // Then
        assertFailure(result, ResponseSigningFailureReason.INVALID_PROOF, ResponseSigningV2.SIGNATURE_SYNTAX)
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
        assertFailure(result, ResponseSigningFailureReason.INVALID_PROOF, ResponseSigningV2.SIGNATURE_HIGH_S)
    }

    @Test
    fun `M ignore other labels W verification()`() {
        // Given
        val request = request()
        val headers = sign(request).newBuilder()
            .add("Signature-Input", "other=(\"@status\");created=1")
            .add("Signature", "other=:AAAA:")
            .build()

        // When
        val result = verify(request, headers)

        // Then
        assertThat(result.failure).describedAs("rule ${result.rule}").isNull()
    }

    // endregion

    // region Rule 1: required set

    @Test
    fun `M reject the request W verification() {Accept-Signature is not exactly the profile list}`() {
        // Given
        val accept = ResponseSigningV2.acceptSignature(NONCE)
        val invalid = listOf(
            accept.replace(" \"dd-client-token\";req", ""),
            accept.replace("\"dd-client-token\";req", "\"dd-client-token\";req \"dd-service\";req"),
            "$accept;created=1",
            "$accept, other=(\"@status\")"
        )

        // When
        val results = invalid.map { value -> request(acceptSignature = value).let { verify(it, sign(it)) } }

        // Then
        results.forEach {
            assertFailure(it, ResponseSigningFailureReason.UNSUPPORTED_REQUEST, ResponseSigningV2.ACCEPT_SIGNATURE)
        }
    }

    @Test
    fun `M reject W verification() {a required component is not covered}`() {
        // Given
        val request = request()
        val covered = defaultComponents(request).filter { it != "\"@query\";req" }

        // When
        val result = verify(request, sign(request, components = covered))

        // Then
        assertFailure(result, ResponseSigningFailureReason.INVALID_PROOF, ResponseSigningV2.REQUIRED_COMPONENT_MISSING)
    }

    // endregion

    // region Rule 2: allowed set

    @Test
    fun `M reject W verification() {a component outside the allowed set}`() {
        // Given
        val request = request()
        val extras = listOf("\"cache-control\"", "\"@target-uri\";req", "\"content-type\";req=?0", "\"@status\";req")

        // When
        val results = extras.map { extra ->
            verify(
                request,
                sign(
                    request,
                    components =
                        defaultComponents(request) + extra
                )
            )
        }

        // Then
        results.forEach {
            assertFailure(it, ResponseSigningFailureReason.INVALID_PROOF, ResponseSigningV2.COMPONENT_NOT_ALLOWED)
        }
    }

    @Test
    fun `M reject W verification() {a component twice}`() {
        // Given
        val request = request()

        // When
        val result = verify(request, sign(request, components = defaultComponents(request) + "\"@status\""))

        // Then
        assertFailure(result, ResponseSigningFailureReason.INVALID_PROOF, ResponseSigningV2.COMPONENT_DUPLICATE)
    }

    // endregion

    // region Rule 3: bind what you sent

    @Test
    fun `M reject W verification() {a sent request header is not covered}`() {
        // Given
        val request = request(extraHeaders = listOf("dd-assignment-token" to "fake-token", "dd-service" to "svc"))
        val covered = defaultComponents(request).filter { it != "\"dd-service\";req" }

        // When
        val result = verify(request, sign(request, components = covered))

        // Then
        assertFailure(result, ResponseSigningFailureReason.INVALID_PROOF, ResponseSigningV2.REQUEST_HEADER_NOT_COVERED)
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

    @Test
    fun `M reject W verification() {a covered header is absent}`() {
        // Given
        val request = request()

        // When
        val result = verify(request, sign(request, components = defaultComponents(request) + "\"$SELECTION_IGNORED\""))

        // Then
        assertFailure(result, ResponseSigningFailureReason.INVALID_PROOF, ResponseSigningV2.COVERED_COMPONENT_ABSENT)
    }

    // endregion

    // region Rule 5: single values only

    @Test
    fun `M reject W verification() {two field lines of a covered response header}`() {
        // Given
        val request = request()
        val headers = sign(request).newBuilder().add("content-type", "text/plain").build()

        // When
        val result = verify(request, headers)

        // Then
        assertFailure(result, ResponseSigningFailureReason.INVALID_PROOF, ResponseSigningV2.MULTIPLE_FIELD_LINES)
    }

    @Test
    fun `M reject W verification() {joined field lines of a covered response header}`() {
        // Given
        val request = request()
        val headers = sign(request, contentType = "application/json, text/plain")

        // When
        val result = verify(request, headers)

        // Then
        assertFailure(result, ResponseSigningFailureReason.INVALID_PROOF, ResponseSigningV2.COMBINED_RESPONSE_HEADER)
    }

    @Test
    fun `M reject W verification() {a covered response value is not printable ASCII}`() {
        // Given
        val request = request()

        // When
        val result = verify(request, sign(request, contentType = "application/jsön"))

        // Then
        assertFailure(result, ResponseSigningFailureReason.INVALID_PROOF, ResponseSigningV2.HEADER_VALUE_NOT_ASCII)
    }

    @Test
    fun `M reject the request W verification() {a comma or two lines in a request header}`() {
        // Given
        val comma = request(extraHeaders = listOf("dd-service" to "a,b"))
        val twice = request(extraHeaders = listOf("dd-service" to "a", "dd-service" to "b"))

        // When
        val commaResult = verify(comma, sign(comma))
        val twiceResult = verify(twice, sign(twice))

        // Then
        assertFailure(
            commaResult,
            ResponseSigningFailureReason.UNSUPPORTED_REQUEST,
            ResponseSigningV2.COMBINED_SEMANTIC_HEADER
        )
        assertFailure(
            twiceResult,
            ResponseSigningFailureReason.UNSUPPORTED_REQUEST,
            ResponseSigningV2.DUPLICATE_REQUEST_HEADER
        )
    }

    @Test
    fun `M reject the request W verification() {Content-Digest does not match the body}`() {
        // Given
        val request = request().newBuilder().header(
            "Content-Digest",
            "sha-256=:${sha(byteArrayOf(1)).toByteString().base64()}:"
        ).build()

        // When
        val result = verify(request, sign(request))

        // Then
        assertFailure(result, ResponseSigningFailureReason.UNSUPPORTED_REQUEST, ResponseSigningV2.REQUEST_DIGEST)
    }

    // endregion

    // region Rule 6: parameters

    @Test
    fun `M reject W verification() {a wrong parameter}`() {
        // Given
        val request = request()
        val cases = mapOf(
            "parameter-nonce" to Parameters(nonce = "ffeeddccbbaa99887766554433221100"),
            "parameter-tag" to Parameters(tag = "datadog.feature-flags.precomputed-assignments.v1"),
            "parameter-alg" to Parameters(alg = "ecdsa-p384-sha384"),
            "parameter-keyid" to Parameters(keyid = "0".repeat(64)),
            "parameter-created" to Parameters(created = null)
        )

        // When
        val results = cases.mapValues { (_, parameters) -> verify(request, sign(request, parameters = parameters)) }

        // Then
        results.forEach { (rule, result) -> assertFailure(result, ResponseSigningFailureReason.INVALID_PROOF, rule) }
    }

    @Test
    fun `M reject W verification() {a parameter key twice}`() {
        // Given
        val request = request()

        // When
        val result = verify(request, sign(request, extraParameters = ";alg=\"$ALG\""))

        // Then
        assertFailure(result, ResponseSigningFailureReason.INVALID_PROOF, ResponseSigningV2.SIGNATURE_INPUT_SYNTAX)
    }

    // endregion

    // region Rule 7: one signature

    @Test
    fun `M reject W verification() {two ffe signatures}`() {
        // Given
        val request = request()
        val signed = sign(request)
        val headers = signed.newBuilder().add("Signature", checkNotNull(signed["Signature"])).build()

        // When
        val result = verify(request, headers)

        // Then
        assertFailure(result, ResponseSigningFailureReason.INVALID_PROOF, ResponseSigningV2.DUPLICATE_PROOF)
    }

    @Test
    fun `M report a missing proof W verification() {no ffe signature}`() {
        // Given
        val request = request()
        val headers = sign(request).newBuilder().removeAll("Signature").removeAll("Signature-Input").build()

        // When
        val result = verify(request, headers)

        // Then
        assertFailure(result, ResponseSigningFailureReason.MISSING_PROOF, ResponseSigningV2.MISSING_PROOF)
    }

    // endregion

    // region Rules 8 to 10: v1 chain, time and client state

    @Test
    fun `M reject W verification() {a chain under another root}`() {
        // Given
        val request = request()
        val otherVerifier = ResponseSigningVerifier(listOf(root("root-b")))

        // When
        val result = otherVerifier.verification(request, 200, sign(request), BODY, now)

        // Then
        assertFailure(result, ResponseSigningFailureReason.INVALID_CERTIFICATE, ResponseSigningV2.CHAIN)
    }

    @Test
    fun `M report an expired proof W verification() {v2, root not yet valid}`() {
        // Given
        now = ROOT_A_NOT_BEFORE - 60
        val request = request()

        // When
        val result = verify(request, sign(request))

        // Then
        assertFailure(result, ResponseSigningFailureReason.EXPIRED_PROOF, ResponseSigningV2.CERTIFICATE_TIME)
    }

    @Test
    fun `M reject W verification() {expired proof}`() {
        // Given
        val request = request()

        // When
        val result = testedVerifier.verification(request, 200, sign(request), BODY, now + 300)

        // Then
        assertFailure(result, ResponseSigningFailureReason.EXPIRED_PROOF, ResponseSigningV2.RESPONSE_TIME)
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
        assertFailure(olderResult, ResponseSigningFailureReason.EXPIRED_PROOF, ResponseSigningV2.RESPONSE_TIME)
    }

    // endregion

    // region Rules 11 and 12: signature and body

    @Test
    fun `M reject W verification() {signature bytes}`() {
        // Given
        val request = request()
        val cases = listOf<Pair<String, (ByteArray) -> ByteArray>>(
            ResponseSigningV2.SIGNATURE_LENGTH to { it.copyOf(63) },
            ResponseSigningV2.SIGNATURE_ENCODING to { it.copyOf(32) + ByteArray(32) },
            ResponseSigningV2.SIGNATURE_ENCODING to { unsigned(P256_N) + it.copyOfRange(32, 64) },
            ResponseSigningV2.SIGNATURE_MISMATCH to { it.copyOf().also { raw -> raw[5] = (raw[5] + 1).toByte() } }
        )

        // When
        val results = cases.map { (rule, change) -> rule to verify(request, sign(request, signature = change)) }

        // Then
        results.forEach { (rule, result) -> assertThat(result.rule).isEqualTo(rule) }
    }

    @Test
    fun `M reject W verification() {body changed}`() {
        // Given
        val request = request()

        // When
        val result = testedVerifier.verification(request, 200, sign(request), BODY + ' '.code.toByte(), now)

        // Then
        assertFailure(result, ResponseSigningFailureReason.INVALID_SIGNATURE, ResponseSigningV2.RESPONSE_DIGEST)
    }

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
        val prepared = ResponseSigningV2.prepare(original, NONCE)

        // Then
        assertThat(prepared.header("Accept-Signature")).isEqualTo(ResponseSigningV2.acceptSignature(NONCE))
        assertThat(
            prepared.header("Content-Digest")
        ).isEqualTo("sha-256=:${sha(REQUEST_BODY).toByteString().base64()}:")
        assertThat(ResponseSigningV2.signedRequest(prepared).nonce).isEqualTo(NONCE)
        assertThat(ResponseSigningV2.isV2(prepared)).isTrue()
        assertThat(ResponseSigningV2.isV2(original)).isFalse()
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
    fun `M share the unverified scope W scope() {v2 request}`() {
        // Given
        val original = baseRequest().build()

        // When
        val scope = ResponseSigningVerifier.scope(ResponseSigningV2.prepare(original, NONCE))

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
        val tag: String = ResponseSigningV2.TAG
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

    private fun request(
        acceptSignature: String = ResponseSigningV2.acceptSignature(NONCE),
        extraHeaders: List<Pair<String, String>> = emptyList()
    ): Request {
        val builder = baseRequest()
        extraHeaders.forEach { (name, value) -> builder.addHeader(name, value) }
        return builder
            .header("Accept-Signature", acceptSignature)
            .header("Content-Digest", "sha-256=:${sha(REQUEST_BODY).toByteString().base64()}:")
            .build()
    }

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
        extraParameters: String = "",
        contentType: String = "application/json",
        extraResponseHeaders: List<Pair<String, String>> = emptyList(),
        signature: (ByteArray) -> ByteArray = { it }
    ): Headers {
        val credential = chainResource("one-intermediate.json")
        val leaf = credential["certificate_der_base64"].asString
        val chain = credential.getAsJsonArray("intermediates_der_base64").joinToString(",") { it.asString }
        val response = linkedMapOf(
            "content-type" to contentType,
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
            ";nonce=\"${parameters.nonce}\";keyid=\"$keyid\";alg=\"${parameters.alg}\";tag=\"${parameters.tag}\"" +
            extraParameters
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
            // The base holds the serialized form: `;req=?1` is serialized as `;req`.
            "${component.replace(";req=?1", ";req")}: $value"
        } + "\"@signature-params\": ${signatureParams.replace(";req=?1", ";req")}"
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

    private fun root(name: String = "root-a"): String =
        chainBytes("$name.pem").toString(Charsets.US_ASCII).lines()
            .filter { it.isNotBlank() && !it.startsWith("-----") }.joinToString("")

    private fun chainResource(name: String): JsonObject =
        JsonParser.parseString(chainBytes(name).toString(Charsets.UTF_8)).asJsonObject

    private fun chainBytes(name: String): ByteArray = checkNotNull(javaClass.classLoader)
        .getResourceAsStream("response-signing-chain/$name").let { checkNotNull(it) }.use { it.readBytes() }

    private fun bytes(value: String): ByteArray = checkNotNull(value.decodeBase64()).toByteArray()

    private fun sha(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    companion object {
        private const val NONCE = "00112233445566778899aabbccddeeff"

        // notBefore of response-signing-chain/root-a.pem: 2026-11-18T04:20:19Z.
        private const val ROOT_A_NOT_BEFORE = 1794975619L
        private const val ALG = "ecdsa-p256-sha256"
        private const val SELECTION_IGNORED = "dd-flag-selection-ignored"
        private const val MINIMUM_LEAF = "x-datadog-feature-flags-minimum-leaf-not-before"
        private val BODY = """{"data":{"attributes":{"flags":{}}}}""".toByteArray()
        private val REQUEST_BODY = """{"subject":{"id":"fake-user"}}""".toByteArray()
        private val P256_N = BigInteger("ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551", 16)
    }
}
