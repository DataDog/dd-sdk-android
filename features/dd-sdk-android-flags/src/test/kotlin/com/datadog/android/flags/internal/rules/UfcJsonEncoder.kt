/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.protobuf.ByteString
import com.google.protobuf.CodedOutputStream
import java.io.ByteArrayOutputStream
import java.time.Instant

/**
 * Converts a JSON rules-based configuration (`ufc-config.json` of `ffe-system-test-data`) to the protobuf body of the
 * client rules endpoint, for tests. It follows the backend converter: it interns strings, attribute references,
 * regexes, versions, JSON values and conditions; it compiles each rule to an ALL condition and several rules to an
 * ANY condition; the `id` attribute falls back to the targeting key when it is null or absent; time windows become
 * a time partition key and shards become MD5 partition keys whose salt ends with `-`. A split without a reason gets the
 * reason that the backend's compiler derives (see [derivedReason]). A flag that it cannot convert is omitted, like a
 * disabled flag.
 */
internal class UfcJsonEncoder {

    private val strings = Interner<String>()
    private val regexes = Interner<String>()
    private val jsonStrings = Interner<String>()
    private val versions = Interner<String>()
    private val attributes = Interner<String>()
    private val conditions = Interner<ByteString>()

    /** Returns the protobuf body for [configuration]. */
    fun encode(configuration: JsonObject): ByteArray {
        val flags = configuration["flags"].asJsonObject.entrySet().sortedBy { it.key }.mapNotNull { (key, flag) ->
            flag.takeIf { it.isJsonObject && it.asJsonObject["enabled"]?.asBoolean == true }
                ?.let { runCatching { key to encodeFlag(it.asJsonObject) }.getOrNull() }
        }
        return message { output ->
            configuration["createdAt"]?.asString?.let { createdAt ->
                output.writeByteArray(1, timestamp(createdAt))
            }
            configuration["environment"]?.asJsonObject?.get("name")?.asString?.let { output.writeString(2, it) }
            for ((key, flag) in flags) {
                output.writeByteArray(
                    3,
                    message { entry ->
                        entry.writeString(1, key)
                        entry.writeByteArray(2, flag)
                    }
                )
            }
            attributes.values.forEach { output.writeByteArray(4, attributeReference(it)) }
            strings.values.forEach { output.writeString(5, it) }
            regexes.values.forEach { output.writeString(6, it) }
            versions.values.forEach { output.writeByteArray(7, version(it)) }
            jsonStrings.values.forEach { output.writeString(8, it) }
            conditions.values.forEach { output.writeBytes(9, it) }
            configuration["evaluatorParams"]?.asJsonObject?.get("maxDependencyDepth")?.let { depth ->
                output.writeByteArray(11, message { it.writeUInt64(1, depth.asLong) })
            }
        }
    }

    private fun encodeFlag(flag: JsonObject): ByteArray {
        val variationType = VARIATION_TYPES.getValue(flag["variationType"].asString)
        val variations = flag["variations"].asJsonObject.entrySet().sortedBy { it.key }
        val variationIndexes = variations.mapIndexed { index, entry -> entry.key to index }.toMap()
        val encodedVariations = variations.map { (_, variation) ->
            encodeVariation(variationType, variation.asJsonObject)
        }
        val allocationObjects = flag["allocations"].asJsonArray.map { it.asJsonObject }
        val allocations = allocationObjects.mapIndexed { index, allocation ->
            encodeAllocation(allocation, variationIndexes, derivedReason(index, allocationObjects))
        }
        return message { output ->
            output.writeEnum(2, variationType)
            encodedVariations.forEach { output.writeByteArray(3, it) }
            allocations.forEach { output.writeByteArray(4, it) }
        }
    }

    private fun encodeVariation(variationType: Int, variation: JsonObject): ByteArray = message { output ->
        output.writeUInt32(1, strings.intern(variation["key"].asString))
        val value = variation["value"]
        when (variationType) {
            STRING -> output.writeUInt32(2, strings.intern(value.asJsonPrimitive.also { check(it.isString) }.asString))
            INTEGER -> output.writeInt64(3, value.asJsonPrimitive.asBigDecimal.longValueExact())
            NUMERIC -> output.writeDouble(4, value.asJsonPrimitive.also { check(it.isNumber) }.asDouble)
            BOOLEAN -> output.writeBool(5, value.asJsonPrimitive.also { check(it.isBoolean) }.asBoolean)
            else -> output.writeUInt32(6, jsonStrings.intern(value.toString()))
        }
    }

