/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

import com.datadog.android.flags.internal.rules.UfcCondition.Kind
import com.datadog.android.flags.utils.forge.ForgeConfigurator
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.RepeatedTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.util.concurrent.TimeUnit

@ExtendWith(ForgeExtension::class)
@ForgeConfiguration(ForgeConfigurator::class)
internal class RulesConfigurationDecoderTest {

    @Test
    fun `M decode the browser SDK fixture W decode()`() {
        // When
        val configuration = decodeFixture(BROWSER_RULES_FIXTURE)

        // Then
        assertThat(configuration.environmentName).isEqualTo("prod")
        assertThat(configuration.strings).isEqualTo(listOf("on", "off", "US", "country"))
        assertThat(configuration.regexes).isEqualTo(listOf("^US$"))
        val flag = checkNotNull(configuration.flags["test-flag"]) { "Expected the flag test-flag" }
        assertThat(flag.variationType).isEqualTo(UfcVariationType.BOOLEAN)
        assertThat(flag.allocations.map { it.key }).isEqualTo(listOf("allocation", "fallback"))
        assertThat(flag.allocations.map { it.logExposureEvent }).isEqualTo(listOf(true, false))
        val splits = flag.allocations.flatMap { it.splits }
        assertThat(splits.map { it.serialId }).isEqualTo(listOf(7, 7))
        assertThat(splits.map { it.reason }).isEqualTo(listOf(UfcReason.TARGETING_MATCH, UfcReason.SPLIT))
    }

    @Test
    fun `M decode the top-level fields and attribute references W decode() {all-fields fixture}`() {
        // When
        val configuration = decodeFixture(ALL_FIELDS_FIXTURE)

        // Then
        assertThat(configuration.createdAt).isEqualTo(UfcTimestamp(seconds = 1_790_000_000, nanos = 123))
        assertThat(configuration.environmentName).isEqualTo("staging")
        assertThat(configuration.environmentId).isEqualTo("6f9619ff-8b86-d011-b42d-00c04fc964ff")
        assertThat(configuration.observeFullEvaluationData).isTrue()
        assertThat(configuration.evaluatorParams).isEqualTo(UfcEvaluatorParams(maxDependencyDepth = 8))
        assertThat(configuration.strings).isEqualTo(ALL_FIELDS_STRINGS)
        assertThat(configuration.regexes).isEqualTo(listOf("^user-[0-9]+$"))
        assertThat(configuration.jsonStrings).isEqualTo(listOf("{\"enabled\":true}"))
        assertThat(configuration.versions).isEqualTo(listOf(UfcVersion(listOf("1", "2", "3"), listOf("beta", "1"))))
        assertThat(configuration.flags.keys).isEqualTo(setOf("all-variations", "unknown-enums"))
        assertThat(configuration.attributes).isEqualTo(
            listOf(
                UfcAttributeReference(UfcAttributeReference.Kind.TargetingKey),
                UfcAttributeReference(
                    UfcAttributeReference.Kind.AttributePath(
                        UfcAttributePath(
                            listOf(
                                UfcAttributePathSegment(UfcAttributePathSegment.Kind.ObjectKeyStringIndex(2)),
                                UfcAttributePathSegment(UfcAttributePathSegment.Kind.ArrayIndex(0))
                            )
                        )
                    )
                )
            )
        )
    }

