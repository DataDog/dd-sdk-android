/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import com.datadog.android.sessionreplay.forge.ForgeConfigurator
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

@ExtendWith(ForgeExtension::class)
@ForgeConfiguration(ForgeConfigurator::class)
internal class CapturedSnapshotDifferTest {

    @ParameterizedTest
    @EnumSource(MutationContractScenario::class)
    fun `M produce the expected layer mutation W diff() { snapshot contract }`(
        scenario: MutationContractScenario,
        forge: Forge
    ) {
        // Given
        val fakeContract = forge.aMutationContractFixture(scenario)

        // When
        val mutation = CapturedSnapshotDiffer.diff(fakeContract.previous, fakeContract.current)

        // Then
        assertThat(mutation).isEqualTo(fakeContract.expected)
    }

    @Test
    fun `M return null W diff { scope differs }`(forge: Forge) {
        // Given
        val previous = forge.aCompositionTestTree()
        val current = forge.aCompositionTestTree(scopeValue = "other-view")

        // When
        val mutation = CapturedSnapshotDiffer.diff(previous.snapshot, current.snapshot)

        // Then
        assertThat(mutation).isNull()
    }

    @Test
    fun `M return null W diff { current has no root }`(forge: Forge) {
        // Given
        val tree = forge.aCompositionTestTree()
        val current = tree.snapshot.copy(root = null)

        // When
        val mutation = CapturedSnapshotDiffer.diff(tree.snapshot, current)

        // Then
        assertThat(mutation).isNull()
    }
}
