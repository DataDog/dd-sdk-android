/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

@file:OptIn(ExperimentalFlagsApi::class)

package com.datadog.android.flags.internal.signing

import com.datadog.android.flags.ExperimentalFlagsApi
import com.datadog.android.flags.ResponseSigningFailureReason
import com.datadog.android.flags.VerifierImplementation
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okio.ByteString.Companion.decodeBase64
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

/**
 * The ffe-v1 chain-only cases (ffe-system-test-data `response-signing/rc-detached/ffe-v1/`), fetched at the pin in
 * `ci/feature-flags-precomputed-fixtures.json`. Each case runs the SDK's own steps: the leaf and chain header
 * parsers of [ResponseSigningV1], [ResponseSigningVerifier.chain], and, for a case with a leaf signature, the r || s
 * rules and [verifySignature].
 *
 * The verdict is normative. The SDK reports one rule code for most v1 chain rules, so the test compares the rule
 * code only for the leaf signature rules and the RC profile rules that have their own code.
 *
 * The chain step also checks the RFC 9421 proof window, which needs `expires > now`. A case with
 * `expires == now` tests only the chain, so the test passes `expires = now + 1`. This cannot change a certificate
 * verdict: `now < not_after` means `not_after >= now + 1`.
 */
internal class ResponseSigningFfeV1ConformanceTest {

    @TestFactory
    fun `M match the ffe-v1 verdict W chain() {ffe-v1 chain-only cases}`(): List<DynamicTest> =
        RustTestCore.implementations.flatMap { implementation -> tests(implementation) }

    private fun tests(implementation: VerifierImplementation): List<DynamicTest> = groups().flatMap { group ->
        group.getAsJsonArray("cases").map { it.asJsonObject }.map { case ->
            val id = group["group"].asString + "/" + case["name"].asString
            DynamicTest.dynamicTest("${implementation.name} " + id) {
                // Given
                val want = case.getAsJsonObject("expected").getAsJsonObject("ffe-v1")

                // When
                val got = run(case, implementation)

                // Then
                RustTestCore.check(id, implementation, RustTestCore.gaps("ffe-v1"), mismatch(id, want, got))
            }
        }
    }

    /** A reject: the SDK rule code and the `sdk_reason` code. */
    private class Outcome(val rule: String, val reason: String) {
        constructor(exception: SigningCheckException, rule: String) : this(rule, exception.reason.code)
    }

    /** Null when [got] matches the corpus [want]; else what differs. */
    @Suppress("ReturnCount") // One return for each kind of difference.
    private fun mismatch(id: String, want: JsonObject, got: Outcome?): String? {
        if (got != null && got.rule.startsWith("crash:")) return "not a clean reject: ${got.rule}"
        if (id in SDK_STRICTER) return if (got == null) "accepted" else null
        if (want["verdict"].asString == "accept") return got?.let { "rejected with ${it.rule}" }
        if (got == null) return "accepted"
        val code = want["rule_code"].asString
        val reason = expectedReason(code)
        if (got.reason != reason) return "reason ${got.reason} (rule ${got.rule}), corpus $reason ($code)"
        val profileRule = (code in PROFILE_RULES || got.rule in PROFILE_RULES) && id !in SERIAL_FIRST
        return if ((code in SIGNATURE_RULES || profileRule) &&
            got.rule != code
        ) {
            "rule ${got.rule}, corpus $code"
        } else {
            null
        }
    }

    /** The `sdk_reason` of a corpus rule code (ffe-v1 README and the v1 README table). */
    private fun expectedReason(code: String): String = when (code) {
        ResponseSigningV1.CHAIN_COUNT, ResponseSigningV1.CERTIFICATE_SIZE -> "invalid-proof"
        ResponseSigningV1.CERTIFICATE_TIME -> "expired-proof"
        in SIGNATURE_RULES -> ResponseSigningV1.reason(code).code
        else -> "invalid-certificate"
    }

