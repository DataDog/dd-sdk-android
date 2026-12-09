/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonParseException
import com.google.gson.TypeAdapter
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.IOException
import java.io.StringReader
import java.util.concurrent.atomic.AtomicReferenceArray

/**
 * A configuration checked once for evaluation. It is immutable, except for the cache of checked JSON variation
 * values, which is thread-safe, so one instance serves concurrent evaluations.
 */
internal class RulesPreparedConfiguration(val configuration: RulesConfiguration) {

    /** The checked conditions, attribute references, regular expressions and versions. */
    val validator: RulesConditionValidator = RulesConditionValidator(configuration)

    /**
     * The maximum depth of prerequisite flags, counted from the requested flag at depth zero. Zero rejects every
     * dependent-flag condition. Like the server's evaluator, an absent value is the default, and a value above 255
     * is zero. The decoder keeps the `uint64` in a [Long], so a value above 2^63 - 1 is negative, and also zero. The
     * browser SDK uses the default for a value above 255.
     */
    val maxDependencyDepth: Int = configuration.evaluatorParams?.maxDependencyDepth
        ?.let { if (it in 0L..MAX_DEPENDENCY_DEPTH) it.toInt() else 0 }
        ?: DEFAULT_MAX_DEPENDENCY_DEPTH

    private val flags: Map<String, PreparedFlag> = configuration.flags.mapValues { (_, flag) -> prepare(flag) }

    // Null until checked, then whether the JSON document at that index is valid.
    private val jsonValidity = AtomicReferenceArray<Boolean>(configuration.jsonStrings.size)

    /** Returns the checked flag, or null when the configuration has no flag [key]. */
    fun flag(key: String): PreparedFlag? = flags[key]

    /**
     * Returns the variation value as text (see [RulesAssignment.variationValue]), or null when the value does not
     * match the variation type, points outside its table, is not finite or is not valid JSON. Like the server's
     * evaluator, this check runs only for the selected variation.
     */
    fun variationText(type: UfcVariationType, value: UfcVariation.Value?): String? = when (type) {
        UfcVariationType.STRING -> (value as? UfcVariation.Value.StringValueIndex)?.let {
            configuration.strings.getOrNull(it.index)
        }
        UfcVariationType.INTEGER -> (value as? UfcVariation.Value.IntegerValue)?.value?.toString()
        UfcVariationType.NUMERIC -> (value as? UfcVariation.Value.NumericValue)?.value
            ?.let { if (it.isFinite()) RulesValues.numericVariationText(it) else null }
        UfcVariationType.BOOLEAN -> (value as? UfcVariation.Value.BooleanValue)?.value?.toString()
        UfcVariationType.JSON -> (value as? UfcVariation.Value.JsonStringIndex)?.let { jsonText(it.index) }
        else -> null
    }

    @Suppress("UnsafeThirdPartyFunctionCall") // Safe: a JSON string exists at index, so jsonValidity has the index
    private fun jsonText(index: Int): String? {
        val text = configuration.jsonStrings.getOrNull(index)
        val isValid =
            text != null && (jsonValidity.get(index) ?: isStrictJson(text).also { jsonValidity.set(index, it) })
        return if (isValid) text else null
    }

    private fun prepare(flag: UfcFlag): PreparedFlag {
        val error = when {
            flag.minimumFeatureLevel != 0 -> "Flag requires an unsupported feature level"
            flag.variationType.value !in SUPPORTED_VARIATION_TYPES -> "Unsupported variation type"
            else -> flag.allocations.firstNotNullOfOrNull { allocationError(it) }
        }
        return if (error == null) {
            PreparedFlag.Valid(flag, flag.allocations.map(::PreparedAllocation))
        } else {
            PreparedFlag.Invalid(error)
        }
    }

    private fun allocationError(allocation: UfcAllocation): String? =
        allocation.targetingConditionIndex?.let { validator.error(it) }
            ?: allocation.partitionKey.firstNotNullOfOrNull { partitionKeyError(it) }
            ?: allocation.splits.firstNotNullOfOrNull { splitError(it, allocation.partitionKey) }

