/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

/** `Flag`. [minimumFeatureLevel] is a `uint32`. */
internal data class UfcFlag(
    val minimumFeatureLevel: Int,
    val variationType: UfcVariationType,
    val variations: List<UfcVariation>,
    val allocations: List<UfcAllocation>
) {
    internal companion object {
        private const val MINIMUM_FEATURE_LEVEL = (1 shl FIELD_SHIFT) or WIRE_VARINT
        private const val VARIATION_TYPE = (2 shl FIELD_SHIFT) or WIRE_VARINT
        private const val VARIATIONS = (3 shl FIELD_SHIFT) or WIRE_LEN
        private const val ALLOCATIONS = (4 shl FIELD_SHIFT) or WIRE_LEN
        private val FIELD_NUMBERS = 1..4

        val EMPTY: UfcFlag = UfcFlag(0, UfcVariationType.UNSPECIFIED, emptyList(), emptyList())

        fun decode(reader: UfcReader, base: UfcFlag?): UfcFlag {
            var minimumFeatureLevel = base?.minimumFeatureLevel ?: 0
            var variationType = base?.variationType ?: UfcVariationType.UNSPECIFIED
            val variations = base?.variations.orEmpty().toMutableList()
            val allocations = base?.allocations.orEmpty().toMutableList()
            reader.forEachField { tag ->
                when (tag) {
                    MINIMUM_FEATURE_LEVEL -> minimumFeatureLevel = reader.int32()
                    VARIATION_TYPE -> variationType = UfcVariationType(reader.int32())
                    VARIATIONS -> variations.add(reader.message { UfcVariation.decode(it) })
                    ALLOCATIONS -> allocations.add(reader.message { UfcAllocation.decode(it) })
                    else -> reader.skipField(tag, FIELD_NUMBERS)
                }
            }
            return UfcFlag(minimumFeatureLevel, variationType, variations, allocations)
        }
    }
}

/** `Variation`. The indexes are `uint32` values into the configuration's string tables. */
internal data class UfcVariation(val keyStringIndex: Int, val value: Value?) {
    sealed interface Value {
        data class StringValueIndex(val index: Int) : Value
        data class IntegerValue(val value: Long) : Value
        data class NumericValue(val value: Double) : Value
        data class BooleanValue(val value: Boolean) : Value
        data class JsonStringIndex(val index: Int) : Value
    }

    internal companion object {
        private const val KEY_STRING_INDEX = (1 shl FIELD_SHIFT) or WIRE_VARINT
        private const val STRING_VALUE_INDEX = (2 shl FIELD_SHIFT) or WIRE_VARINT
        private const val INTEGER_VALUE = (3 shl FIELD_SHIFT) or WIRE_VARINT
        private const val NUMERIC_VALUE = (4 shl FIELD_SHIFT) or WIRE_I64
        private const val BOOLEAN_VALUE = (5 shl FIELD_SHIFT) or WIRE_VARINT
        private const val JSON_STRING_INDEX = (6 shl FIELD_SHIFT) or WIRE_VARINT
        private val FIELD_NUMBERS = 1..6

        fun decode(reader: UfcReader): UfcVariation {
            var keyStringIndex = 0
            var value: Value? = null
            reader.forEachField { tag ->
                when (tag) {
                    KEY_STRING_INDEX -> keyStringIndex = reader.int32()
                    STRING_VALUE_INDEX -> value = Value.StringValueIndex(reader.int32())
                    INTEGER_VALUE -> value = Value.IntegerValue(reader.int64())
                    NUMERIC_VALUE -> value = Value.NumericValue(reader.double())
                    BOOLEAN_VALUE -> value = Value.BooleanValue(reader.bool())
                    JSON_STRING_INDEX -> value = Value.JsonStringIndex(reader.int32())
                    else -> reader.skipField(tag, FIELD_NUMBERS)
                }
            }
            return UfcVariation(keyStringIndex, value)
        }
    }
}

