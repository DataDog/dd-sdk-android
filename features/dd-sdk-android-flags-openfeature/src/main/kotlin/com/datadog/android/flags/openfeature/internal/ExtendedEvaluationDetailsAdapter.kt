/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

@file:Suppress(
    "ObjectExtendsThrowable",
    "ReturnCount",
    "ThrowingInternalException",
    "ThrowsCount",
    "TooManyFunctions",
    "UnsafeThirdPartyFunctionCall"
)

package com.datadog.android.flags.openfeature.internal

import com.datadog.android.flags.internal.model.DatadogEvaluationMetadata
import com.datadog.android.flags.internal.model.DatadogFlagEvaluationDetails
import com.datadog.android.flags.internal.model.ExtendedEvaluationDetails
import com.datadog.android.flags.internal.model.ExtendedEvaluationDetailsWireEncoder
import com.datadog.android.flags.internal.model.FlagValueType
import com.datadog.android.flags.internal.model.RoutedFeatureMaps
import com.datadog.android.flags.model.ErrorCode
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import dev.openfeature.kotlin.sdk.EvaluationMetadata
import dev.openfeature.kotlin.sdk.FlagEvaluationDetails
import java.io.StringReader
import java.math.BigDecimal

/** Sole OpenFeature boundary that combines root details and optional dependent-parent metadata. */
internal fun <T : Any> FlagEvaluationDetails<T>.rehydrateEvaluationDetails(
    fallbackTimestampMs: Long,
    warn: (String) -> Unit = {}
): ExtendedEvaluationDetails<Any> {
    val root = toDatadogFlagEvaluationDetails(fallbackTimestampMs, warn)
    val raw = metadata.getString(DatadogEvaluationMetadata.EXTENDED_EVALUATION_DETAILS)
    if (raw == null) {
        if (metadata.hasNonString(DatadogEvaluationMetadata.EXTENDED_EVALUATION_DETAILS)) warn(INVALID_ENVELOPE_WARNING)
        return ExtendedEvaluationDetails(root)
    }
    return ExtendedEvaluationDetails(root, ParentEnvelopeDecoder.decode(raw, root, warn))
}

private object ParentEnvelopeDecoder {
    private const val MAX_ENCODED_BYTES = 64 * 1024
    private const val MAX_PARENTS = 64

    fun decode(
        encoded: String,
        root: DatadogFlagEvaluationDetails<*>,
        warn: (String) -> Unit
    ): List<DatadogFlagEvaluationDetails<*>> {
        // UTF-8 cannot use fewer bytes than UTF-16 code units. Avoid the byte-array allocation
        // when the inexpensive character bound already proves that the envelope is too large.
        if (encoded.length > MAX_ENCODED_BYTES || encoded.toByteArray(Charsets.UTF_8).size > MAX_ENCODED_BYTES) {
            warn(INVALID_ENVELOPE_WARNING)
            return emptyList()
        }
        return try {
            val envelope = IterativeJsonReader.parse(encoded) as? Map<*, *> ?: throw InvalidEnvelopeException
            if (envelope.requiredVersion() != ExtendedEvaluationDetailsWireEncoder.VERSION) {
                warn(UNSUPPORTED_VERSION_WARNING)
                return emptyList()
            }
            val rawParents = envelope["p"] as? List<*>
            if (rawParents == null || rawParents.size > MAX_PARENTS) {
                warn(INVALID_ENVELOPE_WARNING)
                return emptyList()
            }
            val featureWarnings = FeatureWarnings(warn)
            buildList {
                rawParents.forEach { rawParent ->
                    val parent = try {
                        (rawParent as? Map<*, *>)?.toParent(root, featureWarnings) ?: throw InvalidParentException
                    } catch (@Suppress("TooGenericExceptionCaught") ignored: InvalidParentException) {
                        warn(INVALID_PARENT_WARNING)
                        null
                    }
                    if (parent != null) add(parent)
                }
            }
        } catch (@Suppress("TooGenericExceptionCaught") ignored: Exception) {
            warn(INVALID_ENVELOPE_WARNING)
            emptyList()
        }
    }