    private fun partitionKeyError(partitionKey: UfcPartitionKey): String? = when (val kind = partitionKey.kind) {
        null -> "Unsupported partition key"
        is UfcPartitionKey.Kind.Time -> null
        is UfcPartitionKey.Kind.ShardMd5 -> validator.attributeError(kind.key.attributeIndex)
            ?: if (kind.key.totalShards in 1L..MAX_UINT32) null else "Total shards must be between 1 and 2^32 - 1"
    }

    /**
     * A split has one range for each partition key. A shard range must fit an unsigned 32-bit integer, like in the
     * server's evaluator, so a negative bound that the producer wrote as a large unsigned value is invalid.
     */
    private fun splitError(split: UfcSplit, partitionKey: List<UfcPartitionKey>): String? {
        var hasInvalidShardRange = false
        if (split.ranges.size == partitionKey.size) {
            for (index in partitionKey.indices) {
                val range = split.ranges[index]
                val isShardRange = partitionKey[index].kind is UfcPartitionKey.Kind.ShardMd5
                if (isShardRange && (!isUint32(range.from) || !isUint32(range.to))) hasInvalidShardRange = true
            }
        }
        return when {
            split.ranges.size != partitionKey.size -> "Invalid split"
            hasInvalidShardRange -> "Invalid shard range"
            else -> null
        }
    }

    private companion object {
        const val DEFAULT_MAX_DEPENDENCY_DEPTH = 10
        const val MAX_DEPENDENCY_DEPTH = 255L
        const val MAX_UINT32 = 0xFFFF_FFFFL
        val SUPPORTED_VARIATION_TYPES = 1..5

        @Suppress("UnsafeThirdPartyFunctionCall") // Safe: Gson has a built-in adapter for JsonElement.
        val JSON_ELEMENT_ADAPTER: TypeAdapter<JsonElement> by lazy { Gson().getAdapter(JsonElement::class.java) }

        /** Whether an optional bound is absent, or fits an unsigned 32-bit integer. */
        fun isUint32(bound: Long?): Boolean = bound == null || bound in 0L..MAX_UINT32

        /** Whether [text] is one strict JSON document: no comments, single quotes, special numbers or extra text. */
        fun isStrictJson(text: String): Boolean = try {
            @Suppress("UnsafeThirdPartyFunctionCall") // Safe: the reader is never null.
            val reader = JsonReader(StringReader(text))
            JSON_ELEMENT_ADAPTER.read(reader)
            reader.peek() == JsonToken.END_DOCUMENT
        } catch (_: IOException) {
            false
        } catch (_: JsonParseException) {
            false
        } catch (_: IllegalStateException) {
            false
        }
    }
}

/** A flag checked for evaluation. */
internal sealed class PreparedFlag {

    /** A flag whose structure and conditions are valid. Its variation values are checked when selected. */
    class Valid(val flag: UfcFlag, val allocations: List<PreparedAllocation>) : PreparedFlag() {

        /** Whether an allocation, reachable or not, has an invalid randomization activation. */
        val hasInvalidActivation: Boolean = allocations.any { it.hasInvalidActivation }
    }

    /** A flag that fails every evaluation with [RulesErrorCode.PARSE_ERROR]. */
    class Invalid(val message: String) : PreparedFlag()
}

/** An allocation, the positions of its time partition keys, and its randomization activation. */
internal class PreparedAllocation(val allocation: UfcAllocation) {

    /** When the allocation's randomization started, or null when it is missing or invalid. */
    val activation: RulesInstant? = allocation.randomizationActivatedAt?.let { RulesInstant.of(it) }

    /** Whether the activation is set, but outside the range of a timestamp. */
    val hasInvalidActivation: Boolean = allocation.randomizationActivatedAt != null && activation == null

    /** The indexes of the time partition keys, whose coordinate is the clock reading. */
    val timeDimensions: List<Int> = mutableListOf<Int>().apply {
        for (index in allocation.partitionKey.indices) {
            if (allocation.partitionKey[index].kind is UfcPartitionKey.Kind.Time) add(index)
        }
    }
}
