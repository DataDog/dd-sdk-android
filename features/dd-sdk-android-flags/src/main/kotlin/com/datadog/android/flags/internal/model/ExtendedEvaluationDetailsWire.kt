/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

@file:Suppress(
    "CyclomaticComplexMethod",
    "UndocumentedPublicClass",
    "UndocumentedPublicFunction",
    "UndocumentedPublicProperty",
    "ThrowingInternalException",
    "ThrowsCount",
    "UnsafeThirdPartyFunctionCall"
)

package com.datadog.android.flags.internal.model

import com.datadog.android.flags.model.ErrorCode
import com.datadog.android.lint.InternalApi
import com.google.gson.stream.JsonWriter
import org.json.JSONArray
import org.json.JSONObject
import java.io.Writer

@InternalApi
data class RoutedFeatureWireEntry(val key: String, val value: Any)

@InternalApi
data class RoutedFeaturesWire(
    val values: List<RoutedFeatureWireEntry>,
    val publicHook: List<Int>? = null,
    val exposureEvent: List<Int>? = null,
    val evaluationEvent: List<Int>? = null
)

@InternalApi
data class ParentFlagEvaluationDetailsWire(
    val flagKey: String,
    val value: Any? = null,
    val valueType: FlagValueType? = null,
    val variant: String? = null,
    val reason: String,
    val errorCode: ErrorCode? = null,
    val sanitizedErrorMessage: String? = null,
    val allocationKey: String? = null,
    val targetingRuleKey: String? = null,
    val serialId: Number? = null,
    val doLog: Boolean,
    val isPresentInAssignment: Boolean,
    val exposureCacheHit: Boolean? = null,
    val features: RoutedFeaturesWire? = null
)

@InternalApi
data class ExtendedEvaluationDetailsWire(
    val version: Int = ExtendedEvaluationDetailsWireEncoder.VERSION,
    val parentEvaluations: List<ParentFlagEvaluationDetailsWire>
)

/** Compact abbreviated-key encoder shared with the future dependent-evaluator producer. */
@InternalApi
object ExtendedEvaluationDetailsWireEncoder {
    const val VERSION: Int = 1

    private const val MAX_ENCODED_BYTES = 64 * 1024
    private const val MAX_PARENTS = 64

    /** Returns null when the envelope exceeds its two portable safety bounds or cannot be encoded. */
    fun encode(wire: ExtendedEvaluationDetailsWire): String? {
        if (wire.parentEvaluations.size > MAX_PARENTS) return null
        return try {
            val output = BoundedStringWriter(MAX_ENCODED_BYTES)
            JsonWriter(output).use { writer ->
                writer.beginObject()
                writer.name("v").value(wire.version.toLong())
                writer.name("p").beginArray()
                wire.parentEvaluations.forEach { writer.writeParent(it, output) }
                writer.endArray()
                writer.endObject()
            }
            // UTF-8 cannot use fewer bytes than UTF-16 code units. Avoid allocating a byte array
            // when the inexpensive character bound already proves that the envelope is too large.
            output.toString()
                .takeIf { it.toByteArray(Charsets.UTF_8).size <= MAX_ENCODED_BYTES }
        } catch (@Suppress("TooGenericExceptionCaught") ignored: Exception) {
            null
        }
    }

    private fun JsonWriter.writeParent(parent: ParentFlagEvaluationDetailsWire, output: BoundedStringWriter) {
        beginObject()
        name("k").value(parent.flagKey)
        parent.value?.let {
            name("v")
            writeValue(it, output)
        }
        parent.valueType?.let { name("t").value(it.name.lowercase()) }
        parent.variant?.let { name("vr").value(it) }
        name("r").value(parent.reason)
        parent.errorCode?.let { name("ec").value(it.name) }
        parent.sanitizedErrorMessage?.let { name("em").value(it) }
        parent.allocationKey?.let { name("a").value(it) }
        parent.targetingRuleKey?.let { name("tr").value(it) }
        parent.serialId?.let { name("s").value(it) }
        name("l").value(parent.doLog)
        name("p").value(parent.isPresentInAssignment)
        parent.exposureCacheHit?.let { name("c").value(it) }
        parent.features?.let { features ->
            name("f").beginObject()
            name("v").beginArray()
            features.values.forEach { entry ->
                beginObject()
                name("k").value(entry.key)
                name("v")
                writeValue(entry.value, output)
                endObject()
            }
            endArray()
            features.publicHook?.let {
                name("h")
                writeIndices(it, output)
            }
            features.exposureEvent?.let {
                name("x")
                writeIndices(it, output)
            }
            features.evaluationEvent?.let {
                name("e")
                writeIndices(it, output)
            }
            endObject()
        }
        endObject()
        if (output.length > MAX_ENCODED_BYTES) throw EnvelopeTooLargeException()
    }

    private fun JsonWriter.writeIndices(indices: List<Int>, output: BoundedStringWriter) {
        beginArray()
        indices.forEach {
            value(it.toLong())
            if (output.length > MAX_ENCODED_BYTES) throw EnvelopeTooLargeException()
        }
        endArray()
    }

    private fun JsonWriter.writeValue(root: Any?, output: BoundedStringWriter) {
        when (root) {
            null, JSONObject.NULL -> nullValue()
            is String -> value(root)
            is Boolean -> value(root)
            is Byte -> value(root.toLong())
            is Short -> value(root.toLong())
            is Int -> value(root.toLong())
            is Long -> value(root)
            is Float -> value(root.takeIf { it.isFinite() } ?: throw InvalidValueException())
            is Double -> value(root.takeIf { it.isFinite() } ?: throw InvalidValueException())
            is JSONObject -> {
                beginObject()
                val keys = root.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    name(key)
                    writeValue(root.opt(key), output)
                }
                endObject()
            }
            is Map<*, *> -> {
                beginObject()
                root.forEach { entry ->
                    val key = entry.key as? String ?: throw InvalidValueException()
                    name(key)
                    writeValue(entry.value, output)
                }
                endObject()
            }
            is JSONArray -> {
                beginArray()
                for (index in 0 until root.length()) writeValue(root.opt(index), output)
                endArray()
            }
            is Collection<*> -> {
                beginArray()
                root.forEach { writeValue(it, output) }
                endArray()
            }
            is Array<*> -> {
                beginArray()
                root.forEach { writeValue(it, output) }
                endArray()
            }
            else -> throw InvalidValueException()
        }
        if (output.length > MAX_ENCODED_BYTES) throw EnvelopeTooLargeException()
    }

    private class BoundedStringWriter(private val maxCharacters: Int) : Writer() {
        private val output = StringBuilder()

        val length: Int
            get() = output.length

        override fun write(value: Int) {
            checkCapacity(1)
            output.append(value.toChar())
        }

        override fun write(value: CharArray, offset: Int, length: Int) {
            checkCapacity(length)
            output.append(value, offset, length)
        }

        override fun write(value: String, offset: Int, length: Int) {
            checkCapacity(length)
            output.append(value, offset, offset + length)
        }

        override fun flush() = Unit

        override fun close() = Unit

        override fun toString(): String = output.toString()

        private fun checkCapacity(additionalCharacters: Int) {
            if (additionalCharacters > maxCharacters - output.length) throw EnvelopeTooLargeException()
        }
    }

    private class EnvelopeTooLargeException : IllegalArgumentException()
    private class InvalidValueException : IllegalArgumentException()
}
