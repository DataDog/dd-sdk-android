/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource

internal class UfcBuilderTest {

    @ParameterizedTest(name = "{0}")
    @MethodSource("builders")
    fun `M copy the base and keep each built value W merge() + build()`(case: BuilderCase) {
        // Given
        // The base has one item in each list, in mutable lists: a builder that wrote into them would change the base.
        val testedBuilder = case.newBuilder()

        // When
        testedBuilder.merge(UfcReader(case.occurrence))
        val first = testedBuilder.build()
        testedBuilder.merge(UfcReader(case.occurrence))
        val second = testedBuilder.build()

        // Then
        assertThat(listsOf(case.base).map { it.size }).containsOnly(1)
        assertThat(listsOf(first).map { it.size }).containsOnly(2)
        assertThat(listsOf(second).map { it.size }).containsOnly(3)
    }

    /** A builder from [base], and [occurrence]: one occurrence of its message, with one item for each list. */
    class BuilderCase(
        private val name: String,
        val base: Any,
        val occurrence: ByteArray,
        val newBuilder: () -> UfcBuilder<Any>
    ) {
        override fun toString(): String = name
    }

    companion object {
        @JvmStatic
        fun builders(): List<BuilderCase> = listOf(
            builderCase("ConditionOperands", UfcConditionOperands(mutableListOf(0)), bytesOf(0x08, 0x01)) {
                UfcConditionOperands.Builder(it)
            },
            builderCase(
                "StringMembershipCondition",
                UfcStringMembershipCondition(0, mutableListOf(0), negate = false),
                bytesOf(0x10, 0x01)
            ) { UfcStringMembershipCondition.Builder(it) },
            builderCase(
                "Sha256MembershipCondition",
                UfcSha256MembershipCondition(0, ByteArray(0), mutableListOf(ByteArray(0)), negate = false),
                bytesOf(0x1A, 0x01, 0xAB)
            ) { UfcSha256MembershipCondition.Builder(it) },
            builderCase(
                "FlagEvaluationStringMembershipCondition",
                UfcFlagEvaluationStringMembershipCondition(0, mutableListOf(0), negate = false),
                bytesOf(0x10, 0x01)
            ) { UfcFlagEvaluationStringMembershipCondition.Builder(it) },
            builderCase(
                "AttributePath",
                UfcAttributePath(mutableListOf(UfcAttributePathSegment(null))),
                bytesOf(0x0A, 0x00)
            ) { UfcAttributePath.Builder(it) },
            builderCase(
                "Flag",
                UfcFlag(
                    0,
                    UfcVariationType.UNSPECIFIED,
                    mutableListOf(UfcVariation(0, null)),
                    mutableListOf(
                        UfcAllocation(
                            key = "",
                            targetingConditionIndex = null,
                            partitionKey = emptyList(),
                            splits = emptyList(),
                            logExposureEvent = false,
                            randomizationActivatedAt = null
                        )
                    )
                ),
                // One variation and one allocation, both empty.
                bytesOf(0x1A, 0x00, 0x22, 0x00)
            ) { UfcFlag.Builder(it) }
        )

        private fun <T : Any> builderCase(
            name: String,
            base: T,
            occurrence: ByteArray,
            newBuilder: (T) -> UfcBuilder<T>
        ): BuilderCase = BuilderCase(name, base, occurrence) { newBuilder(base) }

        /** The lists of a value that a builder returns. */
        private fun listsOf(value: Any): List<List<*>> = when (value) {
            is UfcConditionOperands -> listOf(value.conditionIndexes)
            is UfcStringMembershipCondition -> listOf(value.stringIndexes)
            is UfcSha256MembershipCondition -> listOf(value.sha256)
            is UfcFlagEvaluationStringMembershipCondition -> listOf(value.variantKeyStringIndexes)
            is UfcAttributePath -> listOf(value.segments)
            is UfcFlag -> listOf(value.variations, value.allocations)
            else -> error("Unexpected value: $value")
        }

        private fun bytesOf(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }
    }
}
