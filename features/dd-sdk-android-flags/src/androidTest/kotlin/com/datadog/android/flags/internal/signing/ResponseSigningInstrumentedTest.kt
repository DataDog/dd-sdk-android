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
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.internal.http.HttpMethod
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertEquals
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

    private fun assertCorpus(corpus: JsonObject) {
        corpus.getAsJsonArray("cases").forEach { entry ->
            // Given
            val vector = entry.asJsonObject
            val id = vector["id"].asString
            // A case anchor replaces the file anchor (root-profile cases).
            val anchor = (vector["anchor_der_base64"] ?: corpus["anchor_der_base64"]).asString
            val verifier = ResponseSigningVerifier(environment(anchor, vector))
            val input = vector.getAsJsonObject("request")
            val output = vector.getAsJsonObject("response")
            val request = Request.Builder().url(input["url"].asString)
                .headers(headers(input.getAsJsonArray("headers")))
                .method(input["method"].asString, body(input["method"].asString, input["body_base64"].asString))
                .build()
            // When
            val result = verifier.verification(
                request,
                output["status"].asInt,
                headers(output.getAsJsonArray("headers")),
                bytes(output["body_base64"].asString),
                vector["now"].asLong
            )
            // Then
            val expectedAccept = vector["expected_accept"].asBoolean
            assertEquals(id, expectedAccept, result.proof != null)
            if (!expectedAccept && vector["platform_dependent"]?.asBoolean != true) {
                assertEquals(id, vector["sdk_reason"].asString, result.failure?.code)
            }
        }
    }

    private fun environment(anchor: String, vector: JsonObject): ResponseSigningEnvironment =
        ResponseSigningEnvironment(
            origin = null,
            roots = listOf(PinnedRoot(anchor, ResponseSigningTrustRoots.anchor(anchor).orEmpty())),
            leafHost = "ff-cdn." + vector["site"].asString
        )

    private fun asset(name: String): ByteArray =
        InstrumentationRegistry.getInstrumentation().context.assets.open(name).use { it.readBytes() }

    private fun json(raw: ByteArray): JsonObject = JsonParser.parseString(raw.toString(Charsets.UTF_8)).asJsonObject

    private fun bytes(value: String): ByteArray = checkNotNull(value.decodeBase64()).toByteArray()

    private fun headers(values: JsonArray): Headers = Headers.Builder().apply {
        values.forEach { addUnsafeNonAscii(it.asJsonArray[0].asString, it.asJsonArray[1].asString) }
    }.build()

    // OkHttp cannot build a GET with a body. The request-shape case tests the method, so its body is dropped.
    private fun body(method: String, base64: String): RequestBody? =
        if (HttpMethod.permitsRequestBody(method)) bytes(base64).toRequestBody(null) else null
}