    /**
     * The reason of a split that has no JSON `reason`, as the backend's compiler derives it from the allocation list
     * (the iOS SDK's test converter does the same): `SPLIT` for several splits or any shard, `TARGETING_MATCH` for an
     * allocation with rules, `STATIC` for a first allocation without time window that no later allocation follows in
     * reach, and `DEFAULT` otherwise.
     */
    private fun derivedReason(index: Int, allocations: List<JsonObject>): String {
        val allocation = allocations[index]
        val splits = allocation["splits"].asJsonArray.map { it.asJsonObject }
        val hasShards = splits.any { it["shards"].asJsonArray.size() > 0 }
        val hasRules = allocation["rules"]?.takeUnless { it.isJsonNull }?.asJsonArray?.isEmpty == false
        // The allocations after the first one that serves every subject are unreachable.
        val reachableCount = allocations.indexOfFirst { servesEverySubject(it) }.let {
            if (it < 0) allocations.size else it + 1
        }
        return when {
            splits.size > 1 || hasShards -> "SPLIT"
            hasRules -> "TARGETING_MATCH"
            index == 0 && reachableCount == 1 && !hasTimeWindow(allocation) -> "STATIC"
            else -> "DEFAULT"
        }
    }

    private fun servesEverySubject(allocation: JsonObject): Boolean =
        allocation["rules"]?.takeUnless { it.isJsonNull }?.asJsonArray?.isEmpty != false &&
            !hasTimeWindow(allocation) &&
            allocation["splits"].asJsonArray.any { it.asJsonObject["shards"].asJsonArray.isEmpty }

    private fun hasTimeWindow(allocation: JsonObject): Boolean =
        allocation["startAt"]?.isJsonNull == false || allocation["endAt"]?.isJsonNull == false

    private fun encodeAllocation(
        allocation: JsonObject,
        variationIndexes: Map<String, Int>,
        derivedReason: String
    ): ByteArray {
        val rules = allocation["rules"]?.takeUnless { it.isJsonNull }?.asJsonArray.orEmpty()
        val targeting = when (rules.size) {
            0 -> null
            1 -> encodeRule(rules[0].asJsonObject)
            else -> composite(ANY, rules.map { encodeRule(it.asJsonObject) })
        }
        val startAt = allocation["startAt"]?.takeUnless { it.isJsonNull }?.let { epochMillis(it.asString) }
        val endAt = allocation["endAt"]?.takeUnless { it.isJsonNull }?.let { epochMillis(it.asString) }
        val hasTimeWindow = startAt != null || endAt != null
        val splits = allocation["splits"].asJsonArray.map { it.asJsonObject }
        val shardKeys = splits.flatMap { split ->
            split["shards"].asJsonArray.map { shardKey(it.asJsonObject) }
        }.distinct()
        return message { output ->
            output.writeString(1, allocation["key"].asString)
            targeting?.let { output.writeUInt32(2, it) }
            if (hasTimeWindow) output.writeByteArray(3, message { it.writeByteArray(1, ByteArray(0)) })
            for ((salt, totalShards) in shardKeys) {
                output.writeByteArray(
                    3,
                    message { key ->
                        key.writeByteArray(
                            2,
                            message {
                                it.writeString(1, "$salt-")
                                it.writeUInt32(2, attributes.intern(TARGETING_KEY))
                                it.writeUInt64(3, totalShards)
                            }
                        )
                    }
                )
            }
            for (split in splits) {
                for (ranges in splitRanges(split, shardKeys)) {
                    val allRanges = if (hasTimeWindow) listOf(startAt to endAt) + ranges else ranges
                    output.writeByteArray(4, encodeSplit(split, allRanges, variationIndexes, derivedReason))
                }
            }
            output.writeBool(5, allocation["doLog"]?.asBoolean ?: true)
            allocation["randomizationActivatedAt"]?.takeUnless { it.isJsonNull }?.let {
                output.writeByteArray(6, timestamp(it.asString))
            }
        }
    }

    private fun shardKey(shard: JsonObject): Pair<String, Long> = shard["salt"].asString to shard["totalShards"].asLong

    /** The Cartesian product of each shard key's ranges. A shard key that the split does not use is unbounded. */
    private fun splitRanges(split: JsonObject, shardKeys: List<Pair<String, Long>>): List<List<Pair<Long?, Long?>>> {
        val perKey = shardKeys.map { listOf<Pair<Long?, Long?>>(null to null) }.toMutableList()
        for (shard in split["shards"].asJsonArray.map { it.asJsonObject }) {
            val ranges = shard["ranges"].asJsonArray.map {
                val range = it.asJsonObject
                range["start"].asLong to range["end"].asLong
            }
            perKey[shardKeys.indexOf(shardKey(shard))] = ranges.ifEmpty { listOf(0L to 0L) }
        }
        return perKey.fold(listOf(emptyList())) { combinations, options ->
            combinations.flatMap { combination -> options.map { combination + it } }
        }
    }

