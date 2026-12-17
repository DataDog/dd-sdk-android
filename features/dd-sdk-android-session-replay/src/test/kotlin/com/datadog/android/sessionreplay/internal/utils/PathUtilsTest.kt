/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.utils

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.PathMeasure
import com.datadog.android.api.InternalLogger
import com.datadog.android.sessionreplay.internal.recorder.resources.BitmapCachesManager
import com.datadog.android.sessionreplay.internal.recorder.resources.HashGenerator
import com.datadog.android.sessionreplay.internal.utils.PathUtils.Companion.DEFAULT_MAX_PATH_LENGTH
import com.datadog.android.sessionreplay.recorder.wrappers.BitmapWrapper
import com.datadog.android.sessionreplay.recorder.wrappers.CanvasWrapper
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.IntForgery
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.annotation.StringForgery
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
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import kotlin.math.abs

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
internal class PathUtilsTest {
    private lateinit var testedUtils: PathUtils

    @Mock
    private lateinit var mockLogger: InternalLogger

    @Mock
    private lateinit var mockCanvasWrapper: CanvasWrapper

    @Mock
    private lateinit var mockBitmapWrapper: BitmapWrapper

    @Mock
    private lateinit var mockBitmapCachesManager: BitmapCachesManager

    @Mock
    private lateinit var mockBitmap: Bitmap

    @Mock
    private lateinit var mockCanvas: Canvas

    @LongForgery(min = 0xffffffff)
    var fakeCheckmarkColor: Long = 0L

    @Mock lateinit var mockGenerator: HashGenerator

    @Mock lateinit var mockPathMeasure: PathMeasure

    @Mock lateinit var mockPath: Path

    @StringForgery
    lateinit var fakeHash: String

    @BeforeEach
    fun `set up`(forge: Forge) {
        whenever(mockPathMeasure.getPosTan(any(), any(), any()))
            .thenReturn(true)

        val fakeContourLength = forge.aFloat(min = DEFAULT_MAX_PATH_LENGTH.toFloat())
        whenever(mockPathMeasure.length).thenReturn(fakeContourLength)

        testedUtils = PathUtils(
            logger = mockLogger,
            canvasWrapper = mockCanvasWrapper,
            bitmapWrapper = mockBitmapWrapper,
            bitmapCachesManager = mockBitmapCachesManager,
            md5Generator = mockGenerator
        )
    }

    @Test
    fun `M return null W convertPathToBitmap() { failed to create bitmap }`(
        @IntForgery fakeWidth: Int,
        @IntForgery fakeHeight: Int,
        @IntForgery fakeStrokeWidth: Int
    ) {
        // Given
        whenever(mockBitmapWrapper.createBitmap(any(), any(), any(), anyOrNull()))
            .thenReturn(null)

        // When
        val result = testedUtils.convertPathToBitmap(
            checkPath = mockPath,
            desiredWidth = fakeWidth,
            desiredHeight = fakeHeight,
            strokeWidth = fakeStrokeWidth,
            checkmarkColor = fakeCheckmarkColor.toInt()
        )

        // Then
        assertThat(result).isNull()
    }

    @Test
    fun `M return null W convertPathToBitmap() { failed to create canvas }`(
        @IntForgery fakeWidth: Int,
        @IntForgery fakeHeight: Int,
        @IntForgery fakeStrokeWidth: Int
    ) {
        // Given
        whenever(mockCanvasWrapper.createCanvas(any()))
            .thenReturn(null)

        // When
        val result = testedUtils.convertPathToBitmap(
            checkPath = mockPath,
            desiredWidth = fakeWidth,
            desiredHeight = fakeHeight,
            strokeWidth = fakeStrokeWidth,
            checkmarkColor = fakeCheckmarkColor.toInt()
        )

        // Then
        assertThat(result).isNull()
    }

    @Test
    fun `M return bitmap W convertPathToBitmap() { success }`(
        @IntForgery fakeWidth: Int,
        @IntForgery fakeHeight: Int,
        @IntForgery fakeStrokeWidth: Int
    ) {
        // Given
        whenever(mockBitmapWrapper.createBitmap(any(), any(), any(), anyOrNull()))
            .thenReturn(mockBitmap)

        whenever(mockCanvasWrapper.createCanvas(any()))
            .thenReturn(mockCanvas)

        // When
        val result = testedUtils.convertPathToBitmap(
            checkPath = mockPath,
            desiredWidth = fakeWidth,
            desiredHeight = fakeHeight,
            strokeWidth = fakeStrokeWidth,
            checkmarkColor = fakeCheckmarkColor.toInt()
        )

        // Then
        assertThat(result).isEqualTo(mockBitmap)
    }

