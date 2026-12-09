/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

import android.annotation.SuppressLint
import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException

/**
 * Compiles the regular expressions of regex conditions. The patterns use the syntax of the Rust `regex` crate,
 * which the server's evaluator uses, so [translate] rewrites the parts that `java.util.regex` and Android's ICU
 * engine read differently:
 *
 * - `$` matches only at the end of the text, as `\z`, unless multi-line mode is on. Java and ICU also match before a
 *   final `\n`.
 * - `\s` is the Unicode `White_Space` property, written as explicit ranges. Java's `\s` is ASCII, and ICU's misses
 *   U+000B and U+0085.
 * - An ASCII class such as `[[:alnum:]]` or `[[:^digit:]]` becomes explicit ASCII ranges. `java.util.regex` would
 *   read `[:alnum:]` as the characters `:`, `a`, `l`, `n`, `u` and `m`, and Android's ICU engine as a Unicode class.
 * - The inline flags `u` (Unicode mode, always on) and `U` (swap greed, which does not change whether a pattern
 *   matches) are removed. `(?-u)` (ASCII mode) and the `R` flag (CRLF mode) have no translation, so they are
 *   invalid, as on iOS.
 * - A named group `(?P<name>...)` becomes `(?<name>...)`.
 * - `\v` becomes the vertical tab, as in Rust: in Java it is a class of vertical whitespace.
 * - A `}` that does not end a repetition or a braced escape (`\p{...}`, `\P{...}`, `\x{...}`) becomes `\}`. Rust and
 *   Java read it as a literal, and Android's ICU engine rejects it.
 * - In extended mode (the `x` flag), the translation removes the white space and the `#` comments, also in a
 *   character class, as Rust ignores them, and removes the flag. Java ignores only ASCII white space, and would read
 *   the text of a comment as pattern while the scanner checks it.
 *
 * Syntax that the Rust crate rejects makes the pattern invalid, as on the server: look-around, atomic groups and
 * backreferences.
 *
 * Patterns compile with [Pattern.UNICODE_CASE], so `(?i)` folds Unicode case like Rust, with [Pattern.UNIX_LINES],
 * so only `\n` ends a line, like Rust, and with [Pattern.UNICODE_CHARACTER_CLASS] where the engine has it, so `\d`,
 * `\w` and `\b` are Unicode-aware, like Rust. Android's ICU engine rejects that flag, and its `\d`, `\w` and `\b` are
 * Unicode-aware already.
 *
 * Known differences: a repetition of a repetition, such as `a*+`, is invalid here, because Java reads it as
 * possessive, while Rust repeats the inner repetition. The engine backtracks, so it has no linear-time guarantee.
 */
internal object RulesRegex {

    // Probed once: the JVM has the flag, and Android's engine throws IllegalArgumentException for it. The constant is
    // inlined at compile time, so reading it is safe below API 24, where the probe also fails.
    @SuppressLint("InlinedApi")
    private val UNICODE_CLASSES: Int = try {
        Pattern.compile("", Pattern.UNICODE_CHARACTER_CLASS)
        Pattern.UNICODE_CHARACTER_CLASS
    } catch (_: PatternSyntaxException) {
        0
    } catch (_: IllegalArgumentException) {
        0
    }

    private val FLAGS = Pattern.UNICODE_CASE or Pattern.UNIX_LINES or UNICODE_CLASSES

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
    private val scopes = RustFlagScopes(pattern.length)
    private var index = 0
    private var classDepth = 0
    private var afterQuantifier = false

    fun translate(): String? {
        var isValid = true
        while (isValid && index < pattern.length) {
            val char = pattern[index]
            isValid = when {
                char == '\\' -> escape()
                scopes.isExtended && char == '#' -> skipComment()
                // White space is not a token, so a quantifier after it still follows the previous quantifier.
                scopes.isExtended && char in RUST_WHITE_SPACE -> replace("", 1)
                classDepth > 0 -> classToken()
                else -> token()
            }
        }
        return if (isValid) output.toString() else null
    }

