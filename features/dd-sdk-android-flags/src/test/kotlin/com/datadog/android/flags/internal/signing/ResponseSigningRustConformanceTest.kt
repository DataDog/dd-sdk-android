/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

@file:OptIn(ExperimentalFlagsApi::class)

package com.datadog.android.flags.internal.signing

import com.datadog.android.flags.ExperimentalFlagsApi
import com.datadog.android.flags.VerifierImplementation
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okio.ByteString.Companion.decodeBase64
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory

/**
 * NATIVE and RUST agree on the feature-flags-v1 chain cases (ffe-system-test-data
 * `response-signing/rc-detached/feature-flags-v1/`). NATIVE is [CertificateChainVerifier] alone. RUST also runs the
 * Rust core, as [ResponseSigningVerifier] does, after the chain verifier accepts. Both must give the corpus chain
 * verdict. [CertificateChainFeatureFlagsV1ConformanceTest] checks the rule codes of the chain verifier.
 *
 * The leaf signature rules (`signature-*`) are RFC 9421 rules, so a case that fails only one of them is a chain
 * accept here. A core [RustChainVerifier.Kind.SIGNATURE] result is then not a chain reject.
 */
internal class ResponseSigningRustConformanceTest {

    @TestFactory
    fun `M give the corpus chain verdict W chain and core {feature-flags-v1 cases}`(): List<DynamicTest> =
        RustTestCore.implementations.flatMap { implementation ->
            cases().map { (id, case) ->
                DynamicTest.dynamicTest("${implementation.name} $id") {
                    // Given
                    val want = case.getAsJsonObject("expected").getAsJsonObject(PROFILE)
                    val wantAccept = want["verdict"].asString == "accept" ||
                        want["rule_code"].asString.startsWith(SIGNATURE_RULE_PREFIX)

                    // When
                    val got = run(case, implementation)

                    // Then
                    val mismatch = when {
                        wantAccept && got != null -> "rejected with $got"
                        !wantAccept && got == null -> "accepted"
                        else -> null
                    }
                    RustTestCore.check(id, implementation, RustTestCore.gaps(PROFILE), mismatch)
                }
            }
        }

    /** Null (accept) or the rule code of the reject. */
    @Suppress("ReturnCount") // The chain reject, NATIVE and the core result return apart.
    private fun run(case: JsonObject, implementation: VerifierImplementation): String? {
        val root = bytes(case["root_b64"].asString)
        val leaf = bytes(case["leaf_b64"].asString)
        val intermediates = case.getAsJsonArray("intermediates_b64").map { bytes(it.asString) }
        val environment = ResponseSigningEnvironment(
            origin = null,
            roots = listOf(case["root_b64"].asString),
            leafHost = "ff-cdn." + case["site"].asString
        )
        val now = case["now"].asLong
        val chain = CertificateChainVerifier().verifyChain(
            leaf,
            intermediates,
            environment,
            now,
            case["created"].asLong,
            case["expires"].asLong
        )
        if (chain is ChainResult.Rejected) return chain.rule
        val core = RustTestCore.source(implementation)?.invoke() ?: return null
        val signed = case.getAsJsonObject("leaf_signature")
        val raw = signed?.let { bytes(it["signature_b64"].asString) }
        val signature = raw?.takeIf { it.size == RAW_SIGNATURE_BYTES }?.let { RustChainVerifier.derSignature(it) }
        val kind = core.verify(
            root,
            listOf(leaf) + intermediates,
            environment.leafHost,
            now,
            signed?.let { bytes(it["message_b64"].asString) } ?: ByteArray(0),
            RustChainVerifier.envelope(RustChainVerifier.subjectKeyId(leaf), signature ?: NO_SIGNATURE)
        )
        return if (kind == RustChainVerifier.Kind.ACCEPTED || kind == RustChainVerifier.Kind.SIGNATURE) {
            null
        } else {
            RustChainVerifier.failure(kind).second
        }
    }

    private fun cases(): List<Pair<String, JsonObject>> {
        val names = json("SOURCE.json").getAsJsonObject("files").keySet().filter { it.endsWith(".json") }.sorted()
        return names.map { json(it) }.flatMap { group ->
            group.getAsJsonArray("cases").map { it.asJsonObject }
                .map { group["group"].asString + "/" + it["name"].asString to it }
        }
    }

    private fun json(name: String): JsonObject {
        val stream = checkNotNull(javaClass.classLoader?.getResourceAsStream("$FOLDER/$name")) { "Missing $name" }
        return JsonParser.parseString(stream.use { it.readBytes() }.toString(Charsets.UTF_8)).asJsonObject
    }

    private fun bytes(value: String): ByteArray = checkNotNull(value.decodeBase64()).toByteArray()

    private companion object {
        const val FOLDER = "response-signing-feature-flags-v1"
        const val PROFILE = "feature-flags-v1"
        const val SIGNATURE_RULE_PREFIX = "signature-"
        const val RAW_SIGNATURE_BYTES = 64

        // A placeholder signature for a chain-only case; the core then gives SIGNATURE after the chain.
        val NO_SIGNATURE = byteArrayOf(0)
    }
}