/** `Allocation`. [targetingConditionIndex] is a `uint32`, null when the field is absent. */
internal data class UfcAllocation(
    val key: String,
    val targetingConditionIndex: Int?,
    val partitionKey: List<UfcPartitionKey>,
    val splits: List<UfcSplit>,
    val logExposureEvent: Boolean,
    val randomizationActivatedAt: UfcTimestamp?
) {
    internal companion object {
        private const val KEY = (1 shl FIELD_SHIFT) or WIRE_LEN
        private const val TARGETING_CONDITION_INDEX = (2 shl FIELD_SHIFT) or WIRE_VARINT
        private const val PARTITION_KEY = (3 shl FIELD_SHIFT) or WIRE_LEN
        private const val SPLITS = (4 shl FIELD_SHIFT) or WIRE_LEN
        private const val LOG_EXPOSURE_EVENT = (5 shl FIELD_SHIFT) or WIRE_VARINT
        private const val RANDOMIZATION_ACTIVATED_AT = (6 shl FIELD_SHIFT) or WIRE_LEN
        private val FIELD_NUMBERS = 1..6

        fun decode(reader: UfcReader): UfcAllocation {
            var key = ""
            var targetingConditionIndex: Int? = null
            val partitionKey = mutableListOf<UfcPartitionKey>()
            val splits = mutableListOf<UfcSplit>()
            var logExposureEvent = false
            var randomizationActivatedAt: UfcTimestamp? = null
            reader.forEachField { tag ->
                when (tag) {
                    KEY -> key = reader.string()
                    TARGETING_CONDITION_INDEX -> targetingConditionIndex = reader.int32()
                    PARTITION_KEY -> partitionKey.add(reader.message { UfcPartitionKey.decode(it) })
                    SPLITS -> splits.add(reader.message { UfcSplit.decode(it) })
                    LOG_EXPOSURE_EVENT -> logExposureEvent = reader.bool()
                    RANDOMIZATION_ACTIVATED_AT ->
                        randomizationActivatedAt = reader.message { UfcTimestamp.decode(it, randomizationActivatedAt) }
                    else -> reader.skipField(tag, FIELD_NUMBERS)
                }
            }
            return UfcAllocation(
                key,
                targetingConditionIndex,
                partitionKey,
                splits,
                logExposureEvent,
                randomizationActivatedAt
            )
        }
    }
}

/** `PartitionKey`. */
internal data class UfcPartitionKey(val kind: Kind?) {
    sealed interface Kind {
        object Time : Kind
        data class ShardMd5(val key: UfcMd5ShardPartitionKey) : Kind
    }

    internal companion object {
        private const val TIME = (1 shl FIELD_SHIFT) or WIRE_LEN
        private const val SHARD_MD5 = (2 shl FIELD_SHIFT) or WIRE_LEN
        private val FIELD_NUMBERS = 1..2

        fun decode(reader: UfcReader): UfcPartitionKey {
            var kind: Kind? = null
            reader.forEachField { tag ->
                when (tag) {
                    TIME -> kind = reader.message { UfcEmpty.decode(it) }.let { Kind.Time }
                    SHARD_MD5 -> kind = Kind.ShardMd5(
                        reader.message { UfcMd5ShardPartitionKey.decode(it, (kind as? Kind.ShardMd5)?.key) }
                    )
                    else -> reader.skipField(tag, FIELD_NUMBERS)
                }
            }
            return UfcPartitionKey(kind)
        }
    }
}

/** `Md5ShardPartitionKey`. [attributeIndex] is a `uint32` and [totalShards] a `uint64`. */
internal data class UfcMd5ShardPartitionKey(val salt: String, val attributeIndex: Int, val totalShards: Long) {
    internal companion object {
        private const val SALT = (1 shl FIELD_SHIFT) or WIRE_LEN
        private const val ATTRIBUTE_INDEX = (2 shl FIELD_SHIFT) or WIRE_VARINT
        private const val TOTAL_SHARDS = (3 shl FIELD_SHIFT) or WIRE_VARINT
        private val FIELD_NUMBERS = 1..3

        fun decode(reader: UfcReader, base: UfcMd5ShardPartitionKey?): UfcMd5ShardPartitionKey {
            var salt = base?.salt ?: ""
            var attributeIndex = base?.attributeIndex ?: 0
            var totalShards = base?.totalShards ?: 0L
            reader.forEachField { tag ->
                when (tag) {
                    SALT -> salt = reader.string()
                    ATTRIBUTE_INDEX -> attributeIndex = reader.int32()
                    TOTAL_SHARDS -> totalShards = reader.int64()
                    else -> reader.skipField(tag, FIELD_NUMBERS)
                }
            }
            return UfcMd5ShardPartitionKey(salt, attributeIndex, totalShards)
        }
    }
}

