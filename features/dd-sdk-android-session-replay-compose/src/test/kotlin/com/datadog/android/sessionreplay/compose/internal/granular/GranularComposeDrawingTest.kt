/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.internal.granular

import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ModifierInfo
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.text.font.FontFamily
import com.datadog.android.internal.sessionreplay.composition.CapturedShapeStyle
import com.datadog.android.internal.sessionreplay.composition.CapturedWireframe
import com.datadog.android.sessionreplay.TextAndInputPrivacy
import com.datadog.android.sessionreplay.compose.internal.mappers.semantics.TextLayoutInfo
import com.datadog.android.sessionreplay.compose.test.elmyr.SessionReplayComposeForgeConfigurator
import com.datadog.android.sessionreplay.internal.composition.PendingPixelCapture
import com.datadog.android.sessionreplay.internal.composition.PendingPixelCaptureSink
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

@Extensions(ExtendWith(MockitoExtension::class), ExtendWith(ForgeExtension::class))
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(SessionReplayComposeForgeConfigurator::class)
internal class GranularComposeDrawingTest : GranularComposeTestFixture() {
    private val fakeRasterizer = FakeComposeHostCaptureRasterizer()
    private val fakeRectangle =
        ComposeDrawingRect(Offset.Zero, Size(30f, 20f), CapturedShapeStyle(backgroundColor = RED))

