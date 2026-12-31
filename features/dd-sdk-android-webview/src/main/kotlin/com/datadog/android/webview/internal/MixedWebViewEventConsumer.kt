/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.webview.internal

import androidx.annotation.WorkerThread
import com.datadog.android.api.InternalLogger
import com.datadog.android.webview.internal.log.WebViewLogEventConsumer
import com.datadog.android.webview.internal.profiling.WebViewProfilingEventConsumer
import com.datadog.android.webview.internal.replay.WebViewReplayEventConsumer
import com.datadog.android.webview.internal.rum.WebViewRumEventConsumer
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import java.util.Locale.US

internal class MixedWebViewEventConsumer(
    internal val rumEventConsumer: WebViewEventConsumer<JsonObject>,
    internal val replayEventConsumer: WebViewEventConsumer<JsonObject>,
    internal val logsEventConsumer: WebViewEventConsumer<Pair<JsonObject, String>>,
    internal val profilingEventConsumer: WebViewEventConsumer<JsonObject>,
    private val internalLogger: InternalLogger
) : WebViewEventConsumer<String> {

    @WorkerThread
    override fun consume(event: String) {
        try {
            val webEvent = JsonParser.parseString(event).asJsonObject
            if (!webEvent.has(EVENT_TYPE_KEY)) {
                internalLogger.log(
                    InternalLogger.Level.ERROR,
                    listOf(
                        InternalLogger.Target.MAINTAINER,
                        InternalLogger.Target.TELEMETRY
                    ),
                    { WEB_EVENT_MISSING_TYPE_ERROR_MESSAGE },
                    onlyOnce = true,
                    additionalProperties = mapOf(EVENT_KEYS_TELEMETRY_KEY to webEvent.keySet().joinToString())
                )
                return
            }
            if (!webEvent.has(EVENT_KEY)) {
                internalLogger.log(
                    InternalLogger.Level.ERROR,
                    listOf(
                        InternalLogger.Target.MAINTAINER,
                        InternalLogger.Target.TELEMETRY
                    ),
                    { WEB_EVENT_MISSING_WRAPPED_EVENT },
                    onlyOnce = true,
                    additionalProperties = mapOf(EVENT_KEYS_TELEMETRY_KEY to webEvent.keySet().joinToString())
                )
                return
            }
            val eventType = webEvent.get(EVENT_TYPE_KEY).asString
            val wrappedEvent = webEvent.get(EVENT_KEY).asJsonObject
            when (eventType) {
                in (WebViewLogEventConsumer.LOG_EVENT_TYPES) -> {
                    logsEventConsumer.consume(wrappedEvent to eventType)
                }
                in (WebViewRumEventConsumer.RUM_EVENT_TYPES) -> {
                    rumEventConsumer.consume(wrappedEvent)
                }
                in (WebViewReplayEventConsumer.REPLAY_EVENT_TYPES) -> {
                    replayEventConsumer.consume(webEvent)
                }
                in (WebViewProfilingEventConsumer.PROFILING_EVENT_TYPES) -> {
                    profilingEventConsumer.consume(wrappedEvent)
                }
                else -> {
                    internalLogger.log(
                        InternalLogger.Level.ERROR,
                        InternalLogger.Target.MAINTAINER,
                        { WRONG_EVENT_TYPE_ERROR_MESSAGE.format(US, eventType) }
                    )
                }
            }
        } catch (e: JsonParseException) {
            logParsingError(event, e)
        } catch (e: IllegalStateException) {
            logParsingError(event, e)
        } catch (e: UnsupportedOperationException) {
            logParsingError(event, e)
        }
    }

    private fun logParsingError(event: String, throwable: Throwable) {
        internalLogger.log(
            InternalLogger.Level.ERROR,
            listOf(InternalLogger.Target.MAINTAINER, InternalLogger.Target.TELEMETRY),
            { WEB_EVENT_PARSING_ERROR_MESSAGE },
            throwable,
            onlyOnce = true,
            additionalProperties = mapOf(EVENT_SIZE_TELEMETRY_KEY to event.length)
        )
    }

    companion object {
        const val EVENT_TYPE_KEY = "eventType"
        const val EVENT_KEY = "event"
        const val LOG_EVENT_TYPE = "log"
        const val WEB_EVENT_PARSING_ERROR_MESSAGE = "We could not deserialize the" +
            " delegated browser event."
        const val EVENT_SIZE_TELEMETRY_KEY = "event.size"
        const val EVENT_KEYS_TELEMETRY_KEY = "event.keys"
        const val WEB_EVENT_MISSING_TYPE_ERROR_MESSAGE = "The web event is missing" +
            " the event type."
        const val WEB_EVENT_MISSING_WRAPPED_EVENT = "The web event is missing" +
            " the wrapped event object."
        const val WRONG_EVENT_TYPE_ERROR_MESSAGE = "The event type %s for the bundled" +
            " web event is unknown."
    }
}
