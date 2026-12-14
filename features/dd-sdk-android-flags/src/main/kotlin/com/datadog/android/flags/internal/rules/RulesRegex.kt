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
 *   `(?-i:ﬀ)`: Rust matches only that letter. A letter that an engine does not fold to its simple variant, such as
 *   `ß` and `ẞ`, is written with that variant, in a class too.
 * - The class operators `&&`, `--` and `~~` become nested classes with `&&`, the only one that Java has, and an empty
 *   operand is the empty set, as in Rust.
 * - A counted repetition with a bound after another repetition, such as `a{2}{3}`, becomes a group,
 *   `(?:a{2}){3}`, as Rust repeats the inner repetition.
 * - The word boundaries are look-around with `\w`, which Java and ICU define as Rust does. ICU's own `\b` skips
 *   combining marks.
 * - In a Unicode property, Rust's `:` and `!=` become `=`.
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
 * Known differences: a repetition without a bound of a repetition, such as `a*+`, `a**` or `a{2}{3,}`, is invalid
 * here, because Java reads `a*+` as possessive and rejects the others, while Rust repeats the inner repetition. A
 * pattern whose `~~` operators copy more than 4,096 characters is invalid, although Rust accepts it, as on iOS. The
 * engine backtracks, so it has no linear-time guarantee.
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
    fun translate(pattern: String): String? = RustPatternScanner(pattern, isJvm = UNICODE_CLASSES != 0).translate()
}

/**
 * Reads a Rust pattern token by token, and writes its `java.util.regex` form. [isJvm] is true on the JVM, which runs
 * the unit tests, and false on Android's ICU engine.
 */
@Suppress("TooManyFunctions") // A function for each kind of token, as in Rust's parser.
private class RustPatternScanner(private val pattern: String, private val isJvm: Boolean) {

    private val output = StringBuilder()
    private val scopes = RustFlagScopes(pattern.length)
    private val captureNames = mutableSetOf<String>()
    private var index = 0
    private var classDepth = 0
    private var afterQuantifier = false

    // Whether the last token is a flag directive, such as `(?i)`, which Rust does not repeat.
    private var afterDirective = false

    // Where the last token starts in the output when it is an assertion, such as `\b` or `$`, else -1. Rust repeats an
    // assertion and ICU rejects it, so a repeated assertion becomes a group.
    private var assertionStart = -1

    // Where the expression that a repetition repeats starts in the output, else -1.
    private var atomStart = -1

    // The class operators of each open class, at its depth. A class needs at least one character, so the depth stays
    // within the pattern's length.
    @Suppress("UnsafeThirdPartyFunctionCall") // Safe: the size is positive
    private val classOperations = arrayOfNulls<RustClassOperation>(pattern.length + 1)
    private val copyLimit = RustCopyLimit()

    private val classCharacters = RustClassCharacters()

    fun translate(): String? {
        var isValid = true
        while (isValid && index < pattern.length) {
            val char = pattern[index]
            isValid = when {
                char == '\\' -> {
                    if (classDepth == 0) atomStart = output.length
                    escape()
                }
                scopes.isExtended && char == '#' -> replace("", RustLexer.commentLength(pattern, index))
                // White space is not a token, so a quantifier after it still follows the previous quantifier.
                scopes.isExtended && char in RustLexer.SPACES -> replace("", 1)
                classDepth > 0 -> classToken()
                else -> token()
            }
        }
        return if (isValid && classCharacters.isValid) output.toString() else null
    }

    /**
     * A token outside a character class. A repetition is read as Rust reads it ([RustSyntax.readRepetition]), so a
     * `{` that does not start one is invalid, and a quantifier after a flag directive is invalid, as in Rust.
     */
    private fun token(): Boolean {
        val char = pattern[index]
        val start = output.length
        val isAfterDirective = afterDirective
        afterDirective = false
        val repetition = if (char == '{') RustSyntax.readRepetition(pattern, index, scopes.isExtended) else null
        val isQuantifier = repetition != null || char == '*' || char == '+' || char == '?'
        var closedGroupStart = -1
        val isValid = when {
            isQuantifier && isAfterDirective -> false
            isQuantifier && !groupRepeated(char, repetition) -> false
            char == '(' -> group()
            char == ')' -> {
                closedGroupStart = scopes.close()
                copy(1)
            }
            char == '[' -> openClass()
            // Rust's `$` is the end of the text unless multi-line mode is on. Java's also matches before a final `\n`.
            char == '$' -> replace(if (scopes.isMultiline) "$" else "\\z", 1)
            repetition != null -> replace(repetition.first, repetition.second - index)
            char == '{' -> false
            // A literal `}`. Android's ICU engine rejects it unescaped.
            char == '}' -> replace("\\}", 1)
            else -> copyCharacter()
        }
        afterQuantifier = isQuantifier
        assertionStart = if (char == '$' || char == '^') start else -1
        atomStart = when {
            isQuantifier -> atomStart
            closedGroupStart >= 0 -> closedGroupStart
            else -> start
        }
        return isValid
    }

