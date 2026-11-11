/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.internal.granular

import android.graphics.Bitmap
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.ModifierInfo
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.unit.Density
import com.datadog.android.internal.sessionreplay.composition.CapturedBounds
import com.datadog.android.internal.sessionreplay.composition.CapturedClip
import com.datadog.android.internal.sessionreplay.composition.CapturedWireframe
import com.datadog.android.internal.sessionreplay.composition.PixelResource
import com.datadog.android.sessionreplay.ImagePrivacy
import com.datadog.android.sessionreplay.compose.internal.data.BitmapInfo
import com.datadog.android.sessionreplay.compose.test.elmyr.SessionReplayComposeForgeConfigurator
import com.datadog.android.sessionreplay.internal.composition.CompositionSourceImageResources
import com.datadog.android.sessionreplay.internal.composition.PendingPixelCapture
import com.datadog.android.sessionreplay.internal.composition.PendingPixelCaptureSink
import com.datadog.android.sessionreplay.internal.composition.PixelCaptureKind
import com.datadog.android.sessionreplay.utils.GlobalBounds
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

@Extensions(ExtendWith(MockitoExtension::class), ExtendWith(ForgeExtension::class))
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(SessionReplayComposeForgeConfigurator::class)
internal class GranularComposeImageTest : GranularComposeTestFixture() {

