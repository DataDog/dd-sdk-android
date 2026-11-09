/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.internal.granular

import android.graphics.Bitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ModifierInfo
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import com.datadog.android.internal.sessionreplay.composition.CapturedBounds
import com.datadog.android.internal.sessionreplay.composition.CapturedClip
import com.datadog.android.internal.sessionreplay.composition.CapturedWireframe
import com.datadog.android.internal.sessionreplay.composition.PixelResource
import com.datadog.android.sessionreplay.ImagePrivacy
import com.datadog.android.sessionreplay.TextAndInputPrivacy
import com.datadog.android.sessionreplay.compose.internal.mappers.semantics.TextLayoutInfo
import com.datadog.android.sessionreplay.compose.internal.utils.ComposeWindowOffset
import com.datadog.android.sessionreplay.compose.test.elmyr.SessionReplayComposeForgeConfigurator
import com.datadog.android.sessionreplay.internal.composition.CompositionTextResources
import com.datadog.android.sessionreplay.internal.composition.PendingPixelCapture
import com.datadog.android.sessionreplay.internal.composition.PendingPixelCaptureSink
import com.datadog.android.sessionreplay.utils.GlobalBounds
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

@Extensions(ExtendWith(MockitoExtension::class), ExtendWith(ForgeExtension::class))
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(SessionReplayComposeForgeConfigurator::class)
internal class GranularComposeTextPixelTest : GranularComposeTestFixture() {

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M preserve custom font pixels W decompose() { visible static text and masked images }`(
        fakeUnavailable: Boolean
    ) {
        // Given
        val stubText = node()
        scene(stubText)
        whenever(mockSemanticsUtils.resolveTextLayoutInfo(eq(stubText), any(), any()))
            .thenReturn(TextLayoutInfo("250.00 €", Color.Black.value, 20, FontFamily(Font(42))))
        val fakeBitmap: Bitmap = mock()
        val registered = mutableListOf<PendingPixelCapture>()
        val testedDecomposer = decomposer { _, _, _, _ ->
            RasterizedComposeText(fakeBitmap, GlobalBounds(12, 24, 80, 30))
        }

        // When
        val result = testedDecomposer.decompose(
            mockHost,
            request(
                privacy = TextAndInputPrivacy.MASK_SENSITIVE_INPUTS,
                imagePrivacy = ImagePrivacy.MASK_ALL,
                pendingPixelCaptureSink = PendingPixelCaptureSink { registered += it },
                // Glyph-only pixels keep their capture path when mixed content is unavailable.
                unclassifiedPixelCaptureUnavailableLabel = if (fakeUnavailable) "Image" else null
            )
        )

        // Then
        val pixel = checkNotNull(result).wireframes.single() as CapturedWireframe.Pixel
        assertThat(pixel.bounds).isEqualTo(CapturedBounds(12, 24, 80, 30))
        val capture = registered.single()
        assertThat(capture.bitmap).isSameAs(fakeBitmap)
        assertThat(capture.wireframeIdentity).isEqualTo(pixel.identity)
        assertThat(capture.isTextOnly).isTrue()
        assertThat(capture.skipsTextDetection).isFalse()
        assertThat(capture.isSourceImage).isFalse()
    }

    @Test
    fun `M clip glyph images to visible text bounds W decompose()`() {
        // Given
        val stubText = node()
        scene(stubText)
        whenever(mockSemanticsUtils.resolveTextLayoutInfo(eq(stubText), any(), any()))
            .thenReturn(TextLayoutInfo("Long title", Color.Black.value, 20, FontFamily(Font(42))))
        whenever(mockSemanticsUtils.resolveVisibleBounds(eq(stubText), any())).thenReturn(GlobalBounds(16, 45, 272, 36))
        val testedDecomposer = decomposer { _, _, _, _ ->
            RasterizedComposeText(mock(), GlobalBounds(16, 45, 390, 36))
        }

        // When
        val result = testedDecomposer.decompose(mockHost, request(TextAndInputPrivacy.MASK_SENSITIVE_INPUTS))

        // Then
        val pixel = checkNotNull(result).wireframes.single() as CapturedWireframe.Pixel
        assertThat(pixel.clip).isEqualTo(CapturedClip(right = 118))
    }

    @ParameterizedTest
    @CsvSource(
        "MASK_ALL,false,false,false",
        "MASK_ALL_INPUTS,true,false,false",
        "MASK_SENSITIVE_INPUTS,true,false,false",
        "MASK_SENSITIVE_INPUTS,false,true,false",
        "MASK_SENSITIVE_INPUTS,false,false,true"
    )
    fun `M never rasterize protected text W decompose() { custom font }`(
        fakePrivacy: TextAndInputPrivacy,
        fakeEditable: Boolean,
        fakePassword: Boolean,
        fakeInputSemantics: Boolean
    ) {
        // Given
        val stubText = node(input = fakeInputSemantics)
        scene(stubText)
        whenever(mockSemanticsUtils.resolveTextLayoutInfo(eq(stubText), any(), any()))
            .thenReturn(TextLayoutInfo("sensitive", Color.Black.value, 20, FontFamily(Font(42))))
        whenever(mockSemanticsUtils.isEditable(stubText)).thenReturn(fakeEditable)
        whenever(mockSemanticsUtils.isPassword(stubText)).thenReturn(fakePassword)
        val registered = mutableListOf<PendingPixelCapture>()
        val testedDecomposer = decomposer { _, _, _, _ -> error("Protected text must remain semantic") }

        // When
        val result = testedDecomposer.decompose(
            mockHost,
            request(
                privacy = fakePrivacy,
                pendingPixelCaptureSink = PendingPixelCaptureSink { registered += it },
                textResources = mock()
            )
        )

        // Then
        assertThat(checkNotNull(result).wireframes.single()).isInstanceOf(CapturedWireframe.Text::class.java)
        assertThat(registered).isEmpty()
    }

    @Test
    fun `M emit resolved glyphs at current bounds without pending pixels W decompose()`() {
        // Given
        val stubText = node()
        scene(stubText)
        whenever(mockSemanticsUtils.resolveTextLayoutInfo(eq(stubText), any(), any()))
            .thenReturn(TextLayoutInfo("Current", Color.Black.value, 20, FontFamily(Font(42))))
        val stubResources: CompositionTextResources = mock()
        val registered = mutableListOf<PendingPixelCapture>()
        val testedDecomposer = decomposer(
            object : ComposeTextRasterizer {
                override fun rasterize(
                    node: SemanticsNode,
                    text: TextLayoutInfo,
                    modifiers: List<ModifierInfo>,
                    windowOffset: ComposeWindowOffset
                ): RasterizedComposeText? = error("Expected the resource-aware path")

                override fun rasterize(
                    node: SemanticsNode,
                    text: TextLayoutInfo,
                    modifiers: List<ModifierInfo>,
                    windowOffset: ComposeWindowOffset,
                    resources: CompositionTextResources
                ): RasterizedComposeText {
                    assertThat(resources).isSameAs(stubResources)
                    return RasterizedComposeText(null, GlobalBounds(12, 24, 80, 30), "glyph")
                }
            }
        )

        // When
        val result = testedDecomposer.decompose(
            mockHost,
            request(
                privacy = TextAndInputPrivacy.MASK_SENSITIVE_INPUTS,
                pendingPixelCaptureSink = PendingPixelCaptureSink { registered += it },
                textResources = stubResources
            )
        )

        // Then
        val pixel = checkNotNull(result).wireframes.single() as CapturedWireframe.Pixel
        assertThat(pixel.bounds).isEqualTo(CapturedBounds(12, 24, 80, 30))
        assertThat(pixel.resource).isEqualTo(PixelResource.Resolved("glyph", "image/webp"))
        assertThat(registered).isEmpty()
    }

    @Test
    fun `M count resolved glyphs against the host capture limit W decompose()`() {
        // Given
        val stubTexts = List(101) { node() }
        scene(*stubTexts.toTypedArray())
        stubTexts.forEach { stubText ->
            whenever(mockSemanticsUtils.resolveTextLayoutInfo(eq(stubText), any(), any()))
                .thenReturn(TextLayoutInfo("Current", Color.Black.value, 20, FontFamily(Font(42))))
        }
        var captures = 0
        val testedDecomposer = decomposer { _, _, _, _ ->
            captures++
            RasterizedComposeText(null, GlobalBounds(0, 0, 10, 10), "glyph")
        }

        // When
        val result = testedDecomposer.decompose(
            mockHost,
            request(TextAndInputPrivacy.MASK_SENSITIVE_INPUTS, textResources = mock())
        )

        // Then
        val captured = checkNotNull(result)
        assertThat(captures).isEqualTo(100)
        assertThat(captured.wireframes.filterIsInstance<CapturedWireframe.Pixel>()).hasSize(100)
        assertThat(captured.wireframes.filterIsInstance<CapturedWireframe.Text>()).hasSize(1)
    }

    @ParameterizedTest
    @ValueSource(strings = ["sans-serif", "serif", "monospace", "cursive"])
    fun `M retain supported font aliases W decompose() { standard single-line text }`(fakeFamily: String) {
        // Given
        val stubText = node()
        scene(stubText)
        val fakeFont = when (fakeFamily) {
            "serif" -> FontFamily.Serif
            "monospace" -> FontFamily.Monospace
            "cursive" -> FontFamily.Cursive
            else -> FontFamily.SansSerif
        }
        whenever(mockSemanticsUtils.resolveTextLayoutInfo(eq(stubText), any(), any()))
            .thenReturn(TextLayoutInfo("Standard text", Color.Black.value, 14, fakeFont))

        // When
        val result = testedDecomposer.decompose(mockHost, request(TextAndInputPrivacy.MASK_SENSITIVE_INPUTS))

        // Then
        val text = checkNotNull(result).wireframes.single() as CapturedWireframe.Text
        assertThat(text.textStyle.family)
            .isEqualTo(if (fakeFamily == "sans-serif") "roboto, sans-serif" else fakeFamily)
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M rasterize only unrepresentable standard text W decompose()`(fakeRequiresPixels: Boolean) {
        // Given
        val stubText = node()
        scene(stubText)
        whenever(mockSemanticsUtils.resolveTextLayoutInfo(eq(stubText), any(), any())).thenReturn(
            TextLayoutInfo(
                "Standard text",
                Color.Black.value,
                14,
                FontFamily.Serif,
                requiresPixelCapture = fakeRequiresPixels
            )
        )
        var rasterizations = 0
        val testedDecomposer = decomposer { _, _, _, _ ->
            rasterizations++
            RasterizedComposeText(mock(), GlobalBounds(0, 0, 80, 20))
        }

        // When
        val result = testedDecomposer.decompose(mockHost, request(TextAndInputPrivacy.MASK_SENSITIVE_INPUTS))

        // Then
        assertThat(rasterizations).isEqualTo(if (fakeRequiresPixels) 1 else 0)
        assertThat(checkNotNull(result).wireframes.single()).isInstanceOf(
            if (fakeRequiresPixels) CapturedWireframe.Pixel::class.java else CapturedWireframe.Text::class.java
        )
    }

    private fun decomposer(textRasterizer: ComposeTextRasterizer) = GranularComposeDecomposer(
        semanticsUtils = mockSemanticsUtils,
        reflectionUtils = mockReflectionUtils,
        isIncompatible = fakeIsIncompatible,
        textRasterizer = textRasterizer
    )
}