    private fun Map<*, *>.requiredVersion(): Int? {
        val number = this["v"] as? Number ?: return null
        return number.toExactIntOrNull()
    }

    private fun Map<*, *>.toParent(
        root: DatadogFlagEvaluationDetails<*>,
        featureWarnings: FeatureWarnings
    ): DatadogFlagEvaluationDetails<*> = DatadogFlagEvaluationDetails(
        flagKey = requiredString("k"),
        value = optionalValue("v"),
        valueType = optionalString("t")?.let { raw ->
            FlagValueType.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: throw InvalidParentException
        },
        variant = optionalString("vr"),
        reason = requiredString("r"),
        errorCode = optionalString("ec")?.let { raw ->
            ErrorCode.entries.firstOrNull { it.name == raw } ?: ErrorCode.GENERAL
        },
        errorMessage = optionalString("em"),
        evaluatedAtMs = root.evaluatedAtMs,
        telemetryPolicy = root.telemetryPolicy,
        allocationKey = optionalString("a"),
        targetingRuleKey = optionalString("tr"),
        serialId = optionalSerialId("s"),
        doLog = requiredBoolean("l"),
        isPresentInAssignment = requiredBoolean("p"),
        exposureCacheHit = optionalBoolean("c"),
        features = optionalFeatures(featureWarnings)
    )

    private fun Map<*, *>.requiredString(key: String): String =
        optionalString(key) ?: throw InvalidParentException

    private fun Map<*, *>.optionalString(key: String): String? {
        if (!containsKey(key) || this[key] == null) return null
        return this[key] as? String ?: throw InvalidParentException
    }

    private fun Map<*, *>.requiredBoolean(key: String): Boolean =
        (this[key] as? Boolean).takeIf { containsKey(key) } ?: throw InvalidParentException

    private fun Map<*, *>.optionalBoolean(key: String): Boolean? {
        if (!containsKey(key) || this[key] == null) return null
        return this[key] as? Boolean ?: throw InvalidParentException
    }

    private fun Map<*, *>.optionalSerialId(key: String): Number? {
        if (!containsKey(key) || this[key] == null) return null
        val number = this[key] as? Number ?: throw InvalidParentException
        if (number is BigDecimal) return number.toLongOrNull() ?: throw InvalidParentException
        return DatadogEvaluationMetadata.readSerialId(number) ?: throw InvalidParentException
    }

    private fun Map<*, *>.optionalValue(key: String): Any? {
        if (!containsKey(key) || this[key] == null) return null
        return this[key]?.normalizeRuntimeValue()
    }

    // IterativeJsonReader exclusively creates mutable maps/lists; mutate those owned values in place
    // to stay stack-safe for deeply nested, replaceable OpenFeature metadata.
    @Suppress("CyclomaticComplexMethod", "DontDowncastCollectionTypes", "UNCHECKED_CAST")
    private fun Any.normalizeRuntimeValue(): Any {
        fun normalizeScalar(value: Any?): Any? = when (value) {
            null, is String, is Boolean, is Byte, is Short, is Int, is Long -> value
            is Float -> value.takeIf { it.isFinite() } ?: throw InvalidParentException
            is Double -> value.takeIf { it.isFinite() } ?: throw InvalidParentException
            is BigDecimal -> value.toDouble().takeIf { it.isFinite() } ?: throw InvalidParentException
            is Map<*, *>, is List<*> -> value
            else -> throw InvalidParentException
        }

        val root = normalizeScalar(this) ?: throw InvalidParentException
        val containers = ArrayDeque<Any>()
        if (root is Map<*, *> || root is List<*>) containers.addLast(root)
        while (containers.isNotEmpty()) {
            when (val container = containers.removeLast()) {
                is Map<*, *> -> (container as MutableMap<String, Any?>).entries.forEach { entry ->
                    val normalized = normalizeScalar(entry.value)
                    entry.setValue(normalized)
                    if (normalized is Map<*, *> || normalized is List<*>) containers.addLast(normalized)
                }
                is List<*> -> (container as MutableList<Any?>).indices.forEach { index ->
                    val normalized = normalizeScalar(container[index])
                    container[index] = normalized
                    if (normalized is Map<*, *> || normalized is List<*>) containers.addLast(normalized)
                }
            }
        }
        return root
    }

