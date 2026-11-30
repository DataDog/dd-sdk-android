/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.openfeature.internal.rules

import com.datadog.android.flags.openfeature.internal.rules.proto.Ufc
import com.datadog.android.flags.openfeature.internal.rules.proto.Ufc.Condition.KindCase
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.RepeatedTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

@ExtendWith(ForgeExtension::class)
internal class RulesConfigurationDecoderTest {

    @Test
    fun `M decode the browser SDK fixture W decode()`() {
        // When
        val configuration = decodeFixture(BROWSER_RULES_FIXTURE)

        // Then
        assertThat(configuration.environmentName).isEqualTo("prod")
        assertThat(configuration.stringsList).isEqualTo(listOf("on", "off", "US", "country"))
        assertThat(configuration.regexesList).isEqualTo(listOf("^US$"))
        val flag = checkNotNull(configuration.flagsMap["test-flag"]) { "Expected the flag test-flag" }
        assertThat(flag.variationType).isEqualTo(Ufc.VariationType.VARIATION_TYPE_BOOLEAN)
        assertThat(flag.allocationsList.map { it.key }).isEqualTo(listOf("allocation", "fallback"))
        assertThat(flag.allocationsList.map { it.logExposureEvent }).isEqualTo(listOf(true, false))
        val splits = flag.allocationsList.flatMap { it.splitsList }
        assertThat(splits.map { it.serialId }).isEqualTo(listOf(7, 7))
        assertThat(splits.map { it.reason })
            .isEqualTo(listOf(Ufc.Reason.REASON_TARGETING_MATCH, Ufc.Reason.REASON_SPLIT))
    }

    @Test
    fun `M decode the top-level fields W decode() {all-fields fixture}`() {
        // When
        val configuration = decodeFixture(ALL_FIELDS_FIXTURE)

        // Then
        assertThat(configuration.createdAt.seconds).isEqualTo(1_790_000_000L)
        assertThat(configuration.createdAt.nanos).isEqualTo(123)
        assertThat(configuration.environmentName).isEqualTo("staging")
        assertThat(configuration.environmentId).isEqualTo("6f9619ff-8b86-d011-b42d-00c04fc964ff")
        assertThat(configuration.observeFullEvaluationData).isTrue()
        assertThat(configuration.evaluatorParams.maxDependencyDepth).isEqualTo(8L)
        assertThat(configuration.stringsList).isEqualTo(listOf("on", "off", "country", "US", "plan", "ünïcödé-旗"))
        assertThat(configuration.jsonStringsList).isEqualTo(listOf("{\"enabled\":true}"))
        assertThat(configuration.flagsMap.keys).isEqualTo(setOf("all-variations", "unknown-enums"))
        assertThat(configuration.attributesList.map { it.kindCase }).isEqualTo(
            listOf(Ufc.AttributeReference.KindCase.TARGETING_KEY, Ufc.AttributeReference.KindCase.ATTRIBUTE_PATH)
        )
    }

    @Test
    fun `M decode every condition kind W decode() {all-fields fixture}`() {
        // When
        val conditions = decodeFixture(ALL_FIELDS_FIXTURE).conditionsList

        // Then
        assertThat(conditions.map { it.kindCase }).isEqualTo(
            listOf(
                KindCase.ALL,
                KindCase.ANY,
                KindCase.NUMERIC,
                KindCase.REGEX,
                KindCase.STRING_MEMBERSHIP,
                KindCase.SHA256_MEMBERSHIP,
                KindCase.ATTRIBUTE_PRESENCE,
                KindCase.VERSION,
                KindCase.STRING_COMPARISON,
                KindCase.SHA256_STRING_COMPARISON,
                KindCase.FLAG_EVALUATION_STRING_MEMBERSHIP
            )
        )
        assertThat(conditions[0].all.conditionIndexesList).isEqualTo(listOf(1, 2))
        assertThat(conditions[2].numeric.comparand).isEqualTo(2.5)
        assertThat(conditions[5].sha256Membership.sha256List.map { it.toByteArray() })
            .containsExactly(bytesOf(0x01, 0x02, 0x03), bytesOf(0xFF))
        assertThat(conditions[10].flagEvaluationStringMembership.variantKeyStringIndexesList).isEqualTo(listOf(0, 1))
    }

