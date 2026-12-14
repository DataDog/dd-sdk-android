/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal

import com.datadog.android.flags.internal.model.VariationType
import com.datadog.tools.unit.forge.BaseConfigurator
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

@ExtendWith(ForgeExtension::class)
@ForgeConfiguration(BaseConfigurator::class)
internal class FlagValueConverterTest {

    // region Any

    @Test
    fun `M return a List W convert() {JSON array, Any}`(
        @StringForgery fakeItems: List<String>,
        @StringForgery fakeKey: String
    ) {
        // Given
        val fakeValue = JSONArray(fakeItems).put(JSONObject().put(fakeKey, JSONArray(fakeItems))).toString()

        // When
        val result = FlagValueConverter.convert(fakeValue, VariationType.OBJECT.value, Any::class)

        // Then
        assertThat(result.getOrNull()).isEqualTo(fakeItems + mapOf(fakeKey to fakeItems))
    }

    @Test
    fun `M return a Map W convert() {JSON object, Any}`(
        @StringForgery fakeKey: String,
        @StringForgery fakeItems: List<String>
    ) {
        // Given
        val fakeValue = JSONObject().put(fakeKey, JSONArray(fakeItems)).toString()

        // When
        val result = FlagValueConverter.convert(fakeValue, VariationType.OBJECT.value, Any::class)

        // Then
        assertThat(result.getOrNull()).isEqualTo(mapOf(fakeKey to fakeItems))
    }

    @Test
    fun `M return a parse error W convert() {JSON scalar or null, Any}`(forge: Forge) {
        // Given
        val fakeValue = forge.anElementFrom(
            forge.anInt().toString(),
            forge.aDouble().toString(),
            forge.aBool().toString(),
            "null",
            "\"${forge.anAlphabeticalString()}\"",
            forge.anAlphabeticalString()
        )

        // When
        val result = FlagValueConverter.convert(fakeValue, VariationType.OBJECT.value, Any::class)

        // Then
        assertThat(result.exceptionOrNull())
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessage("Failed to parse value '$fakeValue'")
    }

    @Test
    fun `M return a type mismatch W convert() {flag of another type, Any}`(forge: Forge) {
        // Given
        val fakeType = forge.anElementFrom(VariationType.entries - VariationType.OBJECT).value

        // When
        val result = FlagValueConverter.convert("[]", fakeType, Any::class)

        // Then
        assertThat(result.exceptionOrNull())
            .isInstanceOf(TypeMismatchException::class.java)
            .hasMessage("Flag has type '$fakeType' but JSON object or array was requested")
    }

    // endregion
}
