/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.tracking

import com.datadog.android.flags.internal.model.PrecomputedFlag
import com.datadog.android.flags.internal.model.SplitFeature
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.utils.forge.ForgeConfigurator
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.json.JSONObject
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.RepeatedTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

@ExtendWith(ForgeExtension::class)
@ForgeConfiguration(ForgeConfigurator::class)
internal class ExposureCacheEntryTest {

    @StringForgery
    lateinit var fakeFlagKey: String

    @StringForgery
    lateinit var fakeConfigurationId: String

    @Forgery
    lateinit var fakeContext: EvaluationContext

    private lateinit var fakeFlag: PrecomputedFlag
    private lateinit var fakeEntry: ExposureCacheEntry

    @BeforeEach
    fun `set up`(forge: Forge) {
        fakeFlag = forge.getForgery<PrecomputedFlag>().copy(doLog = true)
        fakeEntry = ExposureCacheEntry.create(fakeFlagKey, fakeFlag, fakeContext, fakeConfigurationId)
    }

    @Test
    fun `M create the same entry W create() {same exposure, attributes in another order}`() {
        // Given
        val reordered = fakeContext.copy(
            attributes = fakeContext.attributes.entries.reversed().associate { it.key to it.value }
        )

        // When
        val entry = ExposureCacheEntry.create(fakeFlagKey, fakeFlag.copy(), reordered, fakeConfigurationId)

        // Then
        assertThat(entry).isEqualTo(fakeEntry)
    }

    @Test
    fun `M change the key and the value W create() {new flag, targeting key or attributes}`(
        @StringForgery fakeOther: String
    ) {
        // When
        val entries = listOf(
            ExposureCacheEntry.create(fakeFlagKey + fakeOther, fakeFlag, fakeContext, fakeConfigurationId),
            ExposureCacheEntry.create(
                fakeFlagKey,
                fakeFlag,
                fakeContext.copy(targetingKey = fakeContext.targetingKey + fakeOther),
                fakeConfigurationId
            ),
            ExposureCacheEntry.create(
                fakeFlagKey,
                fakeFlag,
                fakeContext.copy(attributes = fakeContext.attributes + (KEY_PREFIX + fakeOther to fakeOther)),
                fakeConfigurationId
            )
        )

        // Then
        entries.forEach {
            assertThat(it.key).isNotEqualTo(fakeEntry.key)
            assertThat(it.value).isNotEqualTo(fakeEntry.value)
        }
        assertThat(entries.map { it.key }).doesNotHaveDuplicates()
    }

    @Test
    fun `M change only the value W create() {new allocation, variant, serial id or configuration id}`(
        @StringForgery fakeOther: String,
        @LongForgery(min = 0L) fakeSerialId: Long
    ) {
        // When
        val entries = listOf(
            entryFor(fakeFlag.copy(allocationKey = fakeFlag.allocationKey + fakeOther)),
            entryFor(fakeFlag.copy(variationKey = fakeFlag.variationKey + fakeOther)),
            entryFor(fakeFlag.copy(serialId = null)),
            entryFor(fakeFlag.copy(serialId = fakeSerialId)),
            entryFor(fakeFlag.copy(serialId = fakeSerialId xor 1L)),
            entryFor(fakeFlag, configurationId = null),
            entryFor(fakeFlag, configurationId = fakeConfigurationId + fakeOther)
        ).filter { it != fakeEntry }

        // Then
        assertThat(entries).hasSizeGreaterThanOrEqualTo(6)
        entries.forEach {
            assertThat(it.key).isEqualTo(fakeEntry.key)
            assertThat(it.value).isNotEqualTo(fakeEntry.value)
        }
        assertThat(entries.map { it.value }).doesNotHaveDuplicates()
    }

    @Test
    fun `M create the same entry W create() {only features, value, reason or extra logging change}`(
        @StringForgery fakeOther: String
    ) {
        // When
        val entries = listOf(
            entryFor(fakeFlag.copy(features = listOf(SplitFeature(fakeOther, fakeOther, listOf("EXPOSURE"))))),
            entryFor(fakeFlag.copy(variationValue = fakeFlag.variationValue + fakeOther)),
            entryFor(fakeFlag.copy(reason = fakeFlag.reason + fakeOther)),
            entryFor(fakeFlag.copy(extraLogging = JSONObject().put(fakeOther, fakeOther))),
            entryFor(fakeFlag.copy(observeFullEvaluationData = !fakeFlag.observeFullEvaluationData))
        )

        // Then
        assertThat(entries).containsOnly(fakeEntry)
    }

    @Test
    fun `M separate attribute keys and values W create() {same text, other split}`(
        @StringForgery fakeFirst: String,
        @StringForgery fakeSecond: String
    ) {
        // Given
        val context = EvaluationContext(fakeContext.targetingKey, mapOf(fakeFirst + fakeSecond to fakeSecond))
        val otherContext = EvaluationContext(fakeContext.targetingKey, mapOf(fakeFirst to fakeSecond + fakeSecond))

        // When
        val entry = ExposureCacheEntry.create(fakeFlagKey, fakeFlag, context, fakeConfigurationId)
        val otherEntry = ExposureCacheEntry.create(fakeFlagKey, fakeFlag, otherContext, fakeConfigurationId)

        // Then
        assertThat(entry.key).isNotEqualTo(otherEntry.key)
    }

    @RepeatedTest(8)
    fun `M read the entry W decode(encode())`(@LongForgery fakeKey: Long, @LongForgery fakeValue: Long) {
        // Given
        val entry = ExposureCacheEntry(fakeKey, fakeValue)

        // When
        val decoded = ExposureCacheEntry.decode(entry.encode())

        // Then
        assertThat(decoded).isEqualTo(entry)
    }

    @Test
    fun `M return null W decode() {not an encoded entry}`(
        @StringForgery(regex = "[0-9a-f]{31}") fakeShort: String,
        @StringForgery(regex = "[0-9a-f]{33}") fakeLong: String,
        @StringForgery(regex = "[0-9a-f]{16}[g-z]{16}") fakeNotHex: String
    ) {
        // When / Then
        assertThat(ExposureCacheEntry.decode(fakeShort)).isNull()
        assertThat(ExposureCacheEntry.decode(fakeLong)).isNull()
        assertThat(ExposureCacheEntry.decode(fakeNotHex)).isNull()
    }

    private fun entryFor(flag: PrecomputedFlag, configurationId: String? = fakeConfigurationId) =
        ExposureCacheEntry.create(fakeFlagKey, flag, fakeContext, configurationId)

    private companion object {
        // Forged attribute keys are alphabetical, so this prefix never clashes with them.
        const val KEY_PREFIX = "0"
    }
}