    /**
     * Before the quantifier [char], or the counted [repetition], makes a group of what it repeats when Java would read
     * it otherwise: an assertion, which ICU does not repeat, or a counted repetition with a bound after another
     * repetition. Rust repeats a repetition: `a{2}{3}` is `(?:a{2}){3}`, which Java reads as `a{2}` and an empty
     * repetition. Returns false for a repetition without a bound after another one, such as `a*+` or `a{2}{3,}`,
     * which the translation rejects.
     */
    private fun groupRepeated(char: Char, repetition: Pair<String, Int>?): Boolean {
        val isBounded = repetition != null && !repetition.first.endsWith(",}")
        val groupStart = when {
            assertionStart >= 0 -> assertionStart
            afterQuantifier && isBounded -> atomStart
            else -> -1
        }
        if (groupStart >= 0) {
            @Suppress("UnsafeThirdPartyFunctionCall") // Safe: the group starts at an index of the output
            output.insert(groupStart, "(?:")
            output.append(')')
        }
        return !afterQuantifier || (char != '+' && (repetition == null || isBounded))
    }

    /** Copies an operator or a literal character, in the case-insensitive form of [caseInsensitiveForm] if any. */
    private fun copyCharacter(): Boolean {
        val form = if (scopes.isCaseInsensitive) caseInsensitiveForm(pattern[index]) else null
        return if (form == null) copy(1) else replace(form, 1)
    }

    /**
     * A token inside a character class. The class operators `&&`, `--` and `~~` go to [classOperator]. In
     * case-insensitive mode, a character that is not the end of a range also gets its [EXTRA_CASE_VARIANTS].
     */
    private fun classToken(): Boolean {
        val char = pattern[index]
        val asciiClass = ASCII_CLASS.matchAtOrNull(pattern, index)
        val asciiText = asciiClass?.let { asciiClassText(it) }
        val operator = CLASS_OPERATORS.firstOrNull { pattern.startsWith(it, index) }
        val isValid = when {
            // Rust reads a `[` that ends a range as a literal, not a nested class: `[A-[]` is a range from `A` to `[`.
            classCharacters.isRangePending && char == '[' -> replace("\\[", 1).also { classCharacters.text('['.code) }
            // In extended mode, Rust reads a `]` after white space as the end of a range, if `-` started one.
            classCharacters.isRangePending && char == ']' -> replace("\\]", 1).also { classCharacters.text(']'.code) }
            operator != null && !classCharacters.isRangePending -> classOperator(operator)
            asciiClass != null && asciiText != null -> replace(asciiText, asciiClass.value.length)
            pattern[index] == '[' -> openClass()
            pattern[index] == ']' -> closeClass()
            else -> {
                // A character outside the BMP is one character of the class, also as a range end.
                @Suppress("UnsafeThirdPartyFunctionCall") // Safe: index is an index of the pattern
                val codePoint = Character.codePointAt(pattern, index)
                val length = Character.charCount(codePoint)
                val isRangeEnd = classCharacters.isRangePending
                // Rust reads a `-` before `]` or `-` as a literal, as its `peek_space` finds them.
                val next = RustLexer.peekSpace(pattern, index + length, scopes.isExtended)
                val text = classCharacters.text(codePoint, isLast = next == ']' || next == '-')
                if (scopes.isCaseInsensitive && !isRangeEnd) output.append(extraCaseVariants(codePoint))
                if (text == null) copy(length) else replace(text, length)
            }
        }
        if (asciiClass != null) classCharacters.addSet(isEscape = false)
        return isValid
    }

    /** Closes a character class, and writes the result of its class operators if it has any. */
    private fun closeClass(): Boolean {
        val isValid = classOperations[classDepth]?.close(output, copyLimit) != false
        classDepth--
        if (classDepth > 0) classCharacters.closeNested()
        copy(1)
        // ICU reads a class that has one character after case folding as literal text, which it folds fully.
        if (classDepth == 0 && scopes.isCaseInsensitive && classCharacters.isLetterWithoutSimpleVariant()) {
            @Suppress("UnsafeThirdPartyFunctionCall") // Safe: the class starts at an index of the output
            output.insert(classCharacters.start, "(?-i:")
            output.append(')')
        }
        return isValid
    }

    /**
     * Reads the class operator [operator]: intersection `&&`, difference `--` or symmetric difference `~~`. Rust
     * applies them from left to right, after the unions between them, and reads an empty operand as the empty set.
     * Java has only `&&`, so the operands become nested classes ([RustClassOperation]).
     */
    private fun classOperator(operator: String): Boolean {
        val isValid = classOperations[classDepth]?.addOperator(operator, output, copyLimit) != false
        classCharacters.addSet(isEscape = false)
        index += operator.length
        return isValid
    }

    /** Opens a character class. A `]` right after `[` or `[^` is a literal, as in Rust. */
    private fun openClass(): Boolean {
        classCharacters.open(output.length, isNested = classDepth > 0)
        classDepth++
        copy(1)
        // In extended mode, Rust skips white space and comments after `[` and after `^`.
        index = RustLexer.skipSpace(pattern, index, scopes.isExtended)
        if (pattern.startsWith("^", index)) {
            classCharacters.endList()
            copy(1)
            index = RustLexer.skipSpace(pattern, index, scopes.isExtended)
        }
        classOperations[classDepth] = RustClassOperation(output.length)
        // Rust reads the hyphens at the start of a class as literals, and a `]` after none of them as a literal too.
        val hyphenStart = index
        while (pattern.startsWith("-", index)) {
            classCharacters.addLeading('-'.code)
            replace("\\-", 1)
            index = RustLexer.skipSpace(pattern, index, scopes.isExtended)
        }
        when {
            index == hyphenStart && pattern.startsWith("]", index) -> {
                classCharacters.addLeading(']'.code)
                copy(1)
            }
            // ICU reads `[:` as the start of a POSIX class, which Rust does not have outside `[[:alpha:]]`.
            pattern.startsWith(":", index) -> replace("\\:", 1).also { classCharacters.add(':'.code) }
        }
        return true
    }

