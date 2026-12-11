/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

/**
 * A version for version conditions: one or more numeric core components, then optional prerelease identifiers.
 * Build metadata is checked but not kept, because it does not change precedence.
 *
 * Components and numeric identifiers are kept as digits without leading zeros, so they compare by length, then
 * digit by digit. A core component must fit an unsigned 64-bit integer, like in the server's evaluator.
 */
internal class RulesVersion private constructor(
    private val core: List<String>,
    private val prerelease: List<String>?
) : Comparable<RulesVersion> {

    /** Compares precedence: missing core components are zero, and a prerelease precedes its release. */
    override fun compareTo(other: RulesVersion): Int {
        val coreLength = if (core.size > other.core.size) core.size else other.core.size
        var comparison = 0
        var index = 0
        while (comparison == 0 && index < coreLength) {
            val left = if (index < core.size) core[index] else ZERO
            val right = if (index < other.core.size) other.core[index] else ZERO
            comparison = compareNumeric(left, right)
            index++
        }
        return if (comparison != 0) comparison else comparePrerelease(prerelease, other.prerelease)
    }

    internal companion object {
        private const val ZERO = "0"
        private const val MAX_UINT64 = "18446744073709551615"

        /** Parses an attribute value: `major[.minor...][-prerelease][+build]`, without whitespace or prefix. */
        fun parse(value: String): RulesVersion? {
            val build = if (value.indexOf('+') >= 0) value.substringAfter('+') else null
            val withoutBuild = value.substringBefore('+')
            val prerelease = if (withoutBuild.indexOf('-') >= 0) withoutBuild.substringAfter('-') else null
            val core = withoutBuild.substringBefore('-')
            val isValidBuild = build == null || build.split('.').all { isIdentifier(it) }
            val isValidPrerelease = prerelease == null || prerelease.split('.').all { isPrereleaseIdentifier(it) }
            return if (isValidBuild && isValidPrerelease) {
                create(core.split('.'), prerelease?.split('.'))
            } else {
                null
            }
        }

        /** Validates a version that the configuration carries already split. */
        fun fromConfiguration(version: UfcVersion): RulesVersion? = create(
            version.components,
            version.prerelease.takeIf { it.isNotEmpty() }
        )

        private fun create(core: List<String>, prerelease: List<String>?): RulesVersion? {
            val isValid = core.isNotEmpty() &&
                core.all { isCoreComponent(it) } &&
                (prerelease == null || prerelease.all { isPrereleaseIdentifier(it) })
            return if (isValid) RulesVersion(core, prerelease) else null
        }

        private fun isCoreComponent(component: String): Boolean =
            isNumeric(component) && !hasLeadingZero(component) &&
                (
                    component.length < MAX_UINT64.length ||
                        (component.length == MAX_UINT64.length && component <= MAX_UINT64)
                    )

        private fun isPrereleaseIdentifier(identifier: String): Boolean =
            isIdentifier(identifier) && !(isNumeric(identifier) && hasLeadingZero(identifier))

        private fun isIdentifier(identifier: String): Boolean =
            identifier.isNotEmpty() &&
                identifier.all { it in '0'..'9' || it in 'a'..'z' || it in 'A'..'Z' || it == '-' }

        private fun hasLeadingZero(digits: String): Boolean = digits.length > 1 && digits[0] == '0'
    }
}

private fun isNumeric(text: String): Boolean = text.isNotEmpty() && text.all { it in '0'..'9' }

/** Compares digits without leading zeros: by length, then digit by digit. */
private fun compareNumeric(left: String, right: String): Int =
    if (left.length != right.length) compareInts(left.length, right.length) else compareStrings(left, right)

/** A version without prerelease has a higher precedence. Then identifiers compare in order, then their count. */
private fun comparePrerelease(left: List<String>?, right: List<String>?): Int = when {
    left == null || right == null -> (if (left == null) 1 else 0) - (if (right == null) 1 else 0)
    else -> {
        var comparison = 0
        var index = 0
        while (comparison == 0 && index < left.size && index < right.size) {
            comparison = compareIdentifier(left[index], right[index])
            index++
        }
        if (comparison != 0) comparison else compareInts(left.size, right.size)
    }
}

/** Numeric identifiers compare as numbers and precede alphanumeric ones, which compare as ASCII text. */
private fun compareIdentifier(left: String, right: String): Int {
    val leftNumeric = isNumeric(left)
    val rightNumeric = isNumeric(right)
    return when {
        leftNumeric && rightNumeric -> compareNumeric(left, right)
        leftNumeric -> -1
        rightNumeric -> 1
        else -> compareStrings(left, right)
    }
}

private fun compareInts(left: Int, right: Int): Int = when {
    left < right -> -1
    left > right -> 1
    else -> 0
}

private fun compareStrings(left: String, right: String): Int = when {
    left < right -> -1
    left > right -> 1
    else -> 0
}
