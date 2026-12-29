/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing.rfc9421

/** The result of [ResponseSigningV1.checkResponse] and [ResponseSigningV1.verifySignature]. */
internal sealed class ResponseResult<out T : Any> {

    /** The response passed the rules of the call. */
    class Accepted<out T : Any>(val value: T) : ResponseResult<T>()

    /**
     * The response broke [rule], a rule code of the ffe-system-test-data response-signing corpus (or an Android only
     * code of [ResponseSigningV1]). [reason] is the cross-SDK reason of that rule.
     */
    class Rejected(val reason: ResponseSigningReason, val rule: String) : ResponseResult<Nothing>()
}

/**
 * A response that passed corpus steps 1 to 8 (see [ResponseSigningV1.checkResponse]).
 *
 * @param issuedAt the `created` parameter, in epoch seconds.
 * @param expiresAt the `expires` parameter, in epoch seconds.
 * @param coveredHeaders each response header that the SDK can act on, only when the signature covers it.
 * @param leafCertificate the DER bytes of the leaf header, for the chain rules.
 * @param chain the DER bytes of each intermediate, in header order, for the chain rules.
 * @param signatureBase the RFC 9421 signature base. It contains the client token, so it is never logged.
 * @param digestHeader the response `x-datadog-feature-flags-content-digest` value, checked at step 10.
 * @param signature the raw `r || s` signature bytes, checked at step 11.
 * @param bodySha256 the SHA-256 of the response body.
 */
@Suppress("LongParameterList") // Each value is one part of the parsed proof.
internal class ParsedProof(
    val issuedAt: Long,
    val expiresAt: Long,
    val coveredHeaders: Map<String, String>,
    val leafCertificate: ByteArray,
    val chain: List<ByteArray>,
    val signatureBase: String,
    val digestHeader: String,
    val signature: ByteArray,
    val bodySha256: ByteArray
)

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
