/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.internal.granular

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ModifierInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.datadog.android.internal.sessionreplay.composition.CapturedModifier
import com.datadog.android.sessionreplay.compose.test.elmyr.SessionReplayComposeForgeConfigurator
import com.datadog.android.sessionreplay.utils.DefaultColorStringFormatter
import com.datadog.android.sessionreplay.utils.GlobalBounds
import fr.xgouchet.elmyr.annotation.FloatForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import kotlin.math.roundToInt
import androidx.compose.ui.geometry.Rect as ComposeRect

@Extensions(ExtendWith(MockitoExtension::class), ExtendWith(ForgeExtension::class))
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(SessionReplayComposeForgeConfigurator::class)
internal class GranularComposeModifierTest : GranularComposeTestFixture() {

    // region clip modifier

    @Test
    fun `M emit a Clip modifier W decompose() { graphicsLayer clip enabled with a rounded shape }`() {
        // Given
        val fakeShape: Shape = mock()
        graphicsLayerNode(mapOf("clip" to true, "shape" to fakeShape))
        whenever(mockSemanticsUtils.resolveCornerRadius(eq(fakeShape), any(), any())).thenReturn(10f)

        // When
        val modifiers = decomposedModifiers()

        // Then
        val clip = modifiers.filterIsInstance<CapturedModifier.Clip>().single()
        assertThat(clip.path).isEqualTo(
            "M 10.0,0 L 90.0,0 A 10.0,10.0 0 0 1 100.0,10.0 L 100.0,40.0 A 10.0,10.0 0 0 1 90.0,50.0 " +
                "L 10.0,50.0 A 10.0,10.0 0 0 1 0,40.0 L 0,10.0 A 10.0,10.0 0 0 1 10.0,0 Z"
        )
    }

    @Test
    fun `M not emit a Clip modifier W decompose() { graphicsLayer shape set but clip disabled }`() {
        // Given: a shape without clip=true only outlines the shadow; it doesn't clip content.
        val fakeShape: Shape = mock()
        graphicsLayerNode(mapOf("clip" to false, "shape" to fakeShape))
        whenever(mockSemanticsUtils.resolveCornerRadius(eq(fakeShape), any(), any())).thenReturn(10f)

        // When
        val modifiers = decomposedModifiers()

        // Then
        assertThat(modifiers.filterIsInstance<CapturedModifier.Clip>()).isEmpty()
    }

    @Test
    fun `M not emit a Clip modifier W decompose() { clip enabled but shape resolves to no rounding }`() {
        // Given: a shape whose outline is neither rounded nor rectangular has no captured clip path.
        val fakeShape: Shape = mock()
        graphicsLayerNode(mapOf("clip" to true, "shape" to fakeShape))
        whenever(mockSemanticsUtils.resolveCornerRadius(eq(fakeShape), any(), any())).thenReturn(0f)

        // When
        val modifiers = decomposedModifiers()

        // Then
        assertThat(modifiers.filterIsInstance<CapturedModifier.Clip>()).isEmpty()
    }

    @Test
    fun `M emit a rectangular Clip modifier W decompose() { graphicsLayer clip enabled with RectangleShape }`() {
        // Given: layer bounds do not clip their children, so a rectangular clip must be explicit.
        graphicsLayerNode(mapOf("clip" to true, "shape" to RectangleShape))

        // When
        val modifiers = decomposedModifiers()

        // Then
        val clip = modifiers.filterIsInstance<CapturedModifier.Clip>().single()
        assertThat(clip.path).isEqualTo("M 0.0,0.0 L 100.0,0.0 L 100.0,50.0 L 0.0,50.0 Z")
    }

    @Test
    fun `M read a changed outline W decompose() { same shape object and bounds }`() {
        // Given
        val fakeFirstOutline = Outline.Rectangle(ComposeRect(0f, 0f, 100f, 50f))
        val fakeChangedOutline = Outline.Rectangle(ComposeRect(10f, 5f, 90f, 45f))
        var outlineCalls = 0
        val fakeShape = object : Shape {
            override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
                outlineCalls++
                return if (outlineCalls == 2) fakeChangedOutline else fakeFirstOutline
            }
        }
        graphicsLayerNode(mapOf("clip" to true, "shape" to fakeShape))

        // When
        val first = decomposedModifiers().filterIsInstance<CapturedModifier.Clip>().single().path
        val changed = decomposedModifiers().filterIsInstance<CapturedModifier.Clip>().single().path
        val restored = decomposedModifiers().filterIsInstance<CapturedModifier.Clip>().single().path

