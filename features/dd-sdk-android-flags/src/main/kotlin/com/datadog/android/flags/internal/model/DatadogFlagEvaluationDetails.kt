/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

@file:Suppress(
    "CyclomaticComplexMethod",
    "ReturnCount",
    "UndocumentedPublicClass",
    "UndocumentedPublicFunction",
    "UndocumentedPublicProperty"
)

package com.datadog.android.flags.internal.model

import com.datadog.android.flags.model.ErrorCode
import com.datadog.android.flags.model.ResolutionDetails
import com.datadog.android.lint.InternalApi
import org.json.JSONObject
import kotlin.math.abs

/**
 * Metadata names shared across the separately published native and OpenFeature flagging artifacts.
 *
 * This has public bytecode visibility only to cross that artifact boundary. It is an internal implementation
 * contract, not a supported customer API.
 */
@InternalApi
object DatadogEvaluationMetadata {
    const val EXTENDED_EVALUATION_DETAILS: String = "__dd_extended_evaluation_details"
    const val EVALUATION_TIMESTAMP: String = "__dd_eval_timestamp_ms"
    const val EVALUATIONS_POLICY: String = "__dd_telemetry_policy.evaluations"
    const val EXPOSURES_POLICY: String = "__dd_telemetry_policy.exposures"
    const val OBSERVE_FULL_EVALUATION_DATA: String = "__dd_observe_full_evaluation_data"
    const val DO_LOG: String = "__dd_do_log"
    const val SERIAL_ID: String = "__dd_split_serial_id"
    const val VALUE_TYPE: String = "variationType"
    const val EXPOSURE_CACHE_HIT: String = "__dd_exposure_cache_hit"

    /** Reads an exact serial identifier from native or cross-artifact metadata. */
    fun readSerialId(value: Any?): Number? = when (value) {
        is Byte, is Short, is Int, is Long -> value
        is String -> value.toLongOrNull()
        is Float -> value.takeIf {
            it.isFinite() && it.rem(1f) == 0f && abs(it.toDouble()) <= MAX_SAFE_INTEGER_DOUBLE
        }
        is Double -> value.takeIf {
            it.isFinite() && it.rem(1.0) == 0.0 && abs(it) <= MAX_SAFE_INTEGER_DOUBLE
        }
        else -> null
    }

    /** Reads a non-negative, exactly representable evaluation timestamp. */
    fun readEvaluationTimestamp(value: Any?, fallbackTimestampMs: Long): Long = when (value) {
        is Byte -> value.toLong().takeIf { it >= 0 }
        is Short -> value.toLong().takeIf { it >= 0 }
        is Int -> value.toLong().takeIf { it >= 0 }
        is Long -> value.takeIf { it in 0..MAX_SAFE_INTEGER_LONG }
        is String -> value.toLongOrNull()?.takeIf { it in 0..MAX_SAFE_INTEGER_LONG }
        is Float -> value.toDouble().exactTimestampOrNull()
        is Double -> value.exactTimestampOrNull()
        else -> null
    } ?: fallbackTimestampMs
}

private fun Double.exactTimestampOrNull(): Long? = takeIf {
    it.isFinite() && it >= 0 && it <= MAX_SAFE_INTEGER_DOUBLE && it.rem(1.0) == 0.0
}?.toLong()

private const val MAX_SAFE_INTEGER_LONG = 9_007_199_254_740_991L
private const val MAX_SAFE_INTEGER_DOUBLE = 9_007_199_254_740_991.0

internal const val EVALUATION_TIMESTAMP_METADATA_KEY = DatadogEvaluationMetadata.EVALUATION_TIMESTAMP
internal const val EVALUATIONS_POLICY_METADATA_KEY = DatadogEvaluationMetadata.EVALUATIONS_POLICY
internal const val EXPOSURES_POLICY_METADATA_KEY = DatadogEvaluationMetadata.EXPOSURES_POLICY
internal const val OBSERVE_FULL_EVALUATION_DATA_METADATA_KEY =
    DatadogEvaluationMetadata.OBSERVE_FULL_EVALUATION_DATA
