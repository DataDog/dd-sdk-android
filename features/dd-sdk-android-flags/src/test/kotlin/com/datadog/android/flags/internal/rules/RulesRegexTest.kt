/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

/**
 * Regex conditions use the dialect of the Rust `regex` crate, like the server's evaluator. Whether a pattern matches
 * an input as in Rust is checked by the shared `regex` suite ([RulesRegexSystemTestDataTest]). These tests check how
 * [RulesRegex.translate] writes the patterns, and what the translation rejects that the shared suite cannot check: the
 * syntax that it rejects on purpose, syntax that only Android's ICU engine would accept, and the `~~` copy limit.
 */
internal class RulesRegexTest {

    @ParameterizedTest(name = "{0} becomes {1}")
    @CsvSource(
        delimiter = '|',
        value = [
            "^([[:alnum:]._%+-]+)@capture\\.example$|^([0-9A-Za-z._%+\\-]+)@capture\\.example\\z",
            "[[:^digit:]]|[[^0-9]]",
            "[^[:space:]]|[^\\t\\n\\x0B\\f\\r ]",
            "[[:punct:]]|[!-/:-@\\[-`{-~]",
            // ICU reads `[:` as a POSIX class, which Rust reads as a class of `:` and letters.
            "[:alnum:]|[\\:alnum:]",
            "[[:unknown:]]|[[\\:unknown:]]",
            "(?iu)abc|(?i)[a][b][c]",
            "(?U)a+|a+",
            "a$|a\\z",
            "(?m)a$|(?m)a$",
            "((?m)a$)b$|((?m)a$)b\\z",
            "(?m:a$)b$|(?m:a$)b\\z",
            "(?m)(?-m)a$|(?m)(?-m)a\\z",
            "(?im-s:a$)|(?im-s:[a]$)",
            "[$]\\$|[$]\\$",
            "a\\sb|a[" + WHITE_SPACE + "]b",
            "[^\\s]|[^" + WHITE_SPACE + "]",
            "(?i:abc)|(?i:[a][b][c])",
            // A named group becomes a non-capturing group: Java and ICU reject `_`, `.`, `[` and `]` in a name.
            "(?P<name>x)|(?:x)",
            "(?<name>x)|(?:x)",
            "(?P<user_id>a)b|(?:a)b",
            "(?<user.id[0]>a)|(?:a)",
            "(?<_>a)(?<é1>b)(?<Ⅻ½>c)|(?:a)(?:b)(?:c)",
            "(?<\uD835\uDC00>a)|(?:a)",
            "(?<a>x)(?<A>y)|(?:x)(?:y)",
            "(?<a>(?<b>x))|(?:(?:x))",
            "(?i)(?<a>x)y|(?i)(?:[x])[y]",
            "a\\vb|a\\x0Bb",
            "[]a]|[]a]",
            "a+?|a+?",
            "a{2,3}|a{2,3}",
            "[a+]+|[a+]+",
            // Android's ICU engine rejects a bare `}`, which Rust and Java read as a literal.
            "a}|a\\}",
            "a{2}}|a{2}\\}",
            "\\}|\\}",
            "[}]|[}]",
            // The closing brace of a braced escape is part of the escape.
            "\\p{L}+|\\p{L}+",
            "\\P{Lu}|\\P{Lu}",
            "\\x{4A}}|\\x{4a}\\}",
            "[\\p{L}}]|[\\p{L}}]",
            // The escapes that Rust defines, and escapes of other ASCII characters, stay as they are.
            "\\a\\f\\t\\n\\r\\A\\z|\\a\\f\\t\\n\\r\\A\\z",
            "[\\a\\f\\t\\n\\r\\d\\w\\D\\W]|[\\a\\f\\t\\n\\r\\d\\w\\D\\W]",
            "\\.\\+\\*\\#\\&\\~\\-|\\.\\+\\*\\#\\&\\~\\-",
            // In case-insensitive mode, a cased letter becomes a class of one letter: ICU folds the full case of
            // literal text, and Rust the simple case of each character. A class stays as it is. `ß` also gets `ẞ`,
            // which java.util.regex misses in a class.
            "(?i)straße|(?i)[s][t][r][a][ßẞ][e]",
            "(?i)ss|(?i)[s][s]",
            "ab(?i)c|ab(?i)[c]",
            "(?i)a(?-i)b|(?i)[a](?-i)b",
            "(?i:a)b|(?i:[a])b",
            "(?ix)s s|(?i)[s][s]",
            "(?i)[ßa-z]+|(?i)[ẞßa-z]+",
            "(?i)1-2|(?i)1-2",
            // Also when a hexadecimal escape writes the letter, but not the argument of an escape.
            "(?i)\\x{DF}\\xDF\\u00DF|(?i)[ßẞ][ßẞ][ßẞ]",
            "(?i)\\x2D\\x{1F600}|(?i)\\x{2d}\\x{1f600}",
            "(?i)\\pL\\p{Lu}|(?i)\\p{L}\\p{Lu}",
            "(?i)[\\x{DF}]|(?i)[ẞ\\x{df}]",
            // ICU reads a class that has one character after case folding as literal text, and Rust's simple case
            // folding leaves these letters alone, so they are case-sensitive.
            "(?i)ﬀ|(?i)(?-i:ﬀ)",
            "(?i)İ|(?i)(?-i:İ)",
            "(?i)\\x{FB00}|(?i)(?-i:ﬀ)",
            // Outside the BMP, the full case folding of a letter is its simple case folding.
            "(?i)\uD801\uDC00|(?i)\uD801\uDC00",
            // So is a class with only one of those letters, which ICU would read as literal text. A class with
            // another character, a range of several characters or a negation is a set, which ICU folds simply.
            "(?i)[ﬀ]|(?i)(?-i:[ﬀ])",
            "(?i)[\\x{FB00}]+|(?i)(?-i:[\\x{fb00}])+",
            "(?i)[ﬀﬀ]|(?i)(?-i:[ﬀﬀ])",
            "(?i)[ﬀ-ﬀ]|(?i)(?-i:[ﬀ-ﬀ])",
            "(?i)[[ﬀ]]|(?i)(?-i:[[ﬀ]])",
            "(?i)[ﬀa]|(?i)[ﬀa]",
            "(?i)[ﬀ-ﬁ]|(?i)[ﬀ-ﬁ]",
            "(?i)[^ﬀ]|(?i)[^ﬀ]",
            "[ﬀ]|[ﬀ]",
            // A hexadecimal escape is read as Rust reads it: exactly 2, 4 or 8 digits, or braced, with leading zeros,
            // and in extended mode with white space and comments between its parts. It is written as `\x{...}`.
            "\\x41\\u0041\\U00000041|\\x{41}\\x{41}\\x{41}",
            "\\x{41}\\u{41}\\U{41}\\x{000000041}|\\x{41}\\x{41}\\x{41}\\x{41}",
            "\\x{10FFFF}|\\x{10ffff}",
            "(?x)\\x 4 1 \\u 0041 \\x{ 4 1 }|\\x{41}\\x{41}\\x{41}",
            "[\\x41-\\x5A]|[\\x{41}-\\x{5a}]",
            // A counted repetition, with white space around its numbers, and in extended mode between its digits.
            "a{ 2 }b{2 , 3}c{2,}|a{2}b{2,3}c{2,}",
            "(?x)a{1 2}|a{12}",
            // In extended mode, white space between `(` and `?` of a group, and at the start of a class.
            "(?x)( ?:a)( b)|(?:a)(b)",
            "(?x)( ?i)ss|(?i)[s][s]",
            "(?x)[ ]$][ ^ ]$]|[]$][^]$]",
            // Hyphens at the start of a class are literals, as in Rust.
            "[--][^--a][-a]|[\\-\\-][^\\-\\-a][\\-a]",
            // An ASCII class or a nested class does not start a range: the `-` after it is a literal, escaped, as ICU
            // reads a `-` between two sets as a difference. A `[` that ends a range is a literal, and a leading `]`
            // does not start a range.
            "[[:digit:]-][[a]-z]|[0-9\\-][[a]\\-z]",
            "[A-[][]-[:]]|[A-\\[][]\\-[\\:]]",
            // A character outside the BMP is one character, also as the end of a range.
            "[x-\uD801\uDC4Fa]|[x-\uD801\uDC4Fa]",
            // An assertion that Rust repeats becomes a group, which ICU can repeat.
            "a$?|a(?:\\z)?",
            "\\A*^+a|(?:\\A)*(?:^)+a",
            // Escapes of other ASCII characters stay as they are.
            "\\%\\ [\\.-z]|\\%\\ [\\.-z]",
            // A Unicode class with one letter is written with braces, which ICU needs.
            "\\pL\\PN|\\p{L}\\P{N}",
            // Rust's `:` and `!=` in a property become `=`. On the JVM, a script name gets `sc=`.
            "\\p{sc:Greek}\\P{gc!=L}|\\p{sc=Greek}\\p{gc=L}",
            "\\p{Greek}\\p{L}|\\p{sc=Greek}\\p{L}",
            // The class operators become nested classes with `&&`, and an empty operand is the empty set.
            "[\\w--\\d]|[[[\\w]&&[^[\\d]]]]",
            "[a-c&&b]|[[[a-c]&&[b]]]",
            "[^a~~b]|[^[[[a]&&[^[b]]][[b]&&[^[a]]]]]",
            "[a&&]|[[[a]&&[^\\x{0}-\\x{10FFFF}]]]",
            // A leading `^` or `:` of an operand stays a literal: ICU reads `[^` as a negation and `[:` as a POSIX class.
            "[a&&^a]|[[[a]&&[\\^a]]]",
            "[a&&:lower:]|[[[a]&&[\\:lower:]]]",
            // A counted repetition with a bound repeats the repetition before it, as in Rust.
            "a{2}{3}|(?:a{2}){3}",
            "(ab)*{2}|(?:(ab)*){2}",
            "(?x)\\p {L} \\p{ L u }|\\p{L}\\p{Lu}"
        ]
    )
    fun `M rewrite the Rust syntax W translate()`(pattern: String, expected: String) {
        // When
        val translated = RulesRegex.translate(pattern)

        // Then
        assertThat(translated).isEqualTo(expected)
    }