    @Test
    fun `M keep unknown enum values W decode() {all-fields fixture}`() {
        // When
        val flag = checkNotNull(decodeFixture(ALL_FIELDS_FIXTURE).flagsMap["unknown-enums"]) { "Expected a flag" }

        // Then
        assertThat(flag.variationTypeValue).isEqualTo(42)
        assertThat(flag.allocationsList.flatMap { it.splitsList }.map { it.reasonValue }).isEqualTo(listOf(77))
    }

    @Test
    fun `M skip unknown fields of every wire type W decode()`() {
        // Given
        // Fields 1000 to 1003, unknown to the schema: a varint, a fixed64, 3 length-delimited bytes and a fixed32.
        val unknownFields = bytesOf(
            0xC0, 0x3E, 0x01,
            0xC9, 0x3E, 1, 2, 3, 4, 5, 6, 7, 8,
            0xD2, 0x3E, 0x03, 1, 2, 3,
            0xDD, 0x3E, 1, 2, 3, 4
        )

        // When
        val configuration = RulesConfigurationDecoder.decode(readFixture(BROWSER_RULES_FIXTURE) + unknownFields)

        // Then
        assertThat(configuration?.flagsMap).isEqualTo(decodeFixture(BROWSER_RULES_FIXTURE).flagsMap)
    }

    @Test
    fun `M return an empty configuration W decode() {no bytes}`() {
        // When / Then
        assertThat(
            RulesConfigurationDecoder.decode(ByteArray(0))
        ).isEqualTo(Ufc.FlagsConfiguration.getDefaultInstance())
    }

    @Test
    fun `M return null W decode() {truncated value}`() {
        // Given
        // Field 1 declares 5 bytes, but only 1 byte follows.
        val bytes = bytesOf(0x0A, 0x05, 0x01)

        // When / Then
        assertThat(RulesConfigurationDecoder.decode(bytes)).isNull()
    }

    @Test
    fun `M return null W decode() {invalid UTF-8 in a string}`() {
        // Given
        // `environment_name` holds 0xC3 0x28, which is not valid UTF-8.
        val bytes = bytesOf(0x12, 0x02, 0xC3, 0x28)

        // When / Then
        assertThat(RulesConfigurationDecoder.decode(bytes)).isNull()
    }

    @RepeatedTest(16)
    fun `M never throw W decode() {corrupted fixture}`(forge: Forge) {
        repeat(CORRUPTED_INPUTS_PER_TEST) {
            // Given
            val bytes = readFixture(forge.anElementFrom(ALL_FIELDS_FIXTURE, BROWSER_RULES_FIXTURE))
            repeat(forge.anInt(min = 1, max = 4)) {
                bytes[forge.anInt(min = 0, max = bytes.size)] = forge.anInt(min = 0, max = 256).toByte()
            }
            val corrupted = if (forge.aBool()) bytes.copyOf(forge.anInt(min = 0, max = bytes.size)) else bytes

            // When / Then
            assertDoesNotThrow { RulesConfigurationDecoder.decode(corrupted) }
        }
    }

    private fun decodeFixture(name: String): RulesConfiguration {
        return checkNotNull(RulesConfigurationDecoder.decode(readFixture(name))) { "Expected a configuration" }
    }

    private fun readFixture(name: String): ByteArray {
        return checkNotNull(javaClass.classLoader?.getResourceAsStream(name)) { "Missing $name" }.use { it.readBytes() }
    }

    private fun bytesOf(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    companion object {
        // The rules response of the browser SDK fixture `rules-v1-wire.json`, so both SDKs decode the same bytes.
        private const val BROWSER_RULES_FIXTURE = "rules/browser-rules.binpb"

        // `rules/all-fields.txtpb`, encoded by protoc. It uses every message, field, oneof case and enum.
        private const val ALL_FIELDS_FIXTURE = "rules/all-fields.binpb"

        private const val CORRUPTED_INPUTS_PER_TEST = 200
    }
}
