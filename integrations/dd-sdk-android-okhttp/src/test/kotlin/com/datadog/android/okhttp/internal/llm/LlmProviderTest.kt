/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.okhttp.internal.llm

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.assertj.core.api.Assertions.assertThat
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
}