    @Test
    fun `M decode every condition kind W decode() {all-fields fixture}`() {
        // When
        val kinds = decodeFixture(ALL_FIELDS_FIXTURE).conditions.map { it.kind }

        // Then
        assertThat(kinds).hasSize(11)
        assertThat(kinds[0]).isEqualTo(Kind.AllOf(UfcConditionOperands(listOf(1, 2))))
        assertThat(kinds[1]).isEqualTo(Kind.AnyOf(UfcConditionOperands(listOf(3))))
        assertThat(kinds[2]).isEqualTo(
            Kind.Numeric(UfcNumericCondition(1, UfcNumericComparator.GREATER_THAN_OR_EQUAL, comparand = 2.5))
        )
        assertThat(kinds[3]).isEqualTo(Kind.Regex(UfcRegexCondition(0, regexIndex = 0, negate = true)))
        assertThat(kinds[4]).isEqualTo(
            Kind.StringMembership(UfcStringMembershipCondition(1, listOf(3, 5), negate = false))
        )
        assertThat(kinds[6]).isEqualTo(Kind.AttributePresence(UfcAttributePresenceCondition(1, expectNull = true)))
        assertThat(kinds[7]).isEqualTo(
            Kind.Version(UfcVersionCondition(1, UfcVersionComparator.LESS_THAN, versionIndex = 0))
        )
        assertThat(kinds[8]).isEqualTo(
            Kind.StringComparison(
                UfcStringComparisonCondition(1, UfcStringComparator.ENDS_WITH, stringIndex = 4, negate = true)
            )
        )
        assertThat(kinds[10]).isEqualTo(
            Kind.FlagEvaluationStringMembership(
                UfcFlagEvaluationStringMembershipCondition(0, listOf(0, 1), negate = true)
            )
        )
    }

    @Test
    fun `M decode the SHA-256 conditions W decode() {all-fields fixture}`() {
        // When
        val kinds = decodeFixture(ALL_FIELDS_FIXTURE).conditions.map { it.kind }

        // Then
        val membership = checkNotNull(kinds[5] as? Kind.Sha256Membership) { "Expected a SHA-256 membership" }
        assertThat(membership.condition.attributeIndex).isEqualTo(0)
        assertThat(membership.condition.salt).isEqualTo("salt".toByteArray())
        assertThat(membership.condition.sha256).containsExactly(bytesOf(0x01, 0x02, 0x03), bytesOf(0xFF))
        assertThat(membership.condition.negate).isTrue()
        val comparison = checkNotNull(kinds[9] as? Kind.Sha256StringComparison) { "Expected a SHA-256 comparison" }
        assertThat(comparison.condition.attributeIndex).isEqualTo(0)
        assertThat(comparison.condition.salt).isEqualTo("s".toByteArray())
        assertThat(comparison.condition.comparator).isEqualTo(UfcSha256StringComparator.STARTS_WITH)
        assertThat(comparison.condition.length).isEqualTo(4)
        assertThat(comparison.condition.sha256).isEqualTo(bytesOf(0xAA, 0xBB))
        assertThat(comparison.condition.negate).isFalse()
    }

    @Test
    fun `M decode every variation value W decode() {all-fields fixture}`() {
        // When
        val flag = checkNotNull(decodeFixture(ALL_FIELDS_FIXTURE).flags["all-variations"]) { "Expected a flag" }

        // Then
        assertThat(flag.minimumFeatureLevel).isEqualTo(2)
        assertThat(flag.variationType).isEqualTo(UfcVariationType.JSON)
        assertThat(flag.variations).isEqualTo(
            listOf(
                UfcVariation(0, UfcVariation.Value.StringValueIndex(1)),
                UfcVariation(1, UfcVariation.Value.IntegerValue(-9_007_199_254_740_993)),
                UfcVariation(2, UfcVariation.Value.NumericValue(-0.125)),
                UfcVariation(3, UfcVariation.Value.BooleanValue(true)),
                UfcVariation(4, UfcVariation.Value.JsonStringIndex(0))
            )
        )
    }

