/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.model

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import java.math.BigDecimal
import java.nio.charset.StandardCharsets

internal const val EXTENDED_EVALUATION_DETAILS_METADATA_KEY = "__dd_extended_evaluation_details"

internal enum class EvaluationValueType(val wireValue: String) {
    BOOLEAN("boolean"), STRING("string"), INTEGER("integer"), DOUBLE("double"), OBJECT("object")
}

internal enum class OpenFeatureErrorCode {
    PROVIDER_NOT_READY, PROVIDER_FATAL, FLAG_NOT_FOUND, PARSE_ERROR, TYPE_MISMATCH,
    TARGETING_KEY_MISSING, INVALID_CONTEXT, GENERAL
}

internal data class RoutedFeaturesWire(
    val values: List<Pair<String, JsonPrimitive>>,
    val publicHook: List<Int>? = null,
    val exposureEvent: List<Int>? = null,
    val evaluationEvent: List<Int>? = null
)

internal data class RoutedFeatures(
    val publicHook: Map<String, JsonPrimitive>? = null,
    val exposureEvent: Map<String, JsonPrimitive>? = null,
    val evaluationEvent: Map<String, JsonPrimitive>? = null
)

internal data class ParentEvaluationDetailsWire(
    val flagKey: String,
    val value: JsonElement? = null,
    val valueType: EvaluationValueType? = null,
    val variant: String? = null,
    val reason: String,
    val errorCode: OpenFeatureErrorCode? = null,
    val sanitizedErrorMessage: String? = null,
    val allocationKey: String? = null,
    val targetingRuleKey: String? = null,
    val serialId: BigDecimal? = null,
    val doLog: Boolean,
    val isPresentInAssignment: Boolean,
    val exposureCacheHit: Boolean? = null,
    val features: RoutedFeaturesWire? = null
)

internal data class ExtendedEvaluationDetailsWire(
    val evaluatedAtMs: Long,
    val observeFullEvaluationData: Boolean,
    val parentEvaluations: List<ParentEvaluationDetailsWire>
)

internal data class DatadogEvaluationDetails(
    val flagKey: String,
    val value: JsonElement? = null,
    val valueType: EvaluationValueType? = null,
    val variant: String? = null,
    val reason: String,
    val errorCode: OpenFeatureErrorCode? = null,
    val errorMessage: String? = null,
    val evaluatedAtMs: Long,
    val observeFullEvaluationData: Boolean,
    val allocationKey: String? = null,
    val targetingRuleKey: String? = null,
    val serialId: BigDecimal? = null,
    val doLog: Boolean,
    val isPresentInAssignment: Boolean,
    val exposureCacheHit: Boolean? = null,
    val features: RoutedFeatures? = null
)

internal data class RootEvaluationDetails(
    val flagKey: String,
    val value: JsonElement? = null,
    val valueType: EvaluationValueType? = null,
    val variant: String? = null,
    val reason: String,
    val errorCode: OpenFeatureErrorCode? = null,
    val errorMessage: String? = null,
    val evaluatedAtMs: Long,
    val observeFullEvaluationData: Boolean,
    val allocationKey: String? = null,
    val targetingRuleKey: String? = null,
    val serialId: BigDecimal? = null,
    val doLog: Boolean,
    val isPresentInAssignment: Boolean,
    val exposureCacheHit: Boolean? = null,
    val features: RoutedFeatures? = null,
    val flagMetadata: Map<String, Any> = emptyMap()
)

internal data class ExtendedEvaluationDetails(
    val root: DatadogEvaluationDetails,
    val parentEvaluations: List<DatadogEvaluationDetails>
)

@Suppress("TooManyFunctions", "UnsafeThirdPartyFunctionCall")
internal object ExtendedEvaluationDetailsCodec {
    private const val VERSION = 1
    private const val MAX_BYTES = 64 * 1024
    private const val MAX_PARENTS = 64
    private const val MAX_STRING = 2 * 1024
    private const val MAX_FEATURES = 128
    private const val MAX_FEATURE_KEY = 256
    private const val MAX_DEPTH = 16
    private const val MAX_NODES = 2 * 1024
    private const val MAX_SAFE_INTEGER = 9_007_199_254_740_991L

