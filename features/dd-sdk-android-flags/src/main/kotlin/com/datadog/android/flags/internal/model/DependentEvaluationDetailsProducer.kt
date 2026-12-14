/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.model

import com.datadog.android.flags.internal.FlagValueConverter
import com.datadog.android.flags.internal.aggregation.EvaluationPrivacy
import com.datadog.android.flags.model.ErrorCode
import org.json.JSONException
import org.json.JSONObject

internal data class ProducedParentEvaluations(
    private val wire: ExtendedEvaluationDetailsWire?,
    val details: List<DatadogFlagEvaluationDetails<*>>
) {
    /** The compact transport is needed only at the OpenFeature metadata boundary. */
    fun encode(): String? = wire?.let(ExtendedEvaluationDetailsWireEncoder::encode)
}

internal enum class ParentValueProjection {
    FULL,
    RUM_ELIGIBLE,
    NONE
}

/** Projects the evaluator's reached-parent facts into the shared runtime and compact wire shapes. */
internal object DependentEvaluationDetailsProducer {

    fun produceForOpenFeature(
        dependencies: List<ResolvedDependencyEvaluation>,
        evaluatedAtMs: Long,
        telemetryPolicy: TelemetryPolicy,
        exposureCacheHit: (String, PrecomputedFlag) -> Boolean?
    ): ProducedParentEvaluations = if (dependencies.size > MAX_PARENT_EVALUATIONS) {
        ProducedParentEvaluations(null, emptyList())
    } else {
        produce(dependencies, evaluatedAtMs, telemetryPolicy, ParentValueProjection.FULL, exposureCacheHit)
    }

    @Suppress("UnsafeThirdPartyFunctionCall") // Sequence bounds only trusted in-memory parent facts.
    fun produce(
        dependencies: List<ResolvedDependencyEvaluation>,
        evaluatedAtMs: Long,
        telemetryPolicy: TelemetryPolicy,
        valueProjection: ParentValueProjection = ParentValueProjection.FULL,
        exposureCacheHit: (String, PrecomputedFlag) -> Boolean?
    ): ProducedParentEvaluations {
        if (
            dependencies.isEmpty() ||
            telemetryPolicy == TelemetryPolicy(TelemetryDetailLevel.NONE, TelemetryDetailLevel.NONE)
        ) {
            return ProducedParentEvaluations(null, emptyList())
        }
        val parents = dependencies.mapNotNull { dependency ->
            dependency.toWire(valueProjection, telemetryPolicy, exposureCacheHit)
        }
        val wire = if (dependencies.size <= MAX_PARENT_EVALUATIONS) {
            ExtendedEvaluationDetailsWire(parentEvaluations = parents)
        } else {
            null
        }
        return ProducedParentEvaluations(
            wire = wire,
            details = parents.map { it.toRuntime(evaluatedAtMs, telemetryPolicy) }
        )
    }

    @Suppress("ReturnCount") // Invalid parent facts are isolated by dropping only that parent.
    private fun ResolvedDependencyEvaluation.toWire(
        valueProjection: ParentValueProjection,
        telemetryPolicy: TelemetryPolicy,
        exposureCacheHit: (String, PrecomputedFlag) -> Boolean?
    ): ParentFlagEvaluationDetailsWire? {
        val resolvedFlag = flag
        if (resolvedFlag == null || errorCode != null) {
            return ParentFlagEvaluationDetailsWire(
                flagKey = flagKey,
                reason = "ERROR",
                errorCode = EvaluationPrivacy.errorCode(errorCode, errorMessage).toErrorCode(),
                doLog = false,
                isPresentInAssignment = false
            )
        }

        val present = isPresentInAssignment == true
        val reason = resolvedFlag.reason.takeIf { it.isNotBlank() } ?: "UNKNOWN"
        val includeValue = when (valueProjection) {
            ParentValueProjection.FULL -> true
            ParentValueProjection.NONE -> false
            ParentValueProjection.RUM_ELIGIBLE ->
                telemetryPolicy.evaluations != TelemetryDetailLevel.NONE &&
                    present && resolvedFlag.variationKey.isNotBlank() && reason != "ERROR"
        }
        val (value, valueType) = if (includeValue) {
            resolvedFlag.toWireValue() ?: return null
        } else {
            null to null
        }
        val exposureCandidate = present && resolvedFlag.doLog &&
            resolvedFlag.variationKey.isNotBlank() && resolvedFlag.allocationKey.isNotBlank()
        return ParentFlagEvaluationDetailsWire(
            flagKey = flagKey,
            value = value,
            valueType = valueType,
            variant = resolvedFlag.variationKey.takeIf { it.isNotBlank() },
            reason = reason,
            allocationKey = resolvedFlag.allocationKey.takeIf { it.isNotBlank() },
            targetingRuleKey = resolvedFlag.extraLogging.opt("targetingRuleKey") as? String,
            serialId = resolvedFlag.serialId,
            doLog = resolvedFlag.doLog,
            isPresentInAssignment = present,
            exposureCacheHit = if (exposureCandidate) exposureCacheHit(flagKey, resolvedFlag) else null,
            features = resolvedFlag.features.toWire()
        )
    }

