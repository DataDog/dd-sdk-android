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
            "^([[:alnum:]._%+-]+)@capture\\.example$|^([0-9A-Za-z._%+-]+)@capture\\.example$",
            "[[:^digit:]]|[[^0-9]]",
            "[^[:space:]]|[^\\t\\n\\x0B\\f\\r ]",
            "[[:punct:]]|[!-/:-@\\[-`{-~]",
            "[:alnum:]|[:alnum:]",
            "[[:unknown:]]|[[:unknown:]]",
            "(?u)\\bmañana\\b|\\bmañana\\b",
            "(?iu)abc|(?i)abc",
            "(?U)a+|a+",
            "(?-u:\\w)|(?:\\w)",
            "(?i:abc)|(?i:abc)",
            "(?P<name>x)|(?<name>x)",
            "a\\vb|a\\x0Bb",
            "[]a]|[]a]",
            "a+?|a+?",
            "a{2,3}|a{2,3}",
            "[a+]+|[a+]+"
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
            "a*+",
            "a++",
            "a?+",
            "a{2}+",
            "*@datadoghq.com",
            "(unclosed"
        ]
    )
    fun `M reject syntax that the Rust crate rejects W compile()`(pattern: String) {
        // When
        val compiled = RulesRegex.compile(pattern)

        // Then
        assertThat(compiled).isNull()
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
            "(?u)\\bmañana\\b|llega mañana temprano"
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
    fun `M match before a final line feed W compile() {known difference from Rust}`() {
        // Given
        val pattern = checkNotNull(RulesRegex.compile("abc$"))

        // Then
        // Rust matches `$` only at the end of the text. java.util.regex also matches before a final `\n`.
        assertThat(pattern.matcher("abc\n").find()).isTrue()
    }
}
