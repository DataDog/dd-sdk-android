/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.animation.Animation
import com.datadog.android.api.InternalLogger
import com.datadog.android.sessionreplay.internal.recorder.ViewUtilsInternal
import com.datadog.android.sessionreplay.utils.DrawableToColorMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.stub
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
internal class ViewOcclusionDetectorTest {
    @Mock lateinit var mockDrawableToColorMapper: DrawableToColorMapper

    @Mock lateinit var mockViewUtilsInternal: ViewUtilsInternal

    @Mock lateinit var mockInternalLogger: InternalLogger

    @Mock lateinit var mockBackView: View

    @Mock lateinit var mockFrontView: View

    @Mock lateinit var mockBackground: ColorDrawable

    @Mock lateinit var mockAnimation: Animation

    @ParameterizedTest
    @ValueSource(ints = [0, 1])
    fun `M retain animated siblings W occludedChildIndices()`(fakeAnimatedIndex: Int) {
        // Given
        val fakeChildren = listOf(mockBackView, mockFrontView)
        fakeChildren.forEach { child ->
            child.stub {
                on { width } doReturn 100
                on { height } doReturn 100
                on { scaleX } doReturn 1f
                on { scaleY } doReturn 1f
                on { alpha } doReturn 1f
                on { background } doReturn mockBackground
            }
        }
        @Suppress("DEPRECATION")
        whenever(mockBackground.opacity).thenReturn(PixelFormat.OPAQUE)
        whenever(mockDrawableToColorMapper.mapDrawableToColor(mockBackground, mockInternalLogger))
            .thenReturn(Color.BLACK)
        whenever(fakeChildren[fakeAnimatedIndex].animation).thenReturn(mockAnimation)
        val testedDetector = ViewOcclusionDetector(
            mockDrawableToColorMapper,
            mockViewUtilsInternal,
            mockInternalLogger
        )
        val fakeOrder = ViewGroupDrawingOrder(fakeChildren, isReliable = true)

        // When
        val result = testedDetector.occludedChildIndices(fakeOrder)

        // Then
        assertThat(result).isEmpty()
    }
}
