/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

import com.datadog.android.flags.internal.isWellFormedUnicode
import com.datadog.android.flags.internal.rules.UfcCondition.Kind

/**
 * Matches the leaf conditions that read an attribute, for one evaluation context. A null or absent attribute only
 * matches an attribute-presence condition, so a negated condition does not match it either.
 *
 * The [validator] checked the conditions: indexes are in range and comparators are known.
 */
internal class RulesConditionMatcher(
    private val configuration: RulesConfiguration,
    private val validator: RulesConditionValidator,
    private val context: RulesEvaluationContext
) {

    /** Whether the leaf condition [kind] matches the context. */
    fun matches(kind: Kind): Boolean {
        val value = attributeValue(kind.leafAttributeIndex())
        return when {
            kind is Kind.AttributePresence -> (value == null) == kind.condition.expectNull
            value == null -> false
            else -> matchesValue(kind, value)
        }
    }

    /**
     * Returns the value of the attribute reference at [index]: the targeting key, or the value at the end of an
     * attribute path. Returns null when the value is null or absent.
     */
    fun attributeValue(index: Int): Any? = when (val kind = configuration.attributes[index].kind) {
        is UfcAttributeReference.Kind.TargetingKey -> context.targetingKey
        is UfcAttributeReference.Kind.AttributePath -> pathValue(kind.path)
        null -> null
    }

    private fun pathValue(path: UfcAttributePath): Any? {
        var value: Any? = context.attributes
        for (segment in path.segments) {
            value = when (val kind = segment.kind) {
                is UfcAttributePathSegment.Kind.ObjectKeyStringIndex ->
                    (value as? Map<*, *>)?.get(configuration.strings[kind.index])
                is UfcAttributePathSegment.Kind.ArrayIndex -> (value as? List<*>)?.getOrNull(kind.index)
                null -> null
            }
        }
        return value
    }

    private fun matchesValue(kind: Kind, value: Any): Boolean = when (kind) {
        is Kind.Numeric -> RulesValues.toConditionNumber(value)?.let { matchesNumber(kind.condition, it) } ?: false
        is Kind.Regex -> RulesValues.toConditionString(value)?.let { text ->
            val matches = validator.pattern(kind.condition.regexIndex)?.matcher(text)?.find() ?: false
            matches != kind.condition.negate
        } ?: false
        is Kind.StringMembership -> RulesValues.toConditionString(value)?.let { text ->
            val isMember = kind.condition.stringIndexes.any { configuration.strings[it] == text }
            isMember != kind.condition.negate
        } ?: false
        is Kind.Sha256Membership -> RulesValues.toConditionString(value)?.let { matchesSha256(kind.condition, it) }
            ?: false
        is Kind.Version -> (value as? String)?.let { matchesVersion(kind.condition, it) } ?: false
        is Kind.StringComparison -> RulesValues.toConditionString(value)?.let { matchesComparison(kind.condition, it) }
            ?: false
        is Kind.Sha256StringComparison -> RulesValues.toConditionString(value)?.let {
            matchesSha256Comparison(kind.condition, it)
        } ?: false
        // `matches` handles attribute presence. The other kinds have no attribute value.
        is Kind.AttributePresence, is Kind.AllOf, is Kind.AnyOf, is Kind.FlagEvaluationStringMembership -> false
    }

    private fun matchesNumber(condition: UfcNumericCondition, actual: Double): Boolean {
        val expected = condition.comparand
        return when (condition.comparator) {
            UfcNumericComparator.LESS_THAN -> actual < expected
            UfcNumericComparator.LESS_THAN_OR_EQUAL -> actual <= expected
            UfcNumericComparator.GREATER_THAN -> actual > expected
            else -> actual >= expected
        }
    }

    private fun matchesVersion(condition: UfcVersionCondition, text: String): Boolean {
        val expected = validator.version(condition.versionIndex)
        val actual = RulesVersion.parse(text)
        val comparison = if (actual == null || expected == null) null else actual.compareTo(expected)
        return comparison != null && when (condition.comparator) {
            UfcVersionComparator.EQUAL -> comparison == 0
            UfcVersionComparator.NOT_EQUAL -> comparison != 0
            UfcVersionComparator.LESS_THAN -> comparison < 0
            UfcVersionComparator.LESS_THAN_OR_EQUAL -> comparison <= 0
            UfcVersionComparator.GREATER_THAN -> comparison > 0
            else -> comparison >= 0
        }
    }

    private fun matchesComparison(condition: UfcStringComparisonCondition, text: String): Boolean {
        val expected = configuration.strings[condition.stringIndex]
        val matches = when (condition.comparator) {
            UfcStringComparator.STARTS_WITH -> text.startsWith(expected)
            UfcStringComparator.ENDS_WITH -> text.endsWith(expected)
            else -> text.contains(expected)
        }
        return matches != condition.negate
    }

    /** UTF-8 cannot encode an unpaired surrogate exactly, so such a value is in no hashed set. */
    private fun matchesSha256(condition: UfcSha256MembershipCondition, text: String): Boolean {
        val digest = if (text.isWellFormedUnicode()) {
            RulesHashes.saltedSha256(condition.salt, text.toByteArray(Charsets.UTF_8))
        } else {
            null
        }
        val isMember = digest != null && condition.sha256.any { it.contentEquals(digest) }
        return isMember != condition.negate
    }

    /**
     * Hashes the first or last [UfcSha256StringComparisonCondition.length] UTF-8 bytes of [text]. The comparison
     * does not match when the text is shorter, or when the bytes would split a code point.
     */
    private fun matchesSha256Comparison(condition: UfcSha256StringComparisonCondition, text: String): Boolean {
        val bytes = if (text.isWellFormedUnicode()) text.toByteArray(Charsets.UTF_8) else null
        val extracted = bytes?.let { extract(it, condition.comparator, condition.length) }
        val digest = extracted?.let { RulesHashes.saltedSha256(condition.salt, it) }
        val matches = digest != null && digest.contentEquals(condition.sha256)
        return matches != condition.negate
    }

    /** Returns the first or last [length] bytes, or null when [bytes] is shorter or they would split a code point. */
    private fun extract(bytes: ByteArray, comparator: UfcSha256StringComparator, length: Int): ByteArray? {
        val start = if (comparator == UfcSha256StringComparator.STARTS_WITH) 0 else bytes.size - length
        val end = start + length
        val isInRange = length >= 0 && length <= bytes.size
        return if (isInRange && bytes.isCodePointBoundary(start) && bytes.isCodePointBoundary(end)) {
            try {
                bytes.copyOfRange(start, end)
            } catch (_: IndexOutOfBoundsException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        } else {
            null
        }
    }
}

/** The attribute index of a leaf condition that reads an attribute, or -1 for other conditions. */
internal fun Kind.leafAttributeIndex(): Int = when (this) {
    is Kind.Numeric -> condition.attributeIndex
    is Kind.Regex -> condition.attributeIndex
    is Kind.StringMembership -> condition.attributeIndex
    is Kind.Sha256Membership -> condition.attributeIndex
    is Kind.AttributePresence -> condition.attributeIndex
    is Kind.Version -> condition.attributeIndex
    is Kind.StringComparison -> condition.attributeIndex
    is Kind.Sha256StringComparison -> condition.attributeIndex
    is Kind.AllOf, is Kind.AnyOf, is Kind.FlagEvaluationStringMembership -> -1
}

private const val UTF8_CONTINUATION_MASK = 0xC0
private const val UTF8_CONTINUATION = 0x80

private fun ByteArray.isCodePointBoundary(index: Int): Boolean =
    index == 0 || index == size || (this[index].toInt() and UTF8_CONTINUATION_MASK) != UTF8_CONTINUATION
