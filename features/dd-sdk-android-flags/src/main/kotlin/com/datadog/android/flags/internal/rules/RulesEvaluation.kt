/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

import com.datadog.android.flags.internal.model.SplitFeature

/** Why [RulesEvaluator] returned its value. The names are the OpenFeature reasons. */
internal enum class RulesReason {
    TARGETING_MATCH,
    SPLIT,
    STATIC,
    DEFAULT,

    /** The selected split has a reason that this SDK version does not know. */
    UNKNOWN,
    ERROR
}

/** Why an evaluation failed. The names are the OpenFeature error codes. */
internal enum class RulesErrorCode {
    FLAG_NOT_FOUND,
    PARSE_ERROR,
    TYPE_MISMATCH,
    TARGETING_KEY_MISSING,
    INVALID_CONTEXT,
    GENERAL
}

/**
 * The allocation, split and variation that [RulesEvaluator] selected for a flag.
 *
 * @property variationKey the key of the selected variation.
 * @property variationType the variation type of the flag.
 * @property variationValue the variation value as text: `true` or `false`, the string, the decimal integer, the
 * shortest decimal that reads back as the same Double, or the JSON document.
 * @property reason the reason of the selected split.
 * @property allocationKey the key of the selected allocation.
 * @property doLog whether the selected allocation logs exposures.
 * @property serialId the serial ID of the selected split, or null when it has none.
 * @property features the valid features of the selected split, in order, with every destination.
 * @property dependencyKeys the prerequisite flags whose exposures belong to this assignment: the prerequisites of
 * the conditions that selected it, then theirs, without duplicates.
 */
internal data class RulesAssignment(
    val variationKey: String,
    val variationType: UfcVariationType,
    val variationValue: String,
    val reason: RulesReason,
    val allocationKey: String,
    val doLog: Boolean,
    val serialId: Int?,
    val features: List<SplitFeature>,
    val dependencyKeys: List<String>
)

/**
 * A prerequisite flag that [RulesEvaluator] evaluated for a dependent-flag condition.
 *
 * @property flagKey the key of the prerequisite flag.
 * @property assignment the assignment of the prerequisite, or null when its evaluation failed.
 * @property errorCode why the evaluation of the prerequisite failed. A prerequisite that fails because another
 * prerequisite failed reports [RulesErrorCode.GENERAL].
 * @property errorMessage the error message, or null when the evaluation succeeded.
 */
internal data class RulesDependencyEvaluation(
    val flagKey: String,
    val assignment: RulesAssignment?,
    val errorCode: RulesErrorCode?,
    val errorMessage: String?
)

/**
 * The result of [RulesEvaluator.evaluate].
 *
 * @param T the type of the default value.
 * @property value the flag value, or the default value when the evaluation fails or no allocation matches.
 * @property variant the key of the selected variation, or null.
 * @property reason why the evaluator returned [value].
 * @property errorCode why the evaluation failed, or null.
 * @property errorMessage the error message, or null.
 * @property flagMetadata the flag metadata, with the keys of the browser SDK.
 * @property assignment the selected allocation and split, or null when no allocation matched or the evaluation
 * failed.
 * @property dependencies the prerequisite flags evaluated for dependent-flag conditions, in the order their
 * evaluation completed, each once.
 */
internal data class RulesEvaluation<T : Any>(
    val value: T,
    val variant: String?,
    val reason: RulesReason,
    val errorCode: RulesErrorCode?,
    val errorMessage: String?,
    val flagMetadata: Map<String, Any>,
    val assignment: RulesAssignment?,
    val dependencies: List<RulesDependencyEvaluation>
)

/** The outcome of resolving one flag, before the value is read as the requested type. */
internal sealed class RulesResolution {

    /** An allocation and split matched. */
    class Assigned(val assignment: RulesAssignment) : RulesResolution()

    /** No allocation matched: the caller gets its default value. */
    object Unassigned : RulesResolution()

    /** The evaluation failed. */
    class Failed(val errorCode: RulesErrorCode, val errorMessage: String) : RulesResolution()
}
