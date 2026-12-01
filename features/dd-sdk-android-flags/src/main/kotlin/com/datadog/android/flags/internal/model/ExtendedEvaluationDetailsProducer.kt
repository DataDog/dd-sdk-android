/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.model

import com.datadog.android.flags.internal.aggregation.EvaluationPrivacy
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import java.math.BigDecimal

internal object ExtendedEvaluationDetailsProducer {

    @Suppress("ReturnCount")
    fun encode(
        dependencies: List<ResolvedDependencyEvaluation>,
        evaluatedAtMs: Long,
        observeFullEvaluationData: Boolean,
        exposureCacheHit: (String, PrecomputedFlag) -> Boolean?
    ): String? {
        if (dependencies.isEmpty()) return null
        val parents = dependencies.map { dependency ->
            project(dependency, exposureCacheHit) ?: return null
        }
        return ExtendedEvaluationDetailsCodec.encode(
            ExtendedEvaluationDetailsWire(
                evaluatedAtMs = evaluatedAtMs,
                observeFullEvaluationData = observeFullEvaluationData,
                parentEvaluations = parents
            )
        )
    }

    @Suppress("ReturnCount")
    private fun project(
        dependency: ResolvedDependencyEvaluation,
        exposureCacheHit: (String, PrecomputedFlag) -> Boolean?
    ): ParentEvaluationDetailsWire? {
        val flag = dependency.flag
        if (flag == null || dependency.errorCode != null) {
            val sanitizedCode = EvaluationPrivacy.errorCode(dependency.errorCode, dependency.errorMessage)
            return ParentEvaluationDetailsWire(
                flagKey = dependency.flagKey,
                reason = "ERROR",
                errorCode = sanitizedCode.toOpenFeatureErrorCode(),
                doLog = false,
                isPresentInAssignment = false
            )
        }

        val (value, valueType) = flag.wireValue() ?: return null
        val selected = dependency.isPresentInAssignment == true
        val isExposure = flag.doLog && flag.variationKey.isNotBlank() && flag.allocationKey.isNotBlank()
        val cacheHit = if (selected && isExposure) {
            exposureCacheHit(dependency.flagKey, flag)
        } else {
            null
        }
        return ParentEvaluationDetailsWire(
            flagKey = dependency.flagKey,
            value = value,
            valueType = valueType,
            variant = flag.variationKey.takeIf { it.isNotBlank() },
            reason = flag.reason.takeIf { it.isNotBlank() } ?: "UNKNOWN",
            allocationKey = flag.allocationKey.takeIf { it.isNotBlank() },
            targetingRuleKey = flag.extraLogging.opt("targetingRuleKey") as? String,
            serialId = flag.serialId?.let {
                @Suppress("UnsafeThirdPartyFunctionCall") // A Long always has an exact BigDecimal representation.
                BigDecimal.valueOf(it)
            },
            doLog = flag.doLog,
            isPresentInAssignment = selected,
            exposureCacheHit = cacheHit,
            features = flag.features.toWire()
        )
    }

    @Suppress("UnsafeThirdPartyFunctionCall") // Parsing is contained by runCatching and validated by the codec.
    private fun PrecomputedFlag.wireValue() = runCatching {
        when (variationType) {
            VariationType.BOOLEAN.value -> JsonPrimitive(variationValue.toBooleanStrict()) to
                EvaluationValueType.BOOLEAN
            VariationType.STRING.value -> JsonPrimitive(variationValue) to EvaluationValueType.STRING
            VariationType.INTEGER.value -> JsonPrimitive(variationValue.toBigDecimal()) to EvaluationValueType.INTEGER
            VariationType.NUMBER.value, VariationType.FLOAT.value ->
                JsonPrimitive(variationValue.toBigDecimal()) to EvaluationValueType.DOUBLE
            VariationType.OBJECT.value -> {
                val value = JsonParser.parseString(variationValue).takeIf { it.isJsonObject } ?: return null
                value to EvaluationValueType.OBJECT
            }
            else -> return null
        }
    }.getOrNull()

    @Suppress("ReturnCount")
    private fun List<SplitFeature>.toWire(): RoutedFeaturesWire? {
        if (isEmpty()) return null
        val ordered = sortedBy { it.key }
        val values = ordered.map { feature ->
            val value = when (val raw = feature.value) {
                is String -> JsonPrimitive(raw)
                is Number -> JsonPrimitive(raw)
                is Boolean -> JsonPrimitive(raw)
                else -> return null
            }
            feature.key to value
        }
        return RoutedFeaturesWire(
            values = values,
            publicHook = ordered.routeIndices(SplitFeature.DESTINATION_HOOK),
            exposureEvent = ordered.routeIndices(SplitFeature.DESTINATION_EXPOSURE),
            evaluationEvent = ordered.routeIndices(SplitFeature.DESTINATION_EVALUATION)
        )
    }

    private fun List<SplitFeature>.routeIndices(destination: String): List<Int>? {
        val indices = mutableListOf<Int>()
        forEachIndexed { index, feature ->
            if (destination in feature.destinations) indices += index
        }
        return indices.takeIf { it.isNotEmpty() }
    }

    private fun String?.toOpenFeatureErrorCode(): OpenFeatureErrorCode = when (this) {
        "PROVIDER_NOT_READY" -> OpenFeatureErrorCode.PROVIDER_NOT_READY
        "PROVIDER_FATAL" -> OpenFeatureErrorCode.PROVIDER_FATAL
        "FLAG_NOT_FOUND" -> OpenFeatureErrorCode.FLAG_NOT_FOUND
        "PARSE_ERROR" -> OpenFeatureErrorCode.PARSE_ERROR
        "TYPE_MISMATCH" -> OpenFeatureErrorCode.TYPE_MISMATCH
        "TARGETING_KEY_MISSING" -> OpenFeatureErrorCode.TARGETING_KEY_MISSING
        "INVALID_CONTEXT" -> OpenFeatureErrorCode.INVALID_CONTEXT
        "GENERAL", null -> OpenFeatureErrorCode.GENERAL
        else -> OpenFeatureErrorCode.GENERAL
    }
}
