/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.internal.granular

import androidx.compose.ui.draw.DrawModifier
import androidx.compose.ui.layout.ModifierInfo
import com.datadog.android.internal.sessionreplay.composition.CapturedWireframe
import com.datadog.android.internal.sessionreplay.composition.PixelResource
import com.datadog.android.sessionreplay.compose.test.elmyr.SessionReplayComposeForgeConfigurator
import com.datadog.android.sessionreplay.internal.composition.PendingPixelCapture
import com.datadog.android.sessionreplay.internal.composition.PendingPixelCaptureSink
import com.datadog.android.sessionreplay.utils.GlobalBounds
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

@Extensions(ExtendWith(MockitoExtension::class), ExtendWith(ForgeExtension::class))
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(SessionReplayComposeForgeConfigurator::class)
internal class GranularComposePixelCaptureTest : GranularComposeTestFixture() {
    private val fakeRasterizer = FakeComposeHostCaptureRasterizer()
    private val testedPixelDecomposer = GranularComposeDecomposer(
        semanticsUtils = mockSemanticsUtils,
        reflectionUtils = mockReflectionUtils,
        isIncompatible = fakeIsIncompatible,
        hostRasterizer = fakeRasterizer
    )

    @Test
    fun `M rasterize only visible leaves W decompose() { culling precedes pixel capture }`() {
        // Given
        val fakeVisibleLeaf = node(bounds = GlobalBounds(10, 10, 20, 20))
        val fakeCulledLeaves = List(MIN_CULLING_SIBLINGS - 1) { node(bounds = GlobalBounds(2000, 2000, 10, 10)) }
        scene(fakeVisibleLeaf, *fakeCulledLeaves.toTypedArray())

        // When
        val result = testedPixelDecomposer.decompose(mockHost, request())

        // Then
        val captured = checkNotNull(result)
        assertThat(fakeIsIncompatible.get()).isFalse()
        assertThat(fakeRasterizer.callCount).isEqualTo(1)
        assertThat(fakeRasterizer.lastRegions).hasSize(1)
        assertThat(captured.nodes).hasSize(1)
        assertThat(captured.wireframes.single()).isInstanceOf(CapturedWireframe.Pixel::class.java)
    }

    @Test
    fun `M register a pending capture and emit a Pixel wireframe W decompose() { drawing-effect node }`() {
        // Given
        scene(drawingEffectNode())
        val fakeRegistered = mutableListOf<PendingPixelCapture>()

        // When
        val result = testedPixelDecomposer.decompose(
            mockHost,
            request(pendingPixelCaptureSink = PendingPixelCaptureSink { fakeRegistered += it })
        )

        // Then
        val captured = checkNotNull(result)
        assertThat(fakeRasterizer.callCount).isEqualTo(1)
        assertThat(fakeRegistered).hasSize(1)
        val pixelWireframe = captured.wireframes.single() as CapturedWireframe.Pixel
        assertThat(pixelWireframe.resource).isEqualTo(PixelResource.Unresolved)
        assertThat(pixelWireframe.identity).isEqualTo(fakeRegistered.single().wireframeIdentity)
        // Never recurses into a capture candidate's own children (would double-render).
        assertThat(captured.nodes).hasSize(1)
    }

    @Test
    fun `M inspect overscroll state on every capture W decompose() { legacy drawing container }`() {
        // Given
        val fakeContainer = node(children = listOf(node(), node()))
        val stubModifier: DrawModifier = mock()
        val stubModifierInfo: ModifierInfo = mock()
        whenever(stubModifierInfo.modifier).thenReturn(stubModifier)
        whenever(fakeContainer.layoutInfo.getModifierInfo()).thenReturn(listOf(stubModifierInfo))
        scene(fakeContainer)

        // When / Then - custom, active and unrecognized drawing modifiers retain whole-container capture.
        assertThat(testedPixelDecomposer.decompose(mockHost, request())?.wireframes).hasSize(1)
        whenever(mockReflectionUtils.isInactiveOverscrollModifier(stubModifier)).thenReturn(true)
        assertThat(testedPixelDecomposer.decompose(mockHost, request())?.wireframes).hasSize(2)
        whenever(mockReflectionUtils.isInactiveOverscrollModifier(stubModifier)).thenReturn(false)
        assertThat(testedPixelDecomposer.decompose(mockHost, request())?.wireframes).hasSize(1)
    }

