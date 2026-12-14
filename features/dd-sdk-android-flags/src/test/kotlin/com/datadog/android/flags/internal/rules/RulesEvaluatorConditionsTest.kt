/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

import com.datadog.android.flags.internal.rules.RulesConfigurationBuilder.Companion.context
import com.datadog.android.flags.internal.rules.RulesConfigurationBuilder.Companion.matches
import com.datadog.android.flags.internal.rules.UfcCondition.Kind
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.security.MessageDigest
import java.util.Date

/** Leaf conditions, and the attribute values that JavaScript and Kotlin read differently. */
internal class RulesEvaluatorConditionsTest {

    @ParameterizedTest(name = "{0} is one of [{1}]: {2}")
    @MethodSource("membershipValues")
    fun `M compare numbers as the server prints them W evaluate() {string membership}`(
        value: Any?,
        member: String,
        expected: Boolean
    ) {
        // Given
        val builder = RulesConfigurationBuilder()
        builder.gate(condition = builder.oneOf(builder.attribute("value"), member))

        // When
        val matches = builder.evaluator().matches(context("user", "value" to value))

        // Then
        assertThat(matches).isEqualTo(expected)
    }

    @ParameterizedTest(name = "{0} > 100: {1}")
    @MethodSource("numericStrings")
    fun `M parse numeric strings like the server W evaluate() {numeric condition}`(value: Any?, expected: Boolean) {
        // Given
        val builder = RulesConfigurationBuilder()
        builder.gate(condition = builder.numeric(builder.attribute("value"), UfcNumericComparator.GREATER_THAN, 100.0))

        // When
        val matches = builder.evaluator().matches(context("user", "value" to value))

        // Then
        assertThat(matches).isEqualTo(expected)
    }

    @Test
    fun `M not match NaN with any comparator W evaluate() {numeric condition}`() {
        // Given
        val comparators = listOf(
            UfcNumericComparator.LESS_THAN,
            UfcNumericComparator.LESS_THAN_OR_EQUAL,
            UfcNumericComparator.GREATER_THAN,
            UfcNumericComparator.GREATER_THAN_OR_EQUAL
        )

        comparators.forEach { comparator ->
            val builder = RulesConfigurationBuilder()
            builder.gate(condition = builder.numeric(builder.attribute("value"), comparator, 0.0))

            // When
            val evaluator = builder.evaluator()

            // Then
            assertThat(evaluator.matches(context("user", "value" to "NaN"))).isFalse()
            assertThat(evaluator.matches(context("user", "value" to Double.NaN))).isFalse()
        }
    }

    @Test
    fun `M compare a Long above 2^53 as the nearest Double W evaluate() {numeric condition}`() {
        // Given
        val builder = RulesConfigurationBuilder()
        builder.gate(
            condition = builder.numeric(
                builder.attribute("id"),
                UfcNumericComparator.GREATER_THAN,
                9_007_199_254_740_992.0
            )
        )

        // When
        val matches = builder.evaluator().matches(context("user", "id" to 9_007_199_254_740_993L))

        // Then
        // Like the server, which reads every number as a 64-bit float.
        assertThat(matches).isFalse()
    }

    @Test
    fun `M not read a boolean as a number W evaluate() {numeric condition}`() {
        // Given
        val builder = RulesConfigurationBuilder()
        builder.gate(
            condition = builder.numeric(builder.attribute("value"), UfcNumericComparator.GREATER_THAN_OR_EQUAL, 0.0)
        )

        // When
        val matches = builder.evaluator().matches(context("user", "value" to true))

        // Then
        assertThat(matches).isFalse()
    }

    @Test
    fun `M not match a negated condition W evaluate() {null or absent attribute}`() {
        // Given
        val builder = RulesConfigurationBuilder()
        builder.gate(condition = builder.oneOf(builder.attribute("country"), "US", negate = true))
        val evaluator = builder.evaluator()

        // Then
        assertThat(evaluator.matches(context("user"))).isFalse()
        assertThat(evaluator.matches(context("user", "country" to null))).isFalse()
        assertThat(evaluator.matches(context("user", "country" to "FR"))).isTrue()
    }

