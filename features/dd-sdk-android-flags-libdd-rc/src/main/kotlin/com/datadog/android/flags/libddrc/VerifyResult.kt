/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.libddrc

/** Result of [SignedPayloadVerifier.verify]. */
sealed class VerifyResult {
    /** The chain is trusted for the endpoint, and the signature is valid. */
    data object Accepted : VerifyResult()

    /**
     * The payload must not be used.
     *
     * @property kind the stable category of the failure.
     * @property libddRcError the exact libdd-rc error name, for example
     *   `ChainVerify:CertExpired`. This is the `libdd_rc_error` value in
     *   `fixtures/vectors.json`. It can change when libdd-rc changes.
     * @property message a human-readable message from libdd-rc. Do not parse it.
     */
    data class Rejected(
        val kind: Kind,
        val libddRcError: String,
        val message: String
    ) : VerifyResult()

    enum class Kind {
        /** No known certificate has the Subject Key Identifier `cert_id`. */
        MISSING_LEAF_CERT,

        /** No chain from the leaf to a trusted root. */
        CHAIN_BUILD,

        /** The chain does not pass RFC 5280, EKU or DC pin checks. */
        CHAIN_VERIFY,

        /** The payload signature is not valid, or is not DER. */
        SIGNATURE,

        /** The `DetachedSignature` envelope does not decode. */
        MALFORMED_ENVELOPE,

        /** Unexpected native failure. Treat as a rejection. */
        INTERNAL
        ;

        internal companion object {
            fun fromLibddRcError(error: String): Kind = when (error.substringBefore(':')) {
                "MissingLeafCert" -> MISSING_LEAF_CERT
                "ChainBuild" -> CHAIN_BUILD
                "ChainVerify" -> CHAIN_VERIFY
                "Signature" -> SIGNATURE
                "MalformedEnvelope" -> MALFORMED_ENVELOPE
                else -> INTERNAL
            }
        }
    }
}