    @ParameterizedTest(name = "{0} is rejected")
    @ValueSource(
        strings = [
            // Java reads `a*+` as possessive, and rejects `a**` and `a+*`: `*`, `+` or `{n,}` after a repetition is
            // invalid, also after white space in extended mode.
            "a*+",
            "a++",
            "a?+",
            "a{2}+",
            "a{2}{3,}",
            "(?x)a+ +",
            // ASCII mode and CRLF mode have no translation.
            "(?-u:\\w)",
            "(?i-u)a",
            "(?R)a$",
            "(?mR:a$)"
        ]
    )
    fun `M reject syntax that Rust accepts W compile() {rejected on purpose}`(pattern: String) {
        // When
        val compiled = RulesRegex.compile(pattern)

        // Then
        // The shared regex suite has Rust's results for these patterns, and skips Android for them.
        assertThat(compiled).isNull()
    }

    @ParameterizedTest(name = "{0} is rejected")
    @ValueSource(
        strings = [
            "[\\d-z]",
            "[a-\\d]",
            "[a-[:alpha:]]",
            "[a-[b]]",
            "(?#c)a",
            "\\é",
            "[\\<]",
            "(?ii)a",
            "(?i-)a",
            "(?w)a",
            "a(?u)*",
            "a(?x){1}",
            "\\x4g",
            "\\uD800",
            "(?x)( ?=a)a"
        ]
    )
    fun `M reject before compiling W translate() {syntax that Rust rejects and ICU accepts}`(pattern: String) {
        // When
        val translated = RulesRegex.translate(pattern)

        // Then
        // java.util.regex rejects some of these, but Android's ICU engine accepts them, so the translation must.
        assertThat(translated).isNull()
    }

