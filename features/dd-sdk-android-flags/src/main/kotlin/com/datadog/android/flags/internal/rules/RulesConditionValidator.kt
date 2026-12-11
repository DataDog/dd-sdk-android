/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

import com.datadog.android.flags.internal.rules.UfcCondition.Kind
import java.util.regex.Pattern

/**
 * Checks every attribute reference and condition of a configuration once, and compiles its regular expressions.
 *
 * The server's evaluator rejects a flag with an invalid condition when it decodes the configuration, even when an
 * earlier allocation would match first. So a flag that reaches an invalid condition fails as a whole, with
 * [RulesErrorCode.PARSE_ERROR]: [RulesPreparedConfiguration] checks the conditions of every allocation before it
 * evaluates any.
 *
 * Conditions refer to each other by index. A condition may only refer to conditions before it, as the browser SDK
 * requires, so the conditions form no cycle and one pass in index order checks them all.
 */
internal class RulesConditionValidator(private val configuration: RulesConfiguration) {

    private val attributeErrors: Array<String?> = Array(configuration.attributes.size) {
        attributeError(configuration.attributes[it])
    }
    private val versions: Array<RulesVersion?> = Array(configuration.versions.size) {
        RulesVersion.fromConfiguration(configuration.versions[it])
    }
    private val patterns = Array<Pattern?>(configuration.regexes.size) { null }

    // A null pattern can also be an invalid regex, so this says which regexes were compiled already: like the browser
    // SDK, each one compiles once, valid or not.
    private val isCompiled = BooleanArray(configuration.regexes.size)

    // The nesting depth of each condition: 1 for a leaf.
    private val depths = IntArray(configuration.conditions.size) { 1 }
    private val conditionErrors = Array<String?>(configuration.conditions.size) { null }

    init {
        for (index in configuration.conditions.indices) {
            conditionErrors[index] = conditionError(index, configuration.conditions[index].kind)
        }
    }

    /** Returns why the condition at [index] is invalid, or null when it is valid, its operands included. */
    fun error(index: Int): String? = when (index) {
        in configuration.conditions.indices -> conditionErrors[index]
        else -> INVALID_CONDITION_INDEX
    }

    /** Returns why the attribute reference at [index] is invalid, or null when it is valid. */
    fun attributeError(index: Int): String? = when (index) {
        in configuration.attributes.indices -> attributeErrors[index]
        else -> INVALID_ATTRIBUTE_INDEX
    }

    /** Returns the compiled pattern of a valid regex condition. */
    fun pattern(index: Int): Pattern? = patterns.getOrNull(index)

    /** Returns the version of a valid version condition. */
    fun version(index: Int): RulesVersion? = versions.getOrNull(index)

    private fun attributeError(reference: UfcAttributeReference): String? {
        val kind = reference.kind
        val segments = (kind as? UfcAttributeReference.Kind.AttributePath)?.path?.segments
        val first = segments?.firstOrNull()?.kind
        return when {
            kind == null -> "Unsupported attribute reference"
            kind is UfcAttributeReference.Kind.TargetingKey -> null
            first !is UfcAttributePathSegment.Kind.ObjectKeyStringIndex -> INVALID_ATTRIBUTE_PATH
            segments.any { segment -> !segment.kind.isValidIn(configuration.strings) } -> INVALID_ATTRIBUTE_PATH
            else -> null
        }
    }

    private fun conditionError(index: Int, kind: Kind?): String? = when (kind) {
        null -> "Unsupported condition"
        is Kind.AllOf -> operandsError(index, kind.operands.conditionIndexes)
        is Kind.AnyOf -> operandsError(index, kind.operands.conditionIndexes)
        is Kind.FlagEvaluationStringMembership -> flagEvaluationError(kind.condition)
        is Kind.Numeric, is Kind.Regex, is Kind.StringMembership, is Kind.Sha256Membership,
        is Kind.AttributePresence, is Kind.Version, is Kind.StringComparison, is Kind.Sha256StringComparison ->
            attributeError(kind.leafAttributeIndex()) ?: leafError(kind)
    }

