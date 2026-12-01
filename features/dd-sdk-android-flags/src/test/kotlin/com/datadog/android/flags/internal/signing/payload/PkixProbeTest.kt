/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing.payload

import org.junit.jupiter.api.Test
import java.security.cert.CertPathValidator

/**
 * Finds out what the platform PKIX `CertPathValidator` checks when it is the only check.
 * The chain is built by AKI to SKI, as the verifier does, and given to PKIX with the
 * vector time. The test records which vectors PKIX alone accepts. Each one that must be
 * rejected is a gap that the verifier closes with an explicit check.
 */
internal class PkixProbeTest {

    /** Vectors that libdd-rc rejects but platform PKIX alone accepts, on every platform tested. */
    val expectedGaps = setOf(
        "leaf_eku_server_auth", // PKIX does not check EKU unless asked.
        "leaf_is_ca", // RFC 5280 PKIX allows a CA certificate as the target.
        "eu_leaf_for_us1_endpoint", // PKIX does not know the endpoint hostname.
        "tampered_payload",
        "signature_from_other_key",
        "signature_bit_flip",
        "signature_not_der" // Payload, not chain.
    )

    @Test
    fun recordWhatPlatformPkixChecks() {
        val validator = CertPathValidator.getInstance("PKIX")
        probe(
            "$PLATFORM_NAME, provider ${validator.provider.name} ${validator.provider.javaClass.name}",
            validator,
            expectedGaps
        )
    }

    /** Runs each vector chain through [validator] alone and checks the gaps. */
    fun probe(label: String, validator: CertPathValidator, wantGaps: Set<String>) {
        println("PKIX probe on $label")
        val pkixAccepts = HashSet<String>()
        for (case in Fixtures.cases) {
            val chain = akiChain(case)
            val outcome = if (chain == null) {
                "n/a (no AKI chain to a trusted root)"
            } else {
                val error = PlatformPkix.validate(
                    chain,
                    Fixtures.trustedRoots[0],
                    Fixtures.verificationTimeMillis,
                    validator
                )
                if (error == null) pkixAccepts.add(case.name)
                error?.let { "reject: ${it.take(160)}" } ?: "accept"
            }
            println(
                "PKIX probe | ${case.name} | want ${if (case.expectedAccept) "accept" else case.libddRcError} | $outcome"
            )
        }
        val gaps = Fixtures.cases.filter { !it.expectedAccept && it.name in pkixAccepts }.map { it.name }.toSet()
        val wrongRejects = Fixtures.cases.filter { it.expectedAccept && it.name !in pkixAccepts }.map { it.name }
        assertEquals("PKIX must accept every valid vector", emptyList<String>(), wrongRejects)
        assertEquals("PKIX gaps changed on $label", wantGaps, gaps)
    }

    /** The leaf-first DER chain by AKI to SKI, or null if it does not reach the root. */
    private fun akiChain(case: Fixtures.Case): List<ByteArray>? {
        val bySki = case.certs.mapNotNull { ParsedCertificate.parse(it) }.associateBy { it.skiHex }
        val rootSki = ParsedCertificate.parse(Fixtures.trustedRoots[0])!!.skiHex
        var cert = bySki[case.certIdHex] ?: return null
        val out = arrayListOf(cert.der)
        while (cert.akiHex != rootSki) {
            cert = bySki[cert.akiHex] ?: return null
            out.add(cert.der)
        }
        return out
    }
}
