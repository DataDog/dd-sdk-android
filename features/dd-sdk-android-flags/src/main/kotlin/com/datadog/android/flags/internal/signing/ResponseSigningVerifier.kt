/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing

import okhttp3.Headers

/**
 * Spike seam: verifies a precomputed assignments response before the SDK parses it.
 *
 * Nothing sets it in production. `PrecomputedAssignmentsDownloader` calls it only when a verifier is given.
 * The libdd-rc implementation is in `:features:dd-sdk-android-flags-libdd-rc`.
 *
 * Contract (RC X.509 detached signature over the raw response body):
 * - [SIGNATURE_HEADER]: base64 `rc.x509.signature.v1.DetachedSignature` protobuf bytes.
 * - [SIGNING_CHAIN_HEADER]: comma-separated base64 DER certificates, leaf first, no root.
 */
internal fun interface ResponseSigningVerifier {

    /**
     * @param body the exact response body bytes.
     * @param headers the response headers.
     * @return null when the body is verified, else a kebab-case failure code.
     */
    fun verify(body: ByteArray, headers: Headers): String?

    companion object {
        // Header names reuse the prefix of the FFLSDK-267 response-signing contract.
        const val PREFIX: String = "x-datadog-feature-flags-"
        const val SIGNATURE_HEADER: String = PREFIX + "signature"
        const val SIGNING_CHAIN_HEADER: String = PREFIX + "signing-chain"
    }
}
