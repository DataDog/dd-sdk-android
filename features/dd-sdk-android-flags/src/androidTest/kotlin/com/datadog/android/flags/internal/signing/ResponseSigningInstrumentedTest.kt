/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

@file:OptIn(ExperimentalFlagsApi::class)

package com.datadog.android.flags.internal.signing

import androidx.test.platform.app.InstrumentationRegistry
import com.datadog.android.flags.ExperimentalFlagsApi
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.Headers
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Exercise the shared contract with Android's actual EC key and signature providers. */
internal class ResponseSigningInstrumentedTest {
    @Test
    fun mustMatchCentralCorpus_whenVerifyingOnAndroid() {
        // Given
        val manifest = json(asset("response-signing-v1/manifest.json"))
        assertEquals(1, manifest["schema_version"].asInt)
        val metadata = manifest.getAsJsonObject("files").getAsJsonObject("corpus.json")
        val raw = asset("response-signing-v1/corpus.json")
        assertEquals(metadata["sha256"].asString, raw.toByteString().sha256().hex())
        val corpus = json(raw)
        val cases = corpus.getAsJsonArray("cases")
        assertEquals(metadata["response_cases"].asInt, cases.size())
        assertEquals(metadata["accepted"].asInt, cases.count { it.asJsonObject["expected_accept"].asBoolean })
        // When / Then
        assertCorpus(corpus)
    }

    @Test
    fun mustMatchCentralCorpusWithKnownRustGaps_whenVerifyingWithRustOnAndroid() {
        // Given
        val core = checkNotNull(RustChainVerifier.instance) { "The Rust core does not load on this device ABI" }
        val corpus = json(asset("response-signing-v1/corpus.json"))
        val gaps = json(asset("response-signing-rust-gaps.json")).getAsJsonObject("v1").keySet()

        // When / Then
        corpus.getAsJsonArray("cases").forEach { entry ->
            val vector = entry.asJsonObject
            val id = vector["id"].asString
            val anchor = (vector["anchor_der_base64"] ?: corpus["anchor_der_base64"]).asString
            val result = verification(ResponseSigningVerifier(listOf(anchor), rust = { core }), vector)
            val expectedAccept = vector["expected_accept"].asBoolean
            val matches = if (expectedAccept) {
                result.proof != null
            } else {
                result.proof == null && (
                    vector["platform_dependent"]?.asBoolean == true ||
                        vector["sdk_reason"].asString == result.failure?.code
                    )
            }
            // A known gap must still diverge; every other case must match.
            assertEquals("$id (rule ${result.rule})", id !in gaps, matches)
        }
    }

    @Test
    fun mustAcceptFfeV1ChainsWithKnownRustGaps_whenVerifyingWithRustOnAndroid() {
        // Given
        val core = checkNotNull(RustChainVerifier.instance) { "The Rust core does not load on this device ABI" }
        val gaps = json(asset("response-signing-rust-gaps.json")).getAsJsonObject("ffe-v1").keySet()
        val index = json(asset("response-signing-ffe-v1/SOURCE.json")).getAsJsonObject("files").keySet()
        var accepted = 0

        // When / Then
        index.filter { it.endsWith(".json") }.forEach { file ->
            val group = json(asset("response-signing-ffe-v1/$file"))
            group.getAsJsonArray("cases").map { it.asJsonObject }
                .filter { it.getAsJsonObject("expected").getAsJsonObject("ffe-v1")["verdict"].asString == "accept" }
                .forEach { case ->
                    val id = group["group"].asString + "/" + case["name"].asString
                    val verifier = ResponseSigningVerifier(
                        listOf(case["root_b64"].asString),
                        leafHost = "ff-cdn." + case["site"].asString,
                        rust = { core }
                    )
                    val now = case["now"].asLong
                    val chainAccepted = try {
                        // The chain only: the leaf and intermediate signatures go through the JNI callback.
                        verifier.chain(
                            bytes(case["leaf_b64"].asString),
                            case.getAsJsonArray("intermediates_b64").map { bytes(it.asString) },
                            now,
                            case["created"].asLong,
                            case["expires"].asLong.let { if (it == now) now + 1 else it }
                        )
                        true
                    } catch (_: SigningCheckException) {
                        false
                    }
                    if (chainAccepted) accepted++
                    assertEquals(id, id !in gaps, chainAccepted)
                }
        }
        assertTrue("the JNI callback verified no chain", accepted > 0)
    }

    private fun verification(
        verifier: ResponseSigningVerifier,
        vector: JsonObject
    ): ResponseSigningVerifier.Verification {
        val input = vector.getAsJsonObject("request")
        val output = vector.getAsJsonObject("response")
        val request = Request.Builder().url(input["url"].asString)
            .headers(headers(input.getAsJsonArray("headers")))
            .method(input["method"].asString, bytes(input["body_base64"].asString).toRequestBody(null)).build()
        return verifier.verification(
            request,
            output["status"].asInt,
            headers(output.getAsJsonArray("headers")),
            bytes(output["body_base64"].asString),
            vector["now"].asLong
        )
    }

    private fun assertCorpus(corpus: JsonObject) {
        corpus.getAsJsonArray("cases").forEach { entry ->
            // Given
            val vector = entry.asJsonObject
            val id = vector["id"].asString
            // A case anchor replaces the file anchor (root-profile cases).
            val anchor = (vector["anchor_der_base64"] ?: corpus["anchor_der_base64"]).asString
            val verifier = ResponseSigningVerifier(listOf(anchor))
            val input = vector.getAsJsonObject("request")
            val output = vector.getAsJsonObject("response")
            val request = Request.Builder().url(input["url"].asString)
                .headers(headers(input.getAsJsonArray("headers")))
                .method(input["method"].asString, bytes(input["body_base64"].asString).toRequestBody(null)).build()
            // When
            val result = verifier.verification(
                request,
                output["status"].asInt,
                headers(output.getAsJsonArray("headers")),
                bytes(output["body_base64"].asString),
                vector["now"].asLong
            )
            // Then
            val expectedAccept = vector["expected_accept"].asBoolean && id !in REJECTED_AFTER_PIN
            assertEquals(id, expectedAccept, result.proof != null)
            if (!vector["expected_accept"].asBoolean && vector["platform_dependent"]?.asBoolean != true) {
                assertEquals(id, vector["sdk_reason"].asString, result.failure?.code)
            }
        }
    }

    private fun asset(name: String): ByteArray =
        InstrumentationRegistry.getInstrumentation().context.assets.open(name).use { it.readBytes() }

    private fun json(raw: ByteArray): JsonObject = JsonParser.parseString(raw.toString(Charsets.UTF_8)).asJsonObject

    private fun bytes(value: String): ByteArray = checkNotNull(value.decodeBase64()).toByteArray()

    private fun headers(values: JsonArray): Headers = Headers.Builder().apply {
        values.forEach { addUnsafeNonAscii(it.asJsonArray[0].asString, it.asJsonArray[1].asString) }
    }.build()

    private companion object {
        // The red-team low-s rule rejects this case; remove it when the pinned corpus has the rule.
        val REJECTED_AFTER_PIN = emptySet<String>()
    }
}