    fun encode(wire: ExtendedEvaluationDetailsWire): String? = runCatching {
        val normalized = normalize(wire) ?: return null
        canonicalEnvelope(normalized).toString().takeIf { it.toByteArray(StandardCharsets.UTF_8).size <= MAX_BYTES }
    }.getOrNull()

    fun decode(encoded: String?): ExtendedEvaluationDetailsWire? = runCatching {
        if (encoded == null || encoded.toByteArray(StandardCharsets.UTF_8).size > MAX_BYTES) return null
        normalize(JsonParser.parseString(encoded))
    }.getOrNull()

    fun rehydrate(root: RootEvaluationDetails): ExtendedEvaluationDetails {
        val rootDetails = DatadogEvaluationDetails(
            root.flagKey, root.value, root.valueType, root.variant, root.reason, root.errorCode,
            root.errorMessage, root.evaluatedAtMs, root.observeFullEvaluationData, root.allocationKey,
            root.targetingRuleKey, root.serialId, root.doLog, root.isPresentInAssignment,
            root.exposureCacheHit, root.features
        )
        val encoded = root.flagMetadata[EXTENDED_EVALUATION_DETAILS_METADATA_KEY] as? String
        val envelope = decode(encoded)
        val parents = envelope?.parentEvaluations?.map { parent ->
            DatadogEvaluationDetails(
                parent.flagKey, parent.value, parent.valueType, parent.variant, parent.reason,
                parent.errorCode, parent.sanitizedErrorMessage, envelope.evaluatedAtMs,
                envelope.observeFullEvaluationData, parent.allocationKey, parent.targetingRuleKey,
                parent.serialId, parent.doLog, parent.isPresentInAssignment, parent.exposureCacheHit,
                parent.features?.runtime()
            )
        }.orEmpty()
        return ExtendedEvaluationDetails(rootDetails, parents)
    }

    @Suppress("ReturnCount")
    private fun normalize(wire: ExtendedEvaluationDetailsWire): ExtendedEvaluationDetailsWire? {
        if (wire.evaluatedAtMs !in 0..MAX_SAFE_INTEGER || wire.parentEvaluations.size > MAX_PARENTS) return null
        val parents = wire.parentEvaluations.map { normalize(it) ?: return null }
        return wire.copy(parentEvaluations = parents)
    }

    @Suppress("ReturnCount")
    private fun normalize(element: JsonElement): ExtendedEvaluationDetailsWire? {
        val value = element.takeIf { it.isJsonObject }?.asJsonObject ?: return null
        if (value.integer("version") != VERSION.toLong()) return null
        val timestamp = value.integer("evaluatedAtMs") ?: return null
        val consent = value.boolean("observeFullEvaluationData") ?: return null
        val parents = value.array("parentEvaluations") ?: return null
        return normalize(
            ExtendedEvaluationDetailsWire(
                timestamp,
                consent,
                parents.map { normalizeParentJson(it) ?: return null }
            )
        )
    }

    @Suppress("ReturnCount")
    private fun normalize(parent: ParentEvaluationDetailsWire): ParentEvaluationDetailsWire? {
        if (!parent.flagKey.bounded() || !parent.reason.bounded()) return null
        if (listOf(parent.variant, parent.sanitizedErrorMessage, parent.allocationKey, parent.targetingRuleKey).any {
                it !=
                    null &&
                    !it.bounded()
            }
        ) {
            return null
        }
        if (parent.serialId != null && !parent.serialId.toDouble().isFinite()) return null
        if (parent.value != null && !boundedValue(parent.value)) return null
        val features = parent.features?.normalized() ?: if (parent.features == null) null else return null
        return parent.copy(value = parent.value?.canonicalValue(), features = features)
    }