    @Test
    fun `M register a pending capture W decompose() { childless leaf with no text or shape }`() {
        // Given - node() is itself exactly this: childless, no text, no resolvable background.
        scene(node())

        // When
        val result = testedPixelDecomposer.decompose(mockHost, request())

        // Then
        val captured = checkNotNull(result)
        assertThat(fakeRasterizer.callCount).isEqualTo(1)
        assertThat(captured.wireframes.single()).isInstanceOf(CapturedWireframe.Pixel::class.java)
    }

    @Test
    fun `M call the rasterizer exactly once W decompose() { two capture candidates under one host }`() {
        // Given - the shared-draw batching guarantee: repeated View#draw on the same Compose host
        // within one cycle can corrupt a stateful Painter's internal state, so this must never be N calls.
        scene(node(), node())

        // When
        val result = testedPixelDecomposer.decompose(mockHost, request())

        // Then
        val captured = checkNotNull(result)
        assertThat(fakeRasterizer.callCount).isEqualTo(1)
        assertThat(fakeRasterizer.lastRegions).hasSize(2)
        assertThat(captured.wireframes).hasSize(2)
    }

    @Test
    fun `M emit a placeholder without registering a capture W decompose() { privacy denies }`(
        @StringForgery fakeLabel: String
    ) {
        // Given
        scene(node())
        val fakeRegistered = mutableListOf<PendingPixelCapture>()

        // When
        val result = testedPixelDecomposer.decompose(
            mockHost,
            request(
                pixelCapturePlaceholderLabelFor = { _, _ -> fakeLabel },
                pendingPixelCaptureSink = PendingPixelCaptureSink { fakeRegistered += it }
            )
        )

        // Then
        val captured = checkNotNull(result)
        assertThat(fakeRasterizer.callCount).isEqualTo(0)
        assertThat(fakeRegistered).isEmpty()
        val placeholder = captured.wireframes.single() as CapturedWireframe.PrivacyPlaceholder
        assertThat(placeholder.label).isEqualTo(fakeLabel)
    }

    @Test
    fun `M emit a placeholder W decompose() { rasterizer returns null for the region }`() {
        // Given
        scene(node())
        val stubRasterizer = FakeComposeHostCaptureRasterizer { regions -> regions.map { null } }
        val testedDecomposer = GranularComposeDecomposer(
            semanticsUtils = mockSemanticsUtils,
            reflectionUtils = mockReflectionUtils,
            isIncompatible = fakeIsIncompatible,
            hostRasterizer = stubRasterizer
        )

        // When
        val result = testedDecomposer.decompose(mockHost, request())

        // Then
        val captured = checkNotNull(result)
        assertThat(captured.wireframes.single()).isInstanceOf(CapturedWireframe.PrivacyPlaceholder::class.java)
    }

    @Test
    fun `M abort before the batched draw W decompose() { shouldContinue denies right before capture }`() {
        // Given - the pre-capture check is the last one before the post-draw re-check, so a policy
        // that denies from that call on proves the draw is skipped without a partial tree.
        scene(node())
        var fakeTotalChecks = 0
        testedPixelDecomposer.decompose(
            mockHost,
            request(shouldContinue = {
                fakeTotalChecks++
                true
            })
        )
        var fakeChecks = 0

        // When
        val result = testedPixelDecomposer.decompose(
            mockHost,
            request(shouldContinue = { ++fakeChecks < fakeTotalChecks - 1 })
        )

        // Then
        assertThat(result).isNull()
        assertThat(fakeRasterizer.callCount).isEqualTo(1)
    }

    @Test
    fun `M discard expired raster output W decompose() { draw consumes deadline }`() {
        // Given
        scene(node())
        var fakeActive = true
        val stubRasterizer = FakeComposeHostCaptureRasterizer { regions ->
            fakeActive = false
            regions.map { mock() }
        }
        val testedDecomposer = GranularComposeDecomposer(
            semanticsUtils = mockSemanticsUtils,
            reflectionUtils = mockReflectionUtils,
            isIncompatible = fakeIsIncompatible,
            hostRasterizer = stubRasterizer
        )
        val fakeRegistered = mutableListOf<PendingPixelCapture>()

        // When
        val result = testedDecomposer.decompose(
            mockHost,
            request(
                shouldContinue = { fakeActive },
                pendingPixelCaptureSink = PendingPixelCaptureSink { fakeRegistered += it }
            )
        )

        // Then
        assertThat(result).isNull()
        assertThat(fakeRegistered).isEmpty()
        assertThat(fakeIsIncompatible.get()).isFalse()
    }

    private companion object {
        const val MIN_CULLING_SIBLINGS = 32
    }
}