    @Test
    fun `M test presence W evaluate() {attribute presence}`() {
        // Given
        val builder = RulesConfigurationBuilder()
        val attribute = builder.attribute("deleted_at")
        builder.gate(
            condition = builder.condition(Kind.AttributePresence(UfcAttributePresenceCondition(attribute, true)))
        )
        builder.gate(
            key = "present",
            condition = builder.condition(Kind.AttributePresence(UfcAttributePresenceCondition(attribute, false)))
        )
        val evaluator = builder.evaluator()

        // Then
        assertThat(evaluator.matches(context("user"))).isTrue()
        assertThat(evaluator.matches(context("user", "deleted_at" to null))).isTrue()
        assertThat(evaluator.matches(context("user", "deleted_at" to ""))).isFalse()
        assertThat(present(evaluator, context("user", "deleted_at" to 0L))).isTrue()
        assertThat(present(evaluator, context("user"))).isFalse()
    }

    @Test
    fun `M not read a Date W evaluate() {string conditions}`() {
        // Given
        val date = Date(0)
        val builder = RulesConfigurationBuilder()
        val attribute = builder.attribute("signup")
        builder.gate(condition = builder.oneOf(attribute, date.toString(), date.time.toString()))
        builder.gate(
            key = "present",
            condition = builder.condition(Kind.AttributePresence(UfcAttributePresenceCondition(attribute, false)))
        )
        val evaluator = builder.evaluator()

        // When
        val matches = evaluator.matches(context("user", "signup" to date))

        // Then
        // The browser SDK compares the local-time text of a Date, which depends on the time zone. The server's
        // evaluator has no date type: a date must come as the JSON text or number that the app chooses.
        assertThat(matches).isFalse()
        assertThat(present(evaluator, context("user", "signup" to date))).isTrue()
    }

    @Test
    fun `M not read the targeting key as an attribute W evaluate() {targetingKey attribute path}`() {
        // Given
        val builder = RulesConfigurationBuilder()
        builder.gate(condition = builder.oneOf(builder.attribute("targetingKey"), "user"))
        builder.gate(key = "key", condition = builder.oneOf(builder.targetingKey(), "user"))
        val evaluator = builder.evaluator()
        val json = JsonParser.parseString("""{"targetingKey":"user"}""").asJsonObject
        val context = RulesEvaluationContext.fromJson(json)

        // When
        val attributeMatches = evaluator.matches(context)
        val keyMatches = evaluator.evaluate("key", false, context, RulesConfigurationBuilder.NOW_MS).value

        // Then
        // The server's evaluator keeps the targeting key out of the attributes; the browser SDK reads it from both.
        assertThat(attributeMatches).isFalse()
        assertThat(keyMatches).isTrue()
    }

    @Test
    fun `M keep the sign of zero W evaluate() {JSON attribute -0}`() {
        // Given
        val builder = RulesConfigurationBuilder()
        builder.gate(condition = builder.oneOf(builder.attribute("balance"), "-0"))
        val evaluator = builder.evaluator()
        val json = JsonParser.parseString("""{"targetingKey":"user","balance":-0}""").asJsonObject

        // Then
        // The server reads -0 as a 64-bit float and prints it "-0", as for a Double attribute.
        assertThat(evaluator.matches(RulesEvaluationContext.fromJson(json))).isTrue()
        assertThat(evaluator.matches(context("user", "balance" to -0.0))).isTrue()
    }

    @Test
    fun `M follow object keys and array indexes W evaluate() {attribute path}`() {
        // Given
        val builder = RulesConfigurationBuilder()
        builder.gate(condition = builder.oneOf(builder.path("account", "plans", 1, "name"), "pro"))
        val evaluator = builder.evaluator()
        val json = JsonParser.parseString(
            """{"targetingKey":"user","account":{"plans":[{"name":"free"},{"name":"pro"}]}}"""
        ).asJsonObject

        // Then
        assertThat(evaluator.matches(RulesEvaluationContext.fromJson(json))).isTrue()
        assertThat(evaluator.matches(RulesEvaluationContext.fromJson(JsonObject()))).isFalse()
        assertThat(
            evaluator.matches(context("user", "account" to mapOf("plans" to listOf(mapOf("name" to "pro")))))
        ).isFalse()
    }

