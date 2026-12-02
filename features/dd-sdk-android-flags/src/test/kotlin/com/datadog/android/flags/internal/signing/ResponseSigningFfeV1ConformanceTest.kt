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
import okio.ByteString.Companion.decodeBase64
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import java.lang.reflect.InvocationTargetException

/**
 * The ffe-v1 chain-only cases (ffe-system-test-data `response-signing/rc-detached/ffe-v1/`), fetched at the pin in
 * `ci/feature-flags-precomputed-fixtures.json`. Each case runs the SDK's own steps: the leaf and chain header
 * parsers of [ResponseSigningV1], [ResponseSigningVerifier.chain], and, for a case with a leaf signature, the r || s
 * rules and [verifySignature].
 *
 * The verdict is normative. The SDK reports one rule code for every v1 chain rule, so the test compares the rule
 * code only for the leaf signature rules.
 *
 * The chain step also checks the RFC 9421 proof window, which needs `expires > now`. A case with
 * `expires == now` tests only the chain, so the test passes `expires = now + 1`. This cannot change a certificate
 * verdict: `now < not_after` means `not_after >= now + 1`.
 */
internal class ResponseSigningFfeV1ConformanceTest {

    @TestFactory
    fun `M match the ffe-v1 verdict W chain() {ffe-v1 chain-only cases}`(): List<DynamicTest> =
        groups().flatMap { group ->
            group.getAsJsonArray("cases").map { it.asJsonObject }.map { case ->
                val id = group["group"].asString + "/" + case["name"].asString
                DynamicTest.dynamicTest(id) {
                    // Given
                    val want = case.getAsJsonObject("expected").getAsJsonObject("ffe-v1")
                    val wantAccept = want["verdict"].asString == "accept"

                    // When
                    val got = run(case)

                    // Then
                    if (got != null) assertThat(got).describedAs("$id: not a clean reject").doesNotStartWith("crash:")
                    if (id in SDK_STRICTER) {
                        assertThat(got).describedAs(id).isNotNull()
                    } else if (wantAccept) {
                        assertThat(got).describedAs(id).isNull()
                    } else {
                        assertThat(got).describedAs(id).isNotNull()
                        val code = want["rule_code"].asString
                        if (code in SIGNATURE_RULES) assertThat(got).describedAs(id).isEqualTo(code)
                    }
                }
            }
        }

    /** Returns null (accept) or the SDK rule code. */
    private fun run(case: JsonObject): String? {
        val now = case["now"].asLong
        val created = case["created"].asLong
        val expires = case["expires"].asLong.let { if (it == now) now + 1 else it }
        val verifier = ResponseSigningVerifier(listOf(case["root_b64"].asString))
        val v1 = ResponseSigningV1(verifier)
        return try {
            val leaf = LEAF_HEADER.invoke(
                v1,
                case["leaf_b64"].asString,
                ResponseSigningV1.CERTIFICATE_BASE64
            ) as ByteArray
            val header = case.getAsJsonArray("intermediates_b64").joinToString(",") { it.asString }

            @Suppress("UNCHECKED_CAST")
            val chain = CHAIN_HEADER.invoke(v1, header) as List<ByteArray>
            val verified = try {
                verifier.chain(leaf, chain, now, created, expires)
            } catch (exception: SigningCheckException) {
                // As ResponseSigningV1.verify: a chain failure without a rule is certificate-time or chain.
                return exception.rule ?: if (exception.reason == ResponseSigningFailureReason.EXPIRED_PROOF) {
                    ResponseSigningV1.CERTIFICATE_TIME
                } else {
                    ResponseSigningV1.CHAIN
                }
            }
            case.getAsJsonObject("leaf_signature")?.let { signed ->
                val der = DER.invoke(v1, bytes(signed["signature_b64"].asString)) as ByteArray
                if (!verifySignature(verified.leaf.publicKey, bytes(signed["message_b64"].asString), der)) {
                    return ResponseSigningV1.SIGNATURE_MISMATCH
                }
            }
            null
        } catch (exception: InvocationTargetException) {
            (exception.cause as? SigningCheckException)?.let { it.rule ?: "invalid-proof" }
                ?: "crash: ${exception.cause}"
        }
    }

    private fun groups(): List<JsonObject> {
        val loader = checkNotNull(javaClass.classLoader)
        val index = JsonParser.parseString(
            checkNotNull(loader.getResourceAsStream("$FOLDER/SOURCE.json")).use {
                it.readBytes()
            }.toString(Charsets.UTF_8)
        ).asJsonObject
        val names = index.getAsJsonObject("files").keySet().filter { it.endsWith(".json") }.sorted()
        assertThat(names).hasSize(GROUP_COUNT)
        return names.map { name ->
            JsonParser.parseString(
                checkNotNull(loader.getResourceAsStream("$FOLDER/$name")).use {
                    it.readBytes()
                }.toString(Charsets.UTF_8)
            ).asJsonObject
        }
    }

    private fun bytes(value: String): ByteArray = checkNotNull(value.decodeBase64()).toByteArray()

    private companion object {
        const val FOLDER = "response-signing-ffe-v1"
        const val GROUP_COUNT = 9

        val SIGNATURE_RULES = setOf(
            ResponseSigningV1.SIGNATURE_LENGTH,
            ResponseSigningV1.SIGNATURE_ENCODING,
            ResponseSigningV1.SIGNATURE_HIGH_S,
            ResponseSigningV1.SIGNATURE_MISMATCH
        )

        /**
         * Pending a decision: the SDK requires a serial of 1 to 20 bytes that is positive and not zero
         * (RFC 5280 section 4.1.2.2). The ffe-v1 reference at this pin accepts these serials. Remove the entries
         * when the corpus or the SDK changes.
         */
        val SDK_STRICTER = setOf(
            "v1-integers/leaf_serial_0",
            "v1-integers/leaf_serial_minus_1",
            "v1-integers/leaf_serial_minus_2_159",
            "v1-integers/leaf_serial_20_bytes_value_21_bytes_der",
            "v1-integers/leaf_serial_21_bytes",
            "v1-integers/leaf_serial_32_bytes"
        )

        val DER = ResponseSigningV1::class.java.getDeclaredMethod("der", ByteArray::class.java)
            .apply { isAccessible = true }
        val CHAIN_HEADER = ResponseSigningV1::class.java.getDeclaredMethod("chain", String::class.java)
            .apply { isAccessible = true }
        val LEAF_HEADER = ResponseSigningV1::class.java
            .getDeclaredMethod("certificateBytes", String::class.java, String::class.java)
            .apply { isAccessible = true }
    }
}