    /**
     * Copies an escape. As in Rust, only an ASCII character can be escaped, and an escape of an ASCII letter or digit
     * that Rust does not define is invalid. `\v` is the vertical tab, `\s` and `\S` are the Unicode `White_Space`
     * property and its complement, and the word boundaries `\<`, `\>` and `\b{start}` of Rust become look-around,
     * which `\w` defines as in Rust.
     */
    private fun escape(): Boolean {
        val next = pattern.getOrNull(index + 1)
        val start = output.length
        val isInClass = classDepth > 0
        afterQuantifier = false
        afterDirective = false
        when {
            !isInClass || next == null || next in HEX_ESCAPES -> Unit
            next in SET_ESCAPES -> classCharacters.addSet(isEscape = true)
            else -> {
                classCharacters.add(ESCAPED_CHARACTER)
                classCharacters.endList()
            }
        }
        val isValid = when {
            next == null -> copy(1)
            next in ARGUMENT_ESCAPES -> escapeWithArgument(next)
            next == 'b' && !isInClass -> RustSyntax.specialWordBoundary(pattern, index + 2, scopes.isExtended)
                ?.let { (text, end) -> text != null && replace(text, end - index) }
                ?: replace(WORD_BOUNDARY, 2)
            else -> escapeText(next, isInClass)?.let { replace(it, 2) } ?: false
        }
        assertionStart = if (!isInClass && next != null && next in ASSERTION_ESCAPES) start else -1
        return isValid
    }

    /**
     * Reads `\p`, `\P`, `\x`, `\u` or `\U` with its argument, as Rust reads it ([RustLexer.readArgument]), and writes
     * it in the form that Java and ICU read the same way: `\p{L}` ([property]) and `\x{41}` ([hexText]). A hexadecimal
     * escape must give a Unicode scalar value, as in Rust.
     */
    private fun escapeWithArgument(letter: Char): Boolean {
        val argument = RustLexer.readArgument(pattern, index + 1, RustLexer.argumentLength(letter), scopes.isExtended)
        val codePoint = if (letter in HEX_ESCAPES) argument?.let { RustLexer.hexValue(it.first) } else null
        val isRangeEnd = classCharacters.isRangePending
        if (codePoint != null && classDepth > 0) classCharacters.add(codePoint)
        val text = when {
            argument == null -> null
            letter !in HEX_ESCAPES -> property(letter, argument.first, isJvm)
            codePoint == null -> null
            else -> hexText(codePoint, isRangeEnd)
        }
        return text != null && argument != null && replace(text, argument.second - index)
    }

    /**
     * How the hexadecimal escape of [codePoint] is written. In case-insensitive mode, it becomes the
     * [caseInsensitiveForm] of its character outside a class, if it has one, and gets its [EXTRA_CASE_VARIANTS] in a
     * class, unless it ends a range ([isRangeEnd]).
     */
    private fun hexText(codePoint: Int, isRangeEnd: Boolean): String {
        val escape = "\\x{${Integer.toHexString(codePoint)}}"
        return when {
            !scopes.isCaseInsensitive -> escape
            classDepth > 0 -> if (isRangeEnd) escape else extraCaseVariants(codePoint) + escape
            codePoint > MAX_BMP -> escape
            else -> caseInsensitiveForm(codePoint.toChar()) ?: escape
        }
    }

    /**
     * Copies a group opening, and rejects look-around and atomic groups. In extended mode, Rust skips white space and
     * comments between `(` and `?`, and nowhere else in the opening. A named group becomes a non-capturing group, and
     * is invalid if Rust rejects its name or the pattern already has it. Flags go to [flagGroup].
     */
    private fun group(): Boolean {
        val start = RustLexer.skipSpace(pattern, index + 1, scopes.isExtended)
        val namedGroup = NAMED_GROUP.matchAtOrNull(pattern, start)
        return when {
            REJECTED_GROUPS.any { pattern.startsWith(it, start) } -> false
            namedGroup != null -> {
                val name = namedGroup.groupValues[1]
                scopes.open(outputIndex = output.length)
                isCaptureName(name) && captureNames.add(name) &&
                    replace("(?:", start + namedGroup.value.length - index)
            }
            pattern.startsWith("?", start) -> flagGroup(start + 1)
            else -> {
                scopes.open(outputIndex = output.length)
                replace("(", start - index)
            }
        }
    }