    @Test
    fun `M reject a pattern W compile() {~~ copies more than the limit}`() {
        // Given
        // `A ~~ B` writes `A` and `B` twice, and `A` holds the earlier operators of the class. Rust accepts these
        // patterns. The limit counts every class of the pattern, as on iOS.
        fun symmetricDifference(count: Int) =
            List(count) { "a" }.joinToString(separator = "~~", prefix = "[", postfix = "]")

        // Then
        assertThat(RulesRegex.compile("^[[a~~b]~~[b~~c]]$")?.matcher("a")?.find()).isTrue()
        assertThat(RulesRegex.compile("^" + symmetricDifference(8) + "$")?.matcher("a")?.find()).isFalse()
        assertThat(RulesRegex.compile(symmetricDifference(12))).isNull()
        assertThat(RulesRegex.compile(symmetricDifference(8) + symmetricDifference(8))).isNull()
        // The text of 64 operands would not fit in memory, so the check must come before the copy.
        assertThat(RulesRegex.compile(symmetricDifference(64))).isNull()
    }

    @Test
    fun `M write word boundaries as look-around W translate()`() {
        // Given
        // `\b` and `\B` become look-around with `\w`, which Java and ICU define as Rust does. ICU's own `\b` skips
        // combining marks, and `|\w\w` lets Java's look-behind read a word character outside the BMP. A repeated
        // assertion becomes a group, which ICU can repeat. The CSV source of the test above cannot hold these
        // translations, which contain `|`.
        val cases = mapOf(
            "(?u)\\bmañana\\b" to WORD_BOUNDARY + "mañana" + WORD_BOUNDARY,
            "\\b\\B" to WORD_BOUNDARY + NOT_WORD_BOUNDARY,
            "\\b{2}" to "(?:$WORD_BOUNDARY){2}",
            "\\<a\\>" to WORD_START + "a" + WORD_END,
            "\\b{start}a\\b{end}" to WORD_START + "a" + WORD_END,
            "\\b{start-half}\\b{end-half}" to "$NO_WORD_BEFORE(?!\\w)",
            "(?x)\\b{ start }a" to WORD_START + "a"
        )

        // When
        val translated = cases.keys.associateWith { RulesRegex.translate(it) }

        // Then
        assertThat(translated).isEqualTo(cases)
    }