internal const val DO_LOG_METADATA_KEY = DatadogEvaluationMetadata.DO_LOG
internal const val SERIAL_ID_METADATA_KEY = DatadogEvaluationMetadata.SERIAL_ID
internal const val VALUE_TYPE_METADATA_KEY = DatadogEvaluationMetadata.VALUE_TYPE
internal const val PUBLIC_HOOK_FEATURE_METADATA_PREFIX = "__dd_feature."

@InternalApi
enum class FlagValueType {
    BOOLEAN,
    STRING,
    INTEGER,
    DOUBLE,
    OBJECT
}

@InternalApi
enum class TelemetryDetailLevel {
    NONE,
    ANONYMOUS,
    PSEUDONYMOUS,
    FULL
}

@InternalApi
data class TelemetryPolicy(
    val evaluations: TelemetryDetailLevel = TelemetryDetailLevel.FULL,
    val exposures: TelemetryDetailLevel = TelemetryDetailLevel.FULL
)

@InternalApi
data class RoutedFeatureMaps(
    val publicHook: Map<String, Any>? = null,
    val exposureEvent: Map<String, Any>? = null,
    val evaluationEvent: Map<String, Any>? = null
)

/**
 * Lifecycle-neutral facts for one completed Datadog flag evaluation.
 *
 * Evaluation context is intentionally not part of this value. Callers pass it separately to telemetry consumers.
 * This type has public bytecode visibility only for the native/OpenFeature artifact boundary and is not a supported
 * customer API.
 */
@InternalApi
data class DatadogFlagEvaluationDetails<T : Any>(
    val flagKey: String,
    val value: T? = null,
    val valueType: FlagValueType? = null,
    val variant: String? = null,
    val reason: String,
    val errorCode: ErrorCode? = null,
    val errorMessage: String? = null,
    val evaluatedAtMs: Long,
    val telemetryPolicy: TelemetryPolicy,
    val allocationKey: String? = null,
    val targetingRuleKey: String? = null,
    val serialId: Number? = null,
    val doLog: Boolean,
    val isPresentInAssignment: Boolean,
    val exposureCacheHit: Boolean? = null,
    val features: RoutedFeatureMaps? = null
)

/** Root evaluation plus the flattened parent evaluations reached while resolving it. */
@InternalApi
data class ExtendedEvaluationDetails<T : Any>(
    val root: DatadogFlagEvaluationDetails<T>,
    val parentEvaluations: List<DatadogFlagEvaluationDetails<*>> = emptyList()
)

/** Resolves the immutable telemetry permission captured for one evaluation. */
internal object TelemetryPolicyResolver {
    fun resolve(
        observeFullEvaluationData: Boolean,
        evaluationTelemetryOptedOut: Boolean,
        trackEvaluations: Boolean,
        trackExposures: Boolean
    ): TelemetryPolicy = TelemetryPolicy(
        evaluations = when {
            !trackEvaluations -> TelemetryDetailLevel.NONE
            evaluationTelemetryOptedOut -> TelemetryDetailLevel.ANONYMOUS
            observeFullEvaluationData -> TelemetryDetailLevel.FULL
            else -> TelemetryDetailLevel.PSEUDONYMOUS
        },
        exposures = if (trackExposures) TelemetryDetailLevel.FULL else TelemetryDetailLevel.NONE
    )
}

/** Flat OpenFeature metadata transport for the root evaluation's resolved telemetry policy. */
@InternalApi
object TelemetryPolicyMetadata {
    fun writeTo(metadata: MutableMap<String, Any>, policy: TelemetryPolicy) {
        if (policy.evaluations != TelemetryDetailLevel.FULL) {
            metadata[EVALUATIONS_POLICY_METADATA_KEY] = policy.evaluations.name
        }
        if (policy.exposures != TelemetryDetailLevel.FULL) {
            metadata[EXPOSURES_POLICY_METADATA_KEY] = policy.exposures.name
        }
    }

