/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.gradle.config

import fr.xgouchet.elmyr.annotation.IntForgery
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

@ExtendWith(ForgeExtension::class)
internal class AndroidConfigTest {

    @Test
    fun `M return major and minor W parseCompileSdk() {default COMPILE_SDK}`() {
        // When
        val parsed = parseCompileSdk(AndroidConfig.COMPILE_SDK)

        // Then
        assertThat(parsed).isEqualTo(ParsedCompileSdk(major = 37, minor = 2))
    }

    @Test
    fun `M return major and minor W parseCompileSdk() {major and minor version}`(
        @IntForgery(min = 1) major: Int,
        @IntForgery(min = 0) minor: Int
    ) {
        // When
        val parsed = parseCompileSdk("$major.$minor")

        // Then
        assertThat(parsed).isEqualTo(ParsedCompileSdk(major = major, minor = minor))
    }

    @Test
    fun `M return major with null minor W parseCompileSdk() {major-only version}`(
        @IntForgery(min = 1) major: Int
    ) {
        // When
        val parsed = parseCompileSdk(major.toString())

        // Then
        assertThat(parsed).isEqualTo(ParsedCompileSdk(major = major, minor = null))
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "abc", "37.", ".2", "37.abc", "37.2.1", "0", "-1", "37.-1"])
    fun `M throw IllegalArgumentException W parseCompileSdk() {malformed version}`(invalidVersion: String) {
        // When / Then
        assertThatThrownBy { parseCompileSdk(invalidVersion) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }
}