/** `Split`. [variationIndex] is a `uint32`, and [serialId] is null when the field is absent. */
internal data class UfcSplit(
    val ranges: List<UfcPartitionRange>,
    val variationIndex: Int,
    val serialId: Int?,
    val reason: UfcReason,
    val features: List<UfcFeature>
) {
    internal companion object {
        private const val RANGES = (1 shl FIELD_SHIFT) or WIRE_LEN
        private const val VARIATION_INDEX = (2 shl FIELD_SHIFT) or WIRE_VARINT
        private const val SERIAL_ID = (3 shl FIELD_SHIFT) or WIRE_VARINT
        private const val REASON = (4 shl FIELD_SHIFT) or WIRE_VARINT
        private const val FEATURES = (5 shl FIELD_SHIFT) or WIRE_LEN
        private val FIELD_NUMBERS = 1..5

        fun decode(reader: UfcReader): UfcSplit {
            val ranges = mutableListOf<UfcPartitionRange>()
            var variationIndex = 0
            var serialId: Int? = null
            var reason = UfcReason.UNSPECIFIED
            val features = mutableListOf<UfcFeature>()
            reader.forEachField { tag ->
                when (tag) {
                    RANGES -> ranges.add(reader.message { UfcPartitionRange.decode(it) })
                    VARIATION_INDEX -> variationIndex = reader.int32()
                    SERIAL_ID -> serialId = reader.int32()
                    REASON -> reason = UfcReason(reader.int32())
                    FEATURES -> features.add(reader.message { UfcFeature.decode(it) })
                    else -> reader.skipField(tag, FIELD_NUMBERS)
                }
            }
            return UfcSplit(ranges, variationIndex, serialId, reason, features)
        }
    }
}

/** `PartitionRange`. Both bounds are `uint64`, null when the field is absent. */
internal data class UfcPartitionRange(val from: Long?, val to: Long?) {
    internal companion object {
        private const val FROM = (1 shl FIELD_SHIFT) or WIRE_VARINT
        private const val TO = (2 shl FIELD_SHIFT) or WIRE_VARINT
        private val FIELD_NUMBERS = 1..2

        fun decode(reader: UfcReader): UfcPartitionRange {
            var from: Long? = null
            var to: Long? = null
            reader.forEachField { tag ->
                when (tag) {
                    FROM -> from = reader.int64()
                    TO -> to = reader.int64()
                    else -> reader.skipField(tag, FIELD_NUMBERS)
                }
            }
            return UfcPartitionRange(from, to)
        }
    }
}

/** `Feature`: a value that a split attaches to the evaluation. */
internal data class UfcFeature(val key: String, val value: Value?, val destinations: List<String>) {
    sealed interface Value {
        data class StringValue(val value: String) : Value
        data class NumberValue(val value: Double) : Value
        data class BoolValue(val value: Boolean) : Value
    }

    internal companion object {
        private const val KEY = (1 shl FIELD_SHIFT) or WIRE_LEN
        private const val STRING_VALUE = (2 shl FIELD_SHIFT) or WIRE_LEN
        private const val NUMBER_VALUE = (3 shl FIELD_SHIFT) or WIRE_I64
        private const val BOOL_VALUE = (4 shl FIELD_SHIFT) or WIRE_VARINT
        private const val DESTINATIONS = (5 shl FIELD_SHIFT) or WIRE_LEN
        private val FIELD_NUMBERS = 1..5

        fun decode(reader: UfcReader): UfcFeature {
            var key = ""
            var value: Value? = null
            val destinations = mutableListOf<String>()
            reader.forEachField { tag ->
                when (tag) {
                    KEY -> key = reader.string()
                    STRING_VALUE -> value = Value.StringValue(reader.string())
                    NUMBER_VALUE -> value = Value.NumberValue(reader.double())
                    BOOL_VALUE -> value = Value.BoolValue(reader.bool())
                    DESTINATIONS -> destinations.add(reader.string())
                    else -> reader.skipField(tag, FIELD_NUMBERS)
                }
            }
            return UfcFeature(key, value, destinations)
        }
    }
}