    @Test
    fun `M decode the allocations and splits W decode() {all-fields fixture}`() {
        // When
        val flag = checkNotNull(decodeFixture(ALL_FIELDS_FIXTURE).flags["all-variations"]) { "Expected a flag" }

        // Then
        assertThat(flag.allocations).isEqualTo(
            listOf(
                UfcAllocation(
                    key = "targeted",
                    targetingConditionIndex = 0,
                    partitionKey = listOf(
                        UfcPartitionKey(UfcPartitionKey.Kind.Time),
                        UfcPartitionKey(UfcPartitionKey.Kind.ShardMd5(UfcMd5ShardPartitionKey("salt", 0, 10_000)))
                    ),
                    splits = listOf(
                        UfcSplit(
                            ranges = listOf(UfcPartitionRange(from = 0, to = 5_000), UfcPartitionRange(null, 10_000)),
                            variationIndex = 4,
                            serialId = -3,
                            reason = UfcReason.TARGETING_MATCH,
                            features = listOf(
                                UfcFeature("team", UfcFeature.Value.StringValue("growth"), listOf("rum", "exposures")),
                                UfcFeature("weight", UfcFeature.Value.NumberValue(0.5), emptyList()),
                                UfcFeature("beta", UfcFeature.Value.BoolValue(true), emptyList())
                            )
                        )
                    ),
                    logExposureEvent = true,
                    randomizationActivatedAt = UfcTimestamp(seconds = 1_780_000_000, nanos = 999)
                ),
                UfcAllocation(
                    key = "fallback",
                    targetingConditionIndex = null,
                    partitionKey = emptyList(),
                    splits = listOf(UfcSplit(emptyList(), 0, serialId = null, UfcReason.STATIC, emptyList())),
                    logExposureEvent = false,
                    randomizationActivatedAt = null
                )
            )
        )
    }

    @Test
    fun `M keep unknown enum values W decode() {all-fields fixture}`() {
        // When
        val flag = checkNotNull(decodeFixture(ALL_FIELDS_FIXTURE).flags["unknown-enums"]) { "Expected a flag" }

        // Then
        assertThat(flag.variationType).isEqualTo(UfcVariationType(42))
        assertThat(flag.allocations.flatMap { it.splits }.map { it.reason }).isEqualTo(listOf(UfcReason(77)))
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
        assertThat(configuration).isEqualTo(decodeFixture(BROWSER_RULES_FIXTURE))
    }

    @Test
    fun `M skip an unknown group W decode()`() {
        // Given
        // Field 1000 as a group, holding a varint and a string. proto3 has no groups, but protobuf-java and
        // SwiftProtobuf skip a group like any other unknown field.
        val unknownGroup = bytesOf(0xC3, 0x3E, 0x08, 0x05, 0x12, 0x01, 0x61, 0xC4, 0x3E)

        // When
        val configuration = RulesConfigurationDecoder.decode(readFixture(BROWSER_RULES_FIXTURE) + unknownGroup)

        // Then
        assertThat(configuration).isEqualTo(decodeFixture(BROWSER_RULES_FIXTURE))
    }

