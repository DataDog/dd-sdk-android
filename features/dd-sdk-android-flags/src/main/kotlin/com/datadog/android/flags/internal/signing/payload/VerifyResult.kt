/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing.payload

/** The result of [SignedPayloadVerifier.verify]. */
internal sealed class VerifyResult {

    /** The chain and the payload signature are valid. */
    object Accepted : VerifyResult() {
        override fun toString(): String = "Accepted"
    }

    /** The payload must not be used. */
    data class Rejected(val kind: RejectKind, val message: String) : VerifyResult()
}

/**
 * Why a payload was rejected.
 *
 * [libddRcError] is the error kind that libdd-rc (`rc_x509_trust::TrustStore::verify`)
 * gives for the same input, in the format of `libdd_rc_error` in `fixtures/vectors.json`.
 * It is null when libdd-rc has no equal rule (this verifier is stricter there).
 */
internal enum class RejectKind(val libddRcError: String?) {
    /** The `DetachedSignature` protobuf is not valid, or `cert_id` has a bad length. */
    MALFORMED_ENVELOPE("Envelope"),

    /** No known certificate has a Subject Key Identifier equal to `cert_id`. */
    MISSING_LEAF_CERT("MissingLeafCert"),

    /** The AKI to SKI walk did not reach a trusted root. */
    CHAIN_BUILD("ChainBuild"),

    /** A certificate in the chain is not valid DER or breaks an X.509 encoding rule. */
    CERT_MALFORMED("ChainVerify:CertMalformed"),

    /** A certificate signature does not verify under its issuer key. */
    CERT_SIGNATURE_INVALID("ChainVerify:CertSignatureInvalid"),

    /** The leaf has CA:TRUE. */
    SIGNER_IS_CA("ChainVerify:SignerIsCa"),

    /** An issuer does not have CA:TRUE. */
    INTERMEDIATE_NOT_CA("ChainVerify:IntermediateNotCa"),

    /** A certificate notAfter is before the verification time. */
    CERT_EXPIRED("ChainVerify:CertExpired"),

    /** A certificate notBefore is after the verification time. */
    CERT_NOT_YET_VALID("ChainVerify:CertFutureValidity"),

    /** The leaf has no DNS SAN equal to the endpoint hostname (the DC pin). */
    LEAF_NAME_MISMATCH("ChainVerify:LeafNameMismatch"),

    /** A certificate name is outside an issuer name constraint. */
    NAME_CONSTRAINT("ChainVerify:ChainNameConstraint"),

    /** The chain is longer than an issuer pathLenConstraint allows. */
    PATH_LEN("ChainVerify:PathLen"),

    /** A certificate has an EKU extension without codeSigning. */
    REQUIRED_EKU("ChainVerify:RequiredEKU"),

    /** The AKI to SKI chain does not chain by issuer and subject names. */
    CHAIN_BUILDING_MISMATCH("ChainVerify:ChainBuildingMismatch"),

    /** The chain uses an algorithm, version or critical extension that is not supported. */
    UNSUPPORTED("ChainVerify:Unsupported"),

    /** A name constraint check went over the comparison budget. */
    CHAIN_WALK_LIMITS("ChainVerify:ChainWalkLimits"),

    /** An issuer has a keyUsage extension without keyCertSign. libdd-rc does not check this. */
    ISSUER_KEY_USAGE(null),

    /** All explicit checks passed, but the platform PKIX validator rejected the chain. */
    PLATFORM_PKIX(null),

    /** The payload signature does not verify under the leaf key. */
    SIGNATURE("Signature")
}
