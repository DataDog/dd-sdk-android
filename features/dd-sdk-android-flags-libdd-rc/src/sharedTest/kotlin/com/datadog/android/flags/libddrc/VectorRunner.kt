/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.libddrc

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.Headers
import java.util.Base64

/**
 * Runs every case in `fixtures/vectors.json`. [read] loads a file by its path relative to `fixtures/`.
 *
 * Each case runs twice: through [SignedPayloadVerifier] (the protobuf envelope), and through
 * [LibddRcResponseVerifier] (the response headers that the flags downloader seam receives).
 */
internal class VectorRunner(private val read: (String) -> ByteArray) {

    data class CaseResult(val name: String, val want: String?, val got: String?, val headerCode: String?) {
        val pass: Boolean get() = want == got && (want == null) == (headerCode == null)
    }

    fun runAll(): List<CaseResult> {
        val v = JsonParser.parseString(String(read("vectors.json"))).asJsonObject
        val roots = v.getAsJsonArray("trusted_roots").map { read(it.asString) }
        return v.getAsJsonArray("cases").map { runCase(it.asJsonObject, roots) }
    }

    private fun runCase(case: JsonObject, roots: List<ByteArray>): CaseResult {
        val name = case["name"].asString
        val host = case["endpoint_hostname"].asString
        val certs = case.getAsJsonArray("certs").map { read(it.asString) }
        val envelopeB64 = case.getAsJsonObject("envelope")["detached_signature_proto_b64"].asString
        val payload = read(case["payload_file"].asString)
        val want = case["libdd_rc_error"].takeUnless { it.isJsonNull }?.asString
        check((want == null) == (case["expected"].asString == "accept")) { "$name: bad vector" }

        val got = SignedPayloadVerifier(roots, host).use { verifier ->
            check(verifier.addCertificates(certs) == 0) { "$name: a certificate did not parse" }
            when (val r = verifier.verify(payload, Base64.getDecoder().decode(envelopeB64))) {
                VerifyResult.Accepted -> null
                is VerifyResult.Rejected -> r.libddRcError
            }
        }
        val headers = Headers.Builder()
            .add(LibddRcResponseVerifier.SIGNATURE_HEADER, envelopeB64)
            .add(
                LibddRcResponseVerifier.SIGNING_CHAIN_HEADER,
                certs.joinToString(",") {
                    Base64.getEncoder().encodeToString(it)
                }
            )
            .build()
        val headerCode = SignedPayloadVerifier(roots, host).use { LibddRcResponseVerifier(it).verify(payload, headers) }
        return CaseResult(name, want, got, headerCode)
    }

    companion object {
        /** Logs one line per case and a summary. Returns the failed cases. */
        fun report(results: List<CaseResult>, log: (String) -> Unit): List<CaseResult> {
            results.forEach {
                log(
                    "${if (it.pass) "PASS" else "FAIL"} ${it.name}: want=${it.want} got=${it.got} header=${it.headerCode}"
                )
            }
            val failed = results.filterNot { it.pass }
            log("vectors: ${results.size - failed.size} passed, ${failed.size} failed, ${results.size} total")
            return failed
        }
    }
}
