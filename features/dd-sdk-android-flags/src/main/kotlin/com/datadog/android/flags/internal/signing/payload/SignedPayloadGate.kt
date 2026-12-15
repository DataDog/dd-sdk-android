/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing.payload

import okio.ByteString.Companion.decodeBase64

/**
 * The connection between the precompute download and [SignedPayloadVerifier].
 *
 * SPIKE: nothing creates a gate in production yet. `FlagsClient` passes no gate to
 * `PrecomputedAssignmentsDownloader`, so the download does not change.
 *
 * The wire format is a proposal. The server API is not final:
 * - [HEADER_SIGNATURE]: base64 of a serialized `rc.x509.signature.v1.DetachedSignature`
 *   over the exact response body bytes.
 * - [HEADER_CERTIFICATE]: base64 DER of one certificate. The header can repeat (leaf and
 *   intermediates). In libdd-rc, RC delivers these certificates. Here the response does.
 */
internal class SignedPayloadGate(private val verifier: SignedPayloadVerifier) {

    /** Adds the certificates in [certificateHeaders], then verifies [body]. It never throws. */
    fun check(body: ByteArray, signatureHeader: String?, certificateHeaders: List<String>): VerifyResult {
        val certificates = certificateHeaders.take(MAX_CERTIFICATE_HEADERS).mapNotNull { it.trim().decodeBase64() }
        verifier.addCertificates(certificates.map { it.toByteArray() })
        val envelope = signatureHeader?.trim()?.decodeBase64()
            ?: return VerifyResult.Rejected(RejectKind.MALFORMED_ENVELOPE, "missing or invalid $HEADER_SIGNATURE")
        return verifier.verify(body, envelope.toByteArray())
    }

    companion object {
        const val HEADER_SIGNATURE = "DD-Payload-Signature"
        const val HEADER_CERTIFICATE = "DD-Payload-Certificate"
        private const val MAX_CERTIFICATE_HEADERS = 8
    }
}
