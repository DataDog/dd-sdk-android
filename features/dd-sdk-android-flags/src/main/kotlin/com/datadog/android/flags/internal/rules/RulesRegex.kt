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
 * - A named group, `(?P<name>...)` or `(?<name>...)`, becomes a non-capturing group `(?:...)`. Matching never reads
 *   a group, and Java and ICU reject names that Rust accepts, such as `user_id`.
 * - `\v` becomes the vertical tab, as in Rust: in Java it is a class of vertical whitespace.
 * - A `}` that does not end a repetition or a braced escape (`\p{...}`, `\P{...}`, `\x{...}`) becomes `\}`. Rust and
 *   Java read it as a literal, and Android's ICU engine rejects it.
 * - In extended mode (the `x` flag), the translation removes the white space and the `#` comments, also in a
 *   character class, as Rust ignores them, and removes the flag. Java ignores only ASCII white space, and would read
 *   the text of a comment as pattern while the scanner checks it.
 * - In case-insensitive mode (the `i` flag), a cased letter outside a class becomes a class of one letter, such as
 *   `[s]`, also when a hexadecimal escape writes it. Android's ICU engine compares literal text with full case
 *   folding, so `(?i)ss` matches `ß`, and a class with simple case folding, one character at a time, like Rust. ICU
 *   reads a class that has one character after case folding as literal text, so a letter whose full folding has
 *   several characters and whose simple folding has no other letter, such as `ﬀ`, becomes a case-sensitive group,
 *   `(?-i:ﬀ)`: Rust matches only that letter.
 *
 * Syntax that the Rust crate rejects makes the pattern invalid, as on the server: look-around, atomic groups,
 * backreferences, a group name that Rust rejects or that the pattern already has, and an escape of an ASCII letter
 * or digit that Rust does not define, such as `\R`, `\h`, `\Q` or `\0`, which Java defines.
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
    private val captureNames = mutableSetOf<String>()
    private var index = 0
    private var classDepth = 0
    private var afterQuantifier = false

    fun translate(): String? {
        var isValid = true
        while (isValid && index < pattern.length) {
            val char = pattern[index]
            isValid = when {
                char == '\\' -> escape()
                scopes.isExtended && char == '#' -> replace("", commentLength(pattern, index))
                // White space is not a token, so a quantifier after it still follows the previous quantifier.
                scopes.isExtended && char in RUST_WHITE_SPACE -> replace("", 1)
                classDepth > 0 -> classToken()
                else -> token()
            }
        }
        return if (isValid) output.toString() else null
    }

    /** A token outside a character class. */
    private fun token(): Boolean {
        val char = pattern[index]
        val repetition = REPETITION.matchAtOrNull(pattern, index)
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
            else -> copyCharacter()
        }
        afterQuantifier = isQuantifier
        return isValid
    }

    /** Copies an operator or a literal character, in the case-insensitive form of [caseInsensitiveForm] if any. */
    private fun copyCharacter(): Boolean {
        val form = if (scopes.isCaseInsensitive) caseInsensitiveForm(pattern[index]) else null
        return if (form == null) copy(1) else replace(form, 1)
    }

    /** A token inside a character class. */
    private fun classToken(): Boolean {
        val asciiClass = ASCII_CLASS.matchAtOrNull(pattern, index)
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
     * Copies an escape. An escape of an ASCII letter or digit that Rust does not define is invalid, `\v` is the
     * vertical tab, and `\s` and `\S` are the Unicode `White_Space` property and its complement.
     */
    private fun escape(): Boolean {
        val next = pattern.getOrNull(index + 1)
        afterQuantifier = false
        return when {
            next == null -> copy(1)
            isUndefinedEscape(next, isInClass = classDepth > 0) -> false
            next == 'v' -> replace("\\x0B", 2)
            next == 's' || next == 'S' -> replace(whiteSpace(isNegated = next == 'S', isInClass = classDepth > 0), 2)
            next in ARGUMENT_ESCAPES -> escapeWithArgument(next)
            else -> copy(2)
        }
    }

    /**
     * Copies `\p`, `\P`, `\x`, `\u` or `\U` with its argument, braced or with as many characters as Rust reads, as one
     * token: the literal-`}` rule does not escape the closing brace of `\p{L}`, and the digits of `\xDF` are not
     * letters. Without its closing brace, the escape is invalid, as in Rust. In case-insensitive mode, a hexadecimal
     * escape outside a class becomes the [caseInsensitiveForm] of its character, if it has one.
     */
    private fun escapeWithArgument(letter: Char): Boolean {
        val isBraced = pattern.getOrNull(index + 2) == '{'
        val argumentStart = index + 2 + if (isBraced) 1 else 0
        val end = if (isBraced) {
            pattern.indexOf('}', startIndex = argumentStart) + 1
        } else {
            minOf(argumentStart + argumentLength(letter), pattern.length)
        }
        val form = if (letter in HEX_ESCAPES && classDepth == 0 && scopes.isCaseInsensitive) {
            hexChar(pattern, argumentStart, if (isBraced) end - 1 else end)?.let { caseInsensitiveForm(it) }
        } else {
            null
        }
        return when {
            end <= 0 -> false
            form != null -> replace(form, end - index)
            else -> copy(end - index)
        }
    }

    /**
     * Copies a group opening, and rejects look-around and atomic groups. A named group becomes a non-capturing group,
     * and is invalid if Rust rejects its name or the pattern already has it. A flag group goes to [flagGroup].
     */
    private fun group(): Boolean {
        val flags = INLINE_FLAGS.matchAtOrNull(pattern, index)
        val namedGroup = NAMED_GROUP.matchAtOrNull(pattern, index)
        return when {
            REJECTED_GROUPS.any { pattern.startsWith(it, index) } -> false
            namedGroup != null -> {
                val name = namedGroup.groupValues[1]
                scopes.open()
                isCaptureName(name) && captureNames.add(name) && replace("(?:", namedGroup.value.length)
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
     * no translation, so they are invalid. The `i` flag decides how a later literal is written, the `m` flag how a
     * later `$` is written, and the `x` flag whether white space and comments are part of the pattern.
     */
    private fun flagGroup(flags: MatchResult): Boolean {
        val letters = flags.groupValues[1]
        val end = flags.groupValues[2]
        val disabled = letters.substringAfter('-', "")
        val isValid = !letters.contains('R') && !disabled.contains('u')
        if (isValid) {
            val isCaseInsensitive = isFlagOn('i', letters, disabled, scopes.isCaseInsensitive)
            val isMultiline = isFlagOn('m', letters, disabled, scopes.isMultiline)
            val isExtended = isFlagOn('x', letters, disabled, scopes.isExtended)
            if (end == ":") {
                scopes.open(isCaseInsensitive, isMultiline, isExtended)
            } else {
                scopes.set(isCaseInsensitive, isMultiline, isExtended)
            }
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

        // The escapes that take an argument: a Unicode property, its negation, and the three hexadecimal escapes.
        const val ARGUMENT_ESCAPES = "pPxuU"
        const val HEX_ESCAPES = "xuU"

        // The ASCII letters that start an escape in Rust (`parse_escape` of regex-syntax 0.8). No digit does: octal
        // escapes are off and backreferences are not supported. In a class, the assertions `\A`, `\z`, `\b` and `\B`
        // are invalid too.
        const val ESCAPE_LETTERS = "aftnrvAzbBxuUpPdswDSW"
        const val CLASS_ESCAPE_LETTERS = "aftnrvxuUpPdswDSW"
        const val HEX_DIGITS = "0123456789abcdef"
        const val HEX_RADIX = 16
        const val X_DIGITS = 2
        const val SHORT_U_DIGITS = 4
        const val LONG_U_DIGITS = 8

        // The letters whose full case folding has several characters and whose simple case folding, which Rust uses,
        // has no other letter: the characters of CaseFolding.txt (Unicode 15) with an F mapping and no C or S mapping
        // to or from them. `ﬀ` folds fully to `ff`, and simply only to itself.
        const val NO_SIMPLE_CASE_VARIANT = "\u0130\u0149\u01F0\u0587\u1E96\u1E97\u1E98\u1E99\u1E9A\u1F50\u1F52" +
            "\u1F54\u1F56\u1FB2\u1FB4\u1FB6\u1FB7\u1FC2\u1FC4\u1FC6\u1FC7\u1FD2\u1FD6\u1FD7\u1FE2\u1FE4\u1FE6\u1FE7" +
            "\u1FF2\u1FF4\u1FF6\u1FF7\uFB00\uFB01\uFB02\uFB03\uFB04\uFB13\uFB14\uFB15\uFB16\uFB17"

        // The characters of the Unicode White_Space property, which Rust ignores in extended mode.
        const val RUST_WHITE_SPACE = "\t\n\u000B\u000C\r \u0085        " +
            "         　"

        // `x` is removed because the translation handles extended mode itself.
        const val REMOVED_FLAGS = "uUx"

        val INLINE_FLAGS = Regex("\\(\\?([a-zA-Z-]*)([:)])")

        // A named group, in both spellings of Rust. The name ends at the first `>`, as in Rust.
        val NAMED_GROUP = Regex("\\(\\?P?<([^>]*)>")

        // The general categories of numbers, which Rust's `char::is_numeric` accepts: Nd, Nl and No.
        val NUMBER_CATEGORIES = setOf(
            Character.DECIMAL_DIGIT_NUMBER.toInt(),
            Character.LETTER_NUMBER.toInt(),
            Character.OTHER_NUMBER.toInt()
        )

        val ASCII_CLASS = Regex("\\[:(\\^?)([a-z]+):]")

        // The closing `}` is escaped: Android's ICU engine rejects a bare one, so this class would fail to load.
        val REPETITION = Regex("\\{[0-9]+(?:,[0-9]*)?\\}")

        /** The length of the `#` comment of extended mode at [index], up to the end of its line. */
        fun commentLength(pattern: String, index: Int): Int {
            val lineEnd = pattern.indexOf('\n', startIndex = index)
            return if (lineEnd < 0) pattern.length - index else lineEnd + 1 - index
        }

        /**
         * How a literal [char] is written in case-insensitive mode, or null when it has no case: a class of one
         * letter, which ICU folds with simple case folding, or a case-sensitive group for a letter of
         * [NO_SIMPLE_CASE_VARIANT], as ICU reads its class as literal text.
         */
        fun caseInsensitiveForm(char: Char): String? = when {
            char in NO_SIMPLE_CASE_VARIANT -> "(?-i:$char)"
            char.isLowerCase() || char.isUpperCase() || char.isTitleCase() -> "[$char]"
            else -> null
        }

        /** The number of characters that Rust reads after `\x`, `\u`, `\U`, `\p` or `\P` without a brace. */
        fun argumentLength(letter: Char): Int = when (letter) {
            'x' -> X_DIGITS
            'u' -> SHORT_U_DIGITS
            'U' -> LONG_U_DIGITS
            else -> 1
        }

        /** The character of the hexadecimal digits of [text] from [start] to [end], or null outside the BMP. */
        fun hexChar(text: String, start: Int, end: Int): Char? {
            var value = 0
            var offset = start
            while (offset < end && value in 0..Char.MAX_VALUE.code) {
                val digit = HEX_DIGITS.indexOf(text[offset], ignoreCase = true)
                value = if (digit < 0) -1 else value * HEX_RADIX + digit
                offset++
            }
            return if (end > start && value in 0..Char.MAX_VALUE.code) value.toChar() else null
        }

        /**
         * Whether [name] is a group name for Rust: a letter or `_`, then letters, digits, `_`, `.`, `[` or `]`. A
         * letter is a character of the Unicode `Alphabetic` property, and a digit one of the number categories, as
         * for Rust's `char::is_alphabetic` and `char::is_numeric`.
         */
        fun isCaptureName(name: String): Boolean {
            var offset = 0
            var isValid = name.isNotEmpty()
            while (isValid && offset < name.length) {
                @Suppress("UnsafeThirdPartyFunctionCall") // Safe: offset is an index of name
                val codePoint = Character.codePointAt(name, offset)
                isValid = when {
                    codePoint == '_'.code || Character.isAlphabetic(codePoint) -> true
                    offset == 0 -> false
                    codePoint == '.'.code || codePoint == '['.code || codePoint == ']'.code -> true
                    else -> Character.getType(codePoint) in NUMBER_CATEGORIES
                }
                offset += Character.charCount(codePoint)
            }
            return isValid
        }

        /** Whether `\` and [char] is an escape of an ASCII letter or digit that Rust does not define. */
        fun isUndefinedEscape(char: Char, isInClass: Boolean): Boolean {
            val isAsciiLetterOrDigit = char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9'
            return isAsciiLetterOrDigit && char !in (if (isInClass) CLASS_ESCAPE_LETTERS else ESCAPE_LETTERS)
        }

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
 * The case-insensitive, multi-line and extended flags of each open group, with the whole pattern at depth 0. A flag
 * directive such as `(?m)` changes the innermost group until it closes, in Rust and in Java.
 */
private class RustFlagScopes(maxDepth: Int) {

    // The flags of each open group as bits, with the whole pattern at depth 0. A group needs at least one character,
    // so the depth stays within the pattern's length.
    private val flagsAt = IntArray(maxDepth + 1)
    private var depth = 0

    /** Whether case-insensitive mode is on at the current position. */
    val isCaseInsensitive: Boolean
        get() = flagsAt[depth] and CASE_INSENSITIVE != 0

    /** Whether multi-line mode is on at the current position. */
    val isMultiline: Boolean
        get() = flagsAt[depth] and MULTILINE != 0

    /** Whether extended mode is on at the current position. */
    val isExtended: Boolean
        get() = flagsAt[depth] and EXTENDED != 0

    /** Opens a group, with the flags of the enclosing group unless the arguments say otherwise. */
    fun open(
        isCaseInsensitive: Boolean = this.isCaseInsensitive,
        isMultiline: Boolean = this.isMultiline,
        isExtended: Boolean = this.isExtended
    ) {
        depth++
        set(isCaseInsensitive, isMultiline, isExtended)
    }

    /** Closes the innermost group. An unbalanced `)` is left for Java to reject. */
    fun close() {
        if (depth > 0) depth--
    }

    /** Sets the flags of the innermost group, for a flag directive. */
    fun set(isCaseInsensitive: Boolean, isMultiline: Boolean, isExtended: Boolean) {
        flagsAt[depth] = (if (isCaseInsensitive) CASE_INSENSITIVE else 0) or
            (if (isMultiline) MULTILINE else 0) or
            (if (isExtended) EXTENDED else 0)
    }

    private companion object {
        const val CASE_INSENSITIVE = 1
        const val MULTILINE = 2
        const val EXTENDED = 4
    }
}

/** Returns the match of this regex that starts at [index] of [text], or null. */
private fun Regex.matchAtOrNull(text: String, index: Int): MatchResult? = try {
    matchAt(text, index)
} catch (_: IndexOutOfBoundsException) {
    null
}
