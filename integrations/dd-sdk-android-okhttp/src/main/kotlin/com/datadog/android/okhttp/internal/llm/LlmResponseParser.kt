/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.okhttp.internal.llm

import com.datadog.android.internal.network.HttpSpec
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.Locale

/** Model and token usage read from an LLM provider response. */
internal data class LlmUsage(
    val modelName: String? = null,
    val inputTokens: Long? = null,
    val outputTokens: Long? = null,
    val totalTokens: Long? = null,
    val finishReason: String? = null
) {
    /** Returns a copy where the non-null values of [other] replace these ones. */
    fun mergedWith(other: LlmUsage) = LlmUsage(
        modelName = other.modelName ?: modelName,
        inputTokens = other.inputTokens ?: inputTokens,
        outputTokens = other.outputTokens ?: outputTokens,
        totalTokens = other.totalTokens ?: totalTokens,
        finishReason = other.finishReason ?: finishReason
    )
}

/**
 * Reads [LlmUsage] from LLM provider response bodies.
 *
 * Supports JSON bodies and Server-Sent Events (streamed) bodies. In streams, usage usually arrives in the
 * last events, so values from later events replace earlier ones. Prompt and completion text are never read.
 *
 * Mirrors `LLMResponseParser` of the iOS SDK, so both platforms report the same values.
 */
internal object LlmResponseParser {

    fun parse(body: ByteArray, mimeType: String?, provider: LlmProvider): LlmUsage? {
        val lowercasedMimeType = mimeType?.lowercase(Locale.US).orEmpty()
        val text = body.toString(Charsets.UTF_8)
        val payloads = when {
            lowercasedMimeType.contains(HttpSpec.ContentType.TEXT_EVENT_STREAM) -> serverSentEventPayloads(text)
            lowercasedMimeType.contains(JSON) -> listOf(text)
            else -> return null
        }

        var usage = LlmUsage()
        payloads.forEach { payload ->
            val event = decodeEvent(payload, provider)
            if (event != null) {
                usage = usage.mergedWith(event)
            }
        }

        // Anthropic doesn't report a total, so it is computed from input and output tokens.
        val inputTokens = usage.inputTokens
        val outputTokens = usage.outputTokens
        if (usage.totalTokens == null && inputTokens != null && outputTokens != null) {
            usage = usage.copy(totalTokens = inputTokens + outputTokens)
        }
        usage = usage.copy(finishReason = usage.finishReason?.lowercase(Locale.US))
        return if (usage == LlmUsage()) null else usage
    }

    /** Returns the `data:` payloads of a Server-Sent Events body, without the `[DONE]` terminator. */
    private fun serverSentEventPayloads(text: String): List<String> = text.lines().mapNotNull { line ->
        if (!line.startsWith(SSE_DATA_PREFIX)) return@mapNotNull null
        val payload = line.removePrefix(SSE_DATA_PREFIX).trim { it == ' ' || it == '\t' }
        if (payload.isEmpty() || payload == SSE_DONE) null else payload
    }

    /**
     * Decodes one JSON response or streamed event. Like the iOS decoder, an event where a read field has an
     * unexpected type is skipped as a whole.
     */
    private fun decodeEvent(payload: String, provider: LlmProvider): LlmUsage? {
        val json = try {
            @Suppress("UnsafeThirdPartyFunctionCall") // JSONException is caught below
            JSONObject(payload)
        } catch (@Suppress("SwallowedException") _: JSONException) {
            return null
        }
        val reader = JsonReader()
        val event = LlmResponsePayload(json, reader)
        return if (reader.hasTypeMismatch) null else event.usage(provider)
    }

    private const val JSON = "json"
    private const val SSE_DATA_PREFIX = "data:"
    private const val SSE_DONE = "[DONE]"
}

/**
 * Fields read from a JSON response or from one streamed event, for all supported providers.
 * Every field is read when the payload is created, so that [JsonReader.hasTypeMismatch] covers all of them.
 */
private class LlmResponsePayload(json: JSONObject, reader: JsonReader) {
    // OpenAI and Anthropic
    private val model = reader.string(json, "model")
    private val usage = reader.obj(json, "usage")?.let { Usage(it, reader) }