    private fun Map<*, *>.optionalFeatures(featureWarnings: FeatureWarnings): RoutedFeatureMaps? {
        if (!containsKey("f") || this["f"] == null) return null
        val features = this["f"] as? Map<*, *> ?: return featureWarnings.invalid()
        val values = features["v"] as? List<*> ?: return featureWarnings.invalid()
        return RoutedFeatureMaps(
            publicHook = features.destination("h", values, featureWarnings),
            exposureEvent = features.destination("x", values, featureWarnings),
            evaluationEvent = features.destination("e", values, featureWarnings)
        ).takeUnless { it.publicHook == null && it.exposureEvent == null && it.evaluationEvent == null }
    }

    private fun Map<*, *>.destination(
        key: String,
        values: List<*>,
        featureWarnings: FeatureWarnings
    ): Map<String, Any>? {
        if (!containsKey(key) || this[key] == null) return null
        val indices = this[key] as? List<*> ?: return featureWarnings.invalid()
        val result = linkedMapOf<String, Any>()
        indices.forEach { rawIndex ->
            val index = rawIndex.indexOrNull()
            val entry = index?.takeIf { it >= 0 && it < values.size }?.let { values[it] as? Map<*, *> }
            val featureKey = entry?.get("k") as? String
            val featureValue = entry?.get("v").featureValueOrNull()
            if (featureKey == null ||
                featureValue == null
            ) {
                featureWarnings.warn()
            } else {
                result[featureKey] = featureValue
            }
        }
        return result.takeIf { it.isNotEmpty() }
    }

    private fun Any?.indexOrNull(): Int? {
        val number = this as? Number ?: return null
        return number.toExactIntOrNull()?.takeIf { it >= 0 }
    }

    private fun Any?.featureValueOrNull(): Any? = when (this) {
        is String, is Boolean, is Byte, is Short, is Int, is Long -> this
        is Float -> takeIf { isFinite() }
        is Double -> takeIf { isFinite() }
        is BigDecimal -> toDouble().takeIf { it.isFinite() }
        else -> null
    }

    private class FeatureWarnings(private val warn: (String) -> Unit) {
        private var emitted = false
        fun warn() {
            if (!emitted) {
                emitted = true
                warn(INVALID_FEATURE_WARNING)
            }
        }
        fun <T> invalid(): T? {
            warn()
            return null
        }
    }

    private object InvalidParentException : RuntimeException()
    private object InvalidEnvelopeException : RuntimeException()
}

/** Stack-safe JSON reader: the wire contract has a byte bound, but deliberately no nesting-depth bound. */
private object IterativeJsonReader {
    fun parse(encoded: String): Any? = JsonReader(StringReader(encoded)).use { reader ->
        reader.isLenient = false
        val root = reader.nextValue()
        val stack = ArrayDeque<ReadFrame>()
        root.frame?.let(stack::addLast)
        while (stack.isNotEmpty()) {
            when (val frame = stack.last()) {
                is ReadFrame.ObjectFrame -> if (reader.hasNext()) {
                    val name = reader.nextName()
                    val child = reader.nextValue()
                    frame.value[name] = child.value
                    child.frame?.let(stack::addLast)
                } else {
                    reader.endObject()
                    stack.removeLast()
                }
                is ReadFrame.ArrayFrame -> if (reader.hasNext()) {
                    val child = reader.nextValue()
                    frame.value.add(child.value)
                    child.frame?.let(stack::addLast)
                } else {
                    reader.endArray()
                    stack.removeLast()
                }
            }
        }
        if (reader.peek() != JsonToken.END_DOCUMENT) throw InvalidJsonException
        root.value
    }

