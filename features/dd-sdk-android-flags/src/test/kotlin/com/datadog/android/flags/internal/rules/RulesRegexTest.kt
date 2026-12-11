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
 * Regex conditions use the dialect of the Rust `regex` crate, like the server's evaluator. The browser SDK rewrites
 * only a leading `(?i)`-style group and `[:alnum:]`; these tests check how `java.util.regex` reads the same
 * patterns after [RulesRegex.translate].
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
            // literal text, and Rust the simple case of each character. A class stays as it is.
            "(?i)straße|(?i)[s][t][r][a][ß][e]",
            "(?i)ss|(?i)[s][s]",
            "ab(?i)c|ab(?i)[c]",
            "(?i)a(?-i)b|(?i)[a](?-i)b",
            "(?i:a)b|(?i:[a])b",
            "(?ix)s s|(?i)[s][s]",
            "(?i)[ßa-z]+|(?i)[ßa-z]+",
            "(?i)1-2|(?i)1-2",
            // Also when a hexadecimal escape writes the letter, but not the argument of an escape.
            "(?i)\\x{DF}\\xDF\\u00DF|(?i)[ß][ß][ß]",
            "(?i)\\x2D\\x{1F600}|(?i)\\x{2d}\\x{1f600}",
            "(?i)\\pL\\p{Lu}|(?i)\\p{L}\\p{Lu}",
            "(?i)[\\x{DF}]|(?i)[\\x{df}]",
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
            // The word boundaries of Rust, as look-around.
            "\\<a\\>|" + WORD_START + "a" + WORD_END,
            "\\b{start}a\\b{end}|" + WORD_START + "a" + WORD_END,
            "\\b{start-half}\\b{end-half}|(?<!\\w)(?!\\w)",
            "(?x)\\b{ start }a|" + WORD_START + "a",
            // Escapes of other ASCII characters stay as they are.
            "\\%\\ [\\.-z]|\\%\\ [\\.-z]",
            // A Unicode class with one letter is written with braces, which ICU needs.
            "\\pL\\PN|\\p{L}\\P{N}",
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
            "(?=a)",
            "(?!a)b",
            "(?<=a)b",
            "(?<!a)b",
            "(?>a)",
            "(a)\\1",
            "(?<n>a)\\k<n>",
            // A group name that Rust rejects: empty, not starting with a letter or `_`, with other punctuation, or
            // used twice.
            "(?P<>a)",
            "(?<>a)",
            "(?<1a>a)",
            "(?<.a>a)",
            "(?<[a]>a)",
            "(?<a-b>a)",
            "(?<a b>a)",
            "(?<a\u0301>a)",
            "(?<a>a)(?<a>b)",
            "(?P<a>a)|(?<a>b)",
            "(?<a",
            // An escape of an ASCII letter or digit that Rust does not define, though Java defines most of them.
            "^\\R$",
            "\\h",
            "\\H",
            "\\Qa\\E",
            "\\Ga",
            "a\\Z",
            "\\X",
            "\\e",
            "\\cA",
            "\\K",
            "\\0",
            "\\01",
            "\\8",
            "[\\R]",
            "[\\h]",
            "[\\k]",
            "[\\0]",
            "[\\1]",
            // In a class, Rust rejects the assertions too.
            "[\\A]",
            "[\\z]",
            "[\\b]",
            "[\\B]",
            "a*+",
            "a++",
            "a?+",
            "a{2}+",
            "*@datadoghq.com",
            "(unclosed",
            "(?-u:\\w)",
            "(?i-u)a",
            "(?R)a$",
            "(?mR:a$)",
            "\\p{L",
            "\\x{4A",
            // A hexadecimal escape with too few digits, a digit that is not hexadecimal, no digit, or a value that
            // is not a Unicode scalar value. Outside extended mode, white space is not part of the escape.
            "\\x",
            "\\x4",
            "\\u041",
            "\\u041X",
            "\\U0000041",
            "\\xG1",
            "\\x{}",
            "\\x{G}",
            "\\x{110000}",
            "\\x{D800}",
            "\\uDFFF",
            "\\x{ 41 }",
            "\\p",
            // A `{` that does not start a valid repetition, and a repetition of nothing.
            "a{",
            "a{x}",
            "a{1 2}",
            "a{3,2}",
            "a{,2}",
            "a{2, }",
            // Flags that Rust rejects: unknown, repeated, a repeated or dangling negation, none, or white space. A
            // flag directive cannot be repeated, also when the translation removes it.
            "(?ii)a",
            "(?i-i)a",
            "(?--i)a",
            "(?-)a",
            "(?-:a)",
            "(?i-)a",
            "(?d)a",
            "(?w)a",
            "(?)a",
            "(?x)(? i)a",
            "(?x)(?i )a",
            "a(?i)*",
            "a(?u)*",
            "a(?x){1}",
            "a(?x) *",
            // A comment group, and look-around after white space in extended mode.
            "(?#c)a",
            "(?x)( ?=a)a",
            "(?x)( ?<=a)b",
            // Rust escapes only ASCII characters, and reads `\\<` and `\\>` as assertions, invalid in a class.
            "\\é",
            "[\\é]",
            "[\\<]",
            "[\\>]",
            "\\b{x}",
            "\\b{start",
            "\\b{ start }a",
            // A class escape cannot be the end of a range, and nothing but a character can end one.
            "[\\d-z]",
            "[a-\\d]",
            "[\\pL-z]",
            "[a-[:alpha:]]",
            "[a-[b]]",
            "[\uD801\uDC4F-z]",
            // In extended mode, white space is not a token, and a comment does not hide real look-around.
            "(?x)a+ +",
            "(?x)(?=a) # look-ahead"
        ]
    )
    fun `M reject syntax that the Rust crate rejects W compile()`(pattern: String) {
        // When
        val compiled = RulesRegex.compile(pattern)

        // Then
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
    fun `M write word boundaries as look-around W translate()`() {
        // Given
        // `\b` and `\B` become look-around with `\w`, which Java and ICU define as Rust does. ICU's own `\b` skips
        // combining marks. A repeated assertion becomes a group, which ICU can repeat. The CSV source of the test
        // above cannot hold these translations, which contain `|`.
        val cases = mapOf(
            "(?u)\\bmañana\\b" to WORD_BOUNDARY + "mañana" + WORD_BOUNDARY,
            "\\b\\B" to WORD_BOUNDARY + NOT_WORD_BOUNDARY,
            "\\b{2}" to "(?:$WORD_BOUNDARY){2}"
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

    @Test
    fun `M match like the Rust crate W compile() {extended mode}`() {
        // Given
        val comment = checkNotNull(RulesRegex.compile("(?x)^ yes $ # (?=ignored)\n"))
        // The ASCII class has a literal space, which must still count without Java's comments mode.
        val space = checkNotNull(RulesRegex.compile("(?x)^[[:space:]]$"))

        // Then
        assertThat(comment.matcher("yes").find()).isTrue()
        assertThat(comment.matcher("y e s").find()).isFalse()
        assertThat(space.matcher(" ").find()).isTrue()
    }

    @Test
    fun `M match ASCII only W compile() {ASCII class}`() {
        // Given
        val pattern = checkNotNull(RulesRegex.compile("^[[:alnum:]]+$"))

        // Then
        assertThat(pattern.matcher("abc123").find()).isTrue()
        // java.util.regex reads `[:alnum:]` as the characters `:alnum`, and ICU as a Unicode class.
        assertThat(pattern.matcher(":").find()).isFalse()
        assertThat(pattern.matcher("é").find()).isFalse()
    }

    @ParameterizedTest(name = "{0} matches {1}")
    @CsvSource(
        delimiter = '|',
        value = [
            // `(?i)` anywhere in the pattern, which JavaScript rejects.
            "ab(?i)c|abC",
            // Unicode case folding, which `java.util.regex` does not do without UNICODE_CASE.
            "(?i)école|ÉCOLE",
            "(?i)k|\u212A",
            "(?u)\\bmañana\\b|llega mañana temprano",
            // Escapes that Rust defines.
            "^\\d\\.\\x41\\p{L}$|1.A\u00C9",
            // The bell and form feed are inside the input, as the CSV parser trims control characters at its ends.
            "^x\\ay\\fz$|x\u0007y\u000Cz",
            // A named group, whose name Java and ICU would reject.
            "(?P<user_id>a)b|ab",
            "^(?<user.id>a)+$|aaa",
            // A literal `}`, which the translation escapes.
            "\\{\"id\":[0-9]+}|{\"id\":42}",
            // Braced escapes, whose closing brace the translation keeps.
            "^\\p{L}+$|mañana",
            "^\\P{L}+$|42",
            "^\\x{4A}$|J",
            // Hexadecimal escapes as Rust reads them.
            "(?x)^\\u 0041$|A",
            "^\\x{000000041}\\U0001F600$|A\uD83D\uDE00",
            "^\\pL\\PL$|a1",
            // A combining mark is a word character for Rust, so a word starts before it. ICU's own `\\b` skips it.
            "\\b\u0301|\u0301",
            "\\<a\\>|a",
            "(?x)( ?i)ss|SS"
        ]
    )
    fun `M match like the Rust crate W compile()`(pattern: String, input: String) {
        // Given
        val compiled = checkNotNull(RulesRegex.compile(pattern))

        // Then
        assertThat(compiled.matcher(input).find()).isTrue()
    }

    @Test
    fun `M end lines only at a line feed W compile()`() {
        // Given
        val dot = checkNotNull(RulesRegex.compile("^a.b$"))
        val multiline = checkNotNull(RulesRegex.compile("(?m)^b"))

        // Then
        assertThat(dot.matcher("a\rb").find()).isTrue()
        assertThat(dot.matcher("a\nb").find()).isFalse()
        assertThat(multiline.matcher("a\rb").find()).isFalse()
        assertThat(multiline.matcher("a\nb").find()).isTrue()
    }

    @Test
    fun `M match the vertical tab W compile() {escape v}`() {
        // Given
        val pattern = checkNotNull(RulesRegex.compile("^\\v$"))

        // Then
        assertThat(pattern.matcher("\u000B").find()).isTrue()
        assertThat(pattern.matcher("\n").find()).isFalse()
    }

    @Test
    fun `M search the whole value W compile() {unanchored pattern}`() {
        // Given
        val pattern = checkNotNull(RulesRegex.compile("@example\\.com"))

        // Then
        assertThat(pattern.matcher("alice@example.com").find()).isTrue()
    }

    @Test
    fun `M match $ only at the end of the text W compile() {multi-line mode off}`() {
        // Given
        val pattern = checkNotNull(RulesRegex.compile("abc$"))
        val multiline = checkNotNull(RulesRegex.compile("(?m)abc$"))

        // Then
        // Like Rust. java.util.regex and ICU also match `$` before a final `\n`.
        assertThat(pattern.matcher("abc").find()).isTrue()
        assertThat(pattern.matcher("abc\n").find()).isFalse()
        assertThat(multiline.matcher("abc\nx").find()).isTrue()
        assertThat(multiline.matcher("abc\n").find()).isTrue()
    }

    @ParameterizedTest(name = "{0} matches {1}: {2}")
    @CsvSource(
        delimiter = '|',
        value = [
            // Unicode decimal digits: Arabic-Indic and fullwidth.
            "^\\d+$|\u0663\u0664\u0665|true",
            "^\\d+$|\uFF11\uFF12\uFF13|true",
            "^\\D$|\u0663|false",
            // Letters, marks and digits of any script are word characters.
            "^\\w+$|man\u0303ana|true",
            "^\\w+$|\u65E5\u672C|true",
            "^\\W$|\u00E9|false",
            // The White_Space property: no-break, ideographic and next-line spaces, but not the zero-width space.
            "^a\\sb$|a\u00A0b|true",
            "^a\\sb$|a\u3000b|true",
            "^a\\sb$|a\u0085b|true",
            "^a\\sb$|a\u000Bb|true",
            "^a\\sb$|a\u200Bb|false",
            "^a\\Sb$|a\u200Bb|true",
            "^a[\\S]b$|a\u00A0b|false",
            // A word boundary uses Unicode word characters.
            "\\bfoo\\b|\u00E9foo|false",
            "\\bfoo\\b|a foo b|true"
        ]
    )
    fun `M match Unicode classes like the Rust crate W compile()`(pattern: String, input: String, expected: Boolean) {
        // Given
        val compiled = checkNotNull(RulesRegex.compile(pattern))

        // Then
        assertThat(compiled.matcher(input).find()).isEqualTo(expected)
    }

    @ParameterizedTest(name = "{0} matches {1}: {2}")
    @CsvSource(
        delimiter = '|',
        value = [
            // Simple case folding, as in Rust: `ß` and `ss` differ, and so do `ﬀ` and `ff`.
            "(?i)^straße$|STRASSE|false",
            "(?i)^straße$|STRAßE|true",
            "(?i)^ss$|ß|false",
            "(?i)^ss$|SS|true",
            "(?i)^stra\\x{DF}e$|strasse|false",
            "(?i)^stra\\x{DF}e$|STRAßE|true",
            "(?i)^ﬀ$|ff|false",
            "(?i)^ﬀ$|ﬀ|true",
            "(?i)^ff$|ﬀ|false",
            "(?i)^st$|ﬆ|false",
            "(?i)^ŉ$|ʼn|false",
            "(?i)^İ$|i\u0307|false",
            "(?i)^i\u0307$|İ|false",
            "(?i)^[a-z]+$|ÀB|false",
            "(?i)^\uD801\uDC00$|\uD801\uDC28|true"
        ]
    )
    fun `M fold case like the Rust crate W compile() {case-insensitive mode}`(
        pattern: String,
        input: String,
        expected: Boolean
    ) {
        // Given
        // The JVM folds case one character at a time, so these rows hold before the translation too. Android's ICU
        // engine folds literal text fully, so there only the translation keeps them.
        val compiled = checkNotNull(RulesRegex.compile(pattern))

        // Then
        assertThat(compiled.matcher(input).find()).isEqualTo(expected)
    }

    private companion object {
        // The word boundaries, as RulesRegex writes them: look-around with `\w`.
        const val WORD_START = "(?<!\\w)(?=\\w)"
        const val WORD_END = "(?<=\\w)(?!\\w)"
        const val WORD_BOUNDARY = "(?:$WORD_START|$WORD_END)"
        const val NOT_WORD_BOUNDARY = "(?:(?<=\\w)(?=\\w)|(?<!\\w)(?!\\w))"

        // The Unicode White_Space property, as RulesRegex writes it for `\s`.
        const val WHITE_SPACE = "\\x{9}-\\x{D}\\x{20}\\x{85}\\x{A0}\\x{1680}\\x{2000}-\\x{200A}" +
            "\\x{2028}\\x{2029}\\x{202F}\\x{205F}\\x{3000}"
    }
}
