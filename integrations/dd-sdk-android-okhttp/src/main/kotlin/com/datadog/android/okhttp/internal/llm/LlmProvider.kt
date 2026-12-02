/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.okhttp.internal.llm

import okhttp3.HttpUrl
import java.util.Locale

/**
 * An LLM provider whose API is called directly from the app.
 *
 * The provider is detected from the exact request host, so proxies and self-hosted gateways are not detected.
 */
internal enum class LlmProvider(val attributeValue: String) {
    OPENAI("openai"),
    ANTHROPIC("anthropic"),
    GOOGLE("google");

    companion object {
        fun from(url: HttpUrl): LlmProvider? = when (url.host.lowercase(Locale.US)) {
            "api.openai.com" -> OPENAI
            "api.anthropic.com" -> ANTHROPIC
            "generativelanguage.googleapis.com" -> GOOGLE
            else -> null
        }
    }
}
