/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

@file:OptIn(ExperimentalFlagsApi::class)

package com.datadog.android.flags.internal.signing

import com.datadog.android.flags.ExperimentalFlagsApi
import com.datadog.android.flags.ResponseSigningFailureReason
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

/** The chain step reports every INVALID_PROOF of the core as `invalid-certificate`, as for the Kotlin chain rules. */
internal class RustChainVerifierTest {

    @ParameterizedTest(name = "{0} -> {1}, {2}")
    @CsvSource(
        "17, INVALID_SIGNATURE, signature-mismatch",
        "8, EXPIRED_PROOF, certificate-time",
        "9, EXPIRED_PROOF, certificate-time",
        "10, INVALID_CERTIFICATE, leaf-site-host",
        "11, INVALID_CERTIFICATE, name-constraints-permitted",
        "3, INVALID_CERTIFICATE, chain-link",
        "13, INVALID_CERTIFICATE, chain-link",
        "18, UNAVAILABLE_CRYPTO, crypto-provider",
        "21, UNAVAILABLE_CRYPTO, crypto-provider",
        "22, UNAVAILABLE_CRYPTO, crypto-provider",
        "-1, UNAVAILABLE_CRYPTO, crypto-provider"
    )
    fun `M map the core result W failure()`(kind: Int, reason: ResponseSigningFailureReason, rule: String) {
        // When
        val (gotReason, gotRule) = RustChainVerifier.failure(kind)

        // Then
        assertThat(gotReason).isEqualTo(reason)
        assertThat(gotRule).isEqualTo(rule)
    }
}
