/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.serialization

import com.datadog.android.flags.internal.rules.RulesEvaluationContext
import com.datadog.android.flags.internal.rules.RulesReason
import com.datadog.android.flags.internal.serialization.PortableFlagsConfiguration.Failure
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/** The rules cases of the browser's wire tests (`wire.test.ts`), with round trips. */
internal class PortableFlagsConfigurationCodecRulesTest {
    private val testedCodec = PortableFlagsConfigurationCodec()

    @Test
    fun `M read the entry and its metadata W decode() {rules entry}`() {
        // When
        val decoded = testedCodec.decode(
            rulesWire("""{"response":"$RULES_RESPONSE","fetchedAt":1731939819456,"etag":"rules-etag"}""")
        )

        // Then
        val rules = checkNotNull(decoded.rules)
        assertThat(decoded.errors).isEmpty()
        assertThat(decoded.precomputed).isNull()
        assertThat(rules.response).isEqualTo(RULES_RESPONSE)
        assertThat(rules.fetchedAt).isEqualTo(1_731_939_819_456.0)
        assertThat(rules.etag).isEqualTo("rules-etag")
        assertThat(rules.configuration.environmentName).isEqualTo("prod")
        assertThat(rules.configuration.flags.keys).containsExactly("browser-flag")
    }

