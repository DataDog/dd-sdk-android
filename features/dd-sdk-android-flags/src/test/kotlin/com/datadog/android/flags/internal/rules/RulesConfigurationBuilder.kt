/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

import com.datadog.android.flags.internal.rules.UfcCondition.Kind

/**
 * Builds decoded rules-based configurations for evaluator tests, with the interned tables of `ufc.proto`.
 *
 * [gate] builds the common shape: a boolean flag `gate` whose first allocation returns `true` when one condition
 * matches, and whose fallback allocation returns `false`.
 */
internal class RulesConfigurationBuilder {

    private val strings = mutableListOf<String>()
    private val attributes = mutableListOf<UfcAttributeReference>()
    private val conditions = mutableListOf<UfcCondition>()
    private val regexes = mutableListOf<String>()
    private val versions = mutableListOf<UfcVersion>()
    private val jsonStrings = mutableListOf<String>()
    private val flags = LinkedHashMap<String, UfcFlag>()

    var observeFullEvaluationData: Boolean = false
    var evaluatorParams: UfcEvaluatorParams? = null

    fun string(value: String): Int = strings.indexOf(value).takeIf { it >= 0 } ?: strings.add(value).let {
        strings.size - 1
    }

    fun attribute(name: String): Int = path(name)

    /** An attribute path: a [String] segment is an object key, an [Int] segment an array index. */
    fun path(vararg segments: Any): Int = reference(
        UfcAttributeReference.Kind.AttributePath(
            UfcAttributePath(
                segments.map {
                    UfcAttributePathSegment(
                        if (it is Int) {
                            UfcAttributePathSegment.Kind.ArrayIndex(it)
                        } else {
                            UfcAttributePathSegment.Kind.ObjectKeyStringIndex(string(it as String))
                        }
                    )
                }
            )
        )
    )

    fun targetingKey(): Int = reference(UfcAttributeReference.Kind.TargetingKey)

    fun reference(kind: UfcAttributeReference.Kind?): Int {
        attributes.add(UfcAttributeReference(kind))
        return attributes.size - 1
    }

    fun condition(kind: Kind?): Int {
        conditions.add(UfcCondition(kind))
        return conditions.size - 1
    }

    fun regex(pattern: String): Int {
        regexes.add(pattern)
        return regexes.size - 1
    }

    fun version(components: List<String>, prerelease: List<String> = emptyList()): Int {
        versions.add(UfcVersion(components, prerelease))
        return versions.size - 1
    }

    fun json(document: String): Int {
        jsonStrings.add(document)
        return jsonStrings.size - 1
    }

    fun oneOf(attribute: Int, vararg values: String, negate: Boolean = false): Int = condition(
        Kind.StringMembership(UfcStringMembershipCondition(attribute, values.map { string(it) }, negate))
    )

    fun all(vararg operands: Int): Int = condition(Kind.AllOf(UfcConditionOperands(operands.toList())))

    fun any(vararg operands: Int): Int = condition(Kind.AnyOf(UfcConditionOperands(operands.toList())))

    fun dependsOn(flagKey: String, vararg variantKeys: String, negate: Boolean = false): Int = condition(
        Kind.FlagEvaluationStringMembership(
            UfcFlagEvaluationStringMembershipCondition(string(flagKey), variantKeys.map { string(it) }, negate)
        )
    )

    fun variation(key: String, value: UfcVariation.Value?): UfcVariation = UfcVariation(string(key), value)

    fun stringValue(value: String): UfcVariation.Value = UfcVariation.Value.StringValueIndex(string(value))

    fun flag(
        key: String,
        variationType: UfcVariationType,
        variations: List<UfcVariation>,
        allocations: List<UfcAllocation>,
        minimumFeatureLevel: Int = 0
    ) {
        flags[key] = UfcFlag(minimumFeatureLevel, variationType, variations, allocations)
    }

    /** A boolean flag [key]: `true` (variant `on`) when [condition] matches, else `false` (variant `off`). */
    fun gate(key: String = GATE, condition: Int?) {
        flag(
            key,
            UfcVariationType.BOOLEAN,
            listOf(
                variation(ON, UfcVariation.Value.BooleanValue(true)),
                variation(OFF, UfcVariation.Value.BooleanValue(false))
            ),
            listOf(
                allocation("targeted", condition, splits = listOf(split(0, reason = UfcReason.TARGETING_MATCH))),
                allocation("fallback", null, splits = listOf(split(1)), doLog = false)
            )
        )
    }

    fun build(): RulesConfiguration = UfcFlagsConfiguration(
        createdAt = null,
        environmentName = "test",
        flags = flags,
        attributes = attributes,
        strings = strings,
        regexes = regexes,
        versions = versions,
        jsonStrings = jsonStrings,
        conditions = conditions,
        observeFullEvaluationData = observeFullEvaluationData,
        evaluatorParams = evaluatorParams,
        environmentId = ""
    )

    fun evaluator(): RulesEvaluator = RulesEvaluator(build())

    internal companion object {
        const val GATE = "gate"
        const val ON = "on"
        const val OFF = "off"
        const val NOW_MS = 1_796_083_200_000L

        fun allocation(
            key: String,
            targetingConditionIndex: Int?,
            partitionKey: List<UfcPartitionKey> = emptyList(),
            splits: List<UfcSplit> = listOf(split(0)),
            doLog: Boolean = true,
            activation: UfcTimestamp? = null
        ): UfcAllocation = UfcAllocation(
            key = key,
            targetingConditionIndex = targetingConditionIndex,
            partitionKey = partitionKey,
            splits = splits,
            logExposureEvent = doLog,
            randomizationActivatedAt = activation
        )

        fun split(
            variationIndex: Int,
            ranges: List<UfcPartitionRange> = emptyList(),
            serialId: Int? = null,
            reason: UfcReason = UfcReason.STATIC,
            features: List<UfcFeature> = emptyList()
        ): UfcSplit = UfcSplit(ranges, variationIndex, serialId, reason, features)

        fun timeKey(): UfcPartitionKey = UfcPartitionKey(UfcPartitionKey.Kind.Time)

        fun shardKey(salt: String, attributeIndex: Int, totalShards: Long): UfcPartitionKey =
            UfcPartitionKey(UfcPartitionKey.Kind.ShardMd5(UfcMd5ShardPartitionKey(salt, attributeIndex, totalShards)))

        fun range(from: Long?, to: Long?): UfcPartitionRange = UfcPartitionRange(from, to)

        fun context(targetingKey: String? = "user", vararg attributes: Pair<String, Any?>): RulesEvaluationContext =
            RulesEvaluationContext.create(targetingKey, mapOf(*attributes))

        /** Whether the `gate` flag of [this] evaluator returns `true` for [context]. */
        fun RulesEvaluator.matches(context: RulesEvaluationContext): Boolean {
            val evaluation = evaluate(GATE, false, context, NOW_MS)
            check(evaluation.errorCode == null) { "Unexpected error: $evaluation" }
            return evaluation.value
        }
    }
}
