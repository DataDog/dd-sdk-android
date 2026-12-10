/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

import com.datadog.android.flags.internal.isWellFormedUnicode
import com.datadog.android.flags.internal.rules.UfcCondition.Kind

/**
 * Resolves one flag: the first allocation whose time range, targeting condition and split all match the context.
 *
 * With an experimentation opt-out ([RulesEvaluationSession.optOut]), an allocation that it excludes is skipped first,
 * as in the browser SDK, so it evaluates no condition and no prerequisite. In future-experiments-only mode, a flag
 * with an invalid randomization activation fails with [RulesErrorCode.PARSE_ERROR].
 *
 * For each allocation, in order:
 * 1. When the allocation has time partition keys, at least one split must contain the clock reading on them.
 *    Like the server's evaluator, this check runs before targeting, so an allocation outside its time window
 *    evaluates no condition and no prerequisite. Also like the server's evaluator, a time range includes its end
 *    instant (see [containsCoordinate]).
 * 2. The targeting condition must match. An allocation without one matches every context.
 * 3. The first split whose ranges contain the partition coordinates is selected. A coordinate is computed only for
 *    a range that bounds it: the clock reading for a time partition key, the shard of the attribute for an MD5
 *    partition key. A missing targeting key fails with [RulesErrorCode.TARGETING_KEY_MISSING], and another missing
 *    or unusable attribute with [RulesErrorCode.INVALID_CONTEXT].
 */