    /** Skips a `#` comment of extended mode, up to the end of its line. */
    private fun skipComment(): Boolean {
        val lineEnd = pattern.indexOf('\n', startIndex = index)
        return replace("", if (lineEnd < 0) pattern.length - index else lineEnd + 1 - index)
    }

    /** A token outside a character class. */
    private fun token(): Boolean {
        val char = pattern[index]
        val repetition = matchHere(REPETITION)
        val isQuantifier = repetition != null || char == '*' || char == '+' || char == '?'
        val isValid = when {
            char == '+' && afterQuantifier -> false
            char == '(' -> group()
            char == ')' -> {
                scopes.close()
                copy(1)
            }
            char == '[' -> openClass()
            // Rust's `$` is the end of the text unless multi-line mode is on. Java's also matches before a final `\n`.
            char == '$' -> replace(if (scopes.isMultiline) "$" else "\\z", 1)
            repetition != null -> copy(repetition.value.length)
            // A literal `}`. Android's ICU engine rejects it unescaped.
            char == '}' -> replace("\\}", 1)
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

    /**
     * Copies an escape. A backreference is invalid, `\v` is the vertical tab, and `\s` and `\S` are the Unicode
     * `White_Space` property and its complement.
     */
    private fun escape(): Boolean {
        val next = pattern.getOrNull(index + 1)
        afterQuantifier = false
        return when {
            next == null -> copy(1)
            classDepth == 0 && (next in '1'..'9' || next == 'k') -> false
            next == 'v' -> replace("\\x0B", 2)
            next == 's' || next == 'S' -> replace(whiteSpace(isNegated = next == 'S', isInClass = classDepth > 0), 2)
            // `\p{...}`, `\P{...}` or `\x{...}` is one token, so the literal-`}` rule does not escape its closing brace.
            // Without a closing brace, the escape is invalid, as in Rust.
            next in BRACED_ESCAPES && pattern.getOrNull(index + 2) == '{' ->
                pattern.indexOf('}', startIndex = index + 3).let { end -> end >= 0 && copy(end + 1 - index) }
            else -> copy(2)
        }
    }

    /** Copies a group opening, and rejects look-around and atomic groups. A flag group goes to [flagGroup]. */
    private fun group(): Boolean {
        val flags = matchHere(INLINE_FLAGS)
        return when {
            REJECTED_GROUPS.any { pattern.startsWith(it, index) } -> false
            pattern.startsWith(PYTHON_NAMED_GROUP, index) -> {
                scopes.open()
                replace("(?<", PYTHON_NAMED_GROUP.length)
            }
            flags != null && flags.groupValues[1].isNotEmpty() -> flagGroup(flags)
            else -> {
                scopes.open()
                copy(1)
            }
        }
    }

    /**
     * A flag directive `(?flags)`, which changes the current group, or a flag group `(?flags:`. `(?-u)` and `R` have
     * no translation, so they are invalid. The `m` flag decides how a later `$` is written, and the `x` flag whether
     * white space and comments are part of the pattern.
     */
    private fun flagGroup(flags: MatchResult): Boolean {
        val letters = flags.groupValues[1]
        val end = flags.groupValues[2]
        val disabled = letters.substringAfter('-', "")
        val isValid = !letters.contains('R') && !disabled.contains('u')
        if (isValid) {
            val isMultiline = isFlagOn('m', letters, disabled, scopes.isMultiline)
            val isExtended = isFlagOn('x', letters, disabled, scopes.isExtended)
            if (end == ":") scopes.open(isMultiline, isExtended) else scopes.set(isMultiline, isExtended)
            replace(flagsText(letters, end), flags.value.length)
        }
        return isValid
    }

    /** Writes [text] for the next [length] characters of the pattern. */
    private fun replace(text: String, length: Int): Boolean {
        output.append(text)
        index += length
        return true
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

        // The Unicode White_Space property, which `\s` matches in Rust, as the body of a character class.
        const val WHITE_SPACE = "\\x{9}-\\x{D}\\x{20}\\x{85}\\x{A0}\\x{1680}\\x{2000}-\\x{200A}\\x{2028}\\x{2029}" +
            "\\x{202F}\\x{205F}\\x{3000}"

        // Look-ahead, look-behind and atomic groups, which the Rust regex crate rejects.
        val REJECTED_GROUPS = listOf("(?=", "(?!", "(?<=", "(?<!", "(?>")

        // The escapes that can take a braced argument: a Unicode property, its negation, and a hexadecimal code point.
        const val BRACED_ESCAPES = "pPx"

        // The characters of the Unicode White_Space property, which Rust ignores in extended mode.
        const val RUST_WHITE_SPACE = "\t\n\u000B\u000C\r \u0085        " +
            "         　"

        const val PYTHON_NAMED_GROUP = "(?P<"

        // `x` is removed because the translation handles extended mode itself.
        const val REMOVED_FLAGS = "uUx"

        val INLINE_FLAGS = Regex("\\(\\?([a-zA-Z-]*)([:)])")
        val ASCII_CLASS = Regex("\\[:(\\^?)([a-z]+):]")

        // The closing `}` is escaped: Android's ICU engine rejects a bare one, so this class would fail to load.
        val REPETITION = Regex("\\{[0-9]+(?:,[0-9]*)?\\}")

        /** `\s` or `\S`, outside a class or as part of one. */
        fun whiteSpace(isNegated: Boolean, isInClass: Boolean): String = when {
            isNegated -> "[^$WHITE_SPACE]"
            isInClass -> WHITE_SPACE
            else -> "[$WHITE_SPACE]"
        }

        /** Whether [flag] is on after a flag group: off when the group disables it, on when it enables it. */
        fun isFlagOn(flag: Char, letters: String, disabled: String, current: Boolean): Boolean = when {
            disabled.contains(flag) -> false
            letters.contains(flag) -> true
            else -> current
        }

        /** The Java form of a flag group: without the removed flags, or nothing for a directive with none left. */
        fun flagsText(letters: String, end: String): String {
            val kept = letters.filter { it !in REMOVED_FLAGS }.trimEnd('-')
            return when {
                kept.any { it != '-' } -> "(?$kept$end"
                end == ":" -> "(?:"
                else -> ""
            }
        }
    }
}

/**
 * The multi-line and extended flags of each open group, with the whole pattern at depth 0. A flag directive such as
 * `(?m)` changes the innermost group until it closes, in Rust and in Java.
 */
private class RustFlagScopes(maxDepth: Int) {

    // The flags of each open group as bits, with the whole pattern at depth 0. A group needs at least one character,
    // so the depth stays within the pattern's length.
    private val flagsAt = IntArray(maxDepth + 1)
    private var depth = 0

    /** Whether multi-line mode is on at the current position. */
    val isMultiline: Boolean
        get() = flagsAt[depth] and MULTILINE != 0

    /** Whether extended mode is on at the current position. */
    val isExtended: Boolean
        get() = flagsAt[depth] and EXTENDED != 0

    /** Opens a group, with the flags of the enclosing group unless the arguments say otherwise. */
    fun open(isMultiline: Boolean = this.isMultiline, isExtended: Boolean = this.isExtended) {
        depth++
        set(isMultiline, isExtended)
    }

    /** Closes the innermost group. An unbalanced `)` is left for Java to reject. */
    fun close() {
        if (depth > 0) depth--
    }

    /** Sets the flags of the innermost group, for a flag directive. */
    fun set(isMultiline: Boolean, isExtended: Boolean) {
        flagsAt[depth] = (if (isMultiline) MULTILINE else 0) or (if (isExtended) EXTENDED else 0)
    }

    private companion object {
        const val MULTILINE = 1
        const val EXTENDED = 2
    }
}
