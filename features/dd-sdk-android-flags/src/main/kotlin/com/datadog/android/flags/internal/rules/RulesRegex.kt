/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException

/**
 * Compiles the regular expressions of regex conditions. The patterns use the syntax of the Rust `regex` crate,
 * which the server's evaluator uses, so [translate] rewrites the parts that `java.util.regex` reads differently:
 *
 * - An ASCII class such as `[[:alnum:]]` or `[[:^digit:]]` becomes explicit ASCII ranges. `java.util.regex` would
 *   read `[:alnum:]` as the characters `:`, `a`, `l`, `n`, `u` and `m`, and Android's ICU engine as a Unicode class.
 * - The inline flags `u` (Unicode, always on in Java), `U` (swap greed, which does not change whether a pattern
 *   matches) and `R` (CRLF mode) are removed, because Java and ICU do not read them the same way.
 * - A named group `(?P<name>...)` becomes `(?<name>...)`.
 * - `\v` becomes the vertical tab, as in Rust: in Java it is a class of vertical whitespace.
 *
 * Syntax that the Rust crate rejects makes the pattern invalid, as on the server: look-around, atomic groups,
 * backreferences and possessive quantifiers.
 *
 * Patterns compile with [Pattern.UNICODE_CASE], so `(?i)` folds Unicode case like Rust, and with
 * [Pattern.UNIX_LINES], so only `\n` ends a line, like Rust.
 *
 * Known differences: `$` also matches before a final `\n` in Java, `\d`, `\w`, `\s` and `\b` are ASCII on the JVM
 * (Unicode on Android's ICU engine), and the engine backtracks, so it has no linear-time guarantee.
 */
internal object RulesRegex {

    private const val FLAGS = Pattern.UNICODE_CASE or Pattern.UNIX_LINES

    /** Returns the compiled pattern, or null when the pattern is invalid. */
    fun compile(pattern: String): Pattern? {
        val translated = translate(pattern) ?: return null
        return try {
            Pattern.compile(translated, FLAGS)
        } catch (_: PatternSyntaxException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    /** Returns [pattern] in the syntax of `java.util.regex`, or null when the Rust crate rejects it. */
    fun translate(pattern: String): String? = RustPatternScanner(pattern).translate()
}

/** Reads a Rust pattern token by token, and writes its `java.util.regex` form. */
private class RustPatternScanner(private val pattern: String) {

    private val output = StringBuilder()
    private var index = 0
    private var classDepth = 0
    private var afterQuantifier = false

    fun translate(): String? {
        var isValid = true
        while (isValid && index < pattern.length) {
            isValid = when {
                pattern[index] == '\\' -> escape()
                classDepth > 0 -> classToken()
                else -> token()
            }
        }
        return if (isValid) output.toString() else null
    }

    /** A token outside a character class. */
    private fun token(): Boolean {
        val char = pattern[index]
        val repetition = matchHere(REPETITION)
        val isQuantifier = repetition != null || char == '*' || char == '+' || char == '?'
        val isValid = when {
            char == '+' && afterQuantifier -> false
            char == '(' -> group()
            char == '[' -> openClass()
            repetition != null -> copy(repetition.value.length)
            else -> copy(1)
        }
        afterQuantifier = isQuantifier
        return isValid
    }

    /** A token inside a character class. */
    private fun classToken(): Boolean {
        val asciiClass = matchHere(ASCII_CLASS)
        val ranges = asciiClass?.groupValues?.getOrNull(2)?.let { ASCII_CLASSES[it] }
        return when {
            asciiClass != null && ranges != null -> {
                if (asciiClass.groupValues[1].isEmpty()) {
                    output.append(ranges)
                } else {
                    output.append("[^").append(ranges).append(']')
                }
                index += asciiClass.value.length
                true
            }
            pattern[index] == '[' -> openClass()
            pattern[index] == ']' -> {
                classDepth--
                copy(1)
            }
            else -> copy(1)
        }
    }

    /** Opens a character class. A `]` right after `[` or `[^` is a literal, as in Rust. */
    private fun openClass(): Boolean {
        classDepth++
        copy(1)
        if (pattern.startsWith("^", index)) copy(1)
        if (pattern.startsWith("]", index)) copy(1)
        return true
    }

    /** Copies an escape. A backreference is invalid, and `\v` is the vertical tab. */
    private fun escape(): Boolean {
        val next = pattern.getOrNull(index + 1)
        afterQuantifier = false
        return when {
            next == null -> copy(1)
            classDepth == 0 && (next in '1'..'9' || next == 'k') -> false
            next == 'v' -> {
                output.append("\\x0B")
                index += 2
                true
            }
            else -> copy(2)
        }
    }

    /** Copies a group opening, removes the flags that Java reads differently, and rejects look-around. */
    private fun group(): Boolean {
        val flags = matchHere(INLINE_FLAGS)
        return when {
            REJECTED_GROUPS.any { pattern.startsWith(it, index) } -> false
            pattern.startsWith(PYTHON_NAMED_GROUP, index) -> {
                output.append("(?<")
                index += PYTHON_NAMED_GROUP.length
                true
            }
            flags != null && flags.groupValues[1].isNotEmpty() -> {
                appendFlags(flags.groupValues[1], flags.groupValues[2])
                index += flags.value.length
                true
            }
            else -> copy(1)
        }
    }

    private fun appendFlags(letters: String, end: String) {
        val kept = letters.filter { it !in REMOVED_FLAGS }.trimEnd('-')
        when {
            kept.any { it != '-' } -> output.append("(?").append(kept).append(end)
            end == ":" -> output.append("(?:")
            // A flag group that only set removed flags: it has no effect left.
            else -> Unit
        }
    }

    private fun copy(count: Int): Boolean {
        repeat(count) {
            output.append(pattern[index])
            index++
        }
        return true
    }

    /** Returns the match of [regex] that starts at the current index, or null. */
    private fun matchHere(regex: Regex): MatchResult? = try {
        regex.matchAt(pattern, index)
    } catch (_: IndexOutOfBoundsException) {
        null
    }

    private companion object {
        // The ASCII classes of the Rust regex crate, as the body of a Java character class.
        val ASCII_CLASSES = mapOf(
            "alnum" to "0-9A-Za-z",
            "alpha" to "A-Za-z",
            "ascii" to "\\x00-\\x7F",
            "blank" to "\\t ",
            "cntrl" to "\\x00-\\x1F\\x7F",
            "digit" to "0-9",
            "graph" to "!-~",
            "lower" to "a-z",
            "print" to " -~",
            "punct" to "!-/:-@\\[-`{-~",
            "space" to "\\t\\n\\x0B\\f\\r ",
            "upper" to "A-Z",
            "word" to "0-9A-Za-z_",
            "xdigit" to "0-9A-Fa-f"
        )

        // Look-ahead, look-behind and atomic groups, which the Rust regex crate rejects.
        val REJECTED_GROUPS = listOf("(?=", "(?!", "(?<=", "(?<!", "(?>")

        const val PYTHON_NAMED_GROUP = "(?P<"
        const val REMOVED_FLAGS = "uUR"

        val INLINE_FLAGS = Regex("\\(\\?([a-zA-Z-]*)([:)])")
        val ASCII_CLASS = Regex("\\[:(\\^?)([a-z]+):]")
        val REPETITION = Regex("\\{[0-9]+(?:,[0-9]*)?}")
    }
}
