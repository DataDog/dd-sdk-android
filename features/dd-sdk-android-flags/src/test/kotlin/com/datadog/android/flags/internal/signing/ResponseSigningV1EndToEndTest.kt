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
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory

/**
 * Every response case of the shared v1 corpus (ffe-system-test-data `response-signing/v1/`) through
 * [ResponseSigningVerifier]: the RFC 9421 rules, the chain rules and the client state together, with each
 * [VerifierImplementation] of [RustTestCore]. Each case must give the corpus verdict, rule code and SDK reason.
 */
internal class ResponseSigningV1EndToEndTest {

    @TestFactory
    fun `M match the corpus W verification() {v1 response cases}`(): List<DynamicTest> =
        RustTestCore.implementations.flatMap { implementation ->
            corpus.getAsJsonArray("cases").map { it.asJsonObject }.map { case ->
                val id = case["id"].asString
                DynamicTest.dynamicTest("${implementation.name} $id") {
                    // When
                    val result = verification(case, implementation)

                    // Then
                    RustTestCore.check(id, implementation, RustTestCore.gaps(PROFILE), mismatch(case, result))
                }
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

    private fun verification(
        case: JsonObject,
        implementation: VerifierImplementation
    ): ResponseSigningVerifier.Verification {
        // A case anchor replaces the file anchor (root-profile cases).
        val anchor = (case["anchor_der_base64"] ?: corpus["anchor_der_base64"]).asString
        val verifier = ResponseSigningVerifier(
            ResponseSigningEnvironment(
                origin = null,
                roots = listOf(anchor),
                leafHost =
                    "ff-cdn." + case["site"].asString
            ),
            rust = RustTestCore.source(implementation)
        )
        val input = case.getAsJsonObject("request")
        val output = case.getAsJsonObject("response")
        val request = Request.Builder().url(input["url"].asString)
            .headers(headers(input.getAsJsonArray("headers")))
            .method(input["method"].asString, bytes(input["body_base64"].asString).toRequestBody(null))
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
        const val PROFILE = "v1"

        val corpus: JsonObject by lazy {
            val stream = checkNotNull(ResponseSigningV1EndToEndTest::class.java.classLoader)
                .getResourceAsStream("response-signing-v1/corpus.json")
            JsonParser.parseString(checkNotNull(stream).use { it.readBytes() }.toString(Charsets.UTF_8)).asJsonObject
        }
    }
}
