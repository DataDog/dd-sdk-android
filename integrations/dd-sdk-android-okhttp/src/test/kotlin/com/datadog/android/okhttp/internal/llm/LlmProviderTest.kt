/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.okhttp.internal.llm

import okhttp3.Headers.Companion.headersOf
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.Test

internal class LlmProviderTest {

    @Test
    fun `M detect the provider from the exact host W from()`() {
        // When / Then
        assertThat(LlmProvider.from("https://api.openai.com/v1/chat/completions".toHttpUrl()))
            .isEqualTo(LlmProvider.OPENAI)
        assertThat(LlmProvider.from("https://API.ANTHROPIC.COM/v1/messages".toHttpUrl()))
            .isEqualTo(LlmProvider.ANTHROPIC)
        assertThat(
            LlmProvider.from(
                "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent".toHttpUrl()
            )
        ).isEqualTo(LlmProvider.GOOGLE)
        assertThat(LlmProvider.from("https://api.shopist.io/products".toHttpUrl())).isNull()
        assertThat(LlmProvider.from("https://openai.com.evil.example/v1/chat/completions".toHttpUrl())).isNull()
    }

    @Test
    fun `M read the model from the request body or URL W requestedModel()`() {
        // Given
        val openAIUrl = "https://api.openai.com/v1/chat/completions".toHttpUrl()
        val geminiUrl =
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-flash-lite-latest:streamGenerateContent"
                .toHttpUrl()

        // When / Then
        assertThat(LlmProvider.OPENAI.requestedModel(openAIUrl, """{"model":"gpt-4o-mini"}""".toByteArray()))
            .isEqualTo("gpt-4o-mini")
        assertThat(LlmProvider.ANTHROPIC.requestedModel(openAIUrl, """{"model":"claude-opus-5-5"}""".toByteArray()))
            .isEqualTo("claude-opus-5-5")
        assertThat(LlmProvider.GOOGLE.requestedModel(geminiUrl, null)).isEqualTo("gemini-flash-lite-latest")
        assertThat(LlmProvider.OPENAI.requestedModel(openAIUrl, "{ not json".toByteArray())).isNull()
        assertThat(LlmProvider.OPENAI.requestedModel(openAIUrl, null)).isNull()
        assertThat(LlmProvider.GOOGLE.requestedModel("https://generativelanguage.googleapis.com/".toHttpUrl(), null))
            .isNull()
    }

    @Test
    fun `M detect a credential without reading it W hasClientSideKey()`() {
        // Given
        val url = "https://api.openai.com/v1/chat/completions".toHttpUrl()

        // When / Then
        assertThat(LlmProvider.hasClientSideKey(url, headersOf("Authorization", "Bearer sk-1"))).isTrue()
        assertThat(LlmProvider.hasClientSideKey(url, headersOf("Authorization", "Bearer "))).isFalse()
        assertThat(LlmProvider.hasClientSideKey(url, headersOf("x-api-key", "sk-ant-1"))).isTrue()
        assertThat(LlmProvider.hasClientSideKey(url, headersOf("X-Goog-Api-Key", "AIza1"))).isTrue()
        assertThat(LlmProvider.hasClientSideKey(url, headersOf("x-api-key", ""))).isFalse()
        assertThat(LlmProvider.hasClientSideKey("$url?key=AIza1".toHttpUrl(), headersOf())).isTrue()
        assertThat(LlmProvider.hasClientSideKey("$url?key=".toHttpUrl(), headersOf())).isFalse()
        assertThat(LlmProvider.hasClientSideKey(url, headersOf())).isFalse()
    }

    @Test
    fun `M read the provider timing header W providerProcessingTime()`() {
        // When / Then
        assertThat(LlmProvider.providerProcessingTime(headersOf("openai-processing-ms", "420")))
            .isCloseTo(0.42, within(0.0001))
        assertThat(
            LlmProvider.providerProcessingTime(headersOf("server-timing", "gfet4t7; dur=625.5, other;dur=1"))
        ).isCloseTo(0.6255, within(0.0001))
        assertThat(LlmProvider.providerProcessingTime(headersOf("server-timing", "cache;desc=hit"))).isNull()
        assertThat(LlmProvider.providerProcessingTime(headersOf())).isNull()
    }
}
