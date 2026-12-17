/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing.rfc9421

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.Headers
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.internal.http.HttpMethod
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.decodeHex
import okio.ByteString.Companion.toByteString
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import java.security.KeyFactory
import java.security.PublicKey
import java.security.spec.X509EncodedKeySpec

/**
 * Response signing v1 conformance: every response case of the shared corpus, fetched from ffe-system-test-data at the
 * pin in `ci/feature-flags-precomputed-fixtures.json`.
 *
 * [ResponseSigningV1] does not run the chain rules (corpus step 9). The test gives [ResponseSigningV1.verifySignature]
 * the public key of the leaf in the response. A case that breaks a chain rule must pass every other rule, so
 * [ResponseSigningV1] accepts it.
 */
internal class ResponseSigningV1ConformanceTest {

    @TestFactory
    fun `M match the corpus W checkResponse() + verifySignature() {corpus response cases}`(): List<DynamicTest> =
        cases.map { case ->
            DynamicTest.dynamicTest(case["id"].asString) {
                // Given
                val response = case.getAsJsonObject("response")
                val headers = headers(response.getAsJsonArray("headers"))

                val testedVerifier = ResponseSigningV1()

                // When
                val parsed = testedVerifier.checkResponse(
                    request(case.getAsJsonObject("request")),
                    response["status"].asInt,
                    headers,
                    bytes(response["body_base64"].asString),
                    case["now"].asLong
                )
                val result = when (parsed) {
                    is ResponseResult.Accepted -> testedVerifier.verifySignature(parsed.value, leafPublicKey(headers))
                    is ResponseResult.Rejected -> parsed
                }

                // Then
                assertThat(mismatch(case, result)).describedAs(case["id"].asString).isNull()
            }
        }

    @Test
    fun `M count the chain cases W corpus load {cases outside this verifier}`() {
        // When
        val chainCases = cases.count { it.rule() in CHAIN_RULES }

        // Then
        assertThat(cases).hasSize(CORPUS_CASES)
        assertThat(chainCases).isEqualTo(CHAIN_CASES)
    }

    @Test
    fun `M build the corpus signature base W checkResponse() {accepted cases}`() {
        // Given
        val accepted = cases.filter { it["expected_accept"].asBoolean }

        // When
        val bases = accepted.associate { case ->
            val response = case.getAsJsonObject("response")
            val parsed = ResponseSigningV1().checkResponse(
                request(case.getAsJsonObject("request")),
                response["status"].asInt,
                headers(response.getAsJsonArray("headers")),
                bytes(response["body_base64"].asString),
                case["now"].asLong
            )
            case["id"].asString to (parsed as? ResponseResult.Accepted)?.value?.signatureBase
        }

        // Then
        assertThat(accepted).isNotEmpty
        accepted.forEach { case ->
            assertThat(bases[case["id"].asString]).describedAs(case["id"].asString)
                .isEqualTo(case["signature_base"].asString)
        }
    }

    /** Null when [result] matches the corpus [case]; else what differs. */
    @Suppress("ReturnCount") // One return for each kind of difference.
    private fun mismatch(case: JsonObject, result: ResponseResult<ParsedProof>): String? {
        val rule = case.rule()
        if (rule in CHAIN_RULES) {
            return (result as? ResponseResult.Rejected)?.let { "chain case rejected by rule ${it.rule}" }
        }
        if (case["expected_accept"].asBoolean) {
            val verified = (result as? ResponseResult.Accepted)?.value
                ?: return "rejected: rule ${(result as ResponseResult.Rejected).rule}"
            val expected = case.getAsJsonObject("verified_response_headers").entrySet()
                .associate { (name, value) -> name to value.asString }
            return if (verified.coveredHeaders == expected) null else "headers ${verified.coveredHeaders}"
        }
        val rejected = result as? ResponseResult.Rejected ?: return "accepted"
        val reason = case["sdk_reason"].asString
        if (case["platform_dependent"]?.asBoolean != true && rejected.reason.code != reason) {
            return "reason ${rejected.reason.code}, corpus reason $reason"
        }
        // OkHttp keeps repeated field lines apart, so the informative rule codes also match.
        return if (rejected.rule != rule) "rule ${rejected.rule}, corpus rule $rule" else null
    }

    private fun JsonObject.rule(): String? = get("rejection_reason")?.takeUnless { it.isJsonNull }?.asString

    private fun request(json: JsonObject): Request = Request.Builder()
        .url(json["url"].asString)
        .method(json["method"].asString, body(json["method"].asString, json["body_base64"].asString))
        .headers(headers(json.getAsJsonArray("headers")))
        .build()

    private fun headers(json: JsonArray): Headers = Headers.Builder().apply {
        json.forEach { addUnsafeNonAscii(it.asJsonArray[0].asString, it.asJsonArray[1].asString) }
    }.build()

    private fun bytes(value: String): ByteArray = checkNotNull(value.decodeBase64()).toByteArray()

    /**
     * The P-256 SubjectPublicKeyInfo inside the leaf DER. The test does not parse the certificate: some corpus leaves
     * are valid for the profile but not for the JCA parser. A case without a leaf key gets an unrelated key; it fails
     * before the signature check.
     */
    private fun leafPublicKey(headers: Headers): PublicKey {
        val leaf = headers.values(V1TestSigner.PREFIX + "signing-certificate").singleOrNull()
            ?.decodeBase64()?.toByteArray()
        val start = leaf?.toByteString()?.indexOf(P256_SPKI_PREFIX) ?: -1
        if (leaf == null || start < 0 || start + P256_SPKI_SIZE > leaf.size) return unrelatedKey
        val spki = leaf.copyOfRange(start, start + P256_SPKI_SIZE)
        return KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(spki))
    }

    // OkHttp cannot build a GET with a body. The request-shape case tests the method, so its body is dropped.
    private fun body(method: String, base64: String): RequestBody? =
        if (HttpMethod.permitsRequestBody(method)) bytes(base64).toRequestBody(null) else null

    companion object {
        private const val CORPUS_CASES = 278
        private const val CHAIN_CASES = 43
        private const val P256_SPKI_SIZE = 91
        private val P256_SPKI_PREFIX = "3059301306072a8648ce3d020106082a8648ce3d030107034200".decodeHex()
        private val unrelatedKey: PublicKey by lazy { V1TestSigner.keyPair().public }

        /** Corpus step 9: the chain and certificate rules, outside [ResponseSigningV1]. */
        private val CHAIN_RULES = setOf(
            "chain-root",
            "chain-link",
            "chain-name",
            "key-identifier",
            "certificate-encoding",
            "critical-extension",
            "unsupported-constraint",
            "leaf-basic-constraints",
            "leaf-eku",
            "leaf-lifetime",
            "intermediate-basic-constraints",
            "intermediate-path-length",
            "intermediate-eku",
            "root-eku",
            "name-constraints",
            "name-constraints-permitted",
            "leaf-san",
            "leaf-site-host",
            "certificate-serial",
            "certificate-time"
        )

        private val cases: List<JsonObject> by lazy {
            val stream = checkNotNull(ResponseSigningV1ConformanceTest::class.java.classLoader)
                .getResourceAsStream("response-signing-v1/corpus.json")
            JsonParser.parseString(checkNotNull(stream).use { it.readBytes() }.toString(Charsets.UTF_8)).asJsonObject
                .getAsJsonArray("cases").map { it.asJsonObject }
        }
    }
}