    @Suppress("ReturnCount")
    private fun normalizeParentJson(element: JsonElement): ParentEvaluationDetailsWire? {
        val value = element.takeIf { it.isJsonObject }?.asJsonObject ?: return null
        val flagKey = value.string("flagKey") ?: return null
        val reason = value.string("reason") ?: return null
        val doLog = value.boolean("doLog") ?: return null
        val present = value.boolean("isPresentInAssignment") ?: return null
        val type = value.optionalString("valueType")?.let { raw ->
            EvaluationValueType.entries.find {
                it.wireValue ==
                    raw
            }
                ?: return null
        }
        val error = value.optionalString("errorCode")?.let {
            runCatching { OpenFeatureErrorCode.valueOf(it) }.getOrNull()
                ?: return null
        }
        val features = value.get("features")?.let { parseFeatures(it) ?: return null }
        return normalize(
            ParentEvaluationDetailsWire(
                flagKey = flagKey,
                value = value.get("value"),
                valueType = type,
                variant = value.optionalString("variant"),
                reason = reason,
                errorCode = error,
                sanitizedErrorMessage = value.optionalString("sanitizedErrorMessage"),
                allocationKey = value.optionalString("allocationKey"),
                targetingRuleKey = value.optionalString("targetingRuleKey"),
                serialId = value.optionalNumber("serialId"),
                doLog = doLog,
                isPresentInAssignment = present,
                exposureCacheHit = value.optionalBoolean("exposureCacheHit"),
                features = features
            )
        )
    }

    private fun canonicalEnvelope(wire: ExtendedEvaluationDetailsWire) = JsonObject().apply {
        addProperty("version", VERSION)
        addProperty("evaluatedAtMs", wire.evaluatedAtMs)
        addProperty("observeFullEvaluationData", wire.observeFullEvaluationData)
        add(
            "parentEvaluations",
            JsonArray().also { array ->
                wire.parentEvaluations.forEach { array.add(canonicalParent(it)) }
            }
        )
    }

    private fun canonicalParent(parent: ParentEvaluationDetailsWire) = JsonObject().apply {
        addProperty("flagKey", parent.flagKey)
        parent.value?.let { add("value", it) }
        parent.valueType?.let { addProperty("valueType", it.wireValue) }
        parent.variant?.let { addProperty("variant", it) }
        addProperty("reason", parent.reason)
        parent.errorCode?.let { addProperty("errorCode", it.name) }
        parent.sanitizedErrorMessage?.let { addProperty("sanitizedErrorMessage", it) }
        parent.allocationKey?.let { addProperty("allocationKey", it) }
        parent.targetingRuleKey?.let { addProperty("targetingRuleKey", it) }
        parent.serialId?.let { addProperty("serialId", it) }
        addProperty("doLog", parent.doLog)
        addProperty("isPresentInAssignment", parent.isPresentInAssignment)
        parent.exposureCacheHit?.let { addProperty("exposureCacheHit", it) }
        parent.features?.let { add("features", it.json()) }
    }

    @Suppress("ReturnCount")
    private fun parseFeatures(element: JsonElement): RoutedFeaturesWire? {
        val value = element.takeIf { it.isJsonObject }?.asJsonObject ?: return null
        val values = value.array("values")?.map { entry ->
            val pair = entry.takeIf { it.isJsonArray }?.asJsonArray ?: return null
            if (pair.size() != 2) return null
            val key = pair[0].takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString ?: return null
            val feature = pair[1].takeIf { it.isJsonPrimitive }?.asJsonPrimitive ?: return null
            if (feature.isNumber && !feature.asDouble.isFinite()) return null
            key to feature
        } ?: return null
        return RoutedFeaturesWire(
            values,
            value.indices("publicHook"),
            value.indices("exposureEvent"),
            value.indices("evaluationEvent")
        )
    }

    @Suppress("ReturnCount")
    private fun RoutedFeaturesWire.normalized(): RoutedFeaturesWire? {
        if (values.size > MAX_FEATURES || values.map { it.first }.toSet().size != values.size) return null
        if (values.any {
                !it.first.bounded(MAX_FEATURE_KEY) || !it.second.isBoundedFeatureValue()
            }
        ) {
            return null
        }
        fun valid(indices: List<Int>?): Boolean =
            indices == null || (indices.toSet().size == indices.size && indices.all { it in values.indices })
        if (!valid(publicHook) || !valid(exposureEvent) || !valid(evaluationEvent)) return null
        val ordered = values.withIndex().sortedBy { it.value.first }
        val remap = ordered.mapIndexed { new, old -> old.index to new }.toMap()
        fun mapped(indices: List<Int>?): List<Int>? = indices
            ?.map { remap.getValue(it) }
            ?.sorted()
            ?.takeIf { it.isNotEmpty() }
        return copy(
            values = ordered.map {
                it.value
            },
            publicHook = mapped(publicHook),
            exposureEvent = mapped(exposureEvent),
            evaluationEvent = mapped(evaluationEvent)
        )
    }

