/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.trace.internal.domain.event

import com.datadog.android.api.InternalLogger
import com.datadog.android.api.context.DatadogContext
import com.datadog.android.core.constraints.DataConstraints
import com.datadog.android.core.constraints.DatadogDataConstraints
import com.datadog.android.internal.utils.NULL_MAP_VALUE
import com.datadog.android.trace.internal.storage.ContextAwareSerializer
import com.datadog.android.trace.model.SpanEvent
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import java.util.Date

internal class SpanEventSerializer(
    private val internalLogger: InternalLogger,
    private val dataConstraints: DataConstraints = DatadogDataConstraints(internalLogger)
) : ContextAwareSerializer<SpanEvent> {

    // region Serializer

    override fun serialize(datadogContext: DatadogContext, model: SpanEvent): String {
        val span = sanitizeKeys(model).toJson()
        val spans = JsonArray(1)
        spans.add(span)

        val jsonObject = JsonObject()
        jsonObject.add(TAG_SPANS, spans)
        jsonObject.addProperty(TAG_ENV, datadogContext.env)

        return jsonObject.toString()
    }

    // endregion

    // region Internal

    private fun sanitizeKeys(model: SpanEvent): SpanEvent {
        val user = model.meta.usr
        val sanitizedUser = user.copy(
            additionalProperties = sanitizeMetaAttributes(user.additionalProperties, META_USR_KEY_PREFIX)
        )
        val sanitizedAccount = model.meta.account?.let {
            it.copy(additionalProperties = sanitizeMetaAttributes(it.additionalProperties, META_ACCOUNT_KEY_PREFIX))
        }
        val newMetricsObject = sanitizeMetrics(model.metrics)
        return model.copy(
            meta = model.meta.copy(usr = sanitizedUser, account = sanitizedAccount),
            metrics = newMetricsObject
        )
    }

    private fun sanitizeMetaAttributes(
        attributes: Map<String, Any?>,
        keyPrefix: String
    ): MutableMap<String, Any?> {
        val sanitized = dataConstraints.validateAttributes(attributes, keyPrefix)
        val result = mutableMapOf<String, Any?>()
        for ((key, value) in sanitized) {
            try {
                if (value == NULL_MAP_VALUE || value == null) continue
                result[key] = when (value) {
                    is Date -> value.time.toString()
                    is JsonPrimitive -> value.asString
                    else -> value.toString()
                }
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                internalLogger.log(
                    level = InternalLogger.Level.ERROR,
                    targets = listOf(
                        InternalLogger.Target.USER,
                        InternalLogger.Target.TELEMETRY
                    ),
                    messageBuilder = {
                        "Error converting value for key $key to meta string, it will be dropped."
                    },
                    throwable = e
                )
            }
        }
        return result
    }

    private fun sanitizeMetrics(metrics: SpanEvent.Metrics): SpanEvent.Metrics {
        val transformedMetrics = dataConstraints.validateAttributes(
            metrics.additionalProperties,
            METRICS_KEY_PREFIX
        )
        return metrics.copy(
            additionalProperties = transformedMetrics
        )
    }

    // endregion

    companion object {

        // PAYLOAD TAGS
        internal const val TAG_SPANS = "spans"
        internal const val TAG_ENV = "env"
        internal const val META_USR_KEY_PREFIX = "meta.usr"
        internal const val META_ACCOUNT_KEY_PREFIX = "meta.account"
        internal const val METRICS_KEY_PREFIX = "metrics"
    }
}
