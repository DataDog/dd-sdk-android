/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition.mapper

import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.widget.ListView
import com.datadog.android.sessionreplay.internal.composition.PixelRasterBudget
import fr.xgouchet.elmyr.annotation.IntForgery
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
internal class DefaultListSelectorRasterizerTest {

    @Mock
    lateinit var mockList: ListView

    @Mock
    lateinit var mockSelector: Drawable

    private val testedRasterizer = DefaultListSelectorRasterizer()

    private var fakeWidth = 0
    private var fakeHeight = 0

    @BeforeEach
    fun `set up`(
        @IntForgery(min = 1, max = 1000) fakeSelectorWidth: Int,
        @IntForgery(min = 1, max = 1000) fakeSelectorHeight: Int
    ) {
        fakeWidth = fakeSelectorWidth
        fakeHeight = fakeSelectorHeight
        whenever(mockList.isPressed) doReturn true
        whenever(mockList.selector) doReturn mockSelector
        whenever(mockSelector.bounds) doReturn Rect(0, 0, fakeWidth, fakeHeight)
    }

    @Test
    fun `M ask for the size of the selector W rasterize()`() {
        // Given
        val fakeAsked = mutableListOf<Pair<Int, Int>>()

        // When
        testedRasterizer.rasterize(mockList, PixelRasterBudget()) { widthPx, heightPx ->
            fakeAsked += widthPx to heightPx
            false
        }

        // Then
        assertThat(fakeAsked).containsExactly(fakeWidth to fakeHeight)
    }

    @Test
    fun `M not draw the selector W rasterize() { size refused }`() {
        // When
        val result = testedRasterizer.rasterize(mockList, PixelRasterBudget()) { _, _ -> false }

        // Then
        assertThat(result).isNull()
        verify(mockSelector, never()).draw(any())
    }
}
