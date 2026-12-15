/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.model

import com.datadog.android.flags.model.ErrorCode
import com.datadog.android.flags.model.ResolutionDetails
import com.datadog.android.lint.InternalApi
import org.json.JSONObject

/**
 * Metadata names shared across the separately published native and OpenFeature flagging artifacts.
 *
 * This has public bytecode visibility only to cross that artifact boundary. It is an internal implementation
 * contract, not a supported customer API.
 */
@InternalApi
object DatadogEvaluationMetadata {
    /** Metadata key for the evaluation timestamp in milliseconds. */
    const val EVALUATION_TIMESTAMP: String = "__dd_eval_timestamp_ms"

    /** Metadata key for the resolved evaluation telemetry detail level. */
    const val EVALUATIONS_POLICY: String = "__dd_telemetry_policy.evaluations"

    /** Metadata key for the resolved exposure telemetry detail level. */
    const val EXPOSURES_POLICY: String = "__dd_telemetry_policy.exposures"

    /** Legacy metadata key indicating whether full evaluation data may be observed. */
    const val OBSERVE_FULL_EVALUATION_DATA: String = "__dd_observe_full_evaluation_data"

    /** Metadata key indicating whether the allocation requests exposure logging. */
    const val DO_LOG: String = "__dd_do_log"

    /** Metadata key for the split serial identifier. */
    const val SERIAL_ID: String = "__dd_split_serial_id"

    /** Metadata key for the evaluated variation's value type. */
    const val VALUE_TYPE: String = "variationType"

    /** Metadata key for the exposure deduplication cache verdict. */
    const val EXPOSURE_CACHE_HIT: String = "__dd_exposure_cache_hit"

    /** Reads a serial identifier from numeric native or cross-artifact metadata. */
    fun readSerialId(value: Any?): Long? = (value as? Number)?.toLong()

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

internal const val PUBLIC_HOOK_FEATURE_METADATA_PREFIX = "__dd_feature."

/** Type of the resolved flag value. */
@InternalApi
enum class FlagValueType {
    /** Boolean value. */
    BOOLEAN,

    /** String value. */
    STRING,

    /** Integral numeric value. */
    INTEGER,

    /** Floating-point numeric value. */
    DOUBLE,

    /** Structured object or list value. */
    OBJECT
}

/** Amount of data that may be sent for one telemetry category. */
@InternalApi
enum class TelemetryDetailLevel {
    /** The telemetry category is disabled. */
    NONE,

    /** Telemetry may contain only anonymous evaluation data. */
    ANONYMOUS,

    /** Telemetry may contain pseudonymous evaluation data. */
    PSEUDONYMOUS,

    /** Telemetry may contain the complete permitted evaluation data. */
    FULL
}

/**
 * Telemetry permissions resolved for one evaluation.
 *
 * @property evaluations permitted evaluation-event detail
 * @property exposures permitted exposure-event detail
 */
@InternalApi
data class TelemetryPolicy(
    val evaluations: TelemetryDetailLevel,
    val exposures: TelemetryDetailLevel
)

/**
 * Feature values routed to their telemetry destinations.
 *
 * @property publicHook values exposed to the public evaluation hook
 * @property exposureEvent values included in exposure events
 * @property evaluationEvent values included in evaluation events
 */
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
 *
 * @param T resolved value type
 * @property flagKey evaluated flag key
 * @property value resolved value, or null when evaluation did not produce a value
 * @property valueType normalized type of [value]
 * @property variant resolved variant key
 * @property reason OpenFeature-compatible evaluation reason
 * @property errorCode normalized Datadog error code
 * @property errorMessage evaluation error details
 * @property evaluatedAtMs time at which evaluation completed, in milliseconds
 * @property telemetryPolicy telemetry permissions captured for this evaluation
 * @property allocationKey matched allocation key
 * @property targetingRuleKey matched targeting rule key
 * @property serialId split serial identifier
 * @property doLog whether the allocation requests exposure logging
 * @property isPresentInAssignment whether the evaluated flag was present in the assignment
 * @property exposureCacheHit exposure deduplication verdict, or null when no verdict was produced
 * @property features feature values grouped by telemetry destination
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
    val serialId: Long? = null,
    val doLog: Boolean,
    val isPresentInAssignment: Boolean,
    val exposureCacheHit: Boolean? = null,
    val features: RoutedFeatureMaps? = null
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
    internal fun writeTo(metadata: MutableMap<String, Any>, policy: TelemetryPolicy) {
        if (policy.evaluations != TelemetryDetailLevel.FULL) {
            metadata[DatadogEvaluationMetadata.EVALUATIONS_POLICY] = policy.evaluations.name
        }
        if (policy.exposures != TelemetryDetailLevel.FULL) {
            metadata[DatadogEvaluationMetadata.EXPOSURES_POLICY] = policy.exposures.name
        }
    }

    /**
     * Reads a resolved policy from [metadata].
     *
     * Missing categories retain their compatibility defaults. Malformed categories fail closed and are reported to
     * [warn].
     */
    fun readFrom(
        metadata: Map<String, Any>,
        warn: (String) -> Unit = {}
    ): TelemetryPolicy = TelemetryPolicy(
        evaluations = readCategory(metadata, DatadogEvaluationMetadata.EVALUATIONS_POLICY, warn)
            ?: if (metadata[DatadogEvaluationMetadata.OBSERVE_FULL_EVALUATION_DATA] == true) {
                TelemetryDetailLevel.FULL
            } else {
                TelemetryDetailLevel.PSEUDONYMOUS
            },
        exposures = readCategory(metadata, DatadogEvaluationMetadata.EXPOSURES_POLICY, warn)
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
        flagMetadata[DatadogEvaluationMetadata.EVALUATION_TIMESTAMP],
        fallbackTimestampMs
    )
    val serialId = DatadogEvaluationMetadata.readSerialId(flagMetadata[DatadogEvaluationMetadata.SERIAL_ID])
    val features = RoutedFeatureMaps(
        publicHook = flagMetadata.features(PUBLIC_HOOK_FEATURE_METADATA_PREFIX)
    ).takeUnless { it.publicHook == null }
    return DatadogFlagEvaluationDetails(
        flagKey = flagKey,
        value = value,
        valueType = readValueType(flagMetadata[DatadogEvaluationMetadata.VALUE_TYPE], value),
        variant = variant,
        reason = reason?.name ?: "UNKNOWN",
        errorCode = errorCode,
        errorMessage = errorMessage,
        evaluatedAtMs = evaluatedAtMs,
        telemetryPolicy = TelemetryPolicyMetadata.readFrom(flagMetadata, warn),
        allocationKey = flagMetadata["allocationKey"] as? String,
        targetingRuleKey = flagMetadata["targetingRuleKey"] as? String,
        serialId = serialId,
        doLog = flagMetadata[DatadogEvaluationMetadata.DO_LOG] == true,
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