    fun readFrom(
        metadata: Map<String, Any>,
        warn: (String) -> Unit = {}
    ): TelemetryPolicy = TelemetryPolicy(
        evaluations = readCategory(metadata, EVALUATIONS_POLICY_METADATA_KEY, warn)
            ?: if (metadata[OBSERVE_FULL_EVALUATION_DATA_METADATA_KEY] == true) {
                TelemetryDetailLevel.FULL
            } else {
                TelemetryDetailLevel.PSEUDONYMOUS
            },
        exposures = readCategory(metadata, EXPOSURES_POLICY_METADATA_KEY, warn)
            ?: TelemetryDetailLevel.FULL
    )

    private fun readCategory(
        metadata: Map<String, Any>,
        key: String,
        warn: (String) -> Unit
    ): TelemetryDetailLevel? {
        if (key !in metadata) return null
        val raw = metadata[key]
        val level = (raw as? String)?.let { value ->
            TelemetryDetailLevel.entries.firstOrNull { it.name == value }
        }
        if (level == null) warn("Invalid Datadog telemetry policy category '$key'; telemetry is disabled")
        return level ?: TelemetryDetailLevel.NONE
    }
}

/** Normalizes native resolution details without moving any telemetry ownership. */
internal fun <T : Any> ResolutionDetails<T>.toDatadogFlagEvaluationDetails(
    flagKey: String,
    fallbackTimestampMs: Long,
    warn: (String) -> Unit = {}
): DatadogFlagEvaluationDetails<T> {
    val evaluatedAtMs = DatadogEvaluationMetadata.readEvaluationTimestamp(
        flagMetadata[EVALUATION_TIMESTAMP_METADATA_KEY],
        fallbackTimestampMs
    )
    val serialId = DatadogEvaluationMetadata.readSerialId(flagMetadata[SERIAL_ID_METADATA_KEY])
    val features = RoutedFeatureMaps(
        publicHook = flagMetadata.features(PUBLIC_HOOK_FEATURE_METADATA_PREFIX)
    ).takeUnless { it.publicHook == null }
    return DatadogFlagEvaluationDetails(
        flagKey = flagKey,
        value = value,
        valueType = readValueType(flagMetadata[VALUE_TYPE_METADATA_KEY], value),
        variant = variant,
        reason = reason?.name ?: "UNKNOWN",
        errorCode = errorCode,
        errorMessage = errorMessage,
        evaluatedAtMs = evaluatedAtMs,
        telemetryPolicy = TelemetryPolicyMetadata.readFrom(flagMetadata, warn),
        allocationKey = flagMetadata["allocationKey"] as? String,
        targetingRuleKey = flagMetadata["targetingRuleKey"] as? String,
        serialId = serialId,
        doLog = flagMetadata[DO_LOG_METADATA_KEY] == true,
        isPresentInAssignment = errorCode == null && variant != null,
        exposureCacheHit = flagMetadata[DatadogEvaluationMetadata.EXPOSURE_CACHE_HIT] as? Boolean,
        features = features
    )
}

private fun Map<String, Any>.features(prefix: String): Map<String, Any>? = entries
    .filter { (key, value) -> key.startsWith(prefix) && value.isFeatureValue() }
    .associate { (key, value) -> key.removePrefix(prefix) to value }
    .takeIf { it.isNotEmpty() }

@Suppress("UnsafeThirdPartyFunctionCall") // Float/Double branches call the nonthrowing isFinite primitive.
private fun Any.isFeatureValue(): Boolean = when (this) {
    is String, is Boolean -> true
    is Byte, is Short, is Int, is Long -> true
    is Float -> isFinite()
    is Double -> isFinite()
    else -> false
}

private fun readValueType(raw: Any?, value: Any): FlagValueType? = when ((raw as? String)?.lowercase()) {
    "boolean" -> FlagValueType.BOOLEAN
    "string" -> FlagValueType.STRING
    "integer" -> FlagValueType.INTEGER
    "number", "numeric", "float", "double" -> FlagValueType.DOUBLE
    "object", "json" -> FlagValueType.OBJECT
    else -> when (value) {
        is Boolean -> FlagValueType.BOOLEAN
        is String -> FlagValueType.STRING
        is Byte, is Short, is Int, is Long -> FlagValueType.INTEGER
        is Number -> FlagValueType.DOUBLE
        is JSONObject, is Map<*, *> -> FlagValueType.OBJECT
        else -> null
    }
}
