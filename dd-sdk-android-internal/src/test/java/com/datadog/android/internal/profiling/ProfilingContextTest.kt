/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.internal.profiling

import com.datadog.android.internal.FeatureContextKeys
import fr.xgouchet.elmyr.annotation.BoolForgery
import fr.xgouchet.elmyr.annotation.FloatForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions

@Extensions(
    ExtendWith(ForgeExtension::class)
)
internal class ProfilingContextTest {

    @Test
    fun `M return the published context W profilingContext()`(
        @FloatForgery(min = 0f, max = 100f) fakeSampleRate: Float,
        @BoolForgery fakeIsRunning: Boolean
    ) {
        // Given
        val fakeProfilingContext = ProfilingContext(
            continuousSampleRate = fakeSampleRate,
            isProfilerRunning = fakeIsRunning
        )
        val featureContext = mapOf(FeatureContextKeys.PROFILING_CONTEXT to fakeProfilingContext)

        // When
        val result = featureContext.profilingContext()

        // Then
        assertThat(result).isSameAs(fakeProfilingContext)
    }

    @Test
    fun `M return null W profilingContext() {entry absent}`() {
        // When
        val result = emptyMap<String, Any?>().profilingContext()

        // Then
        assertThat(result).isNull()
    }

    @Test
    fun `M return null W profilingContext() {entry has unexpected type}`(
        @StringForgery fakeValue: String
    ) {
        // Given
        val featureContext = mapOf(FeatureContextKeys.PROFILING_CONTEXT to fakeValue)

        // When
        val result = featureContext.profilingContext()

        // Then
        assertThat(result).isNull()
    }
}
