/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.okhttp.internal.llm

import java.util.Locale

/** Standard-rate cost estimates matching the iOS POC; cached-input, batch and priority prices are ignored. */
internal object LlmPricing {

    private const val TOKENS_PER_MILLION = 1_000_000.0

    // US dollars per million tokens, matching the iOS table checked on December 2, 2026.
    @Suppress("MagicNumber") // Model rates are table data.
    private val pricesPerMillionTokens = mapOf(
        "gpt-4o-mini" to TokenPrice(input = 0.15, output = 0.60),
        "claude-opus-5-5" to TokenPrice(input = 4.00, output = 20.00),
        "gemini-3.5-flash-lite" to TokenPrice(input = 0.30, output = 2.50)
    )

    /** Dated model versions use the longest matching prefix; missing usage or an unknown model has no estimate. */
    fun estimatedCost(modelName: String?, inputTokens: Long?, outputTokens: Long?): Double? {
        if (modelName == null || inputTokens == null || outputTokens == null) return null
        val normalizedModel = modelName.lowercase(Locale.US)
        var longestPrefixLength = 0
        var price: TokenPrice? = null
        for ((prefix, candidate) in pricesPerMillionTokens) {
            if (prefix.length > longestPrefixLength && normalizedModel.startsWith(prefix)) {
                longestPrefixLength = prefix.length
                price = candidate
            }
        }
        return price?.let {
            (inputTokens.toDouble() * it.input + outputTokens.toDouble() * it.output) / TOKENS_PER_MILLION
        }
    }

    private class TokenPrice(val input: Double, val output: Double)
}
