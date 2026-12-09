/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.tracking

import com.datadog.android.flags.utils.forge.ForgeConfigurator
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.RepeatedTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

@ExtendWith(ForgeExtension::class)
@ForgeConfiguration(ForgeConfigurator::class)
internal class ExposureCacheHashTest {

    @Test
    fun `M return the same hash W of() {same fields}`(forge: Forge) {
        // Given
        val fakeFields = forge.aList { aNullable { anAlphaNumericalString() } }

        // When
        val first = ExposureCacheHash.of(fakeFields)
        val second = ExposureCacheHash.of(fakeFields.toList())

        // Then
        assertThat(first).isEqualTo(second)
    }

    @Test
    fun `M return different hashes W of() {same text in other fields}`(
        @StringForgery fakeFirst: String,
        @StringForgery fakeSecond: String
    ) {
        // When
        val hashes = listOf(
            ExposureCacheHash.of(listOf(fakeFirst, fakeSecond)),
            ExposureCacheHash.of(listOf(fakeFirst + fakeSecond)),
            ExposureCacheHash.of(listOf(fakeFirst + fakeSecond, "")),
            ExposureCacheHash.of(listOf("", fakeFirst + fakeSecond)),
            ExposureCacheHash.of(listOf(fakeFirst, fakeSecond, null)),
            ExposureCacheHash.of(listOf(fakeFirst, null, fakeSecond)),
            ExposureCacheHash.of(listOf(fakeFirst, fakeSecond, "-"))
        )

        // Then
        assertThat(hashes).doesNotHaveDuplicates()
    }

    @Test
    fun `M return different hashes W of() {fields differ only in unpaired surrogates}`(
        @StringForgery fakeText: String
    ) {
        // When
        val hashes = listOf(
            ExposureCacheHash.of(listOf(fakeText + "\uD800")),
            ExposureCacheHash.of(listOf(fakeText + "\uDC00")),
            ExposureCacheHash.of(listOf(fakeText + "?")),
            ExposureCacheHash.of(listOf(fakeText + "�"))
        )

        // Then
        assertThat(hashes).doesNotHaveDuplicates()
    }

    @RepeatedTest(8)
    fun `M read the hash W fromHex(toHex())`(@LongForgery fakeHash: Long) {
        // When
        val hex = ExposureCacheHash.toHex(fakeHash)

        // Then
        assertThat(hex).matches("[0-9a-f]{16}")
        assertThat(ExposureCacheHash.fromHex(hex, 0)).isEqualTo(fakeHash)
    }

    @Test
    fun `M pad and keep the sign bits W toHex()`() {
        // When / Then
        assertThat(ExposureCacheHash.toHex(0L)).isEqualTo("0000000000000000")
        assertThat(ExposureCacheHash.toHex(-1L)).isEqualTo("ffffffffffffffff")
        assertThat(ExposureCacheHash.toHex(Long.MIN_VALUE)).isEqualTo("8000000000000000")
    }

    @Test
    fun `M read the hash at the index W fromHex()`(
        @LongForgery fakeHash: Long,
        @StringForgery fakePrefix: String,
        @StringForgery fakeSuffix: String
    ) {
        // Given
        val text = fakePrefix + ExposureCacheHash.toHex(fakeHash) + fakeSuffix

        // When
        val hash = ExposureCacheHash.fromHex(text, fakePrefix.length)

        // Then
        assertThat(hash).isEqualTo(fakeHash)
    }

    @Test
    fun `M return null W fromHex() {not 16 lowercase hexadecimal digits at the index}`(
        @StringForgery(regex = "[0-9a-f]{1,15}") fakeShort: String,
        @StringForgery(regex = "[0-9a-f]{15}[A-Fg-z]") fakeNotHex: String,
        @StringForgery(regex = "[0-9a-f]{16}") fakeHex: String
    ) {
        // When / Then
        assertThat(ExposureCacheHash.fromHex(fakeShort, 0)).isNull()
        assertThat(ExposureCacheHash.fromHex(fakeNotHex, 0)).isNull()
        assertThat(ExposureCacheHash.fromHex("", 0)).isNull()
        assertThat(ExposureCacheHash.fromHex(fakeHex, 1)).isNull()
        assertThat(ExposureCacheHash.fromHex(fakeHex, -1)).isNull()
    }
}
