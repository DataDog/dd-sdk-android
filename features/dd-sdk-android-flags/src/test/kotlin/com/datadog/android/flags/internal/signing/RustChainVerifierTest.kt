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
import org.assertj.core.api.Assertions.catchThrowableOfType
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

/** The chain step reports every INVALID_PROOF of the core as `invalid-certificate`, as for the Kotlin chain rules. */
internal class RustChainVerifierTest {

    @ParameterizedTest(name = "{0} -> {1}, {2}")
    @CsvSource(
        "8, EXPIRED_PROOF, ''",
        "9, EXPIRED_PROOF, ''",
        "10, INVALID_PROOF, leaf-site-host",
        "11, INVALID_PROOF, name-constraints-permitted",
        "3, INVALID_PROOF, ''",
        "13, INVALID_PROOF, ''",
        "18, UNAVAILABLE_CRYPTO, crypto-provider",
        "21, UNAVAILABLE_CRYPTO, crypto-provider",
        "22, UNAVAILABLE_CRYPTO, crypto-provider",
        "-1, UNAVAILABLE_CRYPTO, crypto-provider"
    )
    fun `M map the core result W failure()`(kind: Int, reason: ResponseSigningFailureReason, rule: String?) {
        // When
        val failure = catchThrowableOfType(SigningCheckException::class.java) { RustChainVerifier.failure(kind) }

        // Then
        assertThat(failure.reason).isEqualTo(reason)
        assertThat(failure.rule).isEqualTo(rule?.ifEmpty { null })
    }
}
