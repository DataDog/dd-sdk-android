/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.internal.granular

import android.graphics.Canvas
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.IntForgery
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mockito.mockConstruction
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions

@ExtendWith(ForgeExtension::class)
internal class ComposeHostClipTest {

    @Test
    fun `M give the part of the host that each region reads W hostClipRects()`(
        @IntForgery(min = 50, max = 2000) fakeWidth: Int,
        @IntForgery(min = 50, max = 2000) fakeHeight: Int,
        forge: Forge
    ) {
        // Given
        val fakeRegions = forge.aList(size = 8) {
            val left = anInt(min = -fakeWidth, max = fakeWidth * 2)
            val top = anInt(min = -fakeHeight, max = fakeHeight * 2)
            Rect(left, top, left + anInt(min = 1, max = fakeWidth), top + anInt(min = 1, max = fakeHeight))
        }

        // When
        val result = hostClipRects(fakeRegions, fakeWidth, fakeHeight)

        // Then
        val expected = fakeRegions.mapNotNull { region ->
            Rect(0, 0, fakeWidth, fakeHeight).takeIf { it.intersect(region) }
        }
        assertThat(result).isEqualTo(expected)
    }

    @Test
    fun `M leave out regions that read nothing W hostClipRects() { outside, empty or inverted }`(
        @IntForgery(min = 50, max = 2000) fakeWidth: Int,
        @IntForgery(min = 50, max = 2000) fakeHeight: Int
    ) {
        // Given
        val stubRead = Rect(1, 2, 20, 30)
        val fakeRegions = listOf(
            Rect(fakeWidth, 0, fakeWidth + 10, 10),
            Rect(0, fakeHeight + 1, 10, fakeHeight + 20),
            Rect(-20, -20, 0, 0),
            Rect(5, 5, 5, 20),
            Rect(5, 5, 20, 5),
            Rect(30, 30, 10, 10),
            stubRead
        )

        // When
        val result = hostClipRects(fakeRegions, fakeWidth, fakeHeight)

        // Then
        assertThat(result).containsExactly(stubRead)
    }

    @Test
    fun `M accept what intersectsHost() accepts W hostClipRects()`(
        @IntForgery(min = 50, max = 2000) fakeWidth: Int,
        @IntForgery(min = 50, max = 2000) fakeHeight: Int,
        forge: Forge
    ) {
        // Given
        val fakeRegions = forge.aList(size = 6) {
            val left = anInt(min = -fakeWidth * 2, max = fakeWidth * 3)
            val top = anInt(min = -fakeHeight * 2, max = fakeHeight * 3)
            Rect(left, top, left + anInt(min = 0, max = fakeWidth), top + anInt(min = 0, max = fakeHeight))
        }

        // When
        val result = hostClipRects(fakeRegions, fakeWidth, fakeHeight)

        // Then
        assertThat(result.isNotEmpty()).isEqualTo(fakeRegions.any { intersectsHost(it, fakeWidth, fakeHeight) })
    }

    @Test
    fun `M clip to the rectangle W clipToRects() { one rectangle }`(
        @IntForgery(min = 0, max = 500) fakeLeft: Int,
        @IntForgery(min = 0, max = 500) fakeTop: Int
    ) {
        // Given
        val mockCanvas: Canvas = mock()
        val fakeRect = Rect(fakeLeft, fakeTop, fakeLeft + 10, fakeTop + 20)

        // When
        clipToRects(mockCanvas, listOf(fakeRect))

        // Then
        verify(mockCanvas).clipRect(eq(fakeRect))
        verify(mockCanvas, never()).clipPath(any())
    }

    @Test
    fun `M clip to the union of the rectangles W clipToRects() { several rectangles }`(
        @IntForgery(min = 2, max = 9) fakeCount: Int
    ) {
        // Given
        val mockCanvas: Canvas = mock()
        val fakeRects = List(fakeCount) { Rect(it * 20, it * 30, it * 20 + 10, it * 30 + 10) }

        mockConstruction(Path::class.java).use { paths ->
            // When
            clipToRects(mockCanvas, fakeRects)

            // Then
            val path = paths.constructed().single()
            verify(path, times(fakeCount)).addRect(any<RectF>(), eq(Path.Direction.CW))
            verify(mockCanvas).clipPath(eq(path))
            verify(mockCanvas, never()).clipRect(any<Rect>())
        }
    }

    @Test
    fun `M leave the canvas alone W clipToRects() { no rectangle }`() {
        // Given
        val mockCanvas: Canvas = mock()

        // When
        clipToRects(mockCanvas, emptyList())

        // Then
        verifyNoInteractions(mockCanvas)
    }
}
