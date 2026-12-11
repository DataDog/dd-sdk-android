/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.libddrc

import okhttp3.Headers
import okio.ByteString.Companion.decodeBase64

/**
 * Spike adapter from a precomputed assignments response to [SignedPayloadVerifier].
 *
 * It has the same shape as the internal seam
 * `com.datadog.android.flags.internal.signing.ResponseSigningVerifier` in `:features:dd-sdk-android-flags`,
 * which `PrecomputedAssignmentsDownloader` calls after it reads the response body. Kotlin `internal` is
 * module-scoped, so a product version needs a public (or `_FlagsInternalProxy`) registration point.
 *
 * @param verifier the libdd-rc verifier, with the trusted root and the DC pin.
 */
class LibddRcResponseVerifier(private val verifier: SignedPayloadVerifier) {

    /**
     * @param body the exact response body bytes.
     * @param headers the response headers.
     * @return null when the body is verified, else a kebab-case failure code.
     */
    @Suppress("ReturnCount")
    fun verify(body: ByteArray, headers: Headers): String? {
        val signature = headers[SIGNATURE_HEADER] ?: return MISSING_PROOF
        val chain = headers[SIGNING_CHAIN_HEADER] ?: return MISSING_PROOF
        // okio base64, because java.util.Base64 needs API 26.
        val envelope = signature.trim().decodeBase64()?.toByteArray() ?: return INVALID_PROOF
        val certificates = chain.split(',').map { it.trim().decodeBase64()?.toByteArray() ?: return INVALID_PROOF }
        verifier.addCertificates(certificates)
        return when (val result = verifier.verify(body, envelope)) {
            VerifyResult.Accepted -> null
            is VerifyResult.Rejected -> result.kind.name.lowercase().replace('_', '-')
        }
    }

    companion object {
        /** Same names as `ResponseSigningVerifier` in the flags feature. */
        const val SIGNATURE_HEADER: String = "x-datadog-feature-flags-signature"

        /** Comma-separated base64 DER certificates, leaf first, no root. */
        const val SIGNING_CHAIN_HEADER: String = "x-datadog-feature-flags-signing-chain"

        internal const val MISSING_PROOF = "missing-proof"
        internal const val INVALID_PROOF = "invalid-proof"
    }
}