    @Test
    fun `M compare UTF-16 strings W evaluate() {string comparisons}`() {
        // Given
        val builder = RulesConfigurationBuilder()
        val email = builder.attribute("email")
        builder.gate(condition = builder.comparison(email, UfcStringComparator.ENDS_WITH, "@example.com"))
        builder.gate(key = "prefix", condition = builder.comparison(email, UfcStringComparator.STARTS_WITH, "admin"))
        builder.gate(
            key = "not-contains",
            condition = builder.comparison(email, UfcStringComparator.CONTAINS, "+", negate = true)
        )
        val evaluator = builder.evaluator()
        val admin = context("user", "email" to "admin@example.com")

        // Then
        assertThat(evaluator.matches(admin)).isTrue()
        assertThat(evaluator.evaluate("prefix", false, admin, RulesConfigurationBuilder.NOW_MS).value).isTrue()
        assertThat(evaluator.evaluate("not-contains", false, admin, RulesConfigurationBuilder.NOW_MS).value).isTrue()
        assertThat(
            evaluator.evaluate("not-contains", false, context("user"), RulesConfigurationBuilder.NOW_MS).value
        ).isFalse()
    }

    @Test
    fun `M match hashed values W evaluate() {SHA-256 membership}`() {
        // Given
        val salt = "s1".toByteArray()
        val builder = RulesConfigurationBuilder()
        val country = builder.attribute("country")
        builder.gate(
            condition = builder.sha256Membership(country, salt, listOf(sha256(salt, "US"), sha256(salt, "42")))
        )
        builder.gate(
            key = "negated",
            condition = builder.sha256Membership(country, salt, listOf(sha256(salt, "US")), negate = true)
        )
        val evaluator = builder.evaluator()

        // Then
        assertThat(evaluator.matches(context("user", "country" to "US"))).isTrue()
        assertThat(evaluator.matches(context("user", "country" to 42L))).isTrue()
        assertThat(evaluator.matches(context("user", "country" to 42.0))).isTrue()
        assertThat(evaluator.matches(context("user", "country" to "FR"))).isFalse()
        assertThat(evaluator.matches(context("user"))).isFalse()
        // UTF-8 cannot encode an unpaired surrogate exactly: the value is in no hashed set.
        assertThat(evaluator.matches(context("user", "country" to "U\uD800"))).isFalse()
        assertThat(negated(evaluator, context("user", "country" to "U\uD800"))).isTrue()
        assertThat(negated(evaluator, context("user", "country" to "US"))).isFalse()
    }

    @Test
    fun `M hash whole code points W evaluate() {SHA-256 string comparison}`() {
        // Given
        val salt = "s1".toByteArray()
        val builder = RulesConfigurationBuilder()
        val name = builder.attribute("name")
        builder.gate(
            condition = builder.sha256Comparison(name, salt, UfcSha256StringComparator.STARTS_WITH, 3, "caf")
        )
        builder.gate(
            key = "suffix",
            condition = builder.sha256Comparison(name, salt, UfcSha256StringComparator.ENDS_WITH, 2, "é")
        )
        builder.gate(
            key = "split",
            condition = builder.sha256Comparison(
                name,
                salt,
                UfcSha256StringComparator.ENDS_WITH,
                length = 1,
                expected = "é",
                negate = true
            )
        )
        val evaluator = builder.evaluator()
        val cafe = context("user", "name" to "café")

        // Then
        assertThat(evaluator.matches(cafe)).isTrue()
        assertThat(evaluator.evaluate("suffix", false, cafe, RulesConfigurationBuilder.NOW_MS).value).isTrue()
        // One byte would split `é`: the comparison does not match, so the negated condition does.
        assertThat(evaluator.evaluate("split", false, cafe, RulesConfigurationBuilder.NOW_MS).value).isTrue()
        assertThat(evaluator.matches(context("user", "name" to "ca"))).isFalse()
    }

    @Test
    fun `M compare string versions only W evaluate() {version condition}`() {
        // Given
        val builder = RulesConfigurationBuilder()
        builder.gate(
            condition = builder.condition(
                Kind.Version(
                    UfcVersionCondition(
                        builder.attribute("app_version"),
                        UfcVersionComparator.GREATER_THAN_OR_EQUAL,
                        builder.version(listOf("1", "2"))
                    )
                )
            )
        )
        val evaluator = builder.evaluator()

        // Then
        assertThat(evaluator.matches(context("user", "app_version" to "1.2.0"))).isTrue()
        assertThat(evaluator.matches(context("user", "app_version" to "1.10"))).isTrue()
        assertThat(evaluator.matches(context("user", "app_version" to "1.2.0-rc.1"))).isFalse()
        assertThat(evaluator.matches(context("user", "app_version" to 1.3))).isFalse()
        assertThat(evaluator.matches(context("user", "app_version" to "18446744073709551616"))).isFalse()
    }

