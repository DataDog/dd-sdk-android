/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

internal class RulesVersionTest {

    @ParameterizedTest(name = "{0} is valid")
    @ValueSource(
        strings = [
            "18",
            "18.0",
            "18.0.0.0.0",
            "1.2.3----R-S.12.9.1--.12+meta",
            "18446744073709551615.0.0",
            "1.0.0-999999999999999999999999"
        ]
    )
    fun `M parse a version W parse()`(text: String) {
        assertThat(RulesVersion.parse(text)).isNotNull()
    }

    @ParameterizedTest(name = "{0} is invalid")
    @ValueSource(
        strings = [
            "",
            "v1.2.3",
            "01.2.3",
            "1.2.3-01",
            "1.2.3-alpha..1",
            "1.2.3+build..1",
            "1.2.3-α",
            "1.2.3-",
            "1.2.3+",
            "1.2.3-alpha_1",
            "1.2.3-alpha+build+other",
            " 1.2.3",
            "1.2.3 ",
            "1.2.3.DEV",
            "1..2",
            // The browser SDK accepts a core component above 2^64 - 1. The server's evaluator does not.
            "18446744073709551616.0.0"
        ]
    )
    fun `M reject an invalid version W parse()`(text: String) {
        assertThat(RulesVersion.parse(text)).isNull()
    }

    @ParameterizedTest(name = "{0} < {1}")
    @CsvSource(
        value = [
            "1.0.0-alpha, 1.0.0-alpha.1",
            "1.0.0-alpha.1, 1.0.0-alpha.beta",
            "1.0.0-alpha.beta, 1.0.0-beta",
            "1.0.0-beta.2, 1.0.0-beta.11",
            "1.0.0-rc.1, 1.0.0",
            "1.0.0-2, 1.0.0-11",
            "1.2.3.3, 1.2.3.4",
            "18446744073709551614, 18446744073709551615"
        ]
    )
    fun `M order versions W compareTo()`(lower: String, higher: String) {
        // When
        val comparison = checkNotNull(RulesVersion.parse(lower)).compareTo(checkNotNull(RulesVersion.parse(higher)))

        // Then
        assertThat(comparison).isNegative()
    }

    @ParameterizedTest(name = "{0} = {1}")
    @CsvSource(value = ["18, 18.0.0", "1.2, 1.2.0.0", "4.0.0+build.42, 4.0.0", "1.0.0+a, 1.0.0+b"])
    fun `M ignore missing components and build metadata W compareTo()`(left: String, right: String) {
        assertThat(checkNotNull(RulesVersion.parse(left)).compareTo(checkNotNull(RulesVersion.parse(right))))
            .isZero()
    }

    @Test
    fun `M reject a configured component above 2^64 - 1 W fromConfiguration()`() {
        assertThat(RulesVersion.fromConfiguration(UfcVersion(listOf("18446744073709551616", "0"), emptyList())))
            .isNull()
        assertThat(RulesVersion.fromConfiguration(UfcVersion(emptyList(), emptyList()))).isNull()
        assertThat(RulesVersion.fromConfiguration(UfcVersion(listOf("1"), listOf("01")))).isNull()
    }
}