    private fun JsonReader.nextValue(): ReadValue = when (peek()) {
        JsonToken.BEGIN_OBJECT -> {
            beginObject()
            linkedMapOf<String, Any?>().let { ReadValue(it, ReadFrame.ObjectFrame(it)) }
        }
        JsonToken.BEGIN_ARRAY -> {
            beginArray()
            mutableListOf<Any?>().let { ReadValue(it, ReadFrame.ArrayFrame(it)) }
        }
        JsonToken.STRING -> ReadValue(nextString())
        JsonToken.NUMBER -> ReadValue(parseNumber(nextString()))
        JsonToken.BOOLEAN -> ReadValue(nextBoolean())
        JsonToken.NULL -> {
            nextNull()
            ReadValue(null)
        }
        else -> throw IllegalArgumentException("Expected JSON value")
    }

    private fun parseNumber(raw: String): Any {
        val decimal = BigDecimal(raw)
        if (!raw.contains('.') && !raw.contains('e', ignoreCase = true)) {
            decimal.toLongOrNull()?.let { return if (it in Int.MIN_VALUE..Int.MAX_VALUE) it.toInt() else it }
        }
        return decimal
    }

    private data class ReadValue(val value: Any?, val frame: ReadFrame? = null)
    private sealed interface ReadFrame {
        data class ObjectFrame(val value: MutableMap<String, Any?>) : ReadFrame
        data class ArrayFrame(val value: MutableList<Any?>) : ReadFrame
    }

    private object InvalidJsonException : RuntimeException()
}

private fun BigDecimal.toLongOrNull(): Long? = takeIf {
    it >= LONG_MIN_DECIMAL && it <= LONG_MAX_DECIMAL && it.isWholeNumber()
}?.toLong()

private fun Number.toExactIntOrNull(): Int? = when (this) {
    is Byte, is Short, is Int -> toInt()
    is Long -> takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt()
    is BigDecimal -> takeIf {
        it >= INT_MIN_DECIMAL && it <= INT_MAX_DECIMAL && it.isWholeNumber()
    }?.toInt()
    is Float -> takeIf { isFinite() && this % 1f == 0f && this >= Int.MIN_VALUE && this <= Int.MAX_VALUE }?.toInt()
    is Double -> takeIf { isFinite() && this % 1.0 == 0.0 && this >= Int.MIN_VALUE && this <= Int.MAX_VALUE }?.toInt()
    else -> null
}

private fun BigDecimal.isWholeNumber(): Boolean {
    if (scale() <= 0 || signum() == 0) return true
    @Suppress("UnsafeThirdPartyFunctionCall") // Safe after the exact Int range check above.
    return stripTrailingZeros().scale() <= 0
}

private val INT_MIN_DECIMAL = BigDecimal.valueOf(Int.MIN_VALUE.toLong())
private val INT_MAX_DECIMAL = BigDecimal.valueOf(Int.MAX_VALUE.toLong())
private val LONG_MIN_DECIMAL = BigDecimal.valueOf(Long.MIN_VALUE)
private val LONG_MAX_DECIMAL = BigDecimal.valueOf(Long.MAX_VALUE)

private fun EvaluationMetadata.hasNonString(key: String): Boolean =
    getBoolean(key) != null || getInt(key) != null || getDouble(key) != null

private const val INVALID_ENVELOPE_WARNING = "Invalid Datadog extended evaluation details; parent telemetry is disabled"
private const val UNSUPPORTED_VERSION_WARNING =
    "Unsupported Datadog extended evaluation details version; parent telemetry is disabled"
private const val INVALID_PARENT_WARNING =
    "Invalid Datadog parent evaluation details; parent telemetry record was dropped"
private const val INVALID_FEATURE_WARNING = "Invalid Datadog parent routed features; affected features were dropped"
