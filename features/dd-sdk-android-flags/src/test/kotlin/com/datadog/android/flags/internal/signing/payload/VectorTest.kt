/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing.payload

import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

/**
 * Runs every case in the shared `vectors.json` (libdd-rc-mobile-spike), with and without
 * the platform PKIX gate. Each rejection kind must map to the `libdd_rc_error` of the case.
 */
internal class VectorTest {

    @ParameterizedTest(name = "{0} pkix={1}")
    @MethodSource("cases")
    fun `M give the libdd-rc result W verify() { shared vector }`(case: Fixtures.Case, usePlatformPkix: Boolean) {
        val result = Fixtures.verifierFor(case, usePlatformPkix).verify(case.payload, case.envelope)
        if (case.expectedAccept) {
            assertEquals("${case.name}: ${case.description}", VerifyResult.Accepted, result)
        } else {
            assertTrue("${case.name}: want reject, got $result", result is VerifyResult.Rejected)
            assertEquals(
                "${case.name}: $result",
                case.libddRcError,
                (result as VerifyResult.Rejected).kind.libddRcError
            )
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    fun `M match the proto bytes W encode() { envelope fields }`(case: Fixtures.Case, usePlatformPkix: Boolean) {
        val expected = Fixtures.envelope(Fixtures.hex(case.certIdHex), Fixtures.base64(case.signatureB64))
        assertArrayEquals(expected, case.envelope)
    }

    @Test
    fun `M have 20 cases W load() { shared vectors }`() {
        assertEquals(20, Fixtures.cases.size)
    }

    companion object {
        @JvmStatic
        fun cases(): List<Arguments> =
            Fixtures.cases.flatMap { c -> listOf(Arguments.of(c, true), Arguments.of(c, false)) }
    }
}