internal class RulesFlagResolver(
    private val session: RulesEvaluationSession,
    private val flag: PreparedFlag.Valid,
    private val frame: RulesFlagFrame
) {

    private val configuration = session.prepared.configuration

    // The outcome of each condition evaluated for this flag, in all its allocations, as in the browser SDK. A condition
    // that other conditions share is evaluated once, so a shared condition graph costs one read per condition.
    private val outcomes = HashMap<Int, ConditionOutcome>()

    /** Returns the assignment of the first matching allocation, [RulesResolution.Unassigned], or a failure. */
    fun resolve(): RulesResolution = when {
        // Like the browser SDK: an invalid activation must not read as a missing one, which this mode excludes.
        flag.hasInvalidActivation && session.optOut is RulesExperimentationOptOut.FutureExperimentsOnly ->
            RulesResolution.Failed(RulesErrorCode.PARSE_ERROR, INVALID_ACTIVATION)
        else -> flag.allocations.firstNotNullOfOrNull { resolveAllocation(it) } ?: RulesResolution.Unassigned
    }

    private fun resolveAllocation(prepared: PreparedAllocation): RulesResolution? {
        val checkpoint = frame.checkpoint()
        val isTargeted = !isExcluded(prepared) && isInTimeRange(prepared) &&
            (prepared.allocation.targetingConditionIndex?.let { conditionOutcome(it).matches } ?: true)
        val dependencyFailure = session.failure
        return when {
            dependencyFailure != null -> RulesResolution.Failed(RulesErrorCode.GENERAL, dependencyFailure.rootMessage)
            !isTargeted -> null
            else -> selectSplit(prepared.allocation).also { if (it == null) frame.rollback(checkpoint) }
        }
    }

    /** Whether the experimentation opt-out skips the allocation: it logs exposures, so it runs an experiment. */
    private fun isExcluded(prepared: PreparedAllocation): Boolean = prepared.allocation.logExposureEvent &&
        when (val optOut = session.optOut) {
            RulesExperimentationOptOut.None -> false
            RulesExperimentationOptOut.Immediate -> true
            // A missing activation counts as after every opt-out, as in the browser SDK.
            is RulesExperimentationOptOut.FutureExperimentsOnly ->
                prepared.activation?.let { it >= optOut.cutoff } ?: true
        }

    private fun isInTimeRange(prepared: PreparedAllocation): Boolean = prepared.timeDimensions.isEmpty() ||
        prepared.allocation.splits.any { split ->
            prepared.timeDimensions.all {
                split.ranges[it].containsCoordinate(session.evaluationTimeMs, isTimeRange = true)
            }
        }

    /**
     * Evaluates the condition at [index], or returns its outcome from an earlier evaluation for this flag. A condition
     * that does not match removes the prerequisites that it selected. Like the browser SDK, an earlier matching outcome
     * selects its prerequisites again: a condition that did not match since then may have removed them. The validator
     * limited the nesting depth of each flag, and the session limits the conditions in progress across the
     * prerequisites. The caller reads [RulesEvaluationSession.failure] after it.
     */
    private fun conditionOutcome(index: Int): ConditionOutcome {
        val cached = outcomes[index]
        return when {
            cached != null -> {
                cached.traces.forEach { frame.select(it) }
                cached
            }
            // Too many conditions in progress across the prerequisites: the session holds the failure.
            !session.enterCondition(frame) -> ConditionOutcome.NO_MATCH
            else -> {
                // Evaluated here, not in another function, so that each nesting level takes one frame less.
                val checkpoint = frame.checkpoint()
                val outcome = when (val kind = configuration.conditions[index].kind) {
                    is Kind.AllOf -> allOf(kind.operands.conditionIndexes)
                    is Kind.AnyOf -> anyOf(kind.operands.conditionIndexes)
                    is Kind.FlagEvaluationStringMembership -> flagEvaluation(kind.condition)
                    null -> ConditionOutcome.NO_MATCH
                    is Kind.Numeric, is Kind.Regex, is Kind.StringMembership, is Kind.Sha256Membership,
                    is Kind.AttributePresence, is Kind.Version, is Kind.StringComparison,
                    is Kind.Sha256StringComparison -> ConditionOutcome.of(session.matcher.matches(kind))
                }
                if (!outcome.matches) frame.rollback(checkpoint)
                // A failure ends the evaluation of the flag, so its outcome is never read again.
                if (session.failure == null) outcomes[index] = outcome
                session.exitCondition()
                outcome
            }
        }
    }

    /**
     * Matches when every operand matches, with the prerequisites that they all selected. Each trace is kept once:
     * operands that share a condition would otherwise repeat its traces, and double them at each level of the graph.
     */
    private fun allOf(indexes: List<Int>): ConditionOutcome {
        val traces = linkedSetOf<List<String>>()
        val matches = indexes.all { child ->
            val outcome = if (session.failure == null) conditionOutcome(child) else ConditionOutcome.NO_MATCH
            traces.addAll(outcome.traces)
            outcome.matches && session.failure == null
        }
        return when {
            !matches -> ConditionOutcome.NO_MATCH
            traces.isEmpty() -> ConditionOutcome.MATCH
            else -> ConditionOutcome(matches = true, traces = traces.toList())
        }
    }

    /** Matches when an operand matches, with the prerequisites that the first matching one selected. */
    private fun anyOf(indexes: List<Int>): ConditionOutcome = indexes.firstNotNullOfOrNull { child ->
        val outcome = if (session.failure == null) conditionOutcome(child) else ConditionOutcome.NO_MATCH
        outcome.takeIf { it.matches && session.failure == null }
    } ?: ConditionOutcome.NO_MATCH

    /**
     * Evaluates the prerequisite flag and tests its variant key. A matching condition selects the prerequisite and
     * the prerequisites that selected its assignment. A prerequisite without a variant key matches no condition, a
     * negated one included: the session then holds the failure, which fails the evaluation.
     */
    private fun flagEvaluation(condition: UfcFlagEvaluationStringMembershipCondition): ConditionOutcome {
        val flagKey = configuration.strings[condition.flagKeyStringIndex]
        val dependency = session.resolveDependency(flagKey, frame.depth + 1, frame) ?: return ConditionOutcome.NO_MATCH
        val variantKey = dependency.assignment.variationKey
        val isMember = condition.variantKeyStringIndexes.any { configuration.strings[it] == variantKey }
        val matches = isMember != condition.negate
        if (matches) frame.select(dependency.trace)
        return if (matches) {
            ConditionOutcome(matches = true, traces = listOf(dependency.trace))
        } else {
            ConditionOutcome.NO_MATCH
        }
    }

    private fun selectSplit(allocation: UfcAllocation): RulesResolution? {
        val coordinates = RulesPartitionCoordinates(session, allocation)
        val split = allocation.splits.firstOrNull { coordinates.failure == null && coordinates.contains(it) }
        return coordinates.failure ?: split?.let { assign(allocation, it) }
    }

    private fun assign(allocation: UfcAllocation, split: UfcSplit): RulesResolution {
        val variation = flag.flag.variations.getOrNull(split.variationIndex)
        val variationKey = variation?.let { configuration.strings.getOrNull(it.keyStringIndex) }
        val variationValue = variation?.let { session.prepared.variationText(flag.flag.variationType, it.value) }
        return when {
            variation == null -> RulesResolution.Failed(RulesErrorCode.PARSE_ERROR, "Invalid split variation index")
            variationKey == null -> RulesResolution.Failed(RulesErrorCode.PARSE_ERROR, "Invalid variation key index")
            variationValue == null -> RulesResolution.Failed(
                RulesErrorCode.PARSE_ERROR,
                "Variation value does not match the flag variation type"
            )
            else -> RulesResolution.Assigned(
                RulesAssignment(
                    variationKey = variationKey,
                    variationType = flag.flag.variationType,
                    variationValue = variationValue,
                    reason = reasonOf(split.reason),
                    allocationKey = allocation.key,
                    doLog = allocation.logExposureEvent,
                    serialId = split.serialId,
                    features = RulesSplitFeatures.features(split.features),
                    dependencyKeys = frame.selected.toList()
                )
            )
        }
    }

    private fun reasonOf(reason: UfcReason): RulesReason = when (reason) {
        UfcReason.TARGETING_MATCH -> RulesReason.TARGETING_MATCH
        UfcReason.SPLIT -> RulesReason.SPLIT
        UfcReason.STATIC -> RulesReason.STATIC
        UfcReason.DEFAULT -> RulesReason.DEFAULT
        else -> RulesReason.UNKNOWN
    }

    private companion object {
        // The browser SDK's message.
        const val INVALID_ACTIVATION = "Invalid randomization activation timestamp"
    }
}

