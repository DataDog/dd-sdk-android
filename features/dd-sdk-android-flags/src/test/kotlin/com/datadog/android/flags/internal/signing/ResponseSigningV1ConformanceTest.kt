/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

@file:OptIn(ExperimentalFlagsApi::class)

package com.datadog.android.flags.internal.signing

import com.datadog.android.flags.ExperimentalFlagsApi
import com.datadog.android.flags.VerifierImplementation
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.Headers
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.ByteString.Companion.decodeBase64
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

/**
 * Response signing v1 conformance: every response case of the shared corpus, fetched from ffe-system-test-data
 * the response-signing corpus at the pin in `ci/feature-flags-precomputed-fixtures.json`.
 *
 * The corpus `sdk_reason` is normative. A `platform_dependent` case must only reject. The Android verifier reports one
 * rule code for every v1 chain rule, so the test compares the rule code only outside the v1 chain rules.
 */
internal class ResponseSigningV1ConformanceTest {

    @TestFactory
    fun `M match the corpus W verification() {corpus response cases}`(): List<DynamicTest> =
        RustTestCore.implementations.flatMap { implementation -> tests(implementation) }

    private fun tests(implementation: VerifierImplementation): List<DynamicTest> =
        corpus.getAsJsonArray("cases").map { it.asJsonObject }.map { case ->
            DynamicTest.dynamicTest("${implementation.name} " + case["id"].asString) {
                // Given
                val anchor = case["anchor_der_base64"]?.asString ?: corpus["anchor_der_base64"].asString
                val testedVerifier = ResponseSigningVerifier(
                    listOf(anchor),
                    leafHost = "ff-cdn." + case["site"].asString,
                    rust = RustTestCore.source(implementation)
                )
                val request = request(case.getAsJsonObject("request"))
                val response = case.getAsJsonObject("response")

                // When
                val result = testedVerifier.verification(
                    request,
                    response["status"].asInt,
                    headers(response.getAsJsonArray("headers")),
                    bytes(response["body_base64"].asString),
                    case["now"].asLong
                )

                // Then
                RustTestCore.check(case["id"].asString, implementation, RustTestCore.gaps("v1"), mismatch(case, result))
            }
        }

    /** Null when [result] matches the corpus [case]; else what differs. */
    @Suppress("ReturnCount") // One return for each kind of difference.
    private fun mismatch(case: JsonObject, result: ResponseSigningVerifier.Verification): String? {
        val got = "reason ${result.failure?.code}, rule ${result.rule}"
        val override = PROFILE_OVERRIDES[case["id"].asString]
        if (override != null) return if (result.rule == override) null else "$got, override $override"
        if (case["expected_accept"].asBoolean) {
            val proof = result.proof ?: return "rejected: $got"
            val expected = case.getAsJsonObject("verified_response_headers").entrySet()
                .associate { (name, value) -> name to value.asString }
            return if (proof.responseHeaders == expected) null else "headers ${proof.responseHeaders}"
        }
        if (result.proof != null) return "accepted"
        val reason = case["sdk_reason"].asString
        if (case["platform_dependent"]?.asBoolean != true && result.failure?.code != reason) {
            return "$got, corpus reason $reason"
        }
        // OkHttp keeps repeated field lines apart, so the informative rule codes also match.
        val rule = case["rejection_reason"].asString
        return if (result.rule != ResponseSigningV1.CHAIN && result.rule != rule) "$got, corpus rule $rule" else null
    }

    @Test
    fun `M build the corpus signature base W verification() {accepted cases}`() {
        // Given
        val accepted = corpus.getAsJsonArray("cases").map { it.asJsonObject }
            .filter { it["expected_accept"].asBoolean }

        // When
        val bases = accepted.associate { case ->
            val response = case.getAsJsonObject("response")
            case["id"].asString to ResponseSigningV1(ResponseSigningVerifier(emptyList())).signatureBase(
                request(case.getAsJsonObject("request")),
                response["status"].asInt,
                headers(response.getAsJsonArray("headers"))
            )
        }

        // Then
        assertThat(accepted).isNotEmpty
        accepted.forEach { case ->
            assertThat(bases[case["id"].asString]).describedAs(case["id"].asString)
                .isEqualTo(case["signature_base"].asString)
        }
    }

    @Test
    fun `M send the corpus Accept-Signature W acceptSignature()`() {
        // Given
        val valid = corpus.getAsJsonArray("cases").map {
            it.asJsonObject
        }.first { it["id"].asString == "valid-current" }
        val sent = valid.getAsJsonObject("request").getAsJsonArray("headers").map { it.asJsonArray }
            .first { it[0].asString == "accept-signature" }[1].asString
        val nonce = Regex("nonce=\"([0-9a-f]{32})\"").find(sent)?.groupValues?.get(1)

        // When
        val value = ResponseSigningV1.acceptSignature(checkNotNull(nonce))

        // Then
        assertThat(value).isEqualTo(sent)
    }

    private fun request(json: JsonObject): Request {
        val builder = Request.Builder()
            .url(json["url"].asString)
            .method(json["method"].asString, bytes(json["body_base64"].asString).toRequestBody(null))
        builder.headers(headers(json.getAsJsonArray("headers")))
        return builder.build()
    }

    private fun headers(json: JsonArray): Headers = Headers.Builder().apply {
        json.forEach { addUnsafeNonAscii(it.asJsonArray[0].asString, it.asJsonArray[1].asString) }
    }.build()

    private fun bytes(value: String): ByteArray = checkNotNull(value.decodeBase64()).toByteArray()

    companion object {
        /**
         * Rules that the red team asked for after this corpus pin, each with the rule code that the SDK now reports.
         * Remove an entry when the pinned corpus has the rule.
         */
        private val PROFILE_OVERRIDES = emptyMap<String, String>()

        private val corpus: JsonObject by lazy {
            val stream = checkNotNull(ResponseSigningV1ConformanceTest::class.java.classLoader)
                .getResourceAsStream("response-signing-v1/corpus.json")
            JsonParser.parseString(checkNotNull(stream).use { it.readBytes() }.toString(Charsets.UTF_8)).asJsonObject
        }
    }
}