    @Test
    fun `M return path W generateKeyForPath`() {
        // Given
        whenever(mockGenerator.generate(any())).thenReturn(fakeHash)
        whenever(mockPathMeasure.nextContour()).thenReturn(true)

        // When
        val result = testedUtils.generateKeyForPath(
            path = mockPath,
            pathMeasure = mockPathMeasure
        )

        // Then
        assertThat(result).isEqualTo(fakeHash)
    }

    @Test
    fun `M sample every contour up to its end W generateKeyForPath()`() {
        // Given
        useSampledPointsAsHash()
        val contourLengths = listOf(25f, 5f)
        var contourIndex = 0
        whenever(mockPathMeasure.length).thenAnswer { contourLengths[contourIndex] }
        whenever(mockPathMeasure.nextContour()).thenAnswer { ++contourIndex < contourLengths.size }
        whenever(mockPathMeasure.getPosTan(any(), any(), any())).thenAnswer {
            val pos = it.getArgument<FloatArray>(1)
            pos[0] = contourIndex.toFloat()
            pos[1] = it.getArgument(0)
            true
        }

        // When
        val result = testedUtils.generateKeyForPath(
            path = mockPath,
            sampleInterval = 10f,
            pathMeasure = mockPathMeasure
        )

        // Then
        assertThat(result).isEqualTo("0.0,0.0;0.0,10.0;0.0,20.0;0.0,25.0;1.0,0.0;1.0,5.0;")
    }

    @Test
    fun `M return different keys W generateKeyForPath() { paths sharing a starting point }`(
        @Mock mockOtherPathMeasure: PathMeasure
    ) {
        // Given
        useSampledPointsAsHash()
        stubStraightContour(mockPathMeasure, deltaY = 10f)
        stubStraightContour(mockOtherPathMeasure, deltaY = -10f)

        // When
        val key = testedUtils.generateKeyForPath(path = mockPath, pathMeasure = mockPathMeasure)
        val otherKey = testedUtils.generateKeyForPath(path = mockPath, pathMeasure = mockOtherPathMeasure)

        // Then
        assertThat(key).isNotEqualTo(otherKey)
    }

    @Test
    fun `M stop sampling at maxPoints W generateKeyForPath()`(
        @IntForgery(min = 1, max = 100) fakeMaxPoints: Int
    ) {
        // Given
        useSampledPointsAsHash()
        whenever(mockPathMeasure.nextContour()).thenReturn(true)

        // When
        val result = testedUtils.generateKeyForPath(
            path = mockPath,
            maxPoints = fakeMaxPoints,
            pathMeasure = mockPathMeasure
        )

        // Then
        assertThat(checkNotNull(result).count { it == ';' }).isEqualTo(fakeMaxPoints)
    }

    @Test
    fun `M return null W generateKeyForPath { empty points }`() {
        // Given
        val emptyPoints = "0.0,0.0;"
        whenever(mockGenerator.generate(emptyPoints.toByteArray())).thenReturn("")
        whenever(mockPathMeasure.length).thenReturn(0f)
        whenever(mockPathMeasure.nextContour()).thenReturn(false)

        // When
        val result = testedUtils.generateKeyForPath(
            path = mockPath,
            pathMeasure = mockPathMeasure
        )

        // Then
        assertThat(result).isNull()
    }

    private fun useSampledPointsAsHash() {
        whenever(mockGenerator.generate(any())).thenAnswer { String(it.getArgument<ByteArray>(0)) }
    }

    // A single vertical contour from (START, START) to (START, START + deltaY).
    private fun stubStraightContour(pathMeasure: PathMeasure, deltaY: Float) {
        whenever(pathMeasure.length).thenReturn(abs(deltaY))
        whenever(pathMeasure.nextContour()).thenReturn(false)
        whenever(pathMeasure.getPosTan(any(), any(), any())).thenAnswer {
            val distance = it.getArgument<Float>(0)
            val pos = it.getArgument<FloatArray>(1)
            pos[0] = START
            pos[1] = if (deltaY < 0f) START - distance else START + distance
            true
        }
    }

    private companion object {
        const val START = 5f
    }
}