    @Test
    fun `M remove white space and comments W translate() {extended mode}`() {
        // Given
        // Rust ignores white space and `#` comments in extended mode, also in a class, but not escaped ones. The flag
        // can be scoped to a group, and turned off again.
        val cases = mapOf(
            "(?x)^yes$ # (?=ignored)\n" to "^yes\\z",
            "(?x)[a # ]\n b]" to "[ab]",
            "(?x)a\\ b\\#c" to "a\\ b\\#c",
            "(?x:a b)c d" to "(?:ab)c d",
            "(?x)a (?-x)b c" to "ab c",
            "(?ix)a b" to "(?i)[a][b]",
            "(?x)a{2} b" to "a{2}b",
            // Also inside an escape, between its letter and its digits, as Rust's parse_hex skips them.
            "(?x)\\x#comment\n41" to "\\x{41}"
        )

        // When
        val translated = cases.keys.associateWith { RulesRegex.translate(it) }

        // Then
        assertThat(translated).isEqualTo(cases)
    }

    private companion object {
        // The word boundaries, as RulesRegex writes them: look-around with `\w`.
        const val WORD_BEFORE = "(?<=\\w|\\w\\w)"
        const val NO_WORD_BEFORE = "(?<!\\w|\\w\\w)"
        const val WORD_START = "$NO_WORD_BEFORE(?=\\w)"
        const val WORD_END = "$WORD_BEFORE(?!\\w)"
        const val WORD_BOUNDARY = "(?:$WORD_START|$WORD_END)"
        const val NOT_WORD_BOUNDARY = "(?:$WORD_BEFORE(?=\\w)|$NO_WORD_BEFORE(?!\\w))"

        // The Unicode White_Space property, as RulesRegex writes it for `\s`.
        const val WHITE_SPACE = "\\x{9}-\\x{D}\\x{20}\\x{85}\\x{A0}\\x{1680}\\x{2000}-\\x{200A}" +
            "\\x{2028}\\x{2029}\\x{202F}\\x{205F}\\x{3000}"
    }
}