    @Test
    fun `M crop source images without resizing W decompose() { image scrolls outside viewport }`() {
        // Given
        val fakeLayoutBounds = GlobalBounds(0, 0, 160, 160)
        val stubImage = imageNode(bitmap(100, 100), bounds = fakeLayoutBounds)

        // When
        val fakeImages = listOf(fakeLayoutBounds, GlobalBounds(0, 60, 160, 100), fakeLayoutBounds).map { visible ->
            whenever(mockSemanticsUtils.resolveVisibleBounds(eq(stubImage), any())).thenReturn(visible)
            checkNotNull(testedDecomposer.decompose(mockHost, request())).wireframes.single()
        }

        // Then
        assertThat(fakeImages).allMatch { it is CapturedWireframe.Pixel }
        assertThat(fakeImages.map { it.bounds }).containsOnly(CapturedBounds(0, 0, 160, 160))
        assertThat(fakeImages.map { it.clip?.top }).containsExactly(null, 60L, null)
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M preserve image padding W decompose() { outer semantics and partial clipping }`(fakeMasked: Boolean) {
        // Given
        val stubImage = imageNode(bitmap(100, 100), bounds = GlobalBounds(0, 0, 224, 224))
        whenever(mockSemanticsUtils.resolvePainterBounds(eq(stubImage), any(), any()))
            .thenReturn(GlobalBounds(32, 32, 160, 160))
        whenever(mockSemanticsUtils.resolveVisibleBounds(eq(stubImage), any()))
            .thenReturn(GlobalBounds(0, 64, 224, 160))
        val fakeImagePrivacy = if (fakeMasked) ImagePrivacy.MASK_ALL else ImagePrivacy.MASK_NONE

        // When
        val result = checkNotNull(testedDecomposer.decompose(mockHost, request(imagePrivacy = fakeImagePrivacy)))

        // Then
        val image = result.wireframes.single()
        assertThat(image.bounds).isEqualTo(CapturedBounds(32, 32, 160, 160))
        assertThat(image.clip?.top).isEqualTo(32L)
        assertThat(image.clip?.left).isNull()
        assertThat(result.nodes.single().bounds).isEqualTo(CapturedBounds(0, 0, 224, 224))
    }

    @Test
    fun `M skip the painter W decompose() { image privacy masks every image }`() {
        // Given
        imageNode(bitmap(100, 100))

        // When
        testedDecomposer.decompose(mockHost, request(imagePrivacy = ImagePrivacy.MASK_ALL))

        // Then
        verify(
            mockSemanticsUtils,
            never()
        ).resolveCompositionPainter(any(), any(), anyOrNull(), any(), anyOrNull(), any(), any())
    }

    @Test
    fun `M crop image to painter viewport W decompose() { crop inside padding }`() {
        // Given
        val stubImage = imageNode(bitmap(200, 100), ContentScale.Crop, GlobalBounds(0, 0, 224, 224))
        whenever(mockSemanticsUtils.resolvePainterBounds(eq(stubImage), any(), any()))
            .thenReturn(GlobalBounds(32, 32, 160, 160))

        // When
        val image = checkNotNull(testedDecomposer.decompose(mockHost, request())).wireframes.single()

        // Then
        assertThat(image.bounds).isEqualTo(CapturedBounds(-48, 32, 320, 160))
        assertThat(image.clip?.left).isEqualTo(80L)
        assertThat(image.clip?.right).isEqualTo(80L)
    }

    @ParameterizedTest
    @CsvSource("true,true,16.0", "true,false,0.0", "false,true,0.0")
    fun `M preserve an equivalent rounded background W decompose() { flat wireframes }`(
        fakeClipEnabled: Boolean,
        fakeSameBounds: Boolean,
        fakeExpectedRadius: Double
    ) {
        // Given
        val stubNode = node(bounds = GlobalBounds(0, 0, 100, 40))
        scene(stubNode)
        val stubShape: Shape = mock()
        val stubBackground: Modifier = mock()
        val stubClipInfo: ModifierInfo = mock {
            on { modifier } doReturn FakeGraphicsLayerModifier(mapOf("clip" to fakeClipEnabled, "shape" to stubShape))
        }
        val stubBackgroundInfo: ModifierInfo = mock { on { modifier } doReturn stubBackground }
        val fakeModifiers = listOf(stubClipInfo, stubBackgroundInfo)
        whenever(stubNode.layoutInfo.getModifierInfo()).thenReturn(fakeModifiers)
        whenever(stubNode.layoutInfo.density).thenReturn(Density(1f))
        whenever(mockReflectionUtils.isBackgroundElement(stubBackground)).thenReturn(true)
        whenever(mockSemanticsUtils.resolveModifierBounds(eq(stubNode), eq(stubClipInfo), any()))
            .thenReturn(GlobalBounds(if (fakeSameBounds) 0 else 8, 0, 100, 40))
        whenever(mockSemanticsUtils.resolveBackgroundColor(fakeModifiers)).thenReturn(Color.Black.value.toLong())
        // Drawing modifiers rebuild each background from its own modifier.
        whenever(mockSemanticsUtils.resolveBackgroundColor(listOf(stubBackgroundInfo)))
            .thenReturn(Color.Black.value.toLong())
        whenever(mockSemanticsUtils.resolveCornerRadius(eq(stubShape), any(), any())).thenReturn(16f)

        // When
        val result = checkNotNull(testedDecomposer.decompose(mockHost, request()))

        // Then
        val backgroundShape = result.wireframes.filterIsInstance<CapturedWireframe.Shape>().single()
        assertThat(backgroundShape.style?.cornerRadius ?: 0.0).isEqualTo(fakeExpectedRadius)
    }

    @ParameterizedTest
    @CsvSource(
        "false,true,false",
        "true,true,false",
        "false,false,false",
        "false,true,true",
        "true,true,true",
        "false,false,true"
    )
    fun `M bake equivalent rounded image clips W decompose() { permitted source only }`(
        fakeMasked: Boolean,
        fakeSameBounds: Boolean,
        fakeShared: Boolean
    ) {
        // Given
        val fakeViewport = GlobalBounds(32, 32, 160, 160)
        val stubBitmap = bitmap(200, 100)
        val stubImage = roundedImageNode(
            stubBitmap,
            fakeViewport,
            clipBounds = if (fakeSameBounds) fakeViewport else GlobalBounds(0, 0, 224, 224)
        )
        val mockResources: CompositionSourceImageResources = mock()
        whenever(
            mockSemanticsUtils.resolveCompositionPainter(
                eq(stubImage),
                any(),
                anyOrNull(),
                any(),
                eq(mockResources),
                any(),
                any()
            )
        )
            .doAnswer {
                // Only an unclipped direct copy may reuse an already-resolved source resource.
                assertThat(it.getArgument<(Boolean) -> Boolean>(6).invoke(false)).isEqualTo(!fakeSameBounds)
                BitmapInfo(stubBitmap, false, ContentScale.Crop, isShared = fakeShared)
            }
        val mockClippedBitmap: Bitmap = mock()
        var clips = 0
        val testedDecomposer = decomposer { source, scaled, crop, radius, _ ->
            clips++
            assertThat(source).isSameAs(stubBitmap)
            assertThat(scaled).isEqualTo(GlobalBounds(-48, 32, 320, 160))
            assertThat(crop).isEqualTo(fakeViewport)
            assertThat(radius).isEqualTo(32f)
            mockClippedBitmap
        }
        val captures = mutableListOf<PendingPixelCapture>()

        // When
        val result = testedDecomposer.decompose(
            mockHost,
            request(
                imagePrivacy = if (fakeMasked) ImagePrivacy.MASK_ALL else ImagePrivacy.MASK_NONE,
                pendingPixelCaptureSink = PendingPixelCaptureSink { captures += it },
                sourceImageResources = mockResources
            )
        )

        // Then
        checkNotNull(result)
        assertThat(clips).isEqualTo(if (!fakeMasked && fakeSameBounds) 1 else 0)
        if (fakeMasked) {
            assertThat(captures).isEmpty()
            verify(
                mockSemanticsUtils,
                never()
            ).resolveCompositionPainter(any(), any(), anyOrNull(), any(), anyOrNull(), any(), any())
        } else {
            assertThat(captures.single().kind).isEqualTo(PixelCaptureKind.SOURCE_IMAGE)
            assertThat(captures.single().bitmap).isSameAs(if (fakeSameBounds) mockClippedBitmap else stubBitmap)
            if (fakeSameBounds) {
                assertThat(result.wireframes.single().bounds).isEqualTo(CapturedBounds(32, 32, 160, 160))
            }
            // Recorder-owned shared pixels are never released by the decomposition.
            verify(stubBitmap, times(if (fakeSameBounds && !fakeShared) 1 else 0)).recycle()
        }
    }

    @Test
    fun `M reuse raw source resources W decompose() { rectangular image clip }`() {
        // Given - Compose Image installs clipToBounds, whose equivalent corner radius is zero.
        val fakeViewport = GlobalBounds(0, 0, 160, 160)
        val stubSource = bitmap(200, 100)
        val stubImage = roundedImageNode(stubSource, fakeViewport, clipBounds = fakeViewport, radius = 0f)
        val mockResources: CompositionSourceImageResources = mock()
        whenever(
            mockSemanticsUtils.resolveCompositionPainter(
                eq(stubImage),
                any(),
                anyOrNull(),
                any(),
                eq(mockResources),
                any(),
                any()
            )
        )
            .doAnswer {
                assertThat(it.getArgument<(Boolean) -> Boolean>(6).invoke(false)).isTrue()
                BitmapInfo(stubSource, false, isShared = true, sourceResourceId = "raw-resource")
            }
        val captures = mutableListOf<PendingPixelCapture>()

        // When
        val result = testedDecomposer.decompose(
            mockHost,
            request(
                pendingPixelCaptureSink = PendingPixelCaptureSink { captures += it },
                sourceImageResources = mockResources
            )
        )

        // Then
        val pixel = checkNotNull(result).wireframes.single() as CapturedWireframe.Pixel
        assertThat(pixel.resource).isEqualTo(PixelResource.Resolved("raw-resource", "image/webp"))
        assertThat(captures).isEmpty()
        verify(stubSource, never()).copy(any(), any())
    }

    @Test
    fun `M rebuild geometry for resolved source images without pending pixels W decompose()`() {
        // Given
        val stubSource = bitmap(200, 100)
        val stubImage = imageNode(stubSource, ContentScale.Crop, GlobalBounds(0, 0, 224, 224))
        val mockResources: CompositionSourceImageResources = mock()
        whenever(
            mockSemanticsUtils.resolveCompositionPainter(
                eq(stubImage),
                any(),
                anyOrNull(),
                any(),
                eq(mockResources),
                any(),
                any()
            )
        )
            .thenReturn(
                BitmapInfo(stubSource, false, ContentScale.Crop, isShared = true, sourceResourceId = "resolved")
            )
        whenever(mockSemanticsUtils.resolvePainterBounds(eq(stubImage), any(), any()))
            .thenReturn(GlobalBounds(32, 32, 160, 160))
        whenever(mockSemanticsUtils.resolveVisibleBounds(eq(stubImage), any()))
            .thenReturn(GlobalBounds(0, 64, 224, 160))
        val captures = mutableListOf<PendingPixelCapture>()

        // When
        val result = testedDecomposer.decompose(
            mockHost,
            request(
                pendingPixelCaptureSink = PendingPixelCaptureSink { captures += it },
                sourceImageResources = mockResources
            )
        )

        // Then
        val pixel = checkNotNull(result).wireframes.single() as CapturedWireframe.Pixel
        assertThat(pixel.resource).isEqualTo(PixelResource.Resolved("resolved", "image/webp"))
        assertThat(pixel.bounds).isEqualTo(CapturedBounds(-48, 32, 320, 160))
        assertThat(pixel.clip).isEqualTo(CapturedClip(top = 32, right = 80, left = 80))
        assertThat(captures).isEmpty()
        verify(stubSource, never()).recycle()
        verify(stubSource, never()).copy(any(), any())
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M apply image privacy before reuse W decompose()`(fakeMaskAll: Boolean) {
        // Given
        val stubSource = bitmap(100, 100)
        val stubImage = imageNode(stubSource)
        val mockResources: CompositionSourceImageResources = mock()
        whenever(
            mockSemanticsUtils.resolveCompositionPainter(
                eq(stubImage),
                any(),
                anyOrNull(),
                any(),
                eq(mockResources),
                any(),
                any()
            )
        )
            .doAnswer {
                // A contextual image is rejected before its source pixels are read.
                val canCapture = it.getArgument<(Boolean) -> Boolean>(5)
                if (canCapture(true)) BitmapInfo(stubSource, true, isShared = true) else null
            }
        val captures = mutableListOf<PendingPixelCapture>()

        // When
        val result = testedDecomposer.decompose(
            mockHost,
            request(
                imagePrivacy = if (fakeMaskAll) ImagePrivacy.MASK_ALL else ImagePrivacy.MASK_LARGE_ONLY,
                pendingPixelCaptureSink = PendingPixelCaptureSink { captures += it },
                sourceImageResources = mockResources
            )
        )

        // Then
        assertThat(checkNotNull(result).wireframes.single())
            .isInstanceOf(CapturedWireframe.PrivacyPlaceholder::class.java)
        assertThat(captures).isEmpty()
        verifyNoInteractions(mockResources)
        if (fakeMaskAll) {
            verify(
                mockSemanticsUtils,
                never()
            ).resolveCompositionPainter(any(), any(), anyOrNull(), any(), anyOrNull(), any(), any())
        }
    }

    @Test
    fun `M recycle the source copy W decompose() { rounded clipping fails }`() {
        // Given
        val fakeViewport = GlobalBounds(32, 32, 160, 160)
        val stubBitmap = bitmap(200, 100)
        roundedImageNode(stubBitmap, fakeViewport, clipBounds = fakeViewport)
        val fakeFailure = IllegalStateException("simulated clipping failure")
        val testedDecomposer = decomposer { _, _, _, _, _ -> throw fakeFailure }
        val captures = mutableListOf<PendingPixelCapture>()

        // When + Then
        assertThatThrownBy {
            testedDecomposer.decompose(
                mockHost,
                request(
                    pendingPixelCaptureSink = PendingPixelCaptureSink {
                        captures +=
                            it
                    }
                )
            )
        }.isSameAs(fakeFailure)
        verify(stubBitmap).recycle()
        assertThat(captures).isEmpty()
    }

    private fun roundedImageNode(
        bitmap: Bitmap,
        viewport: GlobalBounds,
        clipBounds: GlobalBounds,
        radius: Float = 32f
    ): SemanticsNode {
        val stubImage = imageNode(bitmap, ContentScale.Crop, viewport)
        val stubShape: Shape = mock()
        val stubClipInfo: ModifierInfo = mock {
            on { modifier } doReturn FakeGraphicsLayerModifier(mapOf("clip" to true, "shape" to stubShape))
        }
        val stubPainter: Modifier = mock()
        val stubPainterInfo: ModifierInfo = mock { on { modifier } doReturn stubPainter }
        whenever(stubImage.layoutInfo.getModifierInfo()).thenReturn(listOf(stubClipInfo, stubPainterInfo))
        whenever(stubImage.layoutInfo.density).thenReturn(Density(1f))
        whenever(mockReflectionUtils.isImagePainterModifier(stubPainter)).thenReturn(true)
        whenever(
            mockSemanticsUtils.resolveModifierBounds(eq(stubImage), eq(stubClipInfo), any())
        ).thenReturn(clipBounds)
        whenever(mockSemanticsUtils.resolveCornerRadius(eq(stubShape), any(), any())).thenReturn(radius)
        return stubImage
    }

    private fun decomposer(sourceImageClipper: ComposeSourceImageClipper) = GranularComposeDecomposer(
        semanticsUtils = mockSemanticsUtils,
        reflectionUtils = mockReflectionUtils,
        isIncompatible = fakeIsIncompatible,
        sourceImageClipper = sourceImageClipper
    )

    private fun imageNode(
        bitmap: Bitmap,
        contentScale: ContentScale? = null,
        bounds: GlobalBounds = GlobalBounds(10, 20, 30, 40)
    ): SemanticsNode {
        val stubImage = node(bounds = bounds)
        scene(stubImage)
        whenever(mockSemanticsUtils.isImage(stubImage)).thenReturn(true)
        whenever(
            mockSemanticsUtils.resolveCompositionPainter(
                eq(stubImage),
                any(),
                anyOrNull(),
                any(),
                anyOrNull(),
                any(),
                any()
            )
        )
            .thenReturn(BitmapInfo(bitmap, false, contentScale))
        return stubImage
    }

    private fun bitmap(width: Int, height: Int): Bitmap = mock {
        on { this.width } doReturn width
        on { this.height } doReturn height
    }
}