    @Test
    fun `M read both entries W decode() {precomputed and rules entries}`() {
        // When
        val decoded = testedCodec.decode(
            rulesWire("""{"response":"$RULES_RESPONSE","etag":"rules-etag"}""", precomputed = PRECOMPUTED_ENTRY)
        )

        // Then
        assertThat(decoded.errors).isEmpty()
        assertThat(decoded.precomputed?.etag).isEqualTo("precomputed-etag")
        assertThat(decoded.precomputed?.assignments?.flags?.keys).containsExactly("my-flag")
        assertThat(decoded.rules?.etag).isEqualTo("rules-etag")
        assertThat(decoded.rules?.configuration?.flags?.keys).containsExactly("browser-flag")
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M round-trip W decode() and encode() {rules only, or with a precomputed entry}`(withPrecomputed: Boolean) {
        // Given
        val wire = rulesWire(
            """{"response":"$RULES_RESPONSE","fetchedAt":1731939819456,"etag":"rules-etag"}""",
            precomputed = PRECOMPUTED_ENTRY.takeIf { withPrecomputed }
        )

        // When
        val decoded = testedCodec.decode(wire)
        val encoded = testedCodec.encode(decoded)
        val restored = testedCodec.decode(encoded)

        // Then
        assertThat(restored.errors).isEmpty()
        assertThat(json(encoded)).isEqualTo(json(wire))
        assertThat(restored.rules?.response).isEqualTo(RULES_RESPONSE)
        assertThat(restored.rules?.fetchedAt).isEqualTo(1_731_939_819_456.0)
        assertThat(restored.rules?.etag).isEqualTo("rules-etag")
        assertThat(restored.rules?.configuration).isEqualTo(decoded.rules?.configuration)
        assertThat(restored.precomputed?.etag).isEqualTo(if (withPrecomputed) "precomputed-etag" else null)
    }

    @Test
    fun `M keep the version W encode() {rules entry}`() {
        // Given
        val rules = """{"response":"$RULES_RESPONSE"}"""
        val encodedPrecomputed = """{"response":${JsonPrimitive(precomputedResponse(DIGEST, ENCODING))}}"""

        // When
        val rulesOnly = json(testedCodec.encode(testedCodec.decode(rulesWire(rules))))
        val plaintext = json(testedCodec.encode(testedCodec.decode(rulesWire(rules, PRECOMPUTED_ENTRY))))
        val encoded = testedCodec.decode(rulesWire(rules, encodedPrecomputed))
        val encodedOutput = json(testedCodec.encode(encoded))

        // Then
        // Only encoded precomputed keys make the version 2, so that older readers reject them.
        assertThat(rulesOnly.get("version").asInt).isEqualTo(1)
        assertThat(plaintext.get("version").asInt).isEqualTo(1)
        assertThat(encoded.errors).isEmpty()
        assertThat(encodedOutput.get("version").asInt).isEqualTo(2)
        assertThat(encodedOutput.getAsJsonObject("rules").get("response").asString).isEqualTo(RULES_RESPONSE)
    }

    @Test
    fun `M write the response back unchanged W encode()`() {
        // Given
        val body = checkNotNull(ProtobufBase64.decode(RULES_RESPONSE))
        // An unknown field: field 100 with the varint 7. The browser keeps it when it encodes the response again.
        val withUnknownField = ProtobufBase64.encode(body + byteArrayOf(0xA0.toByte(), 0x06, 0x07))
        val urlSafeUnpadded = RULES_RESPONSE.replace('+', '-').replace('/', '_').trimEnd('=')

        for (response in listOf(withUnknownField, urlSafeUnpadded, " $RULES_RESPONSE\n")) {
            // When
            val decoded = testedCodec.decode(rulesWire("""{"response":${JsonPrimitive(response)}}"""))
            val encoded = testedCodec.encode(decoded)

            // Then
            assertThat(decoded.rules?.configuration?.flags?.keys).containsExactly("browser-flag")
            assertThat(json(encoded).getAsJsonObject("rules").get("response").asString).isEqualTo(response)
            assertThat(testedCodec.decode(encoded).rules?.response).isEqualTo(response)
        }
    }

    @Test
    fun `M read a configuration without flags W decode() {empty rules response}`() {
        // When
        // As in the browser's protobuf decoder, no bytes decode to a configuration with default values.
        val decoded = testedCodec.decode(rulesWire("""{"response":""}"""))

        // Then
        assertThat(decoded.errors).isEmpty()
        assertThat(decoded.rules?.configuration?.flags).isEmpty()
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "null", "[]", "\"response\"", "{}", "{\"response\":42}", "{\"response\":null}",
            "{\"response\":42,\"fetchedAt\":\"now\"}", "{\"response\":\"$RULES_RESPONSE\",\"fetchedAt\":\"now\"}",
            "{\"response\":\"$RULES_RESPONSE\",\"fetchedAt\":null}", "{\"response\":\"$RULES_RESPONSE\",\"etag\":42}",
            "{\"response\":\"$RULES_RESPONSE\",\"etag\":null}"
        ]
    )
    fun `M keep the precomputed entry W decode() {invalid rules entry}`(entry: String) {
        // When
        val decoded = testedCodec.decode(rulesWire(entry, precomputed = PRECOMPUTED_ENTRY))

        // Then
        assertThat(decoded.rulesError).isEqualTo(Failure.INVALID_RULES)
        assertThat(decoded.rulesError?.message).isEqualTo("Invalid rules configuration wire entry")
        assertThat(decoded.rules).isNull()
        assertThat(decoded.precomputedError).isNull()
        assertThat(decoded.configurationError).isNull()
        assertThat(decoded.precomputed?.etag).isEqualTo("precomputed-etag")
        assertThat(json(testedCodec.encode(decoded)).has("rules")).isFalse()
    }

    // Not base64, one character in the last group, a field with fewer bytes than its length, and field number 0.
    @ParameterizedTest
    @ValueSource(strings = ["not base64", "AAAAA", "CgQ=", "AAAA"])
    fun `M keep the precomputed entry W decode() {rules response does not decode}`(response: String) {
        // When
        val decoded = testedCodec.decode(
            rulesWire("""{"response":"$response","etag":"rules-etag"}""", precomputed = PRECOMPUTED_ENTRY)
        )

        // Then
        assertThat(decoded.rulesError).isEqualTo(Failure.UNDECODABLE_RULES)
        assertThat(decoded.rulesError?.message).isEqualTo("Rules configuration response could not be decoded")
        assertThat(decoded.rules).isNull()
        assertThat(decoded.precomputedError).isNull()
        assertThat(decoded.precomputed?.etag).isEqualTo("precomputed-etag")
    }

    // The browser's cases: precomputed JSON that does not parse, and invalid wire entries.
    @ParameterizedTest
    @ValueSource(
        strings = [
            "{\"response\":\"{\"}", "null", "[]", "{\"response\":42}", "{\"response\":\"{}\",\"context\":[]}",
            "{\"response\":\"{}\",\"context\":{\"targetingKey\":42}}", "{\"response\":\"{}\",\"fetchedAt\":\"now\"}",
            "{\"response\":\"{}\",\"etag\":42}"
        ]
    )
    fun `M keep the rules entry W decode() {invalid precomputed entry}`(entry: String) {
        // When
        val decoded = testedCodec.decode(rulesWire("""{"response":"$RULES_RESPONSE"}""", precomputed = entry))

        // Then
        assertThat(decoded.precomputedError).isEqualTo(Failure.INVALID_PRECOMPUTED)
        assertThat(decoded.precomputedError?.message).isEqualTo("Invalid precomputed configuration wire entry")
        assertThat(decoded.precomputed).isNull()
        assertThat(decoded.rulesError).isNull()
        assertThat(decoded.configurationError).isNull()
        assertThat(decoded.rules?.configuration?.flags?.keys).containsExactly("browser-flag")
    }

    @ParameterizedTest
    @ValueSource(strings = ["not json", "null", "{\"version\":3}", "{\"version\":3,\"rules\":{\"response\":\"\"}}"])
    fun `M keep only the configuration error W decode() {invalid string}`(wire: String) {
        // When
        val decoded = testedCodec.decode(wire)

        // Then
        assertThat(decoded.configurationError).isEqualTo(Failure.INVALID_ENVELOPE)
        assertThat(decoded.configurationError?.message).isEqualTo("Invalid flags configuration wire format")
        assertThat(decoded.rules).isNull()
        assertThat(decoded.rulesError).isNull()
        assertThat(decoded.precomputedError).isNull()
    }

    @Test
    fun `M build a rules entry W decodeRulesBinary()`() {
        // Given
        val body = checkNotNull(ProtobufBase64.decode(RULES_RESPONSE))

        // When
        val decoded = checkNotNull(testedCodec.decodeRulesBinary(body, 1_731_939_819_456.0, "rules-etag"))
        val restored = testedCodec.decode(testedCodec.encode(decoded))
        val withoutMetadata = testedCodec.decodeRulesBinary(body)

        // Then
        assertThat(decoded.errors).isEmpty()
        assertThat(decoded.precomputed).isNull()
        assertThat(decoded.rules?.response).isEqualTo(RULES_RESPONSE)
        assertThat(decoded.rules?.configuration?.flags?.keys).containsExactly("browser-flag")
        assertThat(restored.rules?.response).isEqualTo(RULES_RESPONSE)
        assertThat(restored.rules?.fetchedAt).isEqualTo(1_731_939_819_456.0)
        assertThat(restored.rules?.etag).isEqualTo("rules-etag")
        assertThat(withoutMetadata?.rules?.fetchedAt).isNull()
        assertThat(withoutMetadata?.rules?.etag).isNull()
    }

    @Test
    fun `M return null W decodeRulesBinary() {body does not decode, or fetchedAt is not finite}`() {
        // Given
        val body = checkNotNull(ProtobufBase64.decode(RULES_RESPONSE))

        // Then
        // The browser's configurationFromRulesBinary throws for a body that does not decode.
        assertThat(testedCodec.decodeRulesBinary(byteArrayOf(0x0A, 0x04))).isNull()
        for (fetchedAt in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            assertThat(testedCodec.decodeRulesBinary(body, fetchedAt)).isNull()
        }
    }

    @Test
    fun `M leave out the retrieval metadata and created_at W identity()`() {
        // Given
        val body = checkNotNull(ProtobufBase64.decode(RULES_RESPONSE))
        // created_at, field 1: seconds 1 and nanos 2.
        val response = ProtobufBase64.encode(byteArrayOf(0x0A, 0x04, 0x08, 0x01, 0x10, 0x02) + body)
        val wire = rulesWire(
            """{"response":"$response","fetchedAt":1731939819456,"etag":"rules-etag"}""",
            precomputed = PRECOMPUTED_ENTRY
        )

        // When
        val identity = json(checkNotNull(testedCodec.identity(testedCodec.decode(wire))))

        // Then
        // Like the string of the browser's computeConfigurationId: no fetchedAt, no etag, and no rules created_at.
        assertThat(identity.get("version").asInt).isEqualTo(1)
        assertThat(identity.getAsJsonObject("precomputed").keySet()).containsExactly("response")
        val rules = identity.getAsJsonObject("rules")
        assertThat(rules.keySet()).containsExactly("response")
        // The identity keeps the bytes of every other field.
        assertThat(ProtobufBase64.decode(rules.get("response").asString)).isEqualTo(body)
    }

    @Test
    fun `M evaluate with the evaluator of the entry W decode() {rules entry}`() {
        // Given
        val rules = checkNotNull(testedCodec.decode(rulesWire("""{"response":"$RULES_RESPONSE"}""")).rules)

        for (targetingKey in listOf("user-1", "user-2")) {
            // When
            val evaluation = rules.evaluator.evaluate(
                "browser-flag",
                false,
                RulesEvaluationContext.create(targetingKey, emptyMap()),
                System.currentTimeMillis()
            )

            // Then
            assertThat(evaluation.value).isTrue()
            assertThat(evaluation.variant).isEqualTo("on")
            assertThat(evaluation.reason).isEqualTo(RulesReason.STATIC)
            assertThat(evaluation.assignment?.allocationKey).isEqualTo("allocation")
        }
    }

    private fun rulesWire(rules: String, precomputed: String? = null): String = JsonObject().apply {
        addProperty("version", 1)
        precomputed?.let { add("precomputed", JsonParser.parseString(it)) }
        add("rules", JsonParser.parseString(rules))
    }.toString()

    private fun json(value: String): JsonObject = JsonParser.parseString(value).asJsonObject

    private val PortableFlagsConfiguration.errors: List<Failure>
        get() = listOfNotNull(configurationError, rulesError, precomputedError)

    private companion object {
        /** The browser's rules fixture: the Boolean flag `browser-flag`, which serves `on` (true) to everyone. */
        const val RULES_RESPONSE = "EgRwcm9kGigKDGJyb3dzZXItZmxhZxIYEAQaAigBIhAKCmFsbG9jYXRpb24iAiADKgJvbg=="
        const val DIGEST = "9817872c144b018abd77e3915bd77e2c27f4f534dccff8ffaca27361e3a5e1ee"
        const val ENCODING = """"obfuscated":true,"obfuscation":{
            "scheme":"flag-key-sha256-v1","salt":"000102030405060708090a0b0c0d0e0f"},"""

        fun precomputedResponse(key: String = "my-flag", encoding: String = ""): String =
            """{"data":{"attributes":{$encoding"createdAt":"2026-07-06T23:01:56.822Z","flags":{"$key":{
            "allocationKey":"alloc-1","variationKey":"true","variationType":"boolean","variationValue":true,
            "reason":"STATIC","doLog":true}}}}}"""

        val PRECOMPUTED_ENTRY = """{"response":${JsonPrimitive(precomputedResponse())},"etag":"precomputed-etag"}"""
    }
}
