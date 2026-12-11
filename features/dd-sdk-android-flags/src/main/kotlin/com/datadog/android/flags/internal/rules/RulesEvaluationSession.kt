/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

/**
 * The state of one evaluation: one configuration, one context and one clock reading, shared by the requested flag
 * and its prerequisite flags.
 *
 * Prerequisites follow the server's evaluator and the browser SDK: each prerequisite is evaluated once and its
 * result reused; a cycle, a missing prerequisite, a prerequisite without assignment, a failed prerequisite or a
 * depth above [RulesPreparedConfiguration.maxDependencyDepth] fails the whole evaluation. The prerequisite where
 * the failure starts keeps its own error code; the flags that depend on it report [RulesErrorCode.GENERAL].
 *
 * The experimentation opt-out ([optOut]) also applies to the prerequisite flags, as in the browser SDK.
 *
 * The conditions in progress, across the requested flag and its prerequisites, are at most
 * [MAX_CONDITION_NESTING]. The validator limits the nesting of each flag and the dependency depth separately, so
 * their product could otherwise overflow the stack of the evaluating thread. Above the limit, the evaluation fails
 * with [RulesErrorCode.GENERAL]. The server's evaluator and the browser SDK have no such limit.
 *
 * Not thread-safe: one session serves one evaluation, on one thread.
 */
internal class RulesEvaluationSession(
    val prepared: RulesPreparedConfiguration,
    val context: RulesEvaluationContext,
    val evaluationTimeMs: Long,
    rootFlagKey: String,
    val optOut: RulesExperimentationOptOut = RulesExperimentationOptOut.None
) {

    /** Matches the leaf conditions against [context]. */
    val matcher: RulesConditionMatcher = RulesConditionMatcher(prepared.configuration, prepared.validator, context)

    /** The failure of a prerequisite, which fails the whole evaluation. Null while no prerequisite failed. */
    var failure: DependencyFailure? = null
        private set

    // The conditions in progress, across the requested flag and its prerequisites.
    private var conditionNesting = 0

    private val completed = HashMap<String, CompletedDependency>()
    private val active = HashSet<String>().apply { add(rootFlagKey) }
    private val evaluations = LinkedHashMap<String, RulesDependencyEvaluation>()

    /** The prerequisites evaluated so far, in the order their evaluation completed. */
    val dependencies: List<RulesDependencyEvaluation>
        get() = evaluations.values.toList()

    /**
     * Resolves the prerequisite [flagKey] at [depth] for a condition of the flag of [parent]. Returns the
     * prerequisite's assignment, or null when the evaluation failed: [failure] then says why.
     */
    fun resolveDependency(flagKey: String, depth: Int, parent: RulesFlagFrame): CompletedDependency? {
        val memoized = completed[flagKey]
        return when {
            failure != null -> null
            depth > prepared.maxDependencyDepth -> {
                if (memoized == null &&
                    flagKey !in active
                ) {
                    record(flagKey, null, RulesErrorCode.GENERAL, DEPTH_EXCEEDED)
                }
                fail(flagKey, RulesErrorCode.GENERAL, DEPTH_EXCEEDED)
            }
            flagKey in active -> fail(flagKey, RulesErrorCode.GENERAL, CYCLE)
            memoized != null -> if (depth + memoized.descendantDepth > prepared.maxDependencyDepth) {
                fail(flagKey, RulesErrorCode.GENERAL, DEPTH_EXCEEDED)
            } else {
                parent.reach(depth + memoized.descendantDepth)
                memoized
            }
            else -> evaluate(flagKey, depth, parent)
        }
    }

    /**
     * Starts a condition of the flag of [frame], and returns true. Returns false, and fails the evaluation, when
     * [MAX_CONDITION_NESTING] conditions are already in progress. Each true result needs a call to [exitCondition].
     */
    fun enterCondition(frame: RulesFlagFrame): Boolean {
        val canEnter = conditionNesting < MAX_CONDITION_NESTING
        if (canEnter) conditionNesting++ else fail(frame.flagKey, RulesErrorCode.GENERAL, NESTING_EXCEEDED)
        return canEnter
    }

    /** Ends a condition that [enterCondition] started. */
    fun exitCondition() {
        conditionNesting--
    }

    private fun evaluate(flagKey: String, depth: Int, parent: RulesFlagFrame): CompletedDependency? {
        val flag = prepared.flag(flagKey)
        val frame = RulesFlagFrame(flagKey, depth)
        active.add(flagKey)
        val resolution = when (flag) {
            null -> RulesResolution.Failed(RulesErrorCode.FLAG_NOT_FOUND, MISSING)
            is PreparedFlag.Invalid -> RulesResolution.Failed(RulesErrorCode.PARSE_ERROR, flag.message)
            is PreparedFlag.Valid -> RulesFlagResolver(this, flag, frame).resolve()
        }
        active.remove(flagKey)
        val nestedFailure = failure
        return when {
            nestedFailure != null -> {
                // Like the browser SDK, the prerequisite where the failure starts keeps its own message.
                val message = if (nestedFailure.flagKey == flagKey) nestedFailure.message else nestedFailure.rootMessage
                record(flagKey, null, RulesErrorCode.GENERAL, message)
                null
            }
            resolution is RulesResolution.Assigned -> {
                val dependency = CompletedDependency(
                    resolution.assignment,
                    trace = frame.selected + flagKey,
                    descendantDepth = frame.maxReachedDepth - depth
                )
                completed[flagKey] = dependency
                record(flagKey, resolution.assignment, null, null)
                parent.reach(frame.maxReachedDepth)
                dependency
            }
            resolution is RulesResolution.Failed -> {
                record(flagKey, null, resolution.errorCode, resolution.errorMessage)
                fail(flagKey, resolution.errorCode, resolution.errorMessage)
            }
            else -> {
                record(flagKey, null, RulesErrorCode.GENERAL, NO_VARIANT)
                fail(flagKey, RulesErrorCode.GENERAL, NO_VARIANT)
            }
        }
    }

    private fun record(
        flagKey: String,
        assignment: RulesAssignment?,
        errorCode: RulesErrorCode?,
        errorMessage: String?
    ) {
        if (flagKey !in evaluations) {
            evaluations[flagKey] = RulesDependencyEvaluation(flagKey, assignment, errorCode, errorMessage)
        }
    }

    private fun fail(flagKey: String, errorCode: RulesErrorCode, message: String): CompletedDependency? {
        if (failure == null) failure = DependencyFailure(flagKey, errorCode, message)
        return null
    }

    internal companion object {
        /** The most conditions in progress at once, across the requested flag and its prerequisites. */
        const val MAX_CONDITION_NESTING = 512

        private const val NESTING_EXCEEDED = "maximum condition nesting exceeded"
        private const val DEPTH_EXCEEDED = "maximum flag dependency depth exceeded"
        private const val CYCLE = "flag dependency cycle detected"
        private const val MISSING = "prerequisite flag is missing"
        private const val NO_VARIANT = "prerequisite flag evaluation returned no variant"
    }
}

