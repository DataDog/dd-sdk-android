/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

@file:OptIn(ExperimentalFlagsApi::class)

package com.datadog.android.flags.internal.signing

import com.datadog.android.flags.ExperimentalFlagsApi
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.Headers
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.internal.http.HttpMethod
import okio.ByteString.Companion.decodeBase64
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory

/**
 * Every response case of the shared v1 corpus (ffe-system-test-data `response-signing/v1/`) through
 * [ResponseSigningVerifier]: its RFC 9421 and chain checks. Each case must give the corpus verdict, rule code and SDK
 * reason. The cases fix the request nonce and the clock, so they run against the verifier and not through the public
 * client, which makes its own nonce and reads the device clock.
 */
internal class ResponseSigningVerifierV1ConformanceTest {

    @TestFactory
    fun `M match the corpus W verification() {v1 response cases}`(): List<DynamicTest> =
        corpus.getAsJsonArray("cases").map { it.asJsonObject }.map { case ->
            val id = case["id"].asString
            DynamicTest.dynamicTest(id) {
                // When
                val result = verification(case)

                // Then
                assertThat(mismatch(case, result)).describedAs(id).isNull()
            }
        }

    /** Null when [result] matches the corpus [case]; else what differs. */
    @Suppress("ReturnCount") // One return for each kind of difference.
    private fun mismatch(case: JsonObject, result: ResponseSigningVerifier.Verification): String? {
        if (case["expected_accept"].asBoolean) {
            val proof = result.proof ?: return "rejected: ${result.failure?.code} (rule ${result.rule})"
            val expected = case.getAsJsonObject("verified_response_headers").entrySet()
                .associate { (name, value) -> name to value.asString }
            return if (proof.responseHeaders == expected) null else "headers ${proof.responseHeaders}"
        }
        if (result.proof != null) return "accepted"
        val reason = case["sdk_reason"].asString
        if (case["platform_dependent"]?.asBoolean != true && result.failure?.code != reason) {
            return "reason ${result.failure?.code}, corpus reason $reason"
        }
        val rule = case["rejection_reason"].asString
        return if (result.rule != rule) "rule ${result.rule}, corpus rule $rule" else null
    }

    private fun verification(case: JsonObject): ResponseSigningVerifier.Verification {
        // A case anchor replaces the file anchor (root-profile cases).
        val anchor = (case["anchor_der_base64"] ?: corpus["anchor_der_base64"]).asString
        val verifier = ResponseSigningVerifier(
            ResponseSigningEnvironment(
                origin = null,
                roots = listOf(testRoot(anchor)),
                leafHost =
                    "ff-cdn." + case["site"].asString
            )
        )
        val input = case.getAsJsonObject("request")
        val output = case.getAsJsonObject("response")
        val request = Request.Builder().url(input["url"].asString)
            .headers(headers(input.getAsJsonArray("headers")))
            .method(input["method"].asString, body(input["method"].asString, input["body_base64"].asString))
            .build()
        return verifier.verification(
            request,
            output["status"].asInt,
            headers(output.getAsJsonArray("headers")),
            bytes(output["body_base64"].asString),
            case["now"].asLong
        )
    }

    private fun bytes(value: String): ByteArray = checkNotNull(value.decodeBase64()).toByteArray()

    private fun headers(values: JsonArray): Headers = Headers.Builder().apply {
        values.forEach { addUnsafeNonAscii(it.asJsonArray[0].asString, it.asJsonArray[1].asString) }
    }.build()

    private companion object {
        val corpus: JsonObject by lazy {
            val stream = checkNotNull(ResponseSigningVerifierV1ConformanceTest::class.java.classLoader)
                .getResourceAsStream("response-signing-v1/corpus.json")
            JsonParser.parseString(checkNotNull(stream).use { it.readBytes() }.toString(Charsets.UTF_8)).asJsonObject
        }
    }

    // OkHttp cannot build a GET with a body. The request-shape case tests the method, so its body is dropped.
    private fun body(method: String, base64: String): RequestBody? =
        if (HttpMethod.permitsRequestBody(method)) bytes(base64).toRequestBody(null) else null
}
