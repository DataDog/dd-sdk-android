/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.okhttp.internal.llm

import com.datadog.android.internal.network.HttpSpec
import okhttp3.Request
import okhttp3.Response
import java.util.Locale
import java.util.concurrent.TimeUnit

/** POC switch for LLM request tracking. Not exposed in the public configuration. */
internal object LlmTracking {
    const val IS_ENABLED: Boolean = true
}

/**
 * Tag set on requests sent to an LLM provider.
 *
 * @param provider the provider the request is sent to.
 * @param requestStartNs when the RUM resource started, in monotonic nanoseconds.
 * @param requestedModel the model the app asked for, if found.
 */
internal class LlmCall(val provider: LlmProvider, val requestStartNs: Long, val requestedModel: String?) {
    /** Set when the response body must be read by the app before the resource stops (streamed responses). */
    @Volatile
    var responseBody: LlmResponseBody? = null
}

/**
 * RUM resource attributes added to LLM requests. The names and values match the iOS SDK.
 */
internal object LlmResourceAttributes {
    const val MODEL_PROVIDER: String = "llm.model_provider"
    const val MODEL_NAME: String = "llm.model_name"

    /** The model the app asked for, to compare with [MODEL_NAME] (the model that answered). */
    const val REQUESTED_MODEL: String = "llm.requested_model"

    /** Whether the request carries a provider credential, meaning the app ships an API key or token. */
    const val CLIENT_SIDE_KEY: String = "llm.client_side_key"

    /** Seconds the provider reports spending on the request, to compare with the network timings. */
    const val PROVIDER_PROCESSING_TIME: String = "llm.provider_processing_time"

    const val INPUT_TOKENS: String = "llm.input_tokens"
    const val OUTPUT_TOKENS: String = "llm.output_tokens"
    const val TOTAL_TOKENS: String = "llm.total_tokens"
    const val FINISH_REASON: String = "llm.finish_reason"

    /** Estimated US dollars from the reported model and token counts, using the POC price table. */
    const val ESTIMATED_COST: String = "llm.estimated_cost"

    /** Seconds between the request start and the first chunk of a streamed response body. */
    const val TIME_TO_FIRST_TOKEN: String = "llm.time_to_first_token"

    /** Longest time in seconds between two chunks of a streamed response, on the network side. */
    const val LONGEST_NETWORK_GAP: String = "llm.longest_network_gap"

    /** Seconds per output token while streaming: (last chunk - first chunk) / output tokens. */
    const val TIME_PER_OUTPUT_TOKEN: String = "llm.time_per_output_token"

    /**
     * @param call the LLM request
     * @param sentRequest the request as sent, read for its URL and headers only
     * @param response the response, read for its status code and headers only, or `null` if the request failed
     * @param body the response body, or `null` if it couldn't be read
     * @param chunkTiming when the chunks of a streamed body were read, or `null` if the body wasn't streamed
     */
    fun build(
        call: LlmCall,
        sentRequest: Request,
        response: Response?,
        body: ByteArray?,
        chunkTiming: LlmChunkTiming?
    ): Map<String, Any?> {
        val attributes = mutableMapOf<String, Any?>(
            MODEL_PROVIDER to call.provider.attributeValue,
            CLIENT_SIDE_KEY to LlmProvider.hasClientSideKey(sentRequest.url, sentRequest.headers)
        )
        call.requestedModel?.let { attributes[REQUESTED_MODEL] = it }
        if (response == null) return attributes

        LlmProvider.providerProcessingTime(response.headers)?.let { attributes[PROVIDER_PROCESSING_TIME] = it }
        val mimeType = response.header(HttpSpec.Header.CONTENT_TYPE)?.lowercase(Locale.US)
        val usage = body?.let { LlmResponseParser.parse(it, mimeType, call.provider) }
        usage?.modelName?.let { attributes[MODEL_NAME] = it }
        usage?.inputTokens?.let { attributes[INPUT_TOKENS] = it }
        usage?.outputTokens?.let { attributes[OUTPUT_TOKENS] = it }
        usage?.totalTokens?.let { attributes[TOTAL_TOKENS] = it }
        usage?.finishReason?.let { attributes[FINISH_REASON] = it }
        LlmPricing.estimatedCost(usage?.modelName, usage?.inputTokens, usage?.outputTokens)?.let {
            attributes[ESTIMATED_COST] = it
        }

        // Streaming timings only make sense for successful streamed responses. Some providers (Gemini) send
        // errors as `text/event-stream` when streaming was requested, and an error has no first token.
        val isSuccessfulStream = response.code in SUCCESS_STATUS_CODES &&
            mimeType?.contains(HttpSpec.ContentType.TEXT_EVENT_STREAM) == true
        if (isSuccessfulStream && chunkTiming != null) {
            attributes.putStreamTimings(call, chunkTiming, usage?.outputTokens)
        }
        return attributes
    }

    private fun MutableMap<String, Any?>.putStreamTimings(
        call: LlmCall,
        chunkTiming: LlmChunkTiming,
        outputTokens: Long?
    ) {
        val firstChunkTimeNs = chunkTiming.firstChunkTimeNs
        val lastChunkTimeNs = chunkTiming.lastChunkTimeNs
        if (firstChunkTimeNs != null && firstChunkTimeNs >= call.requestStartNs) {
            this[TIME_TO_FIRST_TOKEN] = (firstChunkTimeNs - call.requestStartNs).toSeconds()
        }
        chunkTiming.longestChunkGapNs?.let { this[LONGEST_NETWORK_GAP] = it.toSeconds() }
        val streamingTimeNs = if (firstChunkTimeNs != null && lastChunkTimeNs != null) {
            lastChunkTimeNs - firstChunkTimeNs
        } else {
            0L
        }
        if (streamingTimeNs > 0L && outputTokens != null && outputTokens > 0L) {
            this[TIME_PER_OUTPUT_TOKEN] = streamingTimeNs.toSeconds() / outputTokens
        }
    }

    private fun Long.toSeconds(): Double = toDouble() / TimeUnit.SECONDS.toNanos(1)

    private const val FIRST_SUCCESS_STATUS_CODE = 200
    private const val LAST_SUCCESS_STATUS_CODE = 299
    private val SUCCESS_STATUS_CODES = FIRST_SUCCESS_STATUS_CODE..LAST_SUCCESS_STATUS_CODE
}