    @Test
    fun `M capture cached drawing separately W decompose() { protected image child }`() {
        // Given
        val stubImage = node()
        val stubDrawing = drawingEffectNode(children = listOf(stubImage))
        scene(stubDrawing)
        whenever(mockSemanticsUtils.isImage(stubImage)).thenReturn(true)
        val captures = mutableListOf<PendingPixelCapture>()
        val testedDecomposer = decomposer(
            resolverFor(stubDrawing) { ResolvedComposeDrawing(listOf(fakeRectangle), emptyList()) }
        )

        // When
        val result = testedDecomposer.decompose(
            mockHost,
            request(pendingPixelCaptureSink = PendingPixelCaptureSink { captures += it })
        )

        // Then - the background is captured without ever drawing the protected image or the host.
        val captured = checkNotNull(result)
        assertThat(fakeRasterizer.callCount).isZero()
        assertThat(captures).isEmpty()
        assertThat(captured.wireframes.first()).isInstanceOf(CapturedWireframe.Shape::class.java)
        assertThat(captured.wireframes.filterIsInstance<CapturedWireframe.PrivacyPlaceholder>())
            .allMatch { it.label == "Image" }
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `M scan uniform pixels only for unsupported drawing W decompose() { text decoration }`(fakeSupported: Boolean) {
        // Given
        val stubText = node()
        scene(stubText)
        whenever(mockSemanticsUtils.resolveTextLayoutInfo(eq(stubText), any(), any(), anyOrNull()))
            .thenReturn(TextLayoutInfo("visible", Color.Black.value, 16, FontFamily.SansSerif))
        val stubDrawBehind: Modifier = mock()
        val stubInfo: ModifierInfo = mock { on { modifier } doReturn stubDrawBehind }
        whenever(stubText.layoutInfo.getModifierInfo()).thenReturn(listOf(stubInfo))
        whenever(mockReflectionUtils.isDrawBehindElementClass(stubDrawBehind)).thenReturn(true)
        var pixelScans = 0
        val testedDecomposer = GranularComposeDecomposer(
            semanticsUtils = mockSemanticsUtils,
            reflectionUtils = mockReflectionUtils,
            isIncompatible = fakeIsIncompatible,
            textRasterizer = ComposeTextRasterizer { _, _, _, _, _, _, _ -> null },
            drawBehindColorResolver = ComposeDrawBehindColorResolver { _, _ ->
                pixelScans++
                Color.Red
            },
            drawingResolver = resolverFor(stubDrawBehind) {
                ResolvedComposeDrawing(listOf(fakeRectangle), emptyList()).takeIf { fakeSupported }
            }
        )

        // When
        val result = testedDecomposer.decompose(mockHost, request(TextAndInputPrivacy.MASK_SENSITIVE_INPUTS))

        // Then - both routes preserve the fill, but supported drawing never reads bitmap pixels.
        val captured = checkNotNull(result)
        assertThat(captured.wireframes.filterIsInstance<CapturedWireframe.Shape>()).hasSize(1)
        assertThat(captured.wireframes.filterIsInstance<CapturedWireframe.Text>()).hasSize(1)
        assertThat(pixelScans).isEqualTo(if (fakeSupported) 0 else 1)
    }

    @Test
    fun `M omit masked custom control drawing W decompose() { input privacy inherited by children }`() {
        // Given
        val stubDrawing = drawingEffectNode()
        val stubInput = node(listOf(stubDrawing))
        scene(stubInput)
        whenever(mockSemanticsUtils.hasInputState(stubInput)).thenReturn(true)
        val fakeSelected = ComposeDrawingRect(
            Offset.Zero,
            Size(20f, 20f),
            CapturedShapeStyle(backgroundColor = RED, cornerRadius = 10.0)
        )
        val testedDecomposer = decomposer(
            resolverFor(stubDrawing) { ResolvedComposeDrawing(listOf(fakeSelected), emptyList()) }
        )

        // When
        val result = testedDecomposer.decompose(mockHost, request(TextAndInputPrivacy.MASK_ALL))

        // Then - selected control pixels cannot escape through the structural drawing path.
        assertThat(checkNotNull(result).wireframes.filterIsInstance<CapturedWireframe.Shape>())
            .noneMatch { it.style?.backgroundColor == RED }
    }

    @Test
    fun `M retain raster fallback W decompose() { drawing callback cannot be recorded structurally }`() {
        // Given
        val stubDrawing = drawingEffectNode()
        scene(stubDrawing)
        val testedDecomposer = decomposer(resolverFor(stubDrawing) { null })

        // When
        val result = testedDecomposer.decompose(mockHost, request())

        // Then - unsupported drawing still uses the existing privacy-checked bitmap path.
        assertThat(fakeRasterizer.callCount).isEqualTo(1)
        assertThat(checkNotNull(result).wireframes.single()).isInstanceOf(CapturedWireframe.Pixel::class.java)
    }

    @Test
    fun `M omit empty drawing W decompose() { inactive indication overlaps a protected icon }`() {
        // Given
        val stubIndication = drawingEffectNode(children = emptyList())
        val stubIcon = node()
        scene(stubIndication, stubIcon)
        whenever(mockSemanticsUtils.isImage(stubIcon)).thenReturn(true)
        val testedDecomposer = decomposer(
            resolverFor(stubIndication) { ResolvedComposeDrawing(emptyList(), emptyList()) }
        )

        // When
        val result = testedDecomposer.decompose(mockHost, request())

        // Then - a no-op decoration cannot become a Content placeholder on top of the icon.
        assertThat(fakeRasterizer.callCount).isZero()
        assertThat(checkNotNull(result).wireframes.filterIsInstance<CapturedWireframe.PrivacyPlaceholder>())
            .noneMatch { it.label == "Content" }
    }

    private fun resolverFor(node: SemanticsNode, drawing: () -> ResolvedComposeDrawing?) =
        resolverFor(node.layoutInfo.getModifierInfo().single().modifier, drawing)

    private fun resolverFor(target: Modifier, drawing: () -> ResolvedComposeDrawing?) =
        object : ComposeDrawingResolver {
            override fun canResolve(modifier: Modifier) = modifier === target
            override fun resolve(node: SemanticsNode, modifier: ModifierInfo) = drawing()
        }

    private fun decomposer(drawingResolver: ComposeDrawingResolver) = GranularComposeDecomposer(
        semanticsUtils = mockSemanticsUtils,
        reflectionUtils = mockReflectionUtils,
        isIncompatible = fakeIsIncompatible,
        hostRasterizer = fakeRasterizer,
        drawingResolver = drawingResolver
    )

    private companion object {
        const val RED = "#ff0000ff"
    }
}