    private fun operandsError(index: Int, operands: List<Int>): String? {
        var error: String? = null
        var depth = 1
        for (operand in operands) {
            error = when {
                error != null -> error
                operand < 0 || operand >= index -> "Condition must only reference preceding conditions"
                else -> conditionErrors[operand]
            }
            if (error == null && depths[operand] >= depth) depth = depths[operand] + 1
        }
        depths[index] = depth
        return error ?: if (depth > MAX_CONDITION_DEPTH) "Condition nesting is too deep" else null
    }

    private fun flagEvaluationError(condition: UfcFlagEvaluationStringMembershipCondition): String? = when {
        configuration.strings.getOrNull(condition.flagKeyStringIndex).isNullOrEmpty() ->
            "Flag evaluation key must not be empty"
        condition.variantKeyStringIndexes.isEmpty() -> "Flag evaluation condition must list variant keys"
        else -> stringIndexesError(condition.variantKeyStringIndexes)
    }

    private fun leafError(kind: Kind): String? = when (kind) {
        is Kind.Numeric -> when {
            kind.condition.comparator.value !in NUMERIC_COMPARATORS -> "Unsupported numeric comparator"
            kind.condition.comparand.isNaN() -> "Invalid numeric comparand"
            else -> null
        }
        is Kind.Regex -> regexError(kind.condition.regexIndex)
        is Kind.StringMembership -> stringIndexesError(kind.condition.stringIndexes)
        is Kind.Version -> when {
            kind.condition.comparator.value !in VERSION_COMPARATORS -> "Unsupported version comparator"
            versions.getOrNull(kind.condition.versionIndex) == null -> "Invalid version comparand"
            else -> null
        }
        is Kind.StringComparison -> when {
            kind.condition.comparator.value !in STRING_COMPARATORS -> "Unsupported string comparator"
            kind.condition.stringIndex !in configuration.strings.indices -> INVALID_STRING_INDEX
            else -> null
        }
        is Kind.Sha256StringComparison -> when (kind.condition.comparator.value) {
            in SHA256_STRING_COMPARATORS -> null
            else -> "Unsupported SHA-256 string comparator"
        }
        // These leaves have nothing to check beyond their attribute. The other kinds are not leaves.
        is Kind.Sha256Membership, is Kind.AttributePresence -> null
        is Kind.AllOf, is Kind.AnyOf, is Kind.FlagEvaluationStringMembership -> null
    }

    private fun regexError(regexIndex: Int): String? {
        val source = configuration.regexes.getOrNull(regexIndex)
        if (source != null && !isCompiled[regexIndex]) {
            patterns[regexIndex] = RulesRegex.compile(source)
            isCompiled[regexIndex] = true
        }
        return if (patterns.getOrNull(regexIndex) == null) "Invalid regular expression" else null
    }

    private fun stringIndexesError(indexes: List<Int>): String? =
        if (indexes.all { it in configuration.strings.indices }) null else INVALID_STRING_INDEX

    private companion object {
        const val INVALID_CONDITION_INDEX = "Invalid condition index"
        const val INVALID_ATTRIBUTE_INDEX = "Invalid condition attribute index"
        const val INVALID_ATTRIBUTE_PATH = "Invalid attribute path"
        const val INVALID_STRING_INDEX = "Invalid condition string index"

        // The producer nests conditions a few levels deep. The limit keeps validation and evaluation off a deep stack.
        const val MAX_CONDITION_DEPTH = 64

        val NUMERIC_COMPARATORS = 1..4
        val STRING_COMPARATORS = 1..3
        val SHA256_STRING_COMPARATORS = 1..2
        val VERSION_COMPARATORS = 1..6
    }
}

private fun UfcAttributePathSegment.Kind?.isValidIn(strings: List<String>): Boolean = when (this) {
    is UfcAttributePathSegment.Kind.ObjectKeyStringIndex -> index in strings.indices
    is UfcAttributePathSegment.Kind.ArrayIndex -> true
    null -> false
}