    // OpenAI
    private val choicesFinishReasons = reader.objects(json, "choices")?.map { reader.string(it, "finish_reason") }

    // Anthropic
    private val stopReason = reader.string(json, "stop_reason")
    private val deltaStopReason = reader.obj(json, "delta")?.let { reader.string(it, "stop_reason") }
    private val message = reader.obj(json, "message")
    private val messageModel = message?.let { reader.string(it, "model") }
    private val messageUsage = message?.let { reader.obj(it, "usage") }?.let { Usage(it, reader) }

    // Gemini
    private val modelVersion = reader.string(json, "modelVersion")
    private val candidatesFinishReasons =
        reader.objects(json, "candidates")?.map { reader.string(it, "finishReason") }
    private val usageMetadata = reader.obj(json, "usageMetadata")
    private val promptTokenCount = usageMetadata?.let { reader.long(it, "promptTokenCount") }
    private val candidatesTokenCount = usageMetadata?.let { reader.long(it, "candidatesTokenCount") }
    private val totalTokenCount = usageMetadata?.let { reader.long(it, "totalTokenCount") }

    fun usage(provider: LlmProvider): LlmUsage = when (provider) {
        LlmProvider.OPENAI -> LlmUsage(
            modelName = model,
            inputTokens = usage?.promptTokens,
            outputTokens = usage?.completionTokens,
            totalTokens = usage?.totalTokens,
            finishReason = choicesFinishReasons?.firstOrNull()
        )
        // In streams, `message_start` carries the model and input tokens in `message`.
        LlmProvider.ANTHROPIC -> LlmUsage(
            modelName = messageModel,
            inputTokens = messageUsage?.inputTokens,
            outputTokens = messageUsage?.outputTokens
        ).mergedWith(
            LlmUsage(
                modelName = model,
                inputTokens = usage?.inputTokens,
                outputTokens = usage?.outputTokens,
                finishReason = stopReason ?: deltaStopReason
            )
        )
        LlmProvider.GOOGLE -> LlmUsage(
            modelName = modelVersion,
            inputTokens = promptTokenCount,
            outputTokens = candidatesTokenCount,
            totalTokens = totalTokenCount,
            finishReason = candidatesFinishReasons?.firstOrNull()
        )
    }

    private class Usage(json: JSONObject, reader: JsonReader) {
        val promptTokens = reader.long(json, "prompt_tokens")
        val completionTokens = reader.long(json, "completion_tokens")
        val totalTokens = reader.long(json, "total_tokens")
        val inputTokens = reader.long(json, "input_tokens")
        val outputTokens = reader.long(json, "output_tokens")
    }
}

/**
 * Reads optional typed values. A missing or `null` value reads as `null`. A value of another type also reads
 * as `null` and sets [hasTypeMismatch].
 */
private class JsonReader {
    var hasTypeMismatch = false
        private set

    fun string(json: JSONObject, key: String): String? = typed(json.opt(key)) { it as? String }

    fun long(json: JSONObject, key: String): Long? = typed(json.opt(key)) { value ->
        when (value) {
            is Int -> value.toLong()
            is Long -> value
            is Number -> value.toDouble().let { if (it % 1.0 == 0.0) it.toLong() else null }
            else -> null
        }
    }

    fun obj(json: JSONObject, key: String): JSONObject? = typed(json.opt(key)) { it as? JSONObject }

    fun objects(json: JSONObject, key: String): List<JSONObject>? = typed(json.opt(key)) { value ->
        (value as? JSONArray)?.let { array ->
            @Suppress("UnsafeThirdPartyFunctionCall") // indices are within the array bounds
            (0 until array.length()).mapNotNull { index -> typed(array.opt(index)) { it as? JSONObject } }
        }
    }

    private fun <T : Any> typed(value: Any?, convert: (Any) -> T?): T? {
        if (value == null || value == JSONObject.NULL) return null
        val converted = convert(value)
        if (converted == null) {
            hasTypeMismatch = true
        }
        return converted
    }
}
