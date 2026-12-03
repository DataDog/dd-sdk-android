/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing.rfc9421

/** The result of [ResponseSigningV1.verifyResponse]. */
internal sealed class ResponseResult {

    /**
     * The response passed every RFC 9421 rule. The chain rules are not part of this check: the caller verifies
     * [leafCertificate] and [chain] and gives the public key of the leaf.
     *
     * @param issuedAt the `created` parameter, in epoch seconds.
     * @param expiresAt the `expires` parameter, in epoch seconds.
     * @param coveredHeaders each response header that the SDK can act on, only when the signature covers it.
     * @param leafCertificate the DER bytes of the leaf header.
     * @param chain the DER bytes of each intermediate, in header order.
     */
    class Verified(
        val issuedAt: Long,
        val expiresAt: Long,
        val coveredHeaders: Map<String, String>,
        val leafCertificate: ByteArray,
        val chain: List<ByteArray>
    ) : ResponseResult()

    /**
     * The response broke [rule], a rule code of the ffe-system-test-data response-signing corpus (or an Android only
     * code of [ResponseSigningV1]). [reason] is the cross-SDK reason of that rule.
     */
    class Rejected(val reason: ResponseSigningReason, val rule: String) : ResponseResult()
}

/** The cross-SDK reason codes (corpus `sdk_reason`) that the RFC 9421 rules can give. */
internal enum class ResponseSigningReason(val code: String) {
    UNSUPPORTED_REQUEST("unsupported-request"),
    UNAVAILABLE_CRYPTO("unavailable-crypto"),
    MISSING_PROOF("missing-proof"),
    INVALID_PROOF("invalid-proof"),
    RESPONSE_TOO_LARGE("response-too-large"),
    INVALID_SIGNATURE("invalid-signature"),
    EXPIRED_PROOF("expired-proof")
}
