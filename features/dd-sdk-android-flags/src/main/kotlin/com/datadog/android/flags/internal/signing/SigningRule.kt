/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing

/**
 * A chain rule of the feature-flags-v1 profile. [code] is the rule code as the ffe-system-test-data corpus names it,
 * for logs and telemetry only. [reason] is the failure reason that the SDK reports for it.
 */
internal enum class SigningRule(val code: String, val reason: SigningFailureReason) {
    CHAIN_COUNT("chain-count", SigningFailureReason.INVALID_PROOF),
    CERTIFICATE_SIZE("certificate-size", SigningFailureReason.INVALID_PROOF),
    CERTIFICATE_ENCODING("certificate-encoding", SigningFailureReason.INVALID_CERTIFICATE),
    UNSUPPORTED_CONSTRAINT("unsupported-constraint", SigningFailureReason.INVALID_CERTIFICATE),
    CRITICAL_EXTENSION("critical-extension", SigningFailureReason.INVALID_CERTIFICATE),
    KEY_IDENTIFIER("key-identifier", SigningFailureReason.INVALID_CERTIFICATE),
    NAME_CONSTRAINTS("name-constraints", SigningFailureReason.INVALID_CERTIFICATE),
    LEAF_SAN("leaf-san", SigningFailureReason.INVALID_CERTIFICATE),
    LEAF_EKU("leaf-eku", SigningFailureReason.INVALID_CERTIFICATE),
    LEAF_BASIC_CONSTRAINTS("leaf-basic-constraints", SigningFailureReason.INVALID_CERTIFICATE),
    LEAF_KEY_USAGE("leaf-key-usage", SigningFailureReason.INVALID_CERTIFICATE),
    INTERMEDIATE_SAN("intermediate-san", SigningFailureReason.INVALID_CERTIFICATE),
    INTERMEDIATE_EKU("intermediate-eku", SigningFailureReason.INVALID_CERTIFICATE),
    INTERMEDIATE_BASIC_CONSTRAINTS("intermediate-basic-constraints", SigningFailureReason.INVALID_CERTIFICATE),
    INTERMEDIATE_PATH_LENGTH("intermediate-path-length", SigningFailureReason.INVALID_CERTIFICATE),
    INTERMEDIATE_KEY_USAGE("intermediate-key-usage", SigningFailureReason.INVALID_CERTIFICATE),
    ROOT_EKU("root-eku", SigningFailureReason.INVALID_CERTIFICATE),
    ROOT_PATH_LENGTH("root-path-length", SigningFailureReason.INVALID_CERTIFICATE),
    CHAIN_LINK("chain-link", SigningFailureReason.INVALID_CERTIFICATE),
    CHAIN_ROOT("chain-root", SigningFailureReason.INVALID_CERTIFICATE),
    CHAIN_NAME("chain-name", SigningFailureReason.INVALID_CERTIFICATE),
    VALIDITY_CONTAINMENT("validity-containment", SigningFailureReason.INVALID_CERTIFICATE),
    NAME_CONSTRAINTS_PERMITTED("name-constraints-permitted", SigningFailureReason.INVALID_CERTIFICATE),
    LEAF_SITE_HOST("leaf-site-host", SigningFailureReason.INVALID_CERTIFICATE),
    LEAF_LIFETIME("leaf-lifetime", SigningFailureReason.INVALID_CERTIFICATE),
    CERTIFICATE_TIME("certificate-time", SigningFailureReason.EXPIRED_PROOF),
    CERTIFICATE_SERIAL("certificate-serial", SigningFailureReason.INVALID_CERTIFICATE),

    /** Android only: the endpoint has no entry in [ResponseSigningTrustRoots]. */
    UNSUPPORTED_SITE("unsupported-site", SigningFailureReason.UNSUPPORTED_SITE),

    /** Android only: the endpoint entry has no root that decodes. */
    MISSING_ANCHOR("missing-anchor", SigningFailureReason.MISSING_ANCHOR),

    /** Android only: the pinned crypto provider is missing. */
    CRYPTO_PROVIDER("crypto-provider", SigningFailureReason.UNAVAILABLE_CRYPTO);

    /** Fails with this rule if [condition] is false. */
    fun enforce(condition: Boolean) {
        if (!condition) reject()
    }

    /** Fails with this rule. [CertificateChainVerifier.verifyChain] converts the failure to [ChainResult.Rejected]. */
    @Suppress("ThrowingInternalException") // Every signing entry point catches this bounded validation failure.
    fun reject(): Nothing = throw SigningCheckException(this)
}

/**
 * A bounded validation failure of [rule]. It is not an [IllegalArgumentException], so a catch of a third-party
 * exception never catches it by accident.
 */
internal class SigningCheckException(val rule: SigningRule) : RuntimeException("Invalid signing input: ${rule.code}")