    private fun JsonPrimitive.isBoundedFeatureValue(): Boolean = when {
        isString -> asString.length <= MAX_STRING
        isNumber -> asDouble.isFinite()
        else -> true
    }

    private fun RoutedFeaturesWire.json() = JsonObject().apply {
        add(
            "values",
            JsonArray().also { outer ->
                values.forEach { (key, value) -> outer.add(JsonArray().also { it.add(key); it.add(value) }) }
            }
        )
        fun addIndices(
            key: String,
            indices: List<Int>?
        ) { indices?.let { add(key, JsonArray().also { array -> it.forEach(array::add) }) } }
        addIndices(
            "publicHook",
            publicHook
        ); addIndices("exposureEvent", exposureEvent); addIndices("evaluationEvent", evaluationEvent)
    }

    private fun RoutedFeaturesWire.runtime(): RoutedFeatures {
        fun route(indices: List<Int>?) = indices?.associate { values[it] }
        return RoutedFeatures(route(publicHook), route(exposureEvent), route(evaluationEvent))
    }

    private fun boundedValue(value: JsonElement, depth: Int = 0, nodes: IntArray = intArrayOf(0)): Boolean {
        if (depth > MAX_DEPTH || ++nodes[0] > MAX_NODES) return false
        return when {
            value.isJsonNull -> true
            value.isJsonPrimitive -> when {
                value.asJsonPrimitive.isString -> value.asString.length <= MAX_STRING
                value.asJsonPrimitive.isNumber -> value.asDouble.isFinite()
                else -> true
            }
            value.isJsonArray -> value.asJsonArray.all { boundedValue(it, depth + 1, nodes) }
            value.isJsonObject -> value.asJsonObject.entrySet().all {
                it.key.length <= MAX_FEATURE_KEY &&
                    boundedValue(it.value, depth + 1, nodes)
            }
            else -> false
        }
    }

    private fun JsonElement.canonicalValue(): JsonElement = when {
        isJsonObject -> JsonObject().also { result ->
            asJsonObject.entrySet().sortedBy { it.key }.forEach { result.add(it.key, it.value.canonicalValue()) }
        }
        isJsonArray -> JsonArray().also { result -> asJsonArray.forEach { result.add(it.canonicalValue()) } }
        isJsonNull -> JsonNull.INSTANCE
        else -> deepCopy()
    }

    private fun String.bounded(max: Int = MAX_STRING) = isNotEmpty() && length <= max
    private fun JsonObject.string(
        key: String
    ) = get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

    @Suppress("ThrowingInternalException")
    private fun JsonObject.optionalString(key: String): String? = if (!has(key)) {
        null
    } else {
        string(key) ?: throw IllegalArgumentException("Expected optional string")
    }
    private fun JsonObject.boolean(
        key: String
    ) = get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean

    @Suppress("ThrowingInternalException")
    private fun JsonObject.optionalBoolean(key: String): Boolean? = if (!has(key)) {
        null
    } else {
        boolean(key) ?: throw IllegalArgumentException("Expected optional boolean")
    }
    private fun JsonObject.integer(key: String): Long? = get(key)?.takeIf {
        it.isJsonPrimitive &&
            it.asJsonPrimitive.isNumber
    }?.asBigDecimal?.takeIf { it.scale() <= 0 }?.longValueExact()

    @Suppress("ThrowingInternalException")
    private fun JsonObject.optionalNumber(key: String): BigDecimal? = if (!has(key)) {
        null
    } else {
        get(key).takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asBigDecimal
            ?: throw IllegalArgumentException("Expected optional number")
    }
    private fun JsonObject.array(key: String) = get(key)?.takeIf { it.isJsonArray }?.asJsonArray

    @Suppress("ThrowingInternalException", "UseRequire")
    private fun JsonObject.indices(key: String): List<Int>? = if (!has(key)) {
        null
    } else {
        array(key)?.map { item ->
            val value =
                item.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asBigDecimal
                    ?: throw IllegalArgumentException("Expected route index")
            if (value.scale() > 0) throw IllegalArgumentException("Expected integer route index")
            value.intValueExact()
        } ?: throw IllegalArgumentException("Expected route indices")
    }
}
