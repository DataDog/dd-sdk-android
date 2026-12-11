/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

internal class UnicodeExtensionsTest {

    @ParameterizedTest(name = "[{0}]")
    @ValueSource(strings = ["", "flag", "é中", "😀", "a😀b😀"])
    fun `M accept W isWellFormedUnicode() {no unpaired surrogate}`(value: String) {
        // When
        val isWellFormed = value.isWellFormedUnicode()

        // Then
        assertThat(isWellFormed).isTrue()
    }

    @ParameterizedTest(name = "[{0}]")
    @ValueSource(strings = ["\ud83d", "a\ud83d", "\ud83da", "\ude00", "a\ude00b", "\ude00\ud83d", "\ud83d😀"])
    fun `M reject W isWellFormedUnicode() {unpaired surrogate}`(value: String) {
        // When
        val isWellFormed = value.isWellFormedUnicode()

        // Then
        assertThat(isWellFormed).isFalse()
    }
}