    @Test
    fun `M skip a known field with another wire type W decode()`() {
        // Given
        // `environment_name` (field 2) as a fixed32, then as "A". In the flag "f", `minimum_feature_level` (field 1)
        // as a fixed32, as a packed run (only a repeated number field accepts one), then as 3. protobuf-java and
        // SwiftProtobuf skip each value with the wrong wire type like an unknown field.
        val bytes = bytesOf(
            0x15, 1, 2, 3, 4, 0x12, 0x01, 0x41,
            0x1A, 0x0F, 0x0A, 0x01, 0x66, 0x12, 0x0A, 0x0D, 1, 2, 3, 4, 0x0A, 0x01, 0x07, 0x08, 0x03
        )

        // When
        val configuration = checkNotNull(RulesConfigurationDecoder.decode(bytes)) { "Expected a configuration" }

        // Then
        assertThat(configuration.environmentName).isEqualTo("A")
        assertThat(configuration.flags.getValue("f").minimumFeatureLevel).isEqualTo(3)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("decodingCases")
    fun `M give the expected outcome W decode() {shared decoding vectors}`(
        case: DecodingCases.Case
    ) {
        // When
        val configuration = RulesConfigurationDecoder.decode(case.bytes)

        // Then
        assertThat(configuration != null).describedAs(case.name).isEqualTo(case.isAccepted)
    }

    @Test
    fun `M merge repeated message fields W decode() {two concatenated configurations}`() {
        // Given
        // Protobuf decodes concatenated messages as one merged message.
        val bytes = readFixture(ALL_FIELDS_FIXTURE) + readFixture(MERGE_UPDATE_FIXTURE)

        // When
        val configuration = checkNotNull(RulesConfigurationDecoder.decode(bytes)) { "Expected a configuration" }

        // Then
        assertThat(configuration.createdAt).isEqualTo(UfcTimestamp(seconds = 1_790_000_000, nanos = 5))
        assertThat(configuration.environmentName).isEqualTo("production")
        assertThat(configuration.evaluatorParams).isEqualTo(UfcEvaluatorParams(maxDependencyDepth = 8))
        assertThat(configuration.strings).isEqualTo(ALL_FIELDS_STRINGS + "extra")
        assertThat(configuration.conditions).hasSize(12)
        // A map entry replaces the value of the same key: it is not merged.
        assertThat(configuration.flags["all-variations"])
            .isEqualTo(UfcFlag(9, UfcVariationType.UNSPECIFIED, emptyList(), emptyList()))
    }

    @Test
    fun `M merge the same oneof case W decode() {condition with numeric twice}`() {
        // Given
        // `conditions` holds `numeric { attribute_index: 1 }` then `numeric { comparand: 2.5 }`.
        val bytes = bytesOf(0x4A, 0x0F, 0x1A, 0x02, 0x08, 0x01, 0x1A, 0x09, 0x19, 0, 0, 0, 0, 0, 0, 0x04, 0x40)

        // When
        val configuration = checkNotNull(RulesConfigurationDecoder.decode(bytes)) { "Expected a configuration" }

        // Then
        assertThat(configuration.conditions).isEqualTo(
            listOf(UfcCondition(Kind.Numeric(UfcNumericCondition(1, UfcNumericComparator.UNSPECIFIED, 2.5))))
        )
    }

    @Test
    fun `M keep the last oneof case W decode() {condition with numeric then regex}`() {
        // Given
        // `conditions` holds `numeric { attribute_index: 1 }` then `regex { regex_index: 3 }`.
        val bytes = bytesOf(0x4A, 0x08, 0x1A, 0x02, 0x08, 0x01, 0x22, 0x02, 0x10, 0x03)

        // When
        val configuration = checkNotNull(RulesConfigurationDecoder.decode(bytes)) { "Expected a configuration" }

        // Then
        assertThat(configuration.conditions).isEqualTo(
            listOf(UfcCondition(Kind.Regex(UfcRegexCondition(0, regexIndex = 3, negate = false))))
        )
    }

    @Test
    fun `M merge the occurrences of a list case W decode() {unknown and wrong-wire-type fields between them}`() {
        // Given
        // Each message comes in two occurrences. Between them come an unknown field and fields with the wrong wire
        // type: the same field and, in the condition, another oneof case. The decoder skips these fields, so the two
        // occurrences still merge.
        val skipped = varintField(UNKNOWN_FIELD, 9)
        val condition = field(
            9,
            field(1, varintField(1, 1)),
            skipped,
            varintField(1, 7),
            varintField(2, 8),
            field(1, varintField(1, 2))
        )
        val attribute = field(
            4,
            field(2, field(1, varintField(1, 4))),
            skipped,
            varintField(2, 7),
            field(2, field(1, varintField(2, 5)))
        )
        val entry = field(
            3,
            field(1, "f".toByteArray()),
            field(2, field(3, varintField(1, 1))),
            skipped,
            varintField(2, 7),
            field(2, field(3, varintField(1, 2)))
        )

        // When
        val configuration = checkNotNull(RulesConfigurationDecoder.decode(condition + attribute + entry)) {
            "Expected a configuration"
        }

        // Then
        assertThat(configuration.conditions)
            .isEqualTo(listOf(UfcCondition(Kind.AllOf(UfcConditionOperands(listOf(1, 2))))))
        assertThat(configuration.attributes).isEqualTo(
            listOf(
                UfcAttributeReference(
                    UfcAttributeReference.Kind.AttributePath(
                        UfcAttributePath(
                            listOf(
                                UfcAttributePathSegment(UfcAttributePathSegment.Kind.ObjectKeyStringIndex(4)),
                                UfcAttributePathSegment(UfcAttributePathSegment.Kind.ArrayIndex(5))
                            )
                        )
                    )
                )
            )
        )
        assertThat(configuration.flags.getValue("f").variations.map { it.keyStringIndex }).isEqualTo(listOf(1, 2))
    }

    @Test
    fun `M start from an empty value W decode() {list case, another case, then the list case again}`() {
        // Given
        // Three conditions: `all { 1 }`, `any { 2 }`, `all { 3 }`; then `all { 1 }`, `numeric`, `all { 3 }`; then
        // `numeric { attribute_index: 1 }`, `all { 3 }`, `numeric { comparand: 2.5 }`. Then one attribute: the path
        // [4], the targeting key, then the path [5]. A case after another case starts from an empty value.
        val all = { index: Int -> field(1, varintField(1, index)) }
        val numericAttribute = field(3, varintField(1, 1))
        val numericComparand = field(3, bytesOf(0x19, 0, 0, 0, 0, 0, 0, 0x04, 0x40))
        val path = { index: Int -> field(2, field(1, varintField(1, index))) }
        val bytes = field(9, all(1), field(2, varintField(1, 2)), all(3)) +
            field(9, all(1), numericAttribute, all(3)) +
            field(9, numericAttribute, all(3), numericComparand) +
            field(4, path(4), field(1), path(5))

        // When
        val configuration = checkNotNull(RulesConfigurationDecoder.decode(bytes)) { "Expected a configuration" }

        // Then
        assertThat(configuration.conditions).isEqualTo(
            listOf(
                UfcCondition(Kind.AllOf(UfcConditionOperands(listOf(3)))),
                UfcCondition(Kind.AllOf(UfcConditionOperands(listOf(3)))),
                UfcCondition(Kind.Numeric(UfcNumericCondition(0, UfcNumericComparator.UNSPECIFIED, 2.5)))
            )
        )
        assertThat(configuration.attributes).isEqualTo(
            listOf(
                UfcAttributeReference(
                    UfcAttributeReference.Kind.AttributePath(
                        UfcAttributePath(
                            listOf(UfcAttributePathSegment(UfcAttributePathSegment.Kind.ObjectKeyStringIndex(5)))
                        )
                    )
                )
            )
        )
    }

    @Test
    fun `M replace the earlier entry W decode() {two map entries with the same key}`() {
        // Given
        // Two entries for "f", each with one variation, then one entry for "g" with its value twice.
        val value = { key: Int -> field(2, field(3, varintField(1, key))) }
        val bytes = field(3, field(1, "f".toByteArray()), value(1)) +
            field(3, field(1, "f".toByteArray()), value(2)) +
            field(3, field(1, "g".toByteArray()), value(3), value(4))

        // When
        val configuration = checkNotNull(RulesConfigurationDecoder.decode(bytes)) { "Expected a configuration" }

        // Then
        assertThat(configuration.flags.mapValues { (_, flag) -> flag.variations.map { it.keyStringIndex } })
            .isEqualTo(mapOf("f" to listOf(2), "g" to listOf(3, 4)))
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("splitMessages")
    fun `M decode in linear time W decode() {message split over many occurrences}`(message: SplitMessage) {
        // When
        val start = System.nanoTime()
        val configuration = RulesConfigurationDecoder.decode(message.bytes)
        val duration = System.nanoTime() - start

        // Then
        assertThat(configuration?.let(message.count)).isEqualTo(OCCURRENCES)
        assertThat(TimeUnit.NANOSECONDS.toMillis(duration))
            .describedAs("Decode time in milliseconds")
            .isLessThan(MAX_DECODE_MILLIS)
    }

    @Test
    fun `M return an empty configuration W decode() {no bytes}`() {
        // When
        val configuration = RulesConfigurationDecoder.decode(ByteArray(0))

        // Then
        assertThat(configuration).isEqualTo(
            UfcFlagsConfiguration(
                createdAt = null,
                environmentName = "",
                flags = emptyMap(),
                attributes = emptyList(),
                strings = emptyList(),
                regexes = emptyList(),
                versions = emptyList(),
                jsonStrings = emptyList(),
                conditions = emptyList(),
                observeFullEvaluationData = false,
                evaluatorParams = null,
                environmentId = ""
            )
        )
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
        // The rules response of the browser SDK fixture `rules-v1-wire.json`, so both SDKs decode the same bytes. It is
        // fetched from openfeature-js-client at the commit pinned in `ci/feature-flags-precomputed-fixtures.json`.
        private const val BROWSER_RULES_FIXTURE = "browser-rules/browser-rules.binpb"

        // `rules/all-fields.txtpb`, encoded by protoc. It uses every message, field, oneof case and enum.
        private const val ALL_FIELDS_FIXTURE = "rules/all-fields.binpb"
        private const val MERGE_UPDATE_FIXTURE = "rules/merge-update.binpb"

        private const val CORRUPTED_INPUTS_PER_TEST = 200

        private val ALL_FIELDS_STRINGS = listOf("on", "off", "country", "US", "plan", "ünïcödé-旗")

        // A field number that `ufc.proto` does not use in any message.
        private const val UNKNOWN_FIELD = 15

        // Each split message has this many occurrences of its field, each with one item of its list. A merge that
        // copies the list at each occurrence makes the decode time quadratic: 26 to 74 seconds for each message on a
        // laptop with JDK 17, instead of some milliseconds.
        private const val OCCURRENCES = 200_000
        private const val MAX_DECODE_MILLIS = 1_000L

        private const val SHA256_SIZE = 32

        @JvmStatic
        fun decodingCases(): List<DecodingCases.Case> = DecodingCases.all

        @JvmStatic
        fun splitMessages(): List<SplitMessage> {
            val condition = { case: Int, item: ByteArray -> field(9, repeated(field(case, item), OCCURRENCES)) }
            val flag = { item: ByteArray ->
                field(3, field(1, "f".toByteArray()), repeated(field(2, item), OCCURRENCES))
            }
            return listOf(
                SplitMessage("all", condition(1, varintField(1, 1))) {
                    (it.conditions.single().kind as? Kind.AllOf)?.operands?.conditionIndexes?.size
                },
                SplitMessage("string_membership", condition(5, varintField(2, 1))) {
                    (it.conditions.single().kind as? Kind.StringMembership)?.condition?.stringIndexes?.size
                },
                SplitMessage("sha256_membership", condition(6, field(3, ByteArray(SHA256_SIZE)))) {
                    (it.conditions.single().kind as? Kind.Sha256Membership)?.condition?.sha256?.size
                },
                SplitMessage("flag_evaluation_string_membership", condition(11, varintField(2, 1))) {
                    val kind = it.conditions.single().kind as? Kind.FlagEvaluationStringMembership
                    kind?.condition?.variantKeyStringIndexes?.size
                },
                SplitMessage("attribute_path", field(4, repeated(field(2, field(1)), OCCURRENCES))) {
                    (it.attributes.single().kind as? UfcAttributeReference.Kind.AttributePath)?.path?.segments?.size
                },
                SplitMessage("flag variations", flag(field(3))) { it.flags["f"]?.variations?.size },
                SplitMessage("flag allocations", flag(field(4))) { it.flags["f"]?.allocations?.size }
            )
        }

        /** A length-delimited field: its tag, then the length and the bytes of [values], one after the other. */
        private fun field(number: Int, vararg values: ByteArray): ByteArray {
            val value = values.fold(ByteArray(0), ByteArray::plus)
            return varint((number shl FIELD_SHIFT) or WIRE_LEN) + varint(value.size) + value
        }

        private fun varintField(number: Int, value: Int): ByteArray {
            return varint((number shl FIELD_SHIFT) or WIRE_VARINT) + varint(value)
        }

        private fun varint(value: Int): ByteArray {
            val bytes = mutableListOf<Byte>()
            var rest = value
            while (rest ushr 7 != 0) {
                bytes += ((rest and 0x7F) or 0x80).toByte()
                rest = rest ushr 7
            }
            bytes += rest.toByte()
            return bytes.toByteArray()
        }

        /** [count] copies of [bytes], one after the other. */
        private fun repeated(bytes: ByteArray, count: Int): ByteArray {
            return ByteArray(bytes.size * count) { bytes[it % bytes.size] }
        }
    }

    /** A message that the bytes split over [OCCURRENCES] occurrences of its field. [count] reads its list size. */
    class SplitMessage(
        private val name: String,
        val bytes: ByteArray,
        val count: (RulesConfiguration) -> Int?
    ) {
        override fun toString(): String = name
    }
}