        // Then
        assertThat(first).isEqualTo("M 0.0,0.0 L 100.0,0.0 L 100.0,50.0 L 0.0,50.0 Z")
        assertThat(changed).isEqualTo("M 10.0,5.0 L 90.0,5.0 L 90.0,45.0 L 10.0,45.0 Z")
        assertThat(restored).isSameAs(first)
        assertThat(outlineCalls).isEqualTo(3)
    }

    @Test
    fun `M read a changed radius W decompose() { same shape object and bounds }`() {
        // Given
        val fakeShape: Shape = mock()
        graphicsLayerNode(mapOf("clip" to true, "shape" to fakeShape))
        whenever(mockSemanticsUtils.resolveCornerRadius(eq(fakeShape), any(), any())).thenReturn(10f)
        val first = decomposedModifiers().filterIsInstance<CapturedModifier.Clip>().single().path

        // When
        whenever(mockSemanticsUtils.resolveCornerRadius(eq(fakeShape), any(), any())).thenReturn(12f)
        val changed = decomposedModifiers().filterIsInstance<CapturedModifier.Clip>().single().path

        // Then
        assertThat(changed).startsWith("M 12.0,0 L 88.0,0 A 12.0,12.0")
        assertThat(changed).isNotEqualTo(first)
    }

    // endregion

    // region shadow modifier

    @Test
    fun `M emit a Shadow modifier W decompose() { graphicsLayer has positive elevation }`() {
        // Given: 4px at density 1 is the Material elevation table's 4dp row (offsetY=2, blur=4).
        graphicsLayerNode(mapOf("shadowElevation" to 4f, "spotShadowColor" to Color.Black))

        // When
        val modifiers = decomposedModifiers()

        // Then
        val shadow = modifiers.filterIsInstance<CapturedModifier.Shadow>().single()
        assertThat(shadow.offsetX).isEqualTo(0.0)
        assertThat(shadow.offsetY).isEqualTo(2.0)
        assertThat(shadow.radius).isEqualTo(4.0)
        assertThat(shadow.color).isEqualTo(expectedShadowColor(Color.Black))
    }

    @Test
    fun `M default the shadow color to black W decompose() { spotShadowColor not resolvable }`() {
        // Given
        graphicsLayerNode(mapOf("shadowElevation" to 4f, "spotShadowColor" to null))

        // When
        val modifiers = decomposedModifiers()

        // Then
        val shadow = modifiers.filterIsInstance<CapturedModifier.Shadow>().single()
        assertThat(shadow.color).isEqualTo(expectedShadowColor(Color.Black))
    }

    @Test
    fun `M not emit a Shadow modifier W decompose() { elevation is zero }`() {
        // Given
        graphicsLayerNode(mapOf("shadowElevation" to 0f, "spotShadowColor" to Color.Black))

        // When
        val modifiers = decomposedModifiers()

        // Then
        assertThat(modifiers.filterIsInstance<CapturedModifier.Shadow>()).isEmpty()
    }

    @Test
    fun `M not emit a Shadow modifier W decompose() { elevation not resolvable }`() {
        // Given
        graphicsLayerNode(mapOf("shadowElevation" to null, "spotShadowColor" to Color.Black))

        // When
        val modifiers = decomposedModifiers()

        // Then
        assertThat(modifiers.filterIsInstance<CapturedModifier.Shadow>()).isEmpty()
    }

    // endregion

    // region blur modifier

    @Test
    fun `M emit a GaussianBlur modifier W decompose() { graphicsLayer has a uniform BlurEffect }`() {
        // Given
        val fakeBlurEffect: BlurEffect = mock()
        graphicsLayerNode(mapOf("renderEffect" to fakeBlurEffect))
        whenever(mockReflectionUtils.getBlurRadii(fakeBlurEffect)).thenReturn(8f to 8f)

        // When
        val modifiers = decomposedModifiers()

        // Then
        val blur = modifiers.filterIsInstance<CapturedModifier.GaussianBlur>().single()
        assertThat(blur.radius).isEqualTo(8.0)
    }

    @Test
    fun `M not emit a GaussianBlur modifier W decompose() { radiusX and radiusY differ }`() {
        // Given: GaussianBlur has a single radius, so an elliptical blur has no faithful representation.
        val fakeBlurEffect: BlurEffect = mock()
        graphicsLayerNode(mapOf("renderEffect" to fakeBlurEffect))
        whenever(mockReflectionUtils.getBlurRadii(fakeBlurEffect)).thenReturn(8f to 4f)

        // When
        val modifiers = decomposedModifiers()

        // Then
        assertThat(modifiers.filterIsInstance<CapturedModifier.GaussianBlur>()).isEmpty()
    }

    @Test
    fun `M not emit a GaussianBlur modifier W decompose() { renderEffect is not a BlurEffect }`() {
        // Given
        val fakeRenderEffect: RenderEffect = mock()
        graphicsLayerNode(mapOf("renderEffect" to fakeRenderEffect))

        // When
        val modifiers = decomposedModifiers()

        // Then
        assertThat(modifiers.filterIsInstance<CapturedModifier.GaussianBlur>()).isEmpty()
    }

    @Test
    fun `M not emit a GaussianBlur modifier W decompose() { reflection fails to resolve radii }`() {
        // Given
        val fakeBlurEffect: BlurEffect = mock()
        graphicsLayerNode(mapOf("renderEffect" to fakeBlurEffect))
        whenever(mockReflectionUtils.getBlurRadii(fakeBlurEffect)).thenReturn(null)

        // When
        val modifiers = decomposedModifiers()

        // Then
        assertThat(modifiers.filterIsInstance<CapturedModifier.GaussianBlur>()).isEmpty()
    }

    // endregion

    // region color matrix modifier

    @Test
    fun `M return null W resolveColorMatrixModifier { values is null }`() {
        assertThat(resolveColorMatrixModifier(null)).isNull()
    }

    @Test
    fun `M return a ColorMatrix modifier W resolveColorMatrixModifier { values is not a saturation matrix }`() {
        // Given
        val fakeValues = FloatArray(20) { it.toFloat() }

        // When
        val modifier = resolveColorMatrixModifier(fakeValues)

        // Then
        assertThat(modifier).isEqualTo(CapturedModifier.ColorMatrix(fakeValues.map { it.toDouble() }))
    }

    @Test
    fun `M return a Saturate modifier W resolveColorMatrixModifier { values is a saturation matrix }`() {
        // Given: a fixed non-identity saturation, since 1 would also match the brightness shape.
        val fakeSaturation = 0.4f
        val fakeValues = ColorMatrix().apply { setToSaturation(fakeSaturation) }.values

        // When
        val modifier = resolveColorMatrixModifier(fakeValues)

        // Then
        val saturate = modifier as CapturedModifier.Saturate
        assertThat(saturate.value).isCloseTo(fakeSaturation.toDouble(), within(0.001))
    }

    @Test
    fun `M return null W resolveSaturateValue { values has the wrong size }`() {
        assertThat(resolveSaturateValue(FloatArray(4))).isNull()
    }

    @Test
    fun `M return null W resolveSaturateValue { values does not match the saturation shape }`() {
        assertThat(resolveSaturateValue(FloatArray(20) { it.toFloat() })).isNull()
    }

    @Test
    fun `M return a BrightnessBias modifier W resolveColorMatrixModifier { values is a brightness matrix }`(
        @FloatForgery(min = -1f, max = 1f) fakeBrightness: Float
    ) {
        // Given
        val fakeValues = brightnessMatrix(fakeBrightness, alphaOffset = 0f)

        // When
        val modifier = resolveColorMatrixModifier(fakeValues)

        // Then
        val brightnessBias = modifier as CapturedModifier.BrightnessBias
        assertThat(brightnessBias.value).isCloseTo(fakeBrightness.toDouble(), within(0.001))
    }

    @Test
    fun `M return null W resolveBrightnessValue { values has the wrong size }`() {
        assertThat(resolveBrightnessValue(FloatArray(4))).isNull()
    }

    @Test
    fun `M return null W resolveBrightnessValue { values does not match the brightness shape }`() {
        assertThat(resolveBrightnessValue(FloatArray(20) { it.toFloat() })).isNull()
    }

    @Test
    fun `M return null W resolveBrightnessValue { alpha translation is non-zero }`(
        @FloatForgery(min = -1f, max = 1f) fakeBrightness: Float,
        @FloatForgery(min = 1f, max = 10f) fakeAlphaOffset: Float
    ) {
        // Given
        val fakeValues = brightnessMatrix(fakeBrightness, alphaOffset = fakeAlphaOffset)

        // When + Then
        assertThat(resolveBrightnessValue(fakeValues)).isNull()
    }

    // endregion

    private fun graphicsLayerNode(properties: Map<String, Any?>) {
        val child = node(bounds = GlobalBounds(0, 0, 100, 50))
        scene(child)
        // Text keeps the node structural; a childless leaf with nothing resolved is pixel-captured instead.
        text(child, forge.anAlphabeticalString())
        val stubModifierInfo: ModifierInfo = mock()
        whenever(stubModifierInfo.modifier).thenReturn(FakeGraphicsLayerModifier(properties))
        whenever(child.layoutInfo.getModifierInfo()).thenReturn(listOf(stubModifierInfo))
        whenever(child.layoutInfo.density).thenReturn(Density(1f))
    }

    private fun decomposedModifiers(): List<CapturedModifier> =
        checkNotNull(testedDecomposer.decompose(mockHost, request())).nodes.single().modifiers

    private fun expectedShadowColor(color: Color): String {
        val expectedAlpha = (color.alpha * 0.2f * 255).roundToInt()
        return DefaultColorStringFormatter.formatColorAndAlphaAsHexString(color.toArgb(), expectedAlpha)
    }

    /** Matches the production identity-plus-translation brightness matrix shape. */
    private fun brightnessMatrix(brightness: Float, alphaOffset: Float): FloatArray {
        val offset = brightness * 255f
        return floatArrayOf(
            1f, 0f, 0f, 0f, offset,
            0f, 1f, 0f, 0f, offset,
            0f, 0f, 1f, 0f, offset,
            0f, 0f, 0f, 1f, alphaOffset
        )
    }
}