    private fun encodeSplit(
        split: JsonObject,
        ranges: List<Pair<Long?, Long?>>,
        variationIndexes: Map<String, Int>,
        derivedReason: String
    ): ByteArray = message { output ->
        for ((from, to) in ranges) {
            output.writeByteArray(
                1,
                message { range ->
                    from?.let { range.writeUInt64(1, it) }
                    to?.let { range.writeUInt64(2, it) }
                }
            )
        }
        output.writeUInt32(2, variationIndexes.getValue(split["variationKey"].asString))
        split["serialId"]?.takeUnless { it.isJsonNull }?.let { output.writeInt32(3, it.asInt) }
        output.writeEnum(4, REASONS.getValue(split["reason"]?.asString ?: derivedReason))
        split["features"]?.takeIf { it.isJsonArray }?.asJsonArray?.forEach { feature ->
            output.writeByteArray(5, encodeFeature(feature.asJsonObject))
        }
    }

    private fun encodeFeature(feature: JsonObject): ByteArray = message { output ->
        output.writeString(1, feature["key"].asString)
        val value = feature["value"].asJsonPrimitive
        when {
            value.isString -> output.writeString(2, value.asString)
            value.isNumber -> output.writeDouble(3, value.asDouble)
            else -> output.writeBool(4, value.asBoolean)
        }
        feature["destinations"].asJsonArray.forEach { output.writeString(5, it.asString) }
    }

    private fun encodeRule(rule: JsonObject): Int =
        composite(ALL, rule["conditions"].asJsonArray.map { encodeCondition(it.asJsonObject) })

    private fun encodeCondition(condition: JsonObject): Int {
        val operator = condition["operator"].asString
        val flagEvaluation = condition["flagEvaluation"]?.asJsonObject
        val attribute = condition["attribute"]?.asString
        return when {
            flagEvaluation != null -> {
                check(operator == "ONE_OF" || operator == "NOT_ONE_OF")
                val variants = condition["value"].asJsonArray.map { strings.intern(it.asString) }
                leaf(
                    FLAG_EVALUATION,
                    message { output ->
                        output.writeUInt32(1, strings.intern(flagEvaluation["key"].asString))
                        writePacked(output, 2, variants)
                        output.writeBool(3, operator == "NOT_ONE_OF")
                    }
                )
            }
            attribute == "id" -> composite(
                ANY,
                listOf(
                    composite(
                        ALL,
                        listOf(
                            presence(attributes.intern(attribute), true),
                            leafFor(condition, attributes.intern(TARGETING_KEY))
                        )
                    ),
                    composite(
                        ALL,
                        listOf(
                            presence(attributes.intern(attribute), false),
                            leafFor(condition, attributes.intern(attribute))
                        )
                    )
                )
            )
            else -> leafFor(condition, attributes.intern(checkNotNull(attribute)))
        }
    }

    private fun leafFor(condition: JsonObject, attribute: Int): Int {
        val operator = condition["operator"].asString
        val value = condition["value"]
        return when (operator) {
            "LT", "LTE", "GT", "GTE" -> leaf(
                NUMERIC_CONDITION,
                message { output ->
                    output.writeUInt32(1, attribute)
                    output.writeEnum(2, NUMERIC_COMPARATORS.getValue(operator))
                    output.writeDouble(3, value.asJsonPrimitive.also { check(it.isNumber) }.asDouble)
                }
            )
            "MATCHES", "NOT_MATCHES" -> leaf(
                REGEX_CONDITION,
                message { output ->
                    output.writeUInt32(1, attribute)
                    output.writeUInt32(2, regexes.intern(value.asJsonPrimitive.also { check(it.isString) }.asString))
                    output.writeBool(3, operator == "NOT_MATCHES")
                }
            )
            "ONE_OF", "NOT_ONE_OF" -> leaf(
                MEMBERSHIP_CONDITION,
                message { output ->
                    output.writeUInt32(1, attribute)
                    writePacked(output, 2, value.asJsonArray.map { strings.intern(it.asString) })
                    output.writeBool(3, operator == "NOT_ONE_OF")
                }
            )
            "IS_NULL" -> presence(attribute, value.asJsonPrimitive.also { check(it.isBoolean) }.asBoolean)
            else -> leaf(
                VERSION_CONDITION,
                message { output ->
                    output.writeUInt32(1, attribute)
                    output.writeEnum(2, VERSION_COMPARATORS.getValue(operator))
                    output.writeUInt32(3, versions.intern(value.asJsonPrimitive.also { check(it.isString) }.asString))
                }
            )
        }
    }