/**
 * A prerequisite that resolved to an assignment.
 *
 * @property assignment the assignment of the prerequisite.
 * @property trace the prerequisites whose exposures a matching condition selects: those that selected this
 * assignment, then the prerequisite itself.
 * @property descendantDepth how many dependency levels the prerequisite's own evaluation reached below it.
 */
internal class CompletedDependency(
    val assignment: RulesAssignment,
    val trace: List<String>,
    val descendantDepth: Int
)

/**
 * The failure of the prerequisite [flagKey], where a failed evaluation started.
 *
 * @property flagKey the prerequisite whose evaluation failed first.
 * @property errorCode the error code of that prerequisite.
 * @property message why that prerequisite failed.
 */
internal class DependencyFailure(val flagKey: String, val errorCode: RulesErrorCode, val message: String) {

    /** The error message of the flags that depend on the failed prerequisite, the requested flag included. */
    val rootMessage: String
        get() = "prerequisite flag \"$flagKey\" failed: $message"
}

/**
 * The evaluation of the flag [flagKey] within a session: its dependency depth, and the prerequisites that its
 * matching conditions selected so far.
 *
 * A condition that does not match removes the prerequisites it added ([rollback]), so after an allocation matches,
 * [selected] holds the prerequisites of the conditions that selected it, in order, each once.
 */
internal class RulesFlagFrame(val flagKey: String, val depth: Int) {

    private val selectedKeys = HashSet<String>()

    /** The prerequisites that the matching conditions selected, in order. */
    val selected: MutableList<String> = mutableListOf()

    /** The deepest dependency level that this flag's evaluation reached. */
    var maxReachedDepth: Int = depth
        private set

    /** Returns a checkpoint for [rollback]. */
    fun checkpoint(): Int = selected.size

    /** Removes the prerequisites selected since [checkpoint]. */
    fun rollback(checkpoint: Int) {
        while (selected.size > checkpoint) {
            selectedKeys.remove(selected.removeAt(selected.size - 1))
        }
    }

    /** Adds [keys] to [selected], skipping the keys it already holds. */
    fun select(keys: List<String>) {
        for (key in keys) {
            if (selectedKeys.add(key)) selected.add(key)
        }
    }

    /** Records that this flag's evaluation reached [depth]. */
    fun reach(depth: Int) {
        if (depth > maxReachedDepth) maxReachedDepth = depth
    }
}
