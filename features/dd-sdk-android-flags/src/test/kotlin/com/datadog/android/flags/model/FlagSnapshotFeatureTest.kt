/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.model

import com.datadog.android.flags.model.FlagSnapshotFeature.Value
import com.datadog.android.flags.utils.forge.ForgeConfigurator
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

@ExtendWith(ForgeExtension::class)
@ForgeConfiguration(ForgeConfigurator::class)
internal class FlagSnapshotFeatureTest {
    @Test
    fun `M compare snapshot fields by value W equals() hashCode() and toString()`(forge: Forge) {
        // Given
        val key = forge.anAlphabeticalString()
        val text = forge.anAlphabeticalString()
        val destinations = listOf(forge.anAlphabeticalString())
        val feature = FlagSnapshotFeature(key, text, destinations)

        // When
        val equal = feature == FlagSnapshotFeature(key, Value.Text(text), destinations.toList())
        val hash = feature.hashCode()
        val description = feature.toString()

        // Then
        assertThat(equal).isTrue()
        assertThat(feature).isNotEqualTo(FlagSnapshotFeature("$key-2", text, destinations))
        assertThat(feature).isNotEqualTo(FlagSnapshotFeature(key, "$text-2", destinations))
        assertThat(feature).isNotEqualTo(FlagSnapshotFeature(key, text, emptyList()))
        assertThat(hash).isEqualTo(31 * (31 * key.hashCode() + text.hashCode()) + destinations.hashCode())
        assertThat(description)
            .isEqualTo("FlagSnapshotFeature(key=$key, value=Text(text=$text), destinations=$destinations)")
    }

    @Test
    fun `M retain scalar value semantics W equals() hashCode() and toString()`(forge: Forge) {
        // Given
        val boolean = forge.aBool()
        val bool = Value.Bool(boolean)
        val nan = Value.Numeric(Double.NaN)
        val signedZero = Value.Numeric(-0.0)

        // When
        val equalNaNs = nan == Value.Numeric(Double.fromBits(0x7ff8000000000001))
        val equalZeros = signedZero == Value.Numeric(0.0)

        // Then
        assertThat(equalNaNs).isTrue()
        assertThat(equalZeros).isFalse()
        assertThat(nan.hashCode()).isEqualTo(Double.NaN.hashCode())
        assertThat(signedZero.toString()).isEqualTo("Numeric(number=-0.0)")
        assertThat(bool).isEqualTo(Value.Bool(boolean))
        assertThat(bool).isNotEqualTo(Value.Bool(!boolean))
        assertThat(bool.hashCode()).isEqualTo(boolean.hashCode())
        assertThat(bool.toString()).isEqualTo("Bool(boolean=$boolean)")
    }
}
