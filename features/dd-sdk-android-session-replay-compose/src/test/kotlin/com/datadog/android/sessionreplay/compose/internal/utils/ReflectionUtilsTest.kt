/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package com.datadog.android.sessionreplay.compose.internal.utils

import android.view.View
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.DrawModifier
import androidx.compose.ui.draw.paint
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.VectorPainter
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.layout.ModifierInfo
import androidx.compose.ui.platform.AndroidComposeView
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsNode
import coil.compose.AsyncImagePainter
import coil.request.SuccessResult
import com.datadog.android.sessionreplay.compose.test.elmyr.SessionReplayComposeForgeConfigurator
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import kotlinx.coroutines.flow.MutableStateFlow
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import coil3.compose.AsyncImagePainter as AsyncImagePainter3

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(SessionReplayComposeForgeConfigurator::class)
internal class ReflectionUtilsTest {

    private lateinit var testedReflectionUtils: ReflectionUtils

    @Mock
    private lateinit var mockSemanticsNode: SemanticsNode

    @Mock
    private lateinit var mockLayoutInfo: LayoutInfo

    @Mock
    private lateinit var mockCoordinates: LayoutCoordinates

    @Mock
    private lateinit var mockPainter: Painter

    @Mock
    private lateinit var mockBitmapPainter: BitmapPainter

    @Mock
    private lateinit var mockVectorPainter: VectorPainter

    @Mock
    private lateinit var mockCoilAsyncImagePainter: AsyncImagePainter

    @Mock
    private lateinit var mockCoil3AsyncImagePainter: AsyncImagePainter3

    @BeforeEach
    fun `set up`() {
        testedReflectionUtils = ReflectionUtils()
    }

    // region getBrushColors

    @Test
    fun `M retain raster fallback W isInactiveOverscrollModifier() { unrecognized draw modifier }`() {
        // Given
        val stubModifier = mock<DrawModifier>()

        // When
        val result = testedReflectionUtils.isInactiveOverscrollModifier(stubModifier)

        // Then
        assertThat(result).isFalse()
    }

    @Test
    fun `M return single-element list W getBrushColors { SolidColor }`() {
        // Given
        val fakeColor = Color.Red
        val solidBrush = SolidColor(fakeColor)

        // When
        val result = testedReflectionUtils.getBrushColors(solidBrush)

        // Then
        assertThat(result).containsExactly(fakeColor)
    }

    @Test
    fun `M return Color from SolidColor W getBrushColors { SolidColor with arbitrary color }`() {
        // Given — verify the value round-trips correctly, not just that the list is non-empty
        val fakeColor = Color(0xFF42A5F5.toInt())
        val solidBrush = SolidColor(fakeColor)

        // When
        val result = testedReflectionUtils.getBrushColors(solidBrush)

        // Then — verify the color value round-trips correctly through the list
        assertThat(result).containsExactly(fakeColor)
    }

    @Test
    fun `M return null W getBrushColors { non-SolidColor brush }`() {
        // Given — any non-SolidColor brush hits the reflection path. In the unit-test JVM,
        // ComposeReflection.Gradients.LinearGradientClass and siblings are null (the internal Compose classes
        // are not on the test classpath), so all three isInstance checks evaluate to false and the
        // when-expression takes the `else -> return null` branch (genuinely unrecognised type).
        // In production, a recognised gradient type with an unreadable colors field would return
        // emptyList() instead, making the two failure modes distinguishable in telemetry.
        val mockBrush = mock<Brush>()

        // When
        val result = testedReflectionUtils.getBrushColors(mockBrush)

        // Then
        assertThat(result).isNull()
    }

    // endregion

    // region getPainterCoordinates

    @Test
    fun `M return coordinates of painter node W getPainterCoordinates() { attached }`() {
        // Given
        whenever(mockCoordinates.isAttached) doReturn true
        stubModifierInfo(ModifierInfo(Modifier.paint(mockPainter), mockCoordinates))

        // When
        val result = testedReflectionUtils.getPainterCoordinates(mockSemanticsNode)

        // Then
        assertThat(result).isSameAs(mockCoordinates)
    }

