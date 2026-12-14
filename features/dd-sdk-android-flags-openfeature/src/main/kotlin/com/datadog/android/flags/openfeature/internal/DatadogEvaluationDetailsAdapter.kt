/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.openfeature.internal

import com.datadog.android.flags.internal.model.DatadogEvaluationMetadata
import com.datadog.android.flags.internal.model.DatadogFlagEvaluationDetails
import com.datadog.android.flags.internal.model.FlagValueType
import com.datadog.android.flags.internal.model.TelemetryPolicyMetadata
import com.datadog.android.flags.model.ErrorCode
import dev.openfeature.kotlin.sdk.EvaluationMetadata
import dev.openfeature.kotlin.sdk.FlagEvaluationDetails
import dev.openfeature.kotlin.sdk.Value
import dev.openfeature.kotlin.sdk.exceptions.ErrorCode as OpenFeatureErrorCode

/** Normalizes the root OpenFeature result at the Datadog artifact boundary. */
internal fun <T : Any> FlagEvaluationDetails<T>.toDatadogFlagEvaluationDetails(
    fallbackTimestampMs: Long,
    warn: (String) -> Unit = {}
): DatadogFlagEvaluationDetails<Any> {
    val policyMetadata = buildMap<String, Any> {
        copyMetadataValue(metadata, DatadogEvaluationMetadata.EVALUATIONS_POLICY)
        copyMetadataValue(metadata, DatadogEvaluationMetadata.EXPOSURES_POLICY)
        copyMetadataValue(metadata, DatadogEvaluationMetadata.OBSERVE_FULL_EVALUATION_DATA)
    }
    val timestamp = DatadogEvaluationMetadata.readEvaluationTimestamp(
        metadata.numberValue(DatadogEvaluationMetadata.EVALUATION_TIMESTAMP),
        fallbackTimestampMs
    )
    return DatadogFlagEvaluationDetails(
        flagKey = flagKey,
        value = value.toTelemetryValue(),
        valueType = readValueType(metadata.getString(DatadogEvaluationMetadata.VALUE_TYPE), value),
        variant = variant,
        reason = reason ?: "UNKNOWN",
        errorCode = errorCode?.toDatadogErrorCode(),
        errorMessage = errorMessage,
        evaluatedAtMs = timestamp,
        telemetryPolicy = TelemetryPolicyMetadata.readFrom(policyMetadata, warn),
        allocationKey = metadata.getString("allocationKey"),
        targetingRuleKey = metadata.getString("targetingRuleKey"),
        serialId = DatadogEvaluationMetadata.readSerialId(
            metadata.numberValue(DatadogEvaluationMetadata.SERIAL_ID)
        ),
        doLog = metadata.getBoolean(DatadogEvaluationMetadata.DO_LOG) == true,
        isPresentInAssignment = errorCode == null && variant != null,
        exposureCacheHit = metadata.getBoolean(DatadogEvaluationMetadata.EXPOSURE_CACHE_HIT)
    )
}

@Suppress("UnsafeThirdPartyFunctionCall") // Value.Instant.asString is a nonthrowing typed conversion.
private fun Any.toTelemetryValue(): Any? = when (this) {
    is Value.Boolean -> boolean
    is Value.Integer -> integer
    is Value.Double -> double
    is Value.String -> string
    is Value.Instant -> asString() ?: toString()
    is Value.Null -> null
    is Value.List -> list.map { it.toTelemetryValue() }
    is Value.Structure -> structure.mapValues { (_, value) -> value.toTelemetryValue() }
    else -> this
}

private fun MutableMap<String, Any>.copyMetadataValue(metadata: EvaluationMetadata, key: String) {
    metadata.value(key)?.let { this[key] = it }
}

private fun EvaluationMetadata.value(key: String): Any? =
    getString(key) ?: getBoolean(key) ?: getInt(key) ?: getDouble(key)

private fun EvaluationMetadata.numberValue(key: String): Any? =
    getInt(key) ?: getDouble(key) ?: getString(key)

private fun readValueType(raw: String?, value: Any): FlagValueType? = when (raw?.lowercase()) {
    "boolean" -> FlagValueType.BOOLEAN
    "string" -> FlagValueType.STRING
    "integer" -> FlagValueType.INTEGER
    "number", "numeric", "float", "double" -> FlagValueType.DOUBLE
    "object", "json" -> FlagValueType.OBJECT
    else -> when (value) {
        is Boolean, is Value.Boolean -> FlagValueType.BOOLEAN
        is String, is Value.String -> FlagValueType.STRING
        is Byte, is Short, is Int, is Long, is Value.Integer -> FlagValueType.INTEGER
        is Number, is Value.Double -> FlagValueType.DOUBLE
        is Value.Structure, is Value.List, is Map<*, *>, is List<*> -> FlagValueType.OBJECT
        else -> null
    }
}

private fun OpenFeatureErrorCode.toDatadogErrorCode(): ErrorCode = when (this) {
    OpenFeatureErrorCode.PROVIDER_NOT_READY -> ErrorCode.PROVIDER_NOT_READY
    OpenFeatureErrorCode.FLAG_NOT_FOUND -> ErrorCode.FLAG_NOT_FOUND
    OpenFeatureErrorCode.PARSE_ERROR -> ErrorCode.PARSE_ERROR
    OpenFeatureErrorCode.TYPE_MISMATCH -> ErrorCode.TYPE_MISMATCH
    OpenFeatureErrorCode.INVALID_CONTEXT -> ErrorCode.INVALID_CONTEXT
    OpenFeatureErrorCode.TARGETING_KEY_MISSING,
    OpenFeatureErrorCode.PROVIDER_FATAL,
    OpenFeatureErrorCode.GENERAL -> ErrorCode.GENERAL
}
