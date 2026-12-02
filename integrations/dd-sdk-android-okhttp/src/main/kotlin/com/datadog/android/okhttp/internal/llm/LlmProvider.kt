/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.okhttp.internal.llm

import okhttp3.Headers
import okhttp3.HttpUrl
import org.json.JSONException
import org.json.JSONObject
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

    /** The model the app asked for: `model` in the JSON body (OpenAI, Anthropic), or the URL path (Gemini). */
    fun requestedModel(url: HttpUrl, body: ByteArray?): String? = when (this) {
        OPENAI, ANTHROPIC -> body?.let { modelInJsonBody(it) }
        GOOGLE -> {
            // e.g. `/v1beta/models/gemini-flash-lite-latest:streamGenerateContent`
            val segments = url.pathSegments

            @Suppress("UnsafeThirdPartyFunctionCall") // indexOf doesn't throw
            val index = segments.indexOf(MODELS_PATH_SEGMENT)
            segments.getOrNull(index + 1)
                ?.takeIf { index >= 0 && it.isNotEmpty() }
                ?.substringBefore(':')
        }
    }

    private fun modelInJsonBody(body: ByteArray): String? = try {
        @Suppress("UnsafeThirdPartyFunctionCall") // JSONException is caught below
        JSONObject(body.toString(Charsets.UTF_8)).opt(MODEL_KEY) as? String
    } catch (@Suppress("SwallowedException") _: JSONException) {
        null
    }

    companion object {
        fun from(url: HttpUrl): LlmProvider? = when (url.host.lowercase(Locale.US)) {
            "api.openai.com" -> OPENAI
            "api.anthropic.com" -> ANTHROPIC
            "generativelanguage.googleapis.com" -> GOOGLE
            else -> null
        }

        /**
         * Whether the request carries a provider credential, meaning the app ships an API key or token.
         * Only checks that a credential is present. Its value is never read or recorded.
         */
        fun hasClientSideKey(url: HttpUrl, headers: Headers): Boolean {
            val authorization = headers[AUTHORIZATION_HEADER].orEmpty()
            val hasBearerToken = authorization.lowercase(Locale.US).startsWith(BEARER_PREFIX) &&
                authorization.length > BEARER_PREFIX.length
            val hasKeyHeader = KEY_HEADERS.any { !headers[it].isNullOrEmpty() }

            @Suppress("UnsafeThirdPartyFunctionCall") // queryParameterValues doesn't throw
            val hasKeyParameter = url.queryParameterValues(KEY_QUERY_PARAMETER).any { !it.isNullOrEmpty() }
            return hasBearerToken || hasKeyHeader || hasKeyParameter
        }

        /**
         * Time the provider reports spending on the request, in seconds: `openai-processing-ms`,
         * or the first `dur=` (milliseconds) of `server-timing` (Gemini, Anthropic).
         */
        fun providerProcessingTime(headers: Headers): Double? {
            headers[OPENAI_PROCESSING_MS_HEADER]?.toDoubleOrNull()?.let { return it / MILLISECONDS_PER_SECOND }
            @Suppress("UnsafeThirdPartyFunctionCall") // values() doesn't throw
            val serverTiming = headers.values(SERVER_TIMING_HEADER).joinToString(", ")

            @Suppress("UnsafeThirdPartyFunctionCall") // find() only throws for a start index out of bounds
            val milliseconds = DURATION_REGEX.find(serverTiming)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
            return milliseconds?.let { it / MILLISECONDS_PER_SECOND }
        }

        private const val MODELS_PATH_SEGMENT = "models"
        private const val MODEL_KEY = "model"
        private const val AUTHORIZATION_HEADER = "Authorization"
        private const val BEARER_PREFIX = "bearer "
        private val KEY_HEADERS = listOf("x-api-key", "x-goog-api-key")
        private const val KEY_QUERY_PARAMETER = "key"
        private const val OPENAI_PROCESSING_MS_HEADER = "openai-processing-ms"
        private const val SERVER_TIMING_HEADER = "server-timing"
        private val DURATION_REGEX = Regex("""dur=([0-9]+(\.[0-9]+)?)""")
        private const val MILLISECONDS_PER_SECOND = 1_000.0
    }
}