    private fun ParentFlagEvaluationDetailsWire.toRuntime(
        evaluatedAtMs: Long,
        telemetryPolicy: TelemetryPolicy
    ): DatadogFlagEvaluationDetails<Any> = DatadogFlagEvaluationDetails(
        flagKey = flagKey,
        value = value,
        valueType = valueType,
        variant = variant,
        reason = reason,
        errorCode = errorCode,
        errorMessage = sanitizedErrorMessage,
        evaluatedAtMs = evaluatedAtMs,
        telemetryPolicy = telemetryPolicy,
        allocationKey = allocationKey,
        targetingRuleKey = targetingRuleKey,
        serialId = serialId,
        doLog = doLog,
        isPresentInAssignment = isPresentInAssignment,
        exposureCacheHit = exposureCacheHit,
        features = features?.toRuntime()
    )

    @Suppress("UnsafeThirdPartyFunctionCall") // Parsing failures are caught and isolate only this parent.
    private fun PrecomputedFlag.toWireValue(): Pair<Any, FlagValueType>? = try {
        when (variationType) {
            VariationType.BOOLEAN.value ->
                FlagValueConverter.convert(variationValue, variationType, Boolean::class).getOrNull()
                    ?.let { it to FlagValueType.BOOLEAN }
            VariationType.STRING.value -> variationValue to FlagValueType.STRING
            VariationType.INTEGER.value, VariationType.NUMBER.value, VariationType.FLOAT.value ->
                FlagValueConverter.convert(variationValue, variationType, Int::class).getOrNull()
                    ?.let { it to FlagValueType.INTEGER }
                    ?: FlagValueConverter.convert(variationValue, variationType, Double::class).getOrNull()
                        ?.let { it to FlagValueType.DOUBLE }
            VariationType.OBJECT.value -> JSONObject(variationValue) to FlagValueType.OBJECT
            else -> null
        }
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: JSONException) {
        null
    }

    private fun List<SplitFeature>.toWire(): RoutedFeaturesWire? {
        if (isEmpty()) return null
        val entries = map { RoutedFeatureWireEntry(it.key, it.value.scalar) }
        return RoutedFeaturesWire(
            values = entries,
            publicHook = routeIndices(SplitFeatureDestinations.DESTINATION_HOOK),
            exposureEvent = routeIndices(SplitFeatureDestinations.DESTINATION_EXPOSURE),
            evaluationEvent = routeIndices(SplitFeatureDestinations.DESTINATION_EVALUATION)
        )
    }

    @Suppress("UnsafeThirdPartyFunctionCall") // List operations only inspect trusted internal feature facts.
    private fun List<SplitFeature>.routeIndices(destination: String): List<Int>? =
        mapIndexedNotNull { index, feature -> index.takeIf { destination in feature.destinations } }
            .takeIf { it.isNotEmpty() }

    private fun RoutedFeaturesWire.toRuntime(): RoutedFeatureMaps = RoutedFeatureMaps(
        publicHook = lookup(publicHook),
        exposureEvent = lookup(exposureEvent),
        evaluationEvent = lookup(evaluationEvent)
    )

    @Suppress("UnsafeThirdPartyFunctionCall") // Map operations use only decoded internal wire values.
    private fun RoutedFeaturesWire.lookup(indices: List<Int>?): Map<String, Any>? {
        if (indices.isNullOrEmpty()) return null
        val result = linkedMapOf<String, Any>()
        indices.forEach { index -> values.getOrNull(index)?.let { result[it.key] = it.value } }
        return result.takeIf { it.isNotEmpty() }
    }

    private fun String?.toErrorCode(): ErrorCode =
        ErrorCode.entries.firstOrNull { it.name == this } ?: ErrorCode.GENERAL

    private const val MAX_PARENT_EVALUATIONS = 64
}