    @Test
    fun `M return null W getPainterCoordinates() { detached }`() {
        // Given
        whenever(mockCoordinates.isAttached) doReturn false
        stubModifierInfo(ModifierInfo(Modifier.paint(mockPainter), mockCoordinates))

        // When
        val result = testedReflectionUtils.getPainterCoordinates(mockSemanticsNode)

        // Then
        assertThat(result).isNull()
    }

    @Test
    fun `M return null W getPainterCoordinates() { no painter modifier }`() {
        // Given
        whenever(mockCoordinates.isAttached) doReturn true
        stubModifierInfo(ModifierInfo(Modifier, mockCoordinates))

        // When
        val result = testedReflectionUtils.getPainterCoordinates(mockSemanticsNode)

        // Then
        assertThat(result).isNull()
    }

    // endregion

    // region isAsyncImagePainter

    @Test
    fun `M return true W isAsyncImagePainter() {Coil AsyncImagePainter}`() {
        // When / Then
        assertThat(testedReflectionUtils.isAsyncImagePainter(mockCoilAsyncImagePainter)).isTrue()
    }

    @Test
    fun `M return true W isAsyncImagePainter() {Coil 3 AsyncImagePainter}`() {
        // When / Then
        assertThat(testedReflectionUtils.isAsyncImagePainter(mockCoil3AsyncImagePainter)).isTrue()
    }

    @Test
    fun `M return false W isAsyncImagePainter() {built-in painter}`(forge: Forge) {
        // Given
        val fakePainter = forge.anElementFrom(mockBitmapPainter, mockVectorPainter, mockPainter)

        // When
        val result = testedReflectionUtils.isAsyncImagePainter(fakePainter)

        // Then
        assertThat(result).isFalse()
    }

    // endregion

    @Test
    fun `M return state painter W getNestedPainter() {Coil AsyncImagePainter}`() {
        // Given
        val mockLoadedPainter = mock<Painter>()
        val fakeState = AsyncImagePainter.State.Success(mockLoadedPainter, mock<SuccessResult>())
        val mockAsyncImagePainter = mock<AsyncImagePainter> {
            on { state } doReturn fakeState
        }

        // When
        val result = testedReflectionUtils.getNestedPainter(mockAsyncImagePainter)

        // Then
        assertThat(result).isSameAs(mockLoadedPainter)
    }

    @Test
    fun `M return null W getNestedPainter() {Coil AsyncImagePainter with empty state}`() {
        // Given
        val mockAsyncImagePainter = mock<AsyncImagePainter> {
            on { state } doReturn AsyncImagePainter.State.Empty
        }

        // When
        val result = testedReflectionUtils.getNestedPainter(mockAsyncImagePainter)

        // Then
        assertThat(result).isNull()
    }

    @Test
    fun `M return state painter W getNestedPainter() {Coil 3 AsyncImagePainter}`() {
        // Given
        val mockLoadedPainter = mock<Painter>()
        val fakeState = AsyncImagePainter3.State.Loading(mockLoadedPainter)
        val mockAsyncImagePainter = mock<AsyncImagePainter3> {
            on { state } doReturn MutableStateFlow(fakeState)
        }

        // When
        val result = testedReflectionUtils.getNestedPainter(mockAsyncImagePainter)

        // Then
        assertThat(result).isSameAs(mockLoadedPainter)
    }

    // region isAndroidComposeViewByName

    @Test
    fun `M return true W isAndroidComposeViewByName() { composition owner }`() {
        // Given
        val mockOwner = mock<AndroidComposeView>()

        // When
        val result = testedReflectionUtils.isAndroidComposeViewByName(mockOwner)

        // Then
        assertThat(result).isTrue()
    }

    @Test
    fun `M return false W isAndroidComposeViewByName() { ComposeView or plain view }`() {
        // Given
        val mockComposeView = mock<ComposeView>()
        val mockView = mock<View>()

        // When
        val composeViewResult = testedReflectionUtils.isAndroidComposeViewByName(mockComposeView)
        val viewResult = testedReflectionUtils.isAndroidComposeViewByName(mockView)

        // Then
        assertThat(composeViewResult).isFalse()
        assertThat(viewResult).isFalse()
    }

    // endregion
    private fun stubModifierInfo(modifierInfo: ModifierInfo) {
        whenever(mockSemanticsNode.layoutInfo) doReturn mockLayoutInfo
        whenever(mockLayoutInfo.getModifierInfo()) doReturn listOf(modifierInfo)
    }
}
