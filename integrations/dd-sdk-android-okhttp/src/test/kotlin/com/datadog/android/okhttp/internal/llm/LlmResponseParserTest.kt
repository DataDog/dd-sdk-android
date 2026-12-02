/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.okhttp.internal.llm

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

internal class LlmResponseParserTest {

    @Test
    fun `M read model, tokens and finish reason W parse() {OpenAI JSON and stream}`() {
        // Given
        val expected = LlmUsage(
            modelName = "gpt-4o-mini-2024-07-18",
            inputTokens = 12,
            outputTokens = 3,
            totalTokens = 15,
            finishReason = "stop"
        )

        // When
        val json = parse(fixture("openai_response.json"), "application/json", LlmProvider.OPENAI)
        val stream = parse(fixture("openai_stream.txt"), "text/event-stream", LlmProvider.OPENAI)

        // Then
        assertThat(json).isEqualTo(expected)
        assertThat(stream).isEqualTo(expected)
    }

    @Test
    fun `M read model, tokens and finish reason W parse() {Anthropic JSON and stream}`() {
        // Given
        val expected = LlmUsage(
            modelName = "claude-haiku-4-5",
            inputTokens = 20,
            outputTokens = 7,
            totalTokens = 27,
            finishReason = "end_turn"
        )

        // When
        val json = parse(fixture("anthropic_response.json"), "application/json", LlmProvider.ANTHROPIC)
        val stream = parse(fixture("anthropic_stream.txt"), "text/event-stream; charset=utf-8", LlmProvider.ANTHROPIC)

        // Then
        assertThat(json).isEqualTo(expected)
        assertThat(stream).isEqualTo(expected)
    }

    @Test
    fun `M read model, tokens and finish reason W parse() {Gemini JSON and stream}`() {
        // Given
        val expected = LlmUsage(
            modelName = "gemini-2.5-flash",
            inputTokens = 8,
            outputTokens = 4,
            totalTokens = 12,
            finishReason = "stop"
        )

        // When
        val json = parse(fixture("gemini_response.json"), "application/json", LlmProvider.GOOGLE)
        val stream = parse(fixture("gemini_stream.txt"), "text/event-stream", LlmProvider.GOOGLE)

        // Then
        assertThat(json).isEqualTo(expected)
        assertThat(stream).isEqualTo(expected)
    }

    @Test
    fun `M return null W parse() {body without LLM data}`() {
        // Given
        val openAIBody = fixture("openai_response.json")

        // When / Then
        assertThat(parse(openAIBody, "text/html", LlmProvider.OPENAI)).isNull()
        assertThat(parse(openAIBody, null, LlmProvider.OPENAI)).isNull()
        assertThat(parse("{ not json", "application/json", LlmProvider.OPENAI)).isNull()
        assertThat(
            parse(
                """{"error":{"type":"invalid_request_error","message":"Incorrect API key"}}""",
                "application/json",
                LlmProvider.OPENAI
            )
        ).isNull()
        assertThat(parse("data: [DONE]\n\n", "text/event-stream", LlmProvider.OPENAI)).isNull()
    }

    private fun parse(body: String, mimeType: String?, provider: LlmProvider): LlmUsage? =
        LlmResponseParser.parse(body.toByteArray(Charsets.UTF_8), mimeType, provider)

    private fun fixture(name: String): String {
        val stream = checkNotNull(javaClass.classLoader?.getResourceAsStream("llm/$name")) { "Missing fixture $name" }
        return stream.use { it.readBytes().toString(Charsets.UTF_8) }
    }
}