    private fun present(evaluator: RulesEvaluator, context: RulesEvaluationContext): Boolean =
        evaluator.evaluate("present", false, context, RulesConfigurationBuilder.NOW_MS).value

    private fun negated(evaluator: RulesEvaluator, context: RulesEvaluationContext): Boolean =
        evaluator.evaluate("negated", false, context, RulesConfigurationBuilder.NOW_MS).value

    private companion object {

        fun sha256(salt: ByteArray, value: String): ByteArray =
            MessageDigest.getInstance("SHA-256").run {
                update(salt)
                digest(value.toByteArray(Charsets.UTF_8))
            }

        fun RulesConfigurationBuilder.numeric(attribute: Int, comparator: UfcNumericComparator, comparand: Double) =
            condition(Kind.Numeric(UfcNumericCondition(attribute, comparator, comparand)))

        fun RulesConfigurationBuilder.comparison(
            attribute: Int,
            comparator: UfcStringComparator,
            value: String,
            negate: Boolean = false
        ) = condition(Kind.StringComparison(UfcStringComparisonCondition(attribute, comparator, string(value), negate)))

        fun RulesConfigurationBuilder.sha256Membership(
            attribute: Int,
            salt: ByteArray,
            digests: List<ByteArray>,
            negate: Boolean = false
        ) = condition(Kind.Sha256Membership(UfcSha256MembershipCondition(attribute, salt, digests, negate)))

        fun RulesConfigurationBuilder.sha256Comparison(
            attribute: Int,
            salt: ByteArray,
            comparator: UfcSha256StringComparator,
            length: Int,
            expected: String,
            negate: Boolean = false
        ) = condition(
            Kind.Sha256StringComparison(
                UfcSha256StringComparisonCondition(attribute, salt, comparator, length, sha256(salt, expected), negate)
            )
        )

        @JvmStatic
        fun membershipValues(): List<Arguments> = listOf(
            // JavaScript and the server both print 30.0 as `30`. Kotlin's toString prints `30.0`.
            Arguments.of(30.0, "30", true),
            Arguments.of(30L, "30", true),
            Arguments.of(30, "30", true),
            Arguments.of("30.0", "30", false),
            Arguments.of(30.5, "30.5", true),
            Arguments.of(0.1f, "0.1", true),
            // JavaScript prints `0`, `1e+21` and `Infinity`.
            Arguments.of(-0.0, "-0", true),
            Arguments.of(-0.0, "0", false),
            Arguments.of(1e21, "1000000000000000000000", true),
            Arguments.of(Double.POSITIVE_INFINITY, "inf", true),
            // Like on the server, a Long is the nearest Double: 2^53 + 1 is 2^53, and -2^63 has 16 digits, then zeros.
            Arguments.of(9_007_199_254_740_993L, "9007199254740993", false),
            Arguments.of(9_007_199_254_740_993L, "9007199254740992", true),
            Arguments.of(Long.MIN_VALUE, "-9223372036854775808", false),
            Arguments.of(Long.MIN_VALUE, "-9223372036854776000", true),
            Arguments.of(true, "true", true),
            Arguments.of(true, "True", false),
            Arguments.of("US", "US", true),
            Arguments.of(listOf("US"), "US", false),
            Arguments.of(mapOf("country" to "US"), "US", false),
            Arguments.of(null, "null", false)
        )

        @JvmStatic
        fun numericStrings(): List<Arguments> = listOf(
            Arguments.of(101L, true),
            Arguments.of(100.5, true),
            Arguments.of("101", true),
            Arguments.of("1e3", true),
            Arguments.of("5.", false),
            Arguments.of("+101", true),
            // The browser SDK does not read these as numbers.
            Arguments.of("Infinity", true),
            Arguments.of("inf", true),
            Arguments.of("NaN", false),
            Arguments.of("0x100", false),
            Arguments.of(" 101", false),
            Arguments.of("1_000", false),
            Arguments.of(true, false),
            Arguments.of(null, false)
        )
    }
}
