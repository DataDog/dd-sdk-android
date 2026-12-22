/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.processor

import com.datadog.android.sessionreplay.forge.ForgeConfigurator
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.BoolForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(ForgeConfigurator::class)
internal class OpaqueCoverersTest {

    private lateinit var testedOpaqueCoverers: OpaqueCoverers

    private lateinit var fakeOuterBounds: WireframeBounds

    private lateinit var fakeInnerBounds: WireframeBounds

    @BeforeEach
    fun `set up`(forge: Forge) {
        testedOpaqueCoverers = OpaqueCoverers()
        val left = forge.aLong(min = 0, max = 1000)
        val top = forge.aLong(min = 0, max = 1000)
        val width = forge.aLong(min = 3, max = 1000)
        val height = forge.aLong(min = 3, max = 1000)
        fakeOuterBounds = bounds(left, top, left + width, top + height)
        fakeInnerBounds = bounds(left + 1, top + 1, left + width - 1, top + height - 1)
    }

    @Test
    fun `M return false W checkCoveredAndAdd() { no stored bounds }`(@BoolForgery fakeIsOpaque: Boolean) {
        // When / Then
        assertThat(testedOpaqueCoverers.checkCoveredAndAdd(fakeInnerBounds, fakeIsOpaque)).isFalse
    }

    @Test
    fun `M return true W checkCoveredAndAdd() { inside stored opaque bounds }`(@BoolForgery fakeIsOpaque: Boolean) {
        // Given
        testedOpaqueCoverers.checkCoveredAndAdd(fakeOuterBounds, isOpaque = true)

        // When
        val isCovered = testedOpaqueCoverers.checkCoveredAndAdd(fakeInnerBounds, fakeIsOpaque)

        // Then
        assertThat(isCovered).isTrue
    }

    @Test
    fun `M return false W checkCoveredAndAdd() { partially overlapping stored bounds }`(
        @BoolForgery fakeIsOpaque: Boolean
    ) {
        // Given
        testedOpaqueCoverers.checkCoveredAndAdd(fakeInnerBounds, isOpaque = true)
        val fakeOverlappingBounds = fakeInnerBounds.copy(right = fakeOuterBounds.right)

        // When
        val isCovered = testedOpaqueCoverers.checkCoveredAndAdd(fakeOverlappingBounds, fakeIsOpaque)

        // Then
        assertThat(isCovered).isFalse
    }

    @Test
    fun `M not store bounds W checkCoveredAndAdd() { not opaque }`() {
        // Given
        testedOpaqueCoverers.checkCoveredAndAdd(fakeOuterBounds, isOpaque = false)

        // When
        val isCovered = testedOpaqueCoverers.checkCoveredAndAdd(fakeInnerBounds, isOpaque = false)

        // Then
        assertThat(isCovered).isFalse
    }

    @Test
    fun `M still cover inner bounds W checkCoveredAndAdd() { contained stored bounds replaced }`() {
        // Given
        testedOpaqueCoverers.checkCoveredAndAdd(fakeInnerBounds, isOpaque = true)
        testedOpaqueCoverers.checkCoveredAndAdd(fakeOuterBounds, isOpaque = true)
        val fakeBoundsOutsideInner = fakeOuterBounds.copy(right = fakeInnerBounds.left)

        // When
        val isInsideInnerCovered = testedOpaqueCoverers.checkCoveredAndAdd(fakeInnerBounds, isOpaque = false)
        val isOutsideInnerCovered = testedOpaqueCoverers.checkCoveredAndAdd(fakeBoundsOutsideInner, isOpaque = false)

        // Then
        assertThat(isInsideInnerCovered).isTrue
        assertThat(isOutsideInnerCovered).isTrue
    }

    @Test
    fun `M drop contained stored bounds W checkCoveredAndAdd() { opaque }`(
        @Mock mockBoundsUtils: BoundsUtils
    ) {
        // Given
        val fakeOtherBounds = fakeOuterBounds.copy(left = fakeOuterBounds.right, right = fakeOuterBounds.right + 1)
        testedOpaqueCoverers = OpaqueCoverers(mockBoundsUtils)
        whenever(mockBoundsUtils.isCovering(fakeOuterBounds, fakeInnerBounds)).thenReturn(true)
        testedOpaqueCoverers.checkCoveredAndAdd(fakeInnerBounds, isOpaque = true)
        testedOpaqueCoverers.checkCoveredAndAdd(fakeOuterBounds, isOpaque = true)

        // When
        testedOpaqueCoverers.checkCoveredAndAdd(fakeOtherBounds, isOpaque = false)

        // Then
        verify(mockBoundsUtils).isCovering(fakeOuterBounds, fakeOtherBounds)
        verify(mockBoundsUtils, never()).isCovering(fakeInnerBounds, fakeOtherBounds)
    }

    @Test
    fun `M return true W checkCoveredAndAdd() { equal stored bounds }`() {
        // Given
        testedOpaqueCoverers.checkCoveredAndAdd(fakeOuterBounds, isOpaque = true)

        // When
        val isCovered = testedOpaqueCoverers.checkCoveredAndAdd(fakeOuterBounds.copy(), isOpaque = true)

        // Then
        assertThat(isCovered).isTrue
    }

    @Test
    fun `M stop at the first covering bounds W checkCoveredAndAdd() { opaque }`(
        @Mock mockBoundsUtils: BoundsUtils
    ) {
        // Given
        val fakeOtherBounds = fakeOuterBounds.copy(left = fakeOuterBounds.right, right = fakeOuterBounds.right + 1)
        testedOpaqueCoverers = OpaqueCoverers(mockBoundsUtils)
        testedOpaqueCoverers.checkCoveredAndAdd(fakeOuterBounds, isOpaque = true)
        testedOpaqueCoverers.checkCoveredAndAdd(fakeOtherBounds, isOpaque = true)
        whenever(mockBoundsUtils.isCovering(fakeOuterBounds, fakeInnerBounds)).thenReturn(true)

        // When
        val isCovered = testedOpaqueCoverers.checkCoveredAndAdd(fakeInnerBounds, isOpaque = true)

        // Then
        assertThat(isCovered).isTrue
        verify(mockBoundsUtils, never()).isCovering(fakeOtherBounds, fakeInnerBounds)
        verify(mockBoundsUtils, never()).isCovering(fakeInnerBounds, fakeOuterBounds)
    }

    private fun bounds(left: Long, top: Long, right: Long, bottom: Long): WireframeBounds {
        return WireframeBounds(left, right, top, bottom, width = right - left, height = bottom - top)
    }
}
