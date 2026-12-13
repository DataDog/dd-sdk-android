/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.internal.granular

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.DrawModifier
import androidx.compose.ui.layout.ModifierInfo
import com.datadog.android.internal.sessionreplay.composition.CapturedBounds
import com.datadog.android.internal.sessionreplay.composition.CapturedClip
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
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.Mockito.mockConstruction
import org.mockito.Mockito.mockStatic
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import androidx.compose.ui.geometry.Rect as ComposeRect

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
    fun `M leave the region undrawn and give it a placeholder W decompose() { detector refuses the crop size }`() {
        // Given
        val stubDrawing = drawingEffectNode()
        scene(stubDrawing)
        whenever(stubDrawing.boundsInRoot).thenReturn(ComposeRect(40f, 100f, 440f, 500f))
        whenever(mockHost.width).thenReturn(1080)
        whenever(mockHost.height).thenReturn(2640)
        val fakeCaptures = mutableListOf<PendingPixelCapture>()
        val fakeAsked = mutableListOf<Pair<Int, Int>>()

        // When
        val result = testedPixelDecomposer.decompose(
            mockHost,
            request(
                canDetectPixelCaptureSize = { widthPx, heightPx ->
                    fakeAsked += widthPx to heightPx
                    false
                },
                pendingPixelCaptureSink = PendingPixelCaptureSink { fakeCaptures += it }
            )
        )

        // Then
        val captured = checkNotNull(result)
        val placeholder = captured.wireframes.single() as CapturedWireframe.PrivacyPlaceholder
        assertThat(placeholder.label).isEqualTo("Image")
        assertThat(placeholder.bounds).isEqualTo(captured.nodes.single().bounds)
        assertThat(fakeAsked).containsExactly(400 to 400)
        assertThat(fakeRasterizer.callCount).isZero()
        assertThat(fakeCaptures).isEmpty()
    }

    @Test
    fun `M ask for the size of the padded crop W decompose() { region shorter than the minimum image height }`() {
        // Given
        val stubDrawing = drawingEffectNode()
        scene(stubDrawing)
        whenever(stubDrawing.boundsInRoot).thenReturn(ComposeRect(0f, 0f, 100f, 10f))
        whenever(mockHost.width).thenReturn(1080)
        whenever(mockHost.height).thenReturn(2640)
        val fakeAsked = mutableListOf<Pair<Int, Int>>()

        // When
        testedPixelDecomposer.decompose(
            mockHost,
            request(
                canDetectPixelCaptureSize = { widthPx, heightPx ->
                    fakeAsked += widthPx to heightPx
                    true
                }
            )
        )

        // Then
        assertThat(fakeAsked).containsExactly(100 to 40)
    }

    @Test
    fun `M draw only the regions that the detector takes W decompose() { one of two crop sizes refused }`() {
        // Given
        val stubSmall = drawingEffectNode()
        val stubLarge = drawingEffectNode()
        scene(stubSmall, stubLarge)
        whenever(stubSmall.boundsInRoot).thenReturn(ComposeRect(0f, 0f, 100f, 100f))
        whenever(stubLarge.boundsInRoot).thenReturn(ComposeRect(0f, 200f, 800f, 700f))
        whenever(mockHost.width).thenReturn(1080)
        whenever(mockHost.height).thenReturn(2640)

        // When
        val result = testedPixelDecomposer.decompose(
            mockHost,
            request(canDetectPixelCaptureSize = { widthPx, heightPx -> widthPx * heightPx <= SMALL_CROP_PIXELS })
        )

        // Then
        val captured = checkNotNull(result)
        assertThat(fakeRasterizer.lastRegions).containsExactly(Rect(0, 0, 100, 100))
        assertThat(captured.wireframes[0]).isInstanceOf(CapturedWireframe.Pixel::class.java)
        val placeholder = captured.wireframes[1] as CapturedWireframe.PrivacyPlaceholder
        assertThat(placeholder.label).isEqualTo("Image")
        assertThat(captured.wireframes).hasSize(2)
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

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M register a pending capture W decompose() { childless leaf without a resolvable shape }`(
        fakeUnresolvedBackground: Boolean
    ) {
        // Given - node() is childless, without text or a resolvable background.
        val stubLeaf = node()
        if (fakeUnresolvedBackground) {
            val stubBackground: Modifier = mock()
            val stubBackgroundInfo: ModifierInfo = mock { on { modifier } doReturn stubBackground }
            whenever(stubLeaf.layoutInfo.getModifierInfo()).thenReturn(listOf(stubBackgroundInfo))
            whenever(mockReflectionUtils.isBackgroundElement(stubBackground)).thenReturn(true)
        }
        scene(stubLeaf)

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
        const val SMALL_CROP_PIXELS = 10_000
    }

    @ParameterizedTest
    @CsvSource("508,5,194,2", "736,27,280,10", "508,1,194,1")
    fun `M preserve visible crop geometry W decompose() { fractional density and thin captures }`(
        fakeTop: Int,
        fakeHeight: Int,
        fakeExpectedY: Long,
        fakeExpectedHeight: Long
    ) {
        // Given - the emulator's divider geometry; semantic bounds deliberately describe a different box.
        val stubNode = drawingEffectNode()
        scene(stubNode)
        whenever(stubNode.boundsInRoot)
            .thenReturn(ComposeRect(42f, fakeTop.toFloat(), 1038f, (fakeTop + fakeHeight).toFloat()))

        // When
        val result = testedPixelDecomposer.decompose(mockHost, request(screenDensity = 2.625f))

        // Then
        val captured = checkNotNull(result)
        val pixel = captured.wireframes.single() as CapturedWireframe.Pixel
        assertThat(fakeRasterizer.lastRegions).containsExactly(Rect(42, fakeTop, 1038, fakeTop + fakeHeight))
        assertThat(pixel.bounds).isEqualTo(CapturedBounds(16, fakeExpectedY, 379, fakeExpectedHeight))
        assertThat(captured.nodes.single().bounds).isEqualTo(pixel.bounds)
    }

    @Test
    fun `M add the raw host offset before rounding W decompose() { pixel crop }`() {
        // Given - truncating the host offset before adding it would lose a dp.
        val stubNode = node()
        scene(stubNode)
        whenever(stubNode.boundsInRoot).thenReturn(ComposeRect(2f, 2f, 12f, 12f))
        doAnswer { invocation ->
            val offset = invocation.getArgument<IntArray>(0)
            offset[0] = 2
            offset[1] = 2
            null
        }.whenever(mockHost).getLocationOnScreen(any())

        // When
        val result = testedPixelDecomposer.decompose(mockHost, request(screenDensity = 2.625f))

        // Then
        assertThat(checkNotNull(result).wireframes.single().bounds).isEqualTo(CapturedBounds(2, 2, 4, 4))
    }

    @ParameterizedTest
    @CsvSource("5,2,16,40", "27,10,20,54")
    fun `M register padded resource and retain original layer W decompose() { thin drawing }`(
        fakeHeightPx: Int,
        fakeHeightDp: Long,
        fakePaddedHeightDp: Long,
        fakePaddedHeightPx: Int
    ) {
        // Given
        val stubNode = drawingEffectNode()
        scene(stubNode)
        whenever(stubNode.boundsInRoot).thenReturn(ComposeRect(42f, 508f, 1038f, (508 + fakeHeightPx).toFloat()))
        val stubSource: Bitmap = mock {
            on { width } doReturn 996
            on { height } doReturn fakeHeightPx
        }
        val mockPadded: Bitmap = mock()
        val testedThinDecomposer = GranularComposeDecomposer(
            semanticsUtils = mockSemanticsUtils,
            reflectionUtils = mockReflectionUtils,
            isIncompatible = fakeIsIncompatible,
            hostRasterizer = FakeComposeHostCaptureRasterizer { listOf(stubSource) }
        )
        val registered = mutableListOf<PendingPixelCapture>()
        mockStatic(Bitmap::class.java).use { factory ->
            factory.`when`<Bitmap> {
                Bitmap.createBitmap(996, fakePaddedHeightPx, Bitmap.Config.ARGB_8888)
            }.thenReturn(mockPadded)
            mockConstruction(Canvas::class.java).use { _ ->
                // When
                val result = testedThinDecomposer.decompose(
                    mockHost,
                    request(
                        screenDensity = 2.625f,
                        pendingPixelCaptureSink = PendingPixelCaptureSink { registered += it }
                    )
                )

                // Then
                val captured = checkNotNull(result)
                val pixel = captured.wireframes.single() as CapturedWireframe.Pixel
                assertThat(pixel.bounds).isEqualTo(CapturedBounds(16, 194, 379, fakePaddedHeightDp))
                assertThat(pixel.clip).isEqualTo(CapturedClip(bottom = fakePaddedHeightDp - fakeHeightDp))
                assertThat(captured.nodes.single().bounds).isEqualTo(CapturedBounds(16, 194, 379, fakeHeightDp))
                val capture = registered.single()
                assertThat(capture.bitmap).isSameAs(mockPadded)
                assertThat(capture.skipsTextDetection).isFalse()
                verify(stubSource).recycle()
                verify(mockPadded, never()).recycle()
            }
        }
    }

    @ParameterizedTest
    @CsvSource("5,2,16", "27,10,20", "48,18,18")
    fun `M preserve placeholder geometry without drawing W decompose() { mixed pixels unavailable }`(
        fakeHeightPx: Int,
        fakeHeightDp: Long,
        fakePaddedHeight: Long
    ) {
        // Given
        val stubDrawing = drawingEffectNode()
        scene(stubDrawing)
        whenever(stubDrawing.boundsInRoot).thenReturn(ComposeRect(42f, 508f, 1038f, (508 + fakeHeightPx).toFloat()))
        whenever(mockHost.width).thenReturn(1080)
        whenever(mockHost.height).thenReturn(2640)
        val captures = mutableListOf<PendingPixelCapture>()
        mockStatic(Bitmap::class.java).use { bitmaps ->
            // When
            val result = testedPixelDecomposer.decompose(
                mockHost,
                request(
                    screenDensity = 2.625f,
                    unclassifiedPixelCaptureUnavailableLabel = "Image",
                    pendingPixelCaptureSink = PendingPixelCaptureSink { captures += it }
                )
            )

            // Then
            val captured = checkNotNull(result)
            val placeholder = captured.wireframes.single() as CapturedWireframe.PrivacyPlaceholder
            assertThat(placeholder.label).isEqualTo("Image")
            assertThat(placeholder.bounds).isEqualTo(CapturedBounds(16, 194, 379, fakePaddedHeight))
            assertThat(placeholder.clip).isEqualTo(
                if (fakePaddedHeight > fakeHeightDp) CapturedClip(bottom = fakePaddedHeight - fakeHeightDp) else null
            )
            assertThat(captured.nodes.single().bounds).isEqualTo(CapturedBounds(16, 194, 379, fakeHeightDp))
            assertThat(captured.nodes.single().children.single().identity).isEqualTo(placeholder.identity)
            assertThat(fakeRasterizer.callCount).isZero()
            assertThat(captures).isEmpty()
            bitmaps.verifyNoInteractions()
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M retain unavailable content fallback W decompose() { empty or outside host }`(fakeOutside: Boolean) {
        // Given
        val stubLeaf = node()
        scene(stubLeaf)
        whenever(stubLeaf.boundsInRoot).thenReturn(
            if (fakeOutside) ComposeRect(1081f, 0f, 1100f, 10f) else ComposeRect(0f, 0f, 10f, 10f)
        )
        whenever(mockHost.width).thenReturn(if (fakeOutside) 1080 else 0)
        whenever(mockHost.height).thenReturn(if (fakeOutside) 2640 else 0)

        // When
        val result = testedPixelDecomposer.decompose(
            mockHost,
            request(unclassifiedPixelCaptureUnavailableLabel = "Image")
        )

        // Then
        val placeholder = checkNotNull(result).wireframes.single() as CapturedWireframe.PrivacyPlaceholder
        assertThat(placeholder.label).isEqualTo("Content")
        assertThat(placeholder.clip).isNull()
        assertThat(fakeRasterizer.callCount).isZero()
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M retain privacy decisions W decompose() { mixed pixels unavailable and protected sibling }`(
        fakeOverlap: Boolean
    ) {
        // Given
        val stubDrawing = node()
        whenever(stubDrawing.boundsInRoot).thenReturn(ComposeRect(0f, 0f, 20f, 20f))
        val stubProtected = node(bounds = GlobalBounds(if (fakeOverlap) 0L else 20L, 0, 20, 10))
        scene(stubDrawing, stubProtected)
        whenever(mockHost.width).thenReturn(1080)
        whenever(mockHost.height).thenReturn(2640)

        // When
        val result = testedPixelDecomposer.decompose(
            mockHost,
            request(
                unclassifiedPixelCaptureUnavailableLabel = "Image",
                pixelCapturePlaceholderLabelFor = { _, bounds -> if (bounds.width == 20L) "Private" else null }
            )
        )

        // Then
        assertThat(checkNotNull(result).wireframes.filterIsInstance<CapturedWireframe.PrivacyPlaceholder>())
            .extracting<String> { it.label }
            .containsExactlyInAnyOrder("Private", if (fakeOverlap) "Content" else "Image")
        assertThat(fakeRasterizer.callCount).isZero()
    }
}
