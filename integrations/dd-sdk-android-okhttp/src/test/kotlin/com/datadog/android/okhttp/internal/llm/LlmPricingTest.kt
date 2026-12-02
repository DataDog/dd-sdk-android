/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.okhttp.internal.llm

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

internal class LlmPricingTest {

    @ParameterizedTest
    @CsvSource(
        "gpt-4o-mini, 1000000, 1000000, 0.75",
        "claude-opus-5-5, 1000, 1000, 0.024",
        "gemini-3.5-flash-lite, 1000000, 1000000, 2.8",
        "GPT-4O-MINI-2024-07-18, 12, 3, 0.0000036"
    )
    fun `M match iOS standard model prices W estimatedCost()`(
        modelName: String,
        inputTokens: Long,
        outputTokens: Long,
        expectedCost: Double
    ) {
        // When
        val cost = LlmPricing.estimatedCost(modelName, inputTokens, outputTokens)

        // Then
        assertThat(cost).isCloseTo(expectedCost, within(1e-12))
    }

    @Test
    fun `M omit cost W estimatedCost() {unknown model}`() {
        // When / Then
        assertThat(LlmPricing.estimatedCost("some-unknown-model", inputTokens = 10, outputTokens = 10)).isNull()
    }

    @Test
    fun `M omit cost W estimatedCost() {missing model or token count}`() {
        // When / Then
        assertThat(LlmPricing.estimatedCost(null, inputTokens = 10, outputTokens = 10)).isNull()
        assertThat(LlmPricing.estimatedCost("gpt-4o-mini", inputTokens = null, outputTokens = 10)).isNull()
        assertThat(LlmPricing.estimatedCost("gpt-4o-mini", inputTokens = 10, outputTokens = null)).isNull()
    }

    @Test
    fun `M report zero cost W estimatedCost() {zero usage}`() {
        // When / Then
        assertThat(LlmPricing.estimatedCost("gpt-4o-mini", inputTokens = 0, outputTokens = 0)).isZero()
    }
}