    /**
     * A flag directive `(?flags)`, which changes the current group, or a group with flags `(?flags:`, whose flags
     * start at [flagsStart]. The flags must be valid for Rust ([RustSyntax.readFlags]). `(?-u)` and `R` have no
     * translation, so they are invalid. The `i` flag decides how a later literal is written, the `m` flag how a later
     * `$` is written, and the `x` flag whether white space and comments are part of the pattern.
     */
    private fun flagGroup(flagsStart: Int): Boolean {
        val letters = RustSyntax.readFlags(pattern, flagsStart)
        val end = letters?.let { pattern.getOrNull(flagsStart + it.length) }
        val disabled = letters?.substringAfter('-', "").orEmpty()
        val isValid = letters != null && end != null && !letters.contains('R') && !disabled.contains('u')
        if (isValid) {
            val isCaseInsensitive = isFlagOn('i', letters, disabled, scopes.isCaseInsensitive)
            val isMultiline = isFlagOn('m', letters, disabled, scopes.isMultiline)
            val isExtended = isFlagOn('x', letters, disabled, scopes.isExtended)
            if (end == ':') {
                scopes.open(output.length, isCaseInsensitive, isMultiline, isExtended)
            } else {
                scopes.set(isCaseInsensitive, isMultiline, isExtended)
                afterDirective = true
            }
            replace(flagsText(letters, end.toString()), flagsStart + letters.length + 1 - index)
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

        // Look-ahead, look-behind, atomic groups and comment groups, which the Rust regex crate rejects, after the `(`
        // of a group.
        val REJECTED_GROUPS = listOf("?=", "?!", "?<=", "?<!", "?>", "?#")

        // The word boundaries of Rust, as look-around with `\w`. `\<` and `\>` are a word character only after or only
        // before the position, `\b` either of them, and `\B` neither.
        const val WORD_BOUNDARY = "(?:$WORD_START|$WORD_END)"
        const val NOT_WORD_BOUNDARY = "(?:$WORD_BEFORE(?=\\w)|$NO_WORD_BEFORE(?!\\w))"

        // The class operators of Rust: intersection, difference and symmetric difference.
        val CLASS_OPERATORS = listOf("&&", "--", "~~")

        // The escapes that are classes of several characters, which cannot end a range.
        const val SET_ESCAPES = "dDwWsSpP"

        // Stands for an escaped character in a class, which is not one of the letters that the class reader looks for.
        const val ESCAPED_CHARACTER = -1

        // The escapes that are assertions outside a class, which Rust can repeat.
        const val ASSERTION_ESCAPES = "AzbB<>"
        const val MAX_ASCII = 0x7F

        // The escapes that take an argument: a Unicode property, its negation, and the three hexadecimal escapes.
        const val ARGUMENT_ESCAPES = "pPxuU"
        const val HEX_ESCAPES = "xuU"

        // The ASCII letters that start an escape in Rust (`parse_escape` of regex-syntax 0.8). No digit does: octal
        // escapes are off and backreferences are not supported. In a class, the assertions `\A`, `\z`, `\b` and `\B`
        // are invalid too.
        const val ESCAPE_LETTERS = "aftnrvAzbBxuUpPdswDSW"
        const val CLASS_ESCAPE_LETTERS = "aftnrvxuUpPdswDSW"

        // `x` is removed because the translation handles extended mode itself.
        const val REMOVED_FLAGS = "uUx"

        // A named group, in both spellings of Rust, after its `(`. The name ends at the first `>`, as in Rust.
        val NAMED_GROUP = Regex("\\?P?<([^>]*)>")

        // The general categories of numbers, which Rust's `char::is_numeric` accepts: Nd, Nl and No.
        val NUMBER_CATEGORIES = setOf(
            Character.DECIMAL_DIGIT_NUMBER.toInt(),
            Character.LETTER_NUMBER.toInt(),
            Character.OTHER_NUMBER.toInt()
        )

        val ASCII_CLASS = Regex("\\[:(\\^?)([a-z]+):]")

        /**
         * How a literal [char] is written in case-insensitive mode, or null when it has no case: a class of the
         * letter and its [EXTRA_CASE_VARIANTS], which ICU folds with simple case folding, or a case-sensitive group
         * for a letter of [NO_SIMPLE_CASE_VARIANT], as ICU reads its class as literal text.
         */
        fun caseInsensitiveForm(char: Char): String? = when {
            char in NO_SIMPLE_CASE_VARIANT -> "(?-i:$char)"
            char.isLowerCase() || char.isUpperCase() || char.isTitleCase() -> "[$char${extraCaseVariants(char.code)}]"
            else -> null
        }

        /** The letters of [EXTRA_CASE_VARIANTS] for [codePoint], or an empty string. */
        fun extraCaseVariants(codePoint: Int): String =
            codePoint.takeIf { it <= MAX_BMP }?.let { EXTRA_CASE_VARIANTS[it.toChar()] }.orEmpty()

        /**
         * Writes the Unicode property escape `\p{argument}` or `\P{argument}` ([letter]) of Rust. Rust writes a
         * property and its value as `name=value`, `name:value` or `name!=value`, the negation. Java and ICU read only
         * `=`, so `:` becomes `=`, and `!=` becomes `=` in the other escape. On the JVM ([isJvm]), a script name
         * without a property, such as `\p{Greek}`, gets the `sc=` property, which java.util.regex needs: Android's ICU
         * engine reads the name itself.
         */
        @SuppressLint("NewApi") // Character.UnicodeScript (API 24) is read only on the JVM, which always has it
        fun property(letter: Char, argument: String, isJvm: Boolean): String {
            val negation = argument.indexOf("!=")
            val separator = argument.indexOfFirst { it == ':' || it == '=' }

            @Suppress("UnsafeThirdPartyFunctionCall") // Safe: the separators are at indexes of the argument
            val name = when {
                negation >= 0 -> argument.replaceRange(negation, negation + 2, "=")
                separator >= 0 -> argument.replaceRange(separator, separator + 1, "=")
                else -> argument
            }
            val isScript = isJvm && separator < 0 && try {
                Character.UnicodeScript.forName(argument)
                true
            } catch (_: IllegalArgumentException) {
                false
            }
            return when {
                negation >= 0 -> "\\${if (letter == 'p') 'P' else 'p'}{$name}"
                isScript -> "\\$letter{sc=$name}"
                else -> "\\$letter{$name}"
            }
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

        /**
         * The translation of the escape of [char] that takes no argument, or null when Rust rejects it: an escape of a
         * character that is not ASCII, or of an ASCII letter or digit that Rust does not define ([isUndefinedEscape]).
         * The word boundaries become look-around with `\w`, which Java and ICU define as Rust does: ICU's own `\b`
         * skips combining marks.
         */
        fun escapeText(char: Char, isInClass: Boolean): String? = when {
            char.code > MAX_ASCII || isUndefinedEscape(char, isInClass) -> null
            (char == '<' || char == '>') && isInClass -> null
            char == '<' -> WORD_START
            char == '>' -> WORD_END
            char == 'B' && !isInClass -> NOT_WORD_BOUNDARY
            char == 'v' -> "\\x0B"
            char == 's' || char == 'S' -> whiteSpace(isNegated = char == 'S', isInClass = isInClass)
            else -> "\\$char"
        }

        /** The ranges of the ASCII class of [match], such as `[:alpha:]` or `[:^digit:]`, or null for another name. */
        fun asciiClassText(match: MatchResult): String? = ASCII_CLASSES[match.groupValues[2]]?.let { ranges ->
            if (match.groupValues[1].isEmpty()) ranges else "[^$ranges]"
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

// The letters whose full case folding has several characters and whose simple case folding, which Rust uses,
// has no other letter: the characters of CaseFolding.txt (Unicode 15) with an F mapping and no C or S mapping
// to or from them. `ﬀ` folds fully to `ff`, and simply only to itself.
private const val NO_SIMPLE_CASE_VARIANT = "\u0130\u0149\u01F0\u0587\u1E96\u1E97\u1E98\u1E99\u1E9A\u1F50\u1F52" +
    "\u1F54\u1F56\u1FB2\u1FB4\u1FB6\u1FB7\u1FC2\u1FC4\u1FC6\u1FC7\u1FD2\u1FD6\u1FD7\u1FE2\u1FE4\u1FE6\u1FE7" +
    "\u1FF2\u1FF4\u1FF6\u1FF7\uFB00\uFB01\uFB02\uFB03\uFB04\uFB13\uFB14\uFB15\uFB16\uFB17"

// The letters that simple case folding, which Rust uses, makes equal, but that one of the engines does not match in
// case-insensitive mode:
// - `ß` and `ẞ` (`1E9E; S; 00DF` in CaseFolding.txt): java.util.regex reads a class member below U+0100 from a table
//   of 256 entries, so `(?i)[ß]` misses `ẞ`.
// - `ﬅ` and `ﬆ` (`FB05; S; FB06`, new in Unicode 16): Java 21 and ICU before version 76 have older Unicode data.
// Each letter is written with the other one: `(?i)ß` becomes `[ßẞ]`.
private val EXTRA_CASE_VARIANTS = mapOf('ß' to "ẞ", 'ẞ' to "ß", 'ﬅ' to "ﬆ", 'ﬆ' to "ﬅ")

private const val MAX_BMP = 0xFFFF

// Whether the character before the position is a word character, as look-behind. Java measures a look-behind in UTF-16
// units and counts `\w` as one, so `(?<=\w)` misses a word character outside the BMP, such as `𝐀`. The second
// alternative, `\w\w`, makes the look-behind also start two units back, where `\w` reads the whole character.
private const val WORD_BEFORE = "(?<=\\w|\\w\\w)"
private const val NO_WORD_BEFORE = "(?<!\\w|\\w\\w)"
private const val WORD_START = "$NO_WORD_BEFORE(?=\\w)"
private const val WORD_END = "$WORD_BEFORE(?!\\w)"

// The empty set, for an empty operand of a class operator.
private const val EMPTY_SET = "[^\\x{0}-\\x{10FFFF}]"

/**
 * The class operators of one class, whose operands start at [contentStart] in the output, after its `[` or `[^`.
 * Rust applies them from left to right, after the unions between them. The operands before the last operator are
 * already one set, which Java and ICU read as nested classes: `A && B` is `[[A]&&[B]]`, `A -- B` is `[[A]&&[^[B]]]`,
 * and `A ~~ B` is `[[[A]&&[^[B]]][[B]&&[^[A]]]]`.
 */
private class RustClassOperation(private val contentStart: Int) {

    private var set: String? = null
    private var operator: String? = null

    /**
     * Ends the operand before [nextOperator], and folds it into the set. Returns false when a `~~` would copy more
     * than [copyLimit] allows.
     */
    fun addOperator(nextOperator: String, output: StringBuilder, copyLimit: RustCopyLimit): Boolean {
        val isValid = foldOperand(output, copyLimit)
        operator = nextOperator
        return isValid
    }

    /** Writes the set in place of the operands, if the class has an operator, at the `]` of the class. */
    fun close(output: StringBuilder, copyLimit: RustCopyLimit): Boolean {
        if (operator == null) return true
        val isValid = foldOperand(output, copyLimit)
        output.append(set)
        return isValid
    }

    @Suppress("UnsafeThirdPartyFunctionCall") // Safe: the operands start at an index of the output
    private fun foldOperand(output: StringBuilder, copyLimit: RustCopyLimit): Boolean {
        val text = output.substring(contentStart)
        output.setLength(contentStart)
        // In brackets, a leading literal `^` would negate the operand, and a leading `:` would start an ICU POSIX
        // class, so they are escaped.
        val operand = when {
            text.isEmpty() -> EMPTY_SET
            text.startsWith('^') || text.startsWith(':') -> "[\\$text]"
            else -> "[$text]"
        }
        val left = set
        var isValid = true
        set = when (operator) {
            null -> operand
            "&&" -> "[$left&&$operand]"
            "--" -> "[$left&&[^$operand]]"
            else -> {
                isValid = copyLimit.take((left?.length ?: 0) + operand.length)
                if (isValid) "[[$left&&[^$operand]][$operand&&[^$left]]]" else EMPTY_SET
            }
        }
        return isValid
    }
}

/**
 * The characters that the `~~` operators of one pattern copy. `A ~~ B` becomes `[[A&&[^B]][B&&[^A]]]`, which writes
 * `A` and `B` twice, and `A` holds the earlier operators of the class, so each `~~` can double the text. Rust has no
 * such limit: it computes the sets. [MAX_COPY] is far above what a class with a few `~~` copies, and is the same as
 * on iOS.
 */
private class RustCopyLimit {

    private var copied = 0

    /** Counts [count] more characters, or returns false when the pattern would copy more than [MAX_COPY]. */
    fun take(count: Int): Boolean {
        // The copied total never passes the limit, so the subtraction cannot overflow.
        val isAllowed = count <= MAX_COPY - copied
        if (isAllowed) copied += count
        return isAllowed
    }

    private companion object {
        const val MAX_COPY = 4_096
    }
}

/**
 * The characters of the outermost class that the scanner reads, while the class is a list of characters, nested lists
 * and ranges of one character included. A negation, another range, an operator, or an escape other than a hexadecimal
 * one ends the list: the class then has more than one character, or is not checked.
 */
private class RustClassCharacters {

    /** Where the `[` of the outermost class starts in the output. */
    var start: Int = 0
        private set

    /** False once a range has a class as an end, which Rust rejects, as in `[\\d-z]` or `[a-[:alpha:]]`. */
    var isValid: Boolean = true
        private set

    private val characters = HashSet<Int>()
    private var isList = false
    private var last: Int? = null
    private var rangeStart: Int? = null
    private var isAfterSet = false

    /** Starts the outermost class at [outputIndex], or a nested class when [isNested]. */
    fun open(outputIndex: Int, isNested: Boolean) {
        if (!isNested) {
            start = outputIndex
            characters.clear()
            isList = true
        } else if (rangeStart != null) {
            isValid = false
        }
        last = null
        rangeStart = null
        isAfterSet = false
    }

    /** Ends a nested class, which cannot end a range: a `-` after it is a literal, as in Rust. */
    fun closeNested() {
        last = null
        isAfterSet = false
    }

    /**
     * Adds a class of several characters, which cannot end a range. A `-` after an escape such as `\\d` or `\\p{L}`
     * ([isEscape]) starts an invalid range, and a `-` after an ASCII class such as `[:alpha:]` is a literal, as in
     * Rust.
     */
    fun addSet(isEscape: Boolean) {
        if (rangeStart != null) isValid = false
        isList = false
        last = null
        rangeStart = null
        isAfterSet = isEscape
    }

    /** The class is not a list of characters. */
    fun endList() {
        isList = false
    }

    /** Whether a `-` started a range, which the next character ends. */
    val isRangePending: Boolean
        get() = rangeStart != null

    /**
     * Reads a character of the class, [codePoint]: a literal or the `-` of a range. Returns how it is written, or null
     * when it is copied. A `-` is a range between two characters, and a literal at the start of the class or before a
     * `]` or a `-` ([isLast]), as in Rust. A literal `-` is escaped, as ICU reads a `-` between two sets as a
     * difference.
     */
    fun text(codePoint: Int, isLast: Boolean = false): String? {
        val isHyphen = codePoint == '-'.code
        val canStartRange = last != null && !isAfterSet
        val isRange = isHyphen && canStartRange && !isLast
        when {
            isHyphen && isAfterSet && !isLast -> isValid = false
            isRange -> rangeStart = last
            else -> add(codePoint)
        }
        if (!isHyphen) isAfterSet = false
        return if (isHyphen && !isRange) "\\-" else null
    }

    /** Adds [codePoint] that starts the class, a `]` or a `-`, which Rust does not read as the start of a range. */
    fun addLeading(codePoint: Int) {
        add(codePoint)
        last = null
    }

    /** Adds [codePoint], as a character or as the end of a range. A range of several characters ends the list. */
    fun add(codePoint: Int) {
        val from = rangeStart
        if (from != null && from != codePoint) isList = false
        // A range must not end before it starts. Java and ICU check the ranges of escaped characters themselves.
        if (from != null && codePoint >= 0 && from > codePoint) isValid = false
        characters.add(codePoint)
        last = if (from == null) codePoint else null
        rangeStart = null
        isAfterSet = false
    }

    /** Whether the class is a list of one letter of [NO_SIMPLE_CASE_VARIANT], such as `[ﬀ]`. */
    fun isLetterWithoutSimpleVariant(): Boolean {
        val only = characters.singleOrNull()?.takeIf { it <= MAX_BMP }?.toChar()
        return isList && only != null && only in NO_SIMPLE_CASE_VARIANT
    }
}

/** The lexical rules of the Rust regex crate (`regex-syntax` 0.8): white space, comments and escape arguments. */
private object RustLexer {

    // The characters of the Unicode White_Space property, which Rust ignores in extended mode.
    const val SPACES = "\t\n\u000B\u000C\r \u0085\u00A0\u1680\u2000\u2001\u2002\u2003\u2004\u2005\u2006" +
        "\u2007\u2008\u2009\u200A\u2028\u2029\u202F\u205F\u3000"

    private const val HEX_DIGITS = "0123456789abcdef"
    private const val HEX_RADIX = 16
    private const val MAX_CODE_POINT = 0x10FFFF
    private const val X_DIGITS = 2
    private const val SHORT_U_DIGITS = 4
    private const val LONG_U_DIGITS = 8
    private const val MIN_SURROGATE = 0xD800
    private const val MAX_SURROGATE = 0xDFFF

    /** The length of the `#` comment of extended mode at [index], up to the end of its line. */
    fun commentLength(pattern: String, index: Int): Int {
        val lineEnd = pattern.indexOf('\n', startIndex = index)
        return if (lineEnd < 0) pattern.length - index else lineEnd + 1 - index
    }

    /** The number of characters that Rust reads after `\x`, `\u`, `\U`, `\p` or `\P` without a brace. */
    fun argumentLength(letter: Char): Int = when (letter) {
        'x' -> X_DIGITS
        'u' -> SHORT_U_DIGITS
        'U' -> LONG_U_DIGITS
        else -> 1
    }

    /**
     * Reads the argument of the escape whose letter is at [letterIndex], as Rust's `parse_hex` and
     * `parse_unicode_class` read it: the text between braces, or the next [length] characters. In extended mode,
     * white space and comments may come before and between those characters, and are not part of the argument.
     * Returns the argument and the index after it, or null when the pattern ends first.
     */
    fun readArgument(pattern: String, letterIndex: Int, length: Int, isExtended: Boolean): Pair<String, Int>? {
        var offset = skipSpace(pattern, letterIndex + 1, isExtended)
        val isBraced = pattern.getOrNull(offset) == '{'
        if (isBraced) offset = skipSpace(pattern, offset + 1, isExtended)
        val argument = StringBuilder()
        while (offset < pattern.length && if (isBraced) pattern[offset] != '}' else argument.length < length) {
            argument.append(pattern[offset])
            offset = skipSpace(pattern, offset + 1, isExtended)
        }
        val isComplete = if (isBraced) offset < pattern.length else argument.length == length
        return if (isComplete) argument.toString() to (if (isBraced) offset + 1 else offset) else null
    }

    /**
     * The Unicode scalar value of the hexadecimal [digits], or null when one is not a hexadecimal digit, there is
     * none, or the value is a surrogate or above U+10FFFF, as Rust's `char::from_u32` rejects them. Leading zeros
     * are allowed, as in Rust.
     */
    fun hexValue(digits: String): Int? {
        var value = if (digits.isEmpty()) -1 else 0
        for (char in digits) {
            val digit = HEX_DIGITS.indexOf(char, ignoreCase = true)
            value = if (digit < 0 || value < 0) -1 else value * HEX_RADIX + digit
            if (value > MAX_CODE_POINT) value = -1
        }
        return value.takeIf { it >= 0 && it !in MIN_SURROGATE..MAX_SURROGATE }
    }

    /**
     * The character at or after [index], as Rust's `peek_space` finds the next one: in extended mode, it skips white
     * space and the `#` that starts a comment, but stops at any other character, also in the comment. Null at the end.
     */
    fun peekSpace(pattern: String, index: Int, isExtended: Boolean): Char? {
        var offset = index
        var isInComment = false
        while (isExtended && offset < pattern.length) {
            val char = pattern[offset]
            if (char !in SPACES && (char != '#' || isInComment)) break
            if (char == '#') isInComment = true
            offset++
        }
        return pattern.getOrNull(offset)
    }

    /** The first index at or after [index] that is not white space or a comment of extended mode. */
    fun skipSpace(pattern: String, index: Int, isExtended: Boolean): Int {
        var offset = index
        while (isExtended && offset < pattern.length && isSpaceOrComment(pattern[offset])) {
            offset += if (pattern[offset] == '#') commentLength(pattern, offset) else 1
        }
        return offset
    }

    private fun isSpaceOrComment(char: Char): Boolean = char in SPACES || char == '#'
}

/** The parts of the Rust regex syntax (`regex-syntax` 0.8) that the scanner reads before it translates them. */
private object RustSyntax {

    private const val FLAGS = "imsUuRx"
    private const val FLAGS_END = ":)"
    private const val SPECIAL_BOUNDARY_CHARACTERS = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ-"
    private const val MAX_COUNT = Int.MAX_VALUE.toLong()
    private const val DECIMAL_RADIX = 10

    // The special word boundaries of Rust, as look-around with `\w`, which Java and ICU define as Rust does.
    private val SPECIAL_BOUNDARIES = mapOf(
        "start" to WORD_START,
        "end" to WORD_END,
        "start-half" to NO_WORD_BEFORE,
        "end-half" to "(?!\\w)"
    )

    /**
     * Reads the counted repetition at [index], `{n}`, `{n,}` or `{n,m}`, as Rust's `parse_counted_repetition` reads
     * it: white space may come before and after each number, and in extended mode also between its digits. Returns
     * the repetition without white space, and the index after it, or null when it is invalid, as Rust then rejects
     * the pattern.
     */
    fun readRepetition(pattern: String, index: Int, isExtended: Boolean): Pair<String, Int>? {
        val min = readDecimal(pattern, RustLexer.skipSpace(pattern, index + 1, isExtended), isExtended)
        val afterMin = min?.second ?: pattern.length
        val hasMax = pattern.getOrNull(afterMin) == ','
        val maxStart = RustLexer.skipSpace(pattern, afterMin + 1, isExtended)
        val max = if (hasMax && pattern.getOrNull(maxStart) != '}') readDecimal(pattern, maxStart, isExtended) else null
        val end = when {
            !hasMax -> afterMin
            max == null -> maxStart
            else -> max.second
        }
        val isOrdered = max == null || (min != null && max.first >= min.first)
        val isValid = min != null && pattern.getOrNull(end) == '}' && isOrdered
        val text = when {
            !hasMax -> "{${min?.first}}"
            max == null -> "{${min?.first},}"
            else -> "{${min?.first},${max.first}}"
        }
        return if (isValid) text to end + 1 else null
    }

    /**
     * Reads a decimal number at [index], as Rust's `parse_decimal` reads it: white space before and after it is
     * skipped, and in extended mode also between its digits. Returns the number and the index after the white space
     * that follows it, or null when there is no digit or the number is larger than a repetition can be.
     */
    private fun readDecimal(pattern: String, index: Int, isExtended: Boolean): Pair<Long, Int>? {
        var offset = skipWhiteSpace(pattern, index)
        var value = 0L
        var digits = 0
        while (offset < pattern.length && pattern[offset] in '0'..'9' && value <= MAX_COUNT) {
            value = value * DECIMAL_RADIX + (pattern[offset] - '0')
            digits++
            offset = RustLexer.skipSpace(pattern, offset + 1, isExtended)
        }
        offset = skipWhiteSpace(pattern, offset)
        return if (digits > 0 && value <= MAX_COUNT) value to offset else null
    }

    /** The first index at or after [index] that is not Unicode white space, which Rust skips around a number. */
    private fun skipWhiteSpace(pattern: String, index: Int): Int {
        var offset = index
        while (offset < pattern.length && pattern[offset] in RustLexer.SPACES) offset++
        return offset
    }

    /**
     * Reads the flags at [index], up to the `:` or `)` that ends them, as Rust's `parse_flags` reads them. Returns
     * the flags, or null when one is unknown or repeated, the negation `-` is repeated or ends them, the pattern ends
     * first, or a directive `(?)` has none.
     */
    fun readFlags(pattern: String, index: Int): String? {
        var offset = index
        val seen = HashSet<Char>()
        var isValid = true
        while (isValid && offset < pattern.length && pattern[offset] !in FLAGS_END) {
            val char = pattern[offset]
            isValid = (char in FLAGS || char == '-') && seen.add(char)
            offset++
        }
        @Suppress("UnsafeThirdPartyFunctionCall") // Safe: index <= offset <= pattern.length
        val flags = pattern.substring(index, offset)
        val end = pattern.getOrNull(offset)
        val isComplete = isValid && end != null && !flags.endsWith('-')
        return if (isComplete && (flags.isNotEmpty() || end == ':')) flags else null
    }

    /**
     * Reads the special word boundary whose `{` is at [index], after `\b`, as Rust's
     * `maybe_parse_special_word_boundary` reads it. Returns null when it is not one: the brace then starts a
     * repetition of `\b`. Otherwise returns its look-around, or null when its name is unknown, and the index after it.
     */
    fun specialWordBoundary(pattern: String, index: Int, isExtended: Boolean): Pair<String?, Int>? {
        val nameStart = RustLexer.skipSpace(pattern, index + 1, isExtended)
        val first = pattern.getOrNull(nameStart)
        val isSpecial = pattern.getOrNull(index) == '{' && first != null && first in SPECIAL_BOUNDARY_CHARACTERS
        var offset = nameStart
        val name = StringBuilder()
        while (isSpecial && offset < pattern.length && pattern[offset] in SPECIAL_BOUNDARY_CHARACTERS) {
            name.append(pattern[offset])
            offset = RustLexer.skipSpace(pattern, offset + 1, isExtended)
        }
        val boundary = if (pattern.getOrNull(offset) == '}') SPECIAL_BOUNDARIES[name.toString()] else null
        return if (isSpecial) boundary to offset + 1 else null
    }
}

/**
 * The case-insensitive, multi-line and extended flags of each open group, with the whole pattern at depth 0, and where
 * each group starts in the output. A flag directive such as `(?m)` changes the innermost group until it closes, in
 * Rust and in Java.
 */
private class RustFlagScopes(maxDepth: Int) {

    // The flags of each open group as bits, and where it starts in the output, with the whole pattern at depth 0. A
    // group needs at least one character, so the depth stays within the pattern's length.
    private val flagsAt = IntArray(maxDepth + 1)
    private val startAt = IntArray(maxDepth + 1)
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

    /**
     * Opens a group that starts at [outputIndex], with the flags of the enclosing group unless the arguments say
     * otherwise.
     */
    fun open(
        outputIndex: Int,
        isCaseInsensitive: Boolean = this.isCaseInsensitive,
        isMultiline: Boolean = this.isMultiline,
        isExtended: Boolean = this.isExtended
    ) {
        depth++
        startAt[depth] = outputIndex
        set(isCaseInsensitive, isMultiline, isExtended)
    }

    /**
     * Closes the innermost group, and returns where it starts in the output. An unbalanced `)` is left for Java to
     * reject, and returns -1.
     */
    fun close(): Int {
        if (depth == 0) return -1
        depth--
        return startAt[depth + 1]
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