/**
 * The coordinates of one allocation's partition keys, computed when a split first needs them. Shard coordinates
 * are in `[0, totalShards)`, and a time coordinate is the clock reading in Unix milliseconds.
 */
internal class RulesPartitionCoordinates(
    private val session: RulesEvaluationSession,
    private val allocation: UfcAllocation
) {

    private val values = Array<Long?>(allocation.partitionKey.size) { null }

    /** Why a coordinate could not be computed, or null. */
    var failure: RulesResolution.Failed? = null
        private set

    /** Whether every range of [split] contains its coordinate. An unbounded range needs no coordinate. */
    fun contains(split: UfcSplit): Boolean = split.ranges.indices.all { dimension ->
        val range = split.ranges[dimension]
        val isTimeRange = allocation.partitionKey[dimension].kind is UfcPartitionKey.Kind.Time
        (range.from == null && range.to == null) ||
            coordinate(dimension)?.let { range.containsCoordinate(it, isTimeRange) } == true
    }

    private fun coordinate(dimension: Int): Long? = values[dimension] ?: compute(dimension)?.also {
        values[dimension] = it
    }

    private fun compute(dimension: Int): Long? = when (val kind = allocation.partitionKey[dimension].kind) {
        is UfcPartitionKey.Kind.ShardMd5 -> shard(kind.key)
        // Preparation rejects a partition key without a kind.
        is UfcPartitionKey.Kind.Time, null -> session.evaluationTimeMs
    }

    private fun shard(key: UfcMd5ShardPartitionKey): Long? {
        val value = session.matcher.attributeValue(key.attributeIndex)
        val text = RulesValues.toConditionString(value)
        val isTargetingKey = session.prepared.configuration.attributes[key.attributeIndex].kind is
            UfcAttributeReference.Kind.TargetingKey
        val shard = text?.takeIf { it.isWellFormedUnicode() }?.let {
            RulesHashes.md5Shard(key.salt, it, key.totalShards)
        }
        failure = when {
            value == null && isTargetingKey -> RulesResolution.Failed(
                RulesErrorCode.TARGETING_KEY_MISSING,
                "Targeting key is required for split evaluation"
            )
            text == null || !text.isWellFormedUnicode() -> RulesResolution.Failed(
                RulesErrorCode.INVALID_CONTEXT,
                "Evaluation context is missing a required partition attribute"
            )
            shard == null -> RulesResolution.Failed(RulesErrorCode.GENERAL, "MD5 is not available")
            else -> null
        }
        return shard
    }
}

/**
 * Whether the range contains [coordinate], with the bounds read as unsigned 64-bit integers. The lower bound is
 * included. `ufc.proto` says that every range excludes its upper bound, and a shard range does. A time range includes
 * it, like the server's evaluator: the converter writes the end instant of an allocation as this bound, and the
 * server keeps the allocation active until the clock is after its end instant. The browser SDK excludes it.
 *
 * A clock reading before 1970 is negative. Like on iOS and in the browser SDK, it is before every bound, so only a
 * range without a lower bound contains it. Read as unsigned, it would be after every bound.
 */
internal fun UfcPartitionRange.containsCoordinate(coordinate: Long, isTimeRange: Boolean): Boolean {
    if (coordinate < 0) return from == null
    val value = coordinate.toULong()
    val lower = from
    val upper = to
    val isAboveLower = lower == null || value >= lower.toULong()
    val isBelowUpper = when {
        upper == null -> true
        isTimeRange -> value <= upper.toULong()
        else -> value < upper.toULong()
    }
    return isAboveLower && isBelowUpper
}

/**
 * Whether a condition matches, and the prerequisite traces that it selected when it does: one trace for each
 * prerequisite condition that matched, as [CompletedDependency.trace] holds it.
 */
private class ConditionOutcome(val matches: Boolean, val traces: List<List<String>>) {
    companion object {
        val MATCH = ConditionOutcome(matches = true, traces = emptyList())
        val NO_MATCH = ConditionOutcome(matches = false, traces = emptyList())

        fun of(matches: Boolean): ConditionOutcome = if (matches) MATCH else NO_MATCH
    }
}
