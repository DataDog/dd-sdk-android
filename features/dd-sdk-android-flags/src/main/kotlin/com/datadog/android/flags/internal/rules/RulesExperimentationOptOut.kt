/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

import com.datadog.android.flags.ExperimentationOptOutMode
import com.datadog.android.flags.internal.evaluation.ExperimentationOptOut

/**
 * The experimentation opt-out policy of one evaluation, which the browser SDK's rules evaluator also takes as input.
 * An allocation that logs exposures runs an experiment. For an opted-out subject, [RulesEvaluator] checks such an
 * allocation first, before its time range, targeting and shards, also for prerequisite flags. A skipped allocation
 * leaves the subject with a later allocation or the default value, so the subject joins no experiment.
 */
internal sealed class RulesExperimentationOptOut {

    /** The subject is not opted out. */
    object None : RulesExperimentationOptOut()

    /** Every allocation that logs exposures is skipped. */
    object Immediate : RulesExperimentationOptOut()

    /**
     * An allocation that logs exposures is skipped when its randomization activation is missing, or at or after
     * [cutoff], the subject's opt-out instant. So the subject stays in the experiments that started before it opted
     * out. In this mode, a flag with an invalid activation, even on an allocation that cannot match, fails with
     * [RulesErrorCode.PARSE_ERROR]: an invalid activation must not read as a missing one.
     *
     * @property cutoff the subject's opt-out instant.
     */
    data class FutureExperimentsOnly(val cutoff: RulesInstant) : RulesExperimentationOptOut()

    internal companion object {

        /**
         * Returns the policy of [context] under [mode], with the rules of the client: [None] when the mode is
         * disabled or the context has no [ExperimentationOptOut.ATTRIBUTE], and null when that attribute is not a
         * valid timestamp, null included. The caller then fails the evaluation with [RulesErrorCode.INVALID_CONTEXT]
         * and [ExperimentationOptOut.INVALID_CONTEXT_MESSAGE], before it looks up the flag, as the browser SDK does.
         */
        fun of(mode: ExperimentationOptOutMode, context: RulesEvaluationContext): RulesExperimentationOptOut? {
            val attribute = ExperimentationOptOut.ATTRIBUTE
            if (mode == ExperimentationOptOutMode.DISABLED || !context.attributes.containsKey(attribute)) return None
            val cutoff = (context.attributes[attribute] as? String)?.let { RulesInstant.parse(it) }
            return when {
                cutoff == null -> null
                mode == ExperimentationOptOutMode.IMMEDIATE -> Immediate
                else -> FutureExperimentsOnly(cutoff)
            }
        }
    }
}