    private fun presence(attribute: Int, expectNull: Boolean): Int = leaf(
        PRESENCE_CONDITION,
        message { output ->
            output.writeUInt32(1, attribute)
            output.writeBool(2, expectNull)
        }
    )

    private fun composite(field: Int, operands: List<Int>): Int = leaf(field, message { writePacked(it, 1, operands) })

    private fun leaf(field: Int, body: ByteArray): Int = conditions.intern(
        ByteString.copyFrom(
            message {
                it.writeByteArray(field, body)
            }
        )
    )

    private fun attributeReference(name: String): ByteArray = message { output ->
        if (name == TARGETING_KEY) {
            output.writeByteArray(1, ByteArray(0))
        } else {
            output.writeByteArray(
                2,
                message { path ->
                    path.writeByteArray(1, message { it.writeUInt32(1, strings.intern(name)) })
                }
            )
        }
    }

    private fun version(text: String): ByteArray {
        val match = checkNotNull(SEMVER.matchEntire(text)) { "Invalid version $text" }
        return message { output ->
            match.groupValues.subList(1, 4).forEach { output.writeString(1, it) }
            match.groupValues[4].takeIf { it.isNotEmpty() }?.split('.')?.forEach { output.writeString(2, it) }
        }
    }

    private fun writePacked(output: CodedOutputStream, field: Int, values: List<Int>) {
        if (values.isEmpty()) return
        output.writeByteArray(field, message { packed -> values.forEach { packed.writeUInt32NoTag(it) } })
    }

    private class Interner<T> {
        val values = mutableListOf<T>()
        private val indexes = mutableMapOf<T, Int>()
        fun intern(value: T): Int = indexes.getOrPut(value) {
            values.add(value)
            values.size - 1
        }
    }

    private companion object {
        // A sentinel name for the targeting-key attribute reference. No UFC attribute has this name.
        const val TARGETING_KEY = "\u0000targetingKey"

        const val STRING = 1
        const val INTEGER = 2
        const val NUMERIC = 3
        const val BOOLEAN = 4

        // Condition fields.
        const val ALL = 1
        const val ANY = 2
        const val NUMERIC_CONDITION = 3
        const val REGEX_CONDITION = 4
        const val MEMBERSHIP_CONDITION = 5
        const val PRESENCE_CONDITION = 7
        const val VERSION_CONDITION = 8
        const val FLAG_EVALUATION = 11

        val VARIATION_TYPES = mapOf("STRING" to 1, "INTEGER" to 2, "NUMERIC" to 3, "BOOLEAN" to 4, "JSON" to 5)
        val REASONS = mapOf("TARGETING_MATCH" to 1, "SPLIT" to 2, "STATIC" to 3, "DEFAULT" to 4)
        val NUMERIC_COMPARATORS = mapOf("LT" to 1, "LTE" to 2, "GT" to 3, "GTE" to 4)
        val VERSION_COMPARATORS = mapOf(
            "SEMVER_EQ" to 1,
            "SEMVER_NEQ" to 2,
            "SEMVER_LT" to 3,
            "SEMVER_LTE" to 4,
            "SEMVER_GT" to 5,
            "SEMVER_GTE" to 6
        )
        const val SEMVER_IDENTIFIER = "(?:0|[1-9][0-9]*|[0-9]*[a-zA-Z-][0-9a-zA-Z-]*)"
        val SEMVER = Regex(
            "(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)" +
                "(?:-($SEMVER_IDENTIFIER(?:\\.$SEMVER_IDENTIFIER)*))?" +
                "(?:\\+[0-9a-zA-Z-]+(?:\\.[0-9a-zA-Z-]+)*)?"
        )

        fun timestamp(text: String): ByteArray {
            val instant = Instant.parse(text)
            return message { output ->
                output.writeInt64(1, instant.epochSecond)
                output.writeInt32(2, instant.nano)
            }
        }

        /** Unix milliseconds, rounded down like the backend converter. */
        fun epochMillis(text: String): Long = Instant.parse(text).toEpochMilli()

        fun message(write: (CodedOutputStream) -> Unit): ByteArray {
            val bytes = ByteArrayOutputStream()
            val output = CodedOutputStream.newInstance(bytes)
            write(output)
            output.flush()
            return bytes.toByteArray()
        }

        private fun JsonArray?.orEmpty(): List<JsonElement> = this?.toList() ?: emptyList()
    }
}