    /** Returns null (accept) or the SDK rule code and reason. */
    @Suppress("ReturnCount") // Each verifier step reports its own rule code.
    private fun run(case: JsonObject, implementation: VerifierImplementation): Outcome? {
        val now = case["now"].asLong
        val created = case["created"].asLong
        val expires = case["expires"].asLong.let { if (it == now) now + 1 else it }
        val verifier = ResponseSigningVerifier(
            listOf(case["root_b64"].asString),
            leafHost = "ff-cdn." + case["site"].asString,
            rust = RustTestCore.source(implementation)
        )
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
            // As ResponseSigningV1.verify: the signature encodes before the chain step and fails after it.
            val signedCase = case.getAsJsonObject("leaf_signature")
            val encoding = signedCase?.let { signed ->
                try {
                    Result.success(DER.invoke(v1, bytes(signed["signature_b64"].asString)) as ByteArray)
                } catch (exception: InvocationTargetException) {
                    Result.failure(exception)
                }
            }
            val signed = signedCase?.let { signedJson ->
                encoding?.getOrNull()?.let {
                    ResponseSigningVerifier.SignedMessage(bytes(signedJson["message_b64"].asString), it)
                }
            }
            val verified = try {
                verifier.chain(leaf, chain, now, created, expires, signed)
            } catch (exception: SigningCheckException) {
                // As ResponseSigningV1.verify: a chain failure without a rule is certificate-time or chain.
                val rule = exception.rule ?: if (exception.reason == ResponseSigningFailureReason.EXPIRED_PROOF) {
                    ResponseSigningV1.CERTIFICATE_TIME
                } else {
                    ResponseSigningV1.CHAIN
                }
                return Outcome(exception, rule)
            }
            signedCase?.let { signedJson ->
                val der = encoding?.getOrThrow() as ByteArray
                val valid = verified.signatureValid
                    ?: verifySignature(verified.leaf.publicKey, bytes(signedJson["message_b64"].asString), der)
                if (!valid) {
                    val rule = ResponseSigningV1.SIGNATURE_MISMATCH
                    return Outcome(rule, ResponseSigningV1.reason(rule).code)
                }
            }
            null
        } catch (exception: InvocationTargetException) {
            (exception.cause as? SigningCheckException)?.let { Outcome(it, it.rule ?: "invalid-proof") }
                ?: Outcome("crash: ${exception.cause}", "")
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
        const val GROUP_COUNT = 10

        val SIGNATURE_RULES = setOf(
            ResponseSigningV1.SIGNATURE_LENGTH,
            ResponseSigningV1.SIGNATURE_ENCODING,
            ResponseSigningV1.SIGNATURE_HIGH_S,
            ResponseSigningV1.SIGNATURE_MISMATCH
        )

        val PROFILE_RULES = setOf(
            ResponseSigningV1.LEAF_SAN,
            ResponseSigningV1.NAME_CONSTRAINTS,
            ResponseSigningV1.NAME_CONSTRAINTS_PERMITTED,
            ResponseSigningV1.LEAF_SITE_HOST,
            ResponseSigningV1.INTERMEDIATE_SAN
        )

        /**
         * Cases with a serial of more than 20 octets and a leaf SAN without the site host. The SDK rejects the serial
         * when it reads the certificate, so it reports `chain`; the corpus reports `leaf-site-host`. Both reject.
         */
        val SERIAL_FIRST = setOf(
            "v1-fuzz-regressions/fuzz_036",
            "v1-fuzz-regressions/fuzz_038",
            "v1-fuzz-regressions/fuzz_068",
            "v1-fuzz-regressions/fuzz_083",
            "v1-fuzz-regressions/fuzz_092"
        )

        /** Cases where the SDK is deliberately stricter than the ffe-v1 profile. There is none. */
        val SDK_STRICTER = emptySet<String>()

        val DER: Method = ResponseSigningV1::class.java.getDeclaredMethod("der", ByteArray::class.java)
            .apply { isAccessible = true }
        val CHAIN_HEADER: Method = ResponseSigningV1::class.java.getDeclaredMethod("chain", String::class.java)
            .apply { isAccessible = true }
        val LEAF_HEADER: Method = ResponseSigningV1::class.java
            .getDeclaredMethod("certificateBytes", String::class.java, String::class.java)
            .apply { isAccessible = true }
    }
}
