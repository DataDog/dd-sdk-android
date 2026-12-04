/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.util.DisplayMetrics
import android.view.View
import android.view.ViewGroup
import android.widget.CompoundButton
import android.widget.ImageView
import android.widget.TextView
import com.datadog.android.internal.sessionreplay.composition.CapturedBounds
import com.datadog.android.internal.sessionreplay.composition.CapturedWireframe
import com.datadog.android.internal.sessionreplay.composition.RumViewIdentityScope
import com.datadog.android.sessionreplay.ImagePrivacy
import com.datadog.android.sessionreplay.R
import com.datadog.android.sessionreplay.forge.ForgeConfigurator
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedMappingContext
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedViewMapperResult
import com.datadog.android.sessionreplay.internal.composition.mapper.DefaultViewRasterizer
import com.datadog.android.sessionreplay.internal.composition.mapper.ViewRasterizer
import com.datadog.android.sessionreplay.utils.GlobalBounds
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.BoolForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.Mock
import org.mockito.Mockito.mockConstruction
import org.mockito.Mockito.mockStatic
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(ForgeConfigurator::class)
internal class ViewPixelCaptureTest {
    private lateinit var testedMapper: ViewPixelCapture

    private val fakePending = mutableListOf<PendingPixelCapture>()
    private val fakeFactory = DefaultCapturedIdentityFactory(RumViewIdentityScope("view"))
    private val fakeContext = CapturedMappingContext(
        fakeFactory,
        fakeFactory.view(fakeFactory.window("window"), "view"),
        1f,
        bounds = CapturedBounds(0, 0, 100, 50),
        imagePrivacy = ImagePrivacy.MASK_NONE,
        pendingPixelCaptureSink = PendingPixelCaptureSink { fakePending += it }
    )
    private val fakeTransform = ViewTransform(
        floatArrayOf(2f, 0f, 50f, 0f, 2f, 175f, 0f, 0f, 1f),
        GlobalBounds(50, 175, 200, 100)
    )

    @Mock
    lateinit var mockRasterizer: ViewRasterizer

    @BeforeEach
    fun `set up`() {
        testedMapper = ViewPixelCapture(mock(), rasterizer = mockRasterizer, canMaskText = true)
    }

    @Test
    fun `M register the rasterized view for text masking W capture() { unrestricted content }`() {
        // Given
        val stubView = view()
        val mockBitmap: Bitmap = mock()
        whenever(mockRasterizer.rasterize(any())).thenReturn(mockBitmap)

        // When
        val result = testedMapper.capture(stubView, fakeContext)
            as CapturedViewMapperResult.Wireframes

        // Then
        assertThat(result.isTerminal).isTrue()
        assertThat(result.wireframes.single()).isInstanceOf(CapturedWireframe.Pixel::class.java)
        assertThat(fakePending.single().bitmap).isSameAs(mockBitmap)
        assertThat(fakePending.single().skipsTextDetection).isFalse()
    }

    @Test
    fun `M emit a terminal placeholder without drawing W capture() { text cannot be masked }`() {
        // When
        val result = ViewPixelCapture(mock(), rasterizer = mockRasterizer)
            .capture(view(), fakeContext) as CapturedViewMapperResult.Wireframes

        // Then
        assertThat(result.isTerminal).isTrue()
        assertThat(result.wireframes.single()).isInstanceOf(CapturedWireframe.PrivacyPlaceholder::class.java)
        verifyNoInteractions(mockRasterizer)
        assertThat(fakePending).isEmpty()
    }

    @Test
    fun `M emit a terminal placeholder without drawing W captureTransformed() { text cannot be masked }`() {
        // When
        val result = ViewPixelCapture(mock(), rasterizer = mockRasterizer)
            .captureTransformed(view(), fakeContext, fakeTransform, true) as CapturedViewMapperResult.Wireframes

        // Then
        assertThat(result.isTerminal).isTrue()
        assertThat(result.wireframes.single()).isInstanceOf(CapturedWireframe.PrivacyPlaceholder::class.java)
        verifyNoInteractions(mockRasterizer)
        assertThat(fakePending).isEmpty()
    }

    @Test
    fun `M leave the view to the fallback W capture() { hidden or more strictly masked descendant }`(
        @BoolForgery fakeHidden: Boolean
    ) {
        // Given
        val stubParent: ViewGroup = mock()
        val stubResources = resources()
        whenever(stubParent.resources).thenReturn(stubResources)
        whenever(stubParent.width).thenReturn(100)
        whenever(stubParent.height).thenReturn(50)
        val stubChild = view()
        whenever(stubParent.childCount).thenReturn(1)
        whenever(stubParent.getChildAt(0)).thenReturn(stubChild)
        if (fakeHidden) {
            whenever(stubChild.getTag(R.id.datadog_hidden)).thenReturn(true)
        } else {
            whenever(stubChild.getTag(R.id.datadog_image_privacy)).thenReturn(ImagePrivacy.MASK_ALL.name)
        }

        // When
        val result = testedMapper.capture(stubParent, fakeContext)

        // Then
        assertThat(result).isNull()
        verifyNoInteractions(mockRasterizer)
        assertThat(fakePending).isEmpty()
    }

    @Test
    fun `M leave the container to the fallback W capture() { image privacy masks the container }`(forge: Forge) {
        // Given
        val stubParent: ViewGroup = mock()
        val stubResources = resources()
        whenever(stubParent.resources).thenReturn(stubResources)
        whenever(stubParent.width).thenReturn(100)
        whenever(stubParent.height).thenReturn(50)

        // When
        val result = ViewPixelCapture(mock(), rasterizer = mockRasterizer)
            .capture(stubParent, maskedContext(forge))

        // Then
        assertThat(result).isNull()
        verifyNoInteractions(mockRasterizer)
        assertThat(fakePending).isEmpty()
    }

    @Test
    fun `M emit a terminal placeholder W capture() { image privacy masks a leaf view }`(forge: Forge) {
        // When
        val result = ViewPixelCapture(mock(), rasterizer = mockRasterizer)
            .capture(view(), maskedContext(forge)) as CapturedViewMapperResult.Wireframes

        // Then
        assertThat(result.isTerminal).isTrue()
        assertThat(result.wireframes.single()).isInstanceOf(CapturedWireframe.PrivacyPlaceholder::class.java)
        verifyNoInteractions(mockRasterizer)
        assertThat(fakePending).isEmpty()
    }

    @Test
    fun `M register transformed pixels for text masking W capture`() {
        // Given
        val stubView = view()
        val mockBitmap: Bitmap = mock()
        whenever(mockRasterizer.rasterize(any(), any(), any())).thenReturn(mockBitmap)

        // When
        val result = testedMapper.captureTransformed(
            stubView,
            fakeContext,
            fakeTransform,
            true
        ) as CapturedViewMapperResult.Wireframes

        // Then
        assertThat(result.isTerminal).isTrue()
        val fakePixel = result.wireframes.single() as CapturedWireframe.Pixel
        assertThat(fakePixel.bounds.x).isEqualTo(50)
        assertThat(fakePixel.bounds.width).isEqualTo(200)
        assertThat(fakePending.single().wireframeIdentity).isEqualTo(fakePixel.identity)
        assertThat(fakePending.single().bitmap).isSameAs(mockBitmap)
        assertThat(fakePending.single().skipsTextDetection).isFalse()
    }

    @Test
    fun `M mask without drawing W capture under MASK_ALL`() {
        // When
        val result = testedMapper.captureTransformed(
            view(),
            fakeContext.copy(imagePrivacy = ImagePrivacy.MASK_ALL),
            fakeTransform,
            true
        ) as CapturedViewMapperResult.Wireframes

        // Then
        assertThat(result.wireframes.single()).isInstanceOf(CapturedWireframe.PrivacyPlaceholder::class.java)
        assertThat(fakePending).isEmpty()
        verifyNoInteractions(mockRasterizer)
    }

    @Test
    fun `M keep the privacy label W captureTransformed() { image privacy masks a container }`() {
        // Given
        val stubParent: ViewGroup = mock()
        val stubResources = resources()
        whenever(stubParent.resources).thenReturn(stubResources)
        whenever(stubParent.width).thenReturn(100)
        whenever(stubParent.height).thenReturn(50)
        val fakeLargeContext = fakeContext.copy(imagePrivacy = ImagePrivacy.MASK_LARGE_ONLY)

        // When
        val result = testedMapper.captureTransformed(
            stubParent,
            fakeLargeContext,
            fakeTransform,
            true
        ) as CapturedViewMapperResult.Wireframes

        // Then
        assertThat(result.isTerminal).isTrue()
        val fakePlaceholder = result.wireframes.single() as CapturedWireframe.PrivacyPlaceholder
        assertThat(fakePlaceholder.label).isEqualTo("Content Image")
        verifyNoInteractions(mockRasterizer)
        assertThat(fakePending).isEmpty()
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M respect hidden and stronger child privacy W capture subtree`(fakeHidden: Boolean) {
        // Given
        val stubParent: ViewGroup = mock()
        val stubResources = resources()
        whenever(stubParent.resources).thenReturn(stubResources)
        val stubChild = view()
        whenever(stubParent.childCount).thenReturn(1)
        whenever(stubParent.getChildAt(0)).thenReturn(stubChild)
        if (fakeHidden) {
            whenever(stubChild.getTag(R.id.datadog_hidden)).thenReturn(true)
        } else {
            whenever(stubChild.getTag(R.id.datadog_image_privacy)).thenReturn(ImagePrivacy.MASK_ALL.name)
        }

        // When
        val result = testedMapper.captureTransformed(
            stubParent,
            fakeContext,
            fakeTransform,
            true
        ) as CapturedViewMapperResult.Wireframes

        // Then
        assertThat(result.wireframes.single()).isInstanceOf(CapturedWireframe.PrivacyPlaceholder::class.java)
        verifyNoInteractions(mockRasterizer)
        assertThat(fakePending).isEmpty()
    }

    @Test
    fun `M leave a placeholder W captureTransformed() { descendant image is large once scaled }`() {
        // Given
        val stubParent: ViewGroup = mock()
        val stubResources = resources()
        val stubChild = imageView(stubDrawable(intrinsicSizeDp = 10))
        val mockBitmap: Bitmap = mock()
        whenever(stubParent.resources).thenReturn(stubResources)
        whenever(stubChild.parent).thenReturn(stubParent)
        whenever(stubParent.childCount).thenReturn(1)
        whenever(stubParent.getChildAt(0)).thenReturn(stubChild)
        whenever(mockRasterizer.rasterize(any(), any(), any())).thenReturn(mockBitmap)
        val fakeSmallTransform = ViewTransform(fakeTransform.matrix, GlobalBounds(50, 175, 90, 90))
        val fakeLargeContext = fakeContext.copy(imagePrivacy = ImagePrivacy.MASK_LARGE_ONLY)

        // When
        val result = testedMapper.captureTransformed(
            stubParent,
            fakeLargeContext,
            fakeSmallTransform,
            true
        ) as CapturedViewMapperResult.Wireframes

        // Then
        assertThat(result.wireframes.single()).isInstanceOf(CapturedWireframe.PrivacyPlaceholder::class.java)
        verifyNoInteractions(mockRasterizer)
        verify(stubParent, never()).getLocationOnScreen(any())
    }

    @Test
    fun `M not resolve descendant transforms W captureTransformed() { image privacy lets every image through }`() {
        // Given
        val stubParent: ViewGroup = mock()
        val stubResources = resources()
        val stubChild = view()
        val mockBitmap: Bitmap = mock()
        whenever(stubParent.resources).thenReturn(stubResources)
        whenever(stubParent.childCount).thenReturn(1)
        whenever(stubParent.getChildAt(0)).thenReturn(stubChild)
        whenever(mockRasterizer.rasterize(any(), any(), any())).thenReturn(mockBitmap)

        // When
        testedMapper.captureTransformed(stubParent, fakeContext, fakeTransform, true)

        // Then
        verify(stubChild, never()).matrix
    }

    @Test
    fun `M not resolve a hidden descendant W captureTransformed() { image privacy masks large views }`() {
        // Given
        val stubParent: ViewGroup = mock()
        val stubResources = resources()
        val stubChild = view()
        whenever(stubParent.resources).thenReturn(stubResources)
        whenever(stubChild.visibility).thenReturn(View.GONE)
        whenever(stubParent.childCount).thenReturn(1)
        whenever(stubParent.getChildAt(0)).thenReturn(stubChild)
        val fakeSmallTransform = ViewTransform(fakeTransform.matrix, GlobalBounds(50, 175, 90, 90))
        val fakeLargeContext = fakeContext.copy(imagePrivacy = ImagePrivacy.MASK_LARGE_ONLY)

        // When
        testedMapper.captureTransformed(stubParent, fakeLargeContext, fakeSmallTransform, true)

        // Then
        verify(stubChild, never()).matrix
    }

    @Test
    fun `M leave a placeholder W captureTransformed() { descendant transform cannot be resolved }`() {
        // Given
        val stubParent: ViewGroup = mock()
        val stubResources = resources()
        val stubChild = imageView(stubDrawable(intrinsicSizeDp = 10))
        val stubMatrix = matrixOf(1f, 0f, 0f, 0f, 1f, 0f, -0.04f, 0f, 1f)
        val mockBitmap: Bitmap = mock()
        whenever(stubParent.resources).thenReturn(stubResources)
        whenever(stubChild.matrix).thenReturn(stubMatrix)
        whenever(stubParent.childCount).thenReturn(1)
        whenever(stubParent.getChildAt(0)).thenReturn(stubChild)
        whenever(mockRasterizer.rasterize(any(), any(), any())).thenReturn(mockBitmap)
        val fakeSmallTransform = ViewTransform(fakeTransform.matrix, GlobalBounds(50, 175, 90, 90))
        val fakeLargeContext = fakeContext.copy(imagePrivacy = ImagePrivacy.MASK_LARGE_ONLY)

        // When
        val result = testedMapper.captureTransformed(
            stubParent,
            fakeLargeContext,
            fakeSmallTransform,
            true
        ) as CapturedViewMapperResult.Wireframes

        // Then
        assertThat(result.wireframes.single()).isInstanceOf(CapturedWireframe.PrivacyPlaceholder::class.java)
        verifyNoInteractions(mockRasterizer)
    }

    @Test
    fun `M emit a placeholder without drawing W captureTransformed() { view is a composition host }`() {
        // Given
        val mockBitmap: Bitmap = mock()
        whenever(mockRasterizer.rasterize(any(), any(), any())).thenReturn(mockBitmap)
        val fakeHostContext = fakeContext.copy(isCompositionHost = true)

        // When
        val result = testedMapper.captureTransformed(
            view(),
            fakeHostContext,
            fakeTransform,
            true
        ) as CapturedViewMapperResult.Wireframes

        // Then
        assertThat(result.isTerminal).isTrue()
        assertThat(result.wireframes.single()).isInstanceOf(CapturedWireframe.PrivacyPlaceholder::class.java)
        verifyNoInteractions(mockRasterizer)
        assertThat(fakePending).isEmpty()
    }

    @Test
    fun `M emit a placeholder without drawing W captureTransformed() { descendant is a composition host }`() {
        // Given
        val stubParent: ViewGroup = mock()
        val stubResources = resources()
        val stubHost = view()
        val mockBitmap: Bitmap = mock()
        whenever(stubParent.resources).thenReturn(stubResources)
        whenever(stubParent.childCount).thenReturn(1)
        whenever(stubParent.getChildAt(0)).thenReturn(stubHost)
        whenever(mockRasterizer.rasterize(any(), any(), any())).thenReturn(mockBitmap)

        // When
        val result = testedMapper.captureTransformed(
            stubParent,
            fakeContext,
            fakeTransform,
            true,
            isCompositionHost = { it === stubHost }
        ) as CapturedViewMapperResult.Wireframes

        // Then
        assertThat(result.isTerminal).isTrue()
        assertThat(result.wireframes.single()).isInstanceOf(CapturedWireframe.PrivacyPlaceholder::class.java)
        verifyNoInteractions(mockRasterizer)
        assertThat(fakePending).isEmpty()
    }

    @Test
    fun `M place the placeholder at the view W captureTransformed() { parent does not clip, text cannot be masked }`() {
        // Given
        val stubView = viewInWindow()

        // When
        val result = ViewPixelCapture(mock(), rasterizer = mockRasterizer)
            .captureTransformed(stubView, fakeContext, fakeTransform, false) as CapturedViewMapperResult.Wireframes

        // Then
        val fakePlaceholder = result.wireframes.single() as CapturedWireframe.PrivacyPlaceholder
        assertThat(fakePlaceholder.bounds).isEqualTo(CapturedBounds(50, 175, 200, 100))
        verifyNoInteractions(mockRasterizer)
    }

    @Test
    fun `M resolve a descendant from the root W captureTransformed() { no ancestor transform was needed }`() {
        // Given
        val stubRoot: ViewGroup = mock()
        val stubMiddle: ViewGroup = mock()
        val stubResources = resources()
        val stubChild = imageView(stubDrawable(intrinsicSizeDp = 10))
        val mockBitmap: Bitmap = mock()
        whenever(stubRoot.resources).thenReturn(stubResources)
        whenever(stubRoot.childCount).thenReturn(1)
        whenever(stubRoot.getChildAt(0)).thenReturn(stubMiddle)
        whenever(stubMiddle.parent).thenReturn(stubRoot)
        whenever(stubMiddle.childCount).thenReturn(1)
        whenever(stubMiddle.getChildAt(0)).thenReturn(stubChild)
        whenever(stubChild.parent).thenReturn(stubMiddle)
        whenever(stubChild.getTag(R.id.datadog_image_privacy)).thenReturn(ImagePrivacy.MASK_LARGE_ONLY.name)
        whenever(mockRasterizer.rasterize(any(), any(), any())).thenReturn(mockBitmap)

        // When
        val result = testedMapper.captureTransformed(
            stubRoot,
            fakeContext,
            fakeTransform,
            true
        ) as CapturedViewMapperResult.Wireframes

        // Then
        assertThat(result.wireframes.single()).isInstanceOf(CapturedWireframe.Pixel::class.java)
        verify(stubRoot).getLocationOnScreen(any())
    }

    @Test
    fun `M rasterize only the view W captureTransformed() { parent does not clip, large views masked }`() {
        // Given
        val stubView = viewInWindow()
        val mockBitmap: Bitmap = mock()
        whenever(mockRasterizer.rasterize(any(), any(), any())).thenReturn(mockBitmap)
        val fakeSmallTransform = ViewTransform(fakeTransform.matrix, GlobalBounds(50, 175, 90, 90))
        val fakeLargeContext = fakeContext.copy(imagePrivacy = ImagePrivacy.MASK_LARGE_ONLY)

        // When
        val result = testedMapper.captureTransformed(
            stubView,
            fakeLargeContext,
            fakeSmallTransform,
            false
        ) as CapturedViewMapperResult.Wireframes

        // Then
        val fakePixel = result.wireframes.single() as CapturedWireframe.Pixel
        assertThat(fakePixel.bounds).isEqualTo(CapturedBounds(50, 175, 90, 90))
        assertThat(fakePending.single().bitmap).isSameAs(mockBitmap)
        val fakeRaster = argumentCaptor<ViewTransform>()
        verify(mockRasterizer).rasterize(any(), fakeRaster.capture(), eq(true))
        assertThat(fakeRaster.firstValue.pixelBounds).isEqualTo(GlobalBounds(50, 175, 90, 90))
    }

    @Test
    fun `M retain overflow capture placement W capture without parent clipping`() {
        // Given
        val stubView = viewInWindow()
        val mockBitmap: Bitmap = mock()
        whenever(mockRasterizer.rasterize(any(), any(), any())).thenReturn(mockBitmap)

        // When
        val result = testedMapper.captureTransformed(
            stubView,
            fakeContext,
            fakeTransform,
            false
        ) as CapturedViewMapperResult.Wireframes

        // Then
        assertThat(result.wireframes.single().bounds.width).isEqualTo(1000)
        val fakeRaster = argumentCaptor<ViewTransform>()
        verify(mockRasterizer).rasterize(any(), fakeRaster.capture(), eq(false))
        assertThat(fakeRaster.firstValue.pixelBounds).isEqualTo(GlobalBounds(0, 0, 1000, 800))
    }

    @Test
    fun `M fail closed W rasterization fails`() {
        // When
        val result = testedMapper.captureTransformed(
            view(),
            fakeContext,
            fakeTransform,
            true
        ) as CapturedViewMapperResult.Wireframes

        // Then
        assertThat(result.wireframes.single()).isInstanceOf(CapturedWireframe.PrivacyPlaceholder::class.java)
        assertThat(fakePending).isEmpty()
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `M draw with copied matrix and local clips W rasterize`(fakeClipToBounds: Boolean) {
        // Given
        val stubView = view()
        val fakeClip = Rect(10, 5, 90, 45)
        whenever(stubView.clipBounds).thenReturn(fakeClip)
        whenever(stubView.scrollX).thenReturn(7)
        whenever(stubView.scrollY).thenReturn(9)
        val mockBitmap: Bitmap = mock()
        val testedRasterizer = DefaultViewRasterizer(mock())
        mockStatic(Bitmap::class.java).use { fakeBitmaps ->
            fakeBitmaps.`when`<Bitmap> { Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888) }.thenReturn(mockBitmap)
            mockConstruction(Matrix::class.java).use { fakeMatrices ->
                mockConstruction(Canvas::class.java).use { fakeCanvases ->
                    // When
                    assertThat(
                        testedRasterizer.rasterize(stubView, fakeTransform, fakeClipToBounds)
                    ).isSameAs(mockBitmap)

                    // Then
                    val mockCanvas = fakeCanvases.constructed().single()
                    val mockMatrix = fakeMatrices.constructed().single()
                    verify(mockMatrix).setValues(fakeTransform.matrix)
                    verifyDrawCalls(mockCanvas, mockMatrix, stubView, fakeClip, fakeClipToBounds)
                }
            }
        }
    }

    @Test
    fun `M emit a terminal placeholder without drawing W capture() { image is large by its intrinsic size }`() {
        // Given
        val stubImageView = imageView(stubDrawable(intrinsicSizeDp = 200))

        // When
        val result = testedMapper.capture(stubImageView, smallLargeOnlyContext()) as CapturedViewMapperResult.Wireframes

        // Then
        assertThat(result.isTerminal).isTrue()
        assertThat(result.wireframes.single()).isInstanceOf(CapturedWireframe.PrivacyPlaceholder::class.java)
        verifyNoInteractions(mockRasterizer)
        assertThat(fakePending).isEmpty()
    }

    @Test
    fun `M register the rasterized view W capture() { image is small by its intrinsic size }`() {
        // Given
        val stubImageView = imageView(stubDrawable(intrinsicSizeDp = 20))
        val mockBitmap: Bitmap = mock()
        whenever(mockRasterizer.rasterize(any())).thenReturn(mockBitmap)

        // When
        val result = testedMapper.capture(stubImageView, smallLargeOnlyContext()) as CapturedViewMapperResult.Wireframes

        // Then
        assertThat(result.wireframes.single()).isInstanceOf(CapturedWireframe.Pixel::class.java)
        assertThat(fakePending.single().bitmap).isSameAs(mockBitmap)
    }

    @Test
    fun `M leave the container to the fallback W capture() { descendant image is large by its intrinsic size }`() {
        // Given
        val stubParent: ViewGroup = mock()
        val stubResources = resources()
        val stubChild = imageView(stubDrawable(intrinsicSizeDp = 200))
        whenever(stubParent.resources).thenReturn(stubResources)
        whenever(stubParent.width).thenReturn(50)
        whenever(stubParent.height).thenReturn(50)
        whenever(stubParent.childCount).thenReturn(1)
        whenever(stubParent.getChildAt(0)).thenReturn(stubChild)

        // When
        val result = testedMapper.capture(stubParent, smallLargeOnlyContext())

        // Then
        assertThat(result).isNull()
        verifyNoInteractions(mockRasterizer)
        assertThat(fakePending).isEmpty()
    }

    @Test
    fun `M leave the view to the fallback W capture() { background is large by its intrinsic size }`() {
        // Given
        val stubView = view()
        val stubBackground = stubDrawable(intrinsicSizeDp = 300)
        whenever(stubView.background).thenReturn(stubBackground)

        // When
        val result = testedMapper.capture(stubView, smallLargeOnlyContext())

        // Then
        assertThat(result).isNull()
        verifyNoInteractions(mockRasterizer)
        assertThat(fakePending).isEmpty()
    }

    @Test
    fun `M leave the view to the fallback W capture() { foreground is large by its intrinsic size }`() {
        // Given
        val stubView = view()
        val stubForeground = stubDrawable(intrinsicSizeDp = 300)
        whenever(stubView.foreground).thenReturn(stubForeground)

        // When
        val result = testedMapper.capture(stubView, smallLargeOnlyContext())

        // Then
        assertThat(result).isNull()
        verifyNoInteractions(mockRasterizer)
        assertThat(fakePending).isEmpty()
    }

    @Test
    fun `M leave the container to the fallback W capture() { descendant foreground is large by its intrinsic size }`() {
        // Given
        val stubParent: ViewGroup = mock()
        val stubChild = view()
        val stubForeground = stubDrawable(intrinsicSizeDp = 300)
        val stubResources = resources()
        whenever(stubChild.width).thenReturn(20)
        whenever(stubChild.height).thenReturn(20)
        whenever(stubChild.foreground).thenReturn(stubForeground)
        whenever(stubParent.resources).thenReturn(stubResources)
        whenever(stubParent.width).thenReturn(50)
        whenever(stubParent.height).thenReturn(50)
        whenever(stubParent.childCount).thenReturn(1)
        whenever(stubParent.getChildAt(0)).thenReturn(stubChild)

        // When
        val result = testedMapper.capture(stubParent, smallLargeOnlyContext())

        // Then
        assertThat(result).isNull()
        verifyNoInteractions(mockRasterizer)
        assertThat(fakePending).isEmpty()
    }

    @Test
    fun `M leave the view to the fallback W capture() { compound drawable is large by its intrinsic size }`() {
        // Given
        val stubCompoundDrawable = stubDrawable(intrinsicSizeDp = 300)
        val stubTextView = textView(compoundDrawables = arrayOf(null, null, stubCompoundDrawable, null))

        // When
        val result = testedMapper.capture(stubTextView, smallLargeOnlyContext())

        // Then
        assertThat(result).isNull()
        verifyNoInteractions(mockRasterizer)
        assertThat(fakePending).isEmpty()
    }

    @Test
    fun `M register the rasterized view W capture() { compound drawable is small by its intrinsic size }`() {
        // Given
        val stubCompoundDrawable = stubDrawable(intrinsicSizeDp = 20)
        val stubTextView = textView(compoundDrawables = arrayOf(null, stubCompoundDrawable, null, null))
        val mockBitmap: Bitmap = mock()
        whenever(mockRasterizer.rasterize(any())).thenReturn(mockBitmap)

        // When
        val result = testedMapper.capture(stubTextView, smallLargeOnlyContext()) as CapturedViewMapperResult.Wireframes

        // Then
        assertThat(result.wireframes.single()).isInstanceOf(CapturedWireframe.Pixel::class.java)
        assertThat(fakePending.single().bitmap).isSameAs(mockBitmap)
    }

    @Test
    fun `M leave the container to the fallback W capture() { descendant compound drawable is large by its size }`() {
        // Given
        val stubParent: ViewGroup = mock()
        val stubCompoundDrawable = stubDrawable(intrinsicSizeDp = 300)
        val stubChild = textView(compoundDrawables = arrayOf(stubCompoundDrawable, null, null, null))
        val stubResources = resources()
        whenever(stubParent.resources).thenReturn(stubResources)
        whenever(stubParent.width).thenReturn(50)
        whenever(stubParent.height).thenReturn(50)
        whenever(stubParent.childCount).thenReturn(1)
        whenever(stubParent.getChildAt(0)).thenReturn(stubChild)

        // When
        val result = testedMapper.capture(stubParent, smallLargeOnlyContext())

        // Then
        assertThat(result).isNull()
        verifyNoInteractions(mockRasterizer)
        assertThat(fakePending).isEmpty()
    }

    @Test
    fun `M leave a placeholder W captureTransformed() { compound drawable is large by its intrinsic size }`() {
        // Given
        val stubCompoundDrawable = stubDrawable(intrinsicSizeDp = 300)
        val stubTextView = textView(compoundDrawables = arrayOf(stubCompoundDrawable, null, null, null))
        val mockBitmap: Bitmap = mock()
        whenever(mockRasterizer.rasterize(any(), any(), any())).thenReturn(mockBitmap)
        val fakeSmallTransform = ViewTransform(fakeTransform.matrix, GlobalBounds(50, 175, 90, 90))
        val fakeLargeContext = fakeContext.copy(imagePrivacy = ImagePrivacy.MASK_LARGE_ONLY)

        // When
        val result = testedMapper.captureTransformed(
            stubTextView,
            fakeLargeContext,
            fakeSmallTransform,
            true
        ) as CapturedViewMapperResult.Wireframes

        // Then
        assertThat(result.wireframes.single()).isInstanceOf(CapturedWireframe.PrivacyPlaceholder::class.java)
        verifyNoInteractions(mockRasterizer)
        assertThat(fakePending).isEmpty()
    }

    @Test
    fun `M leave the view to the fallback W capture() { button drawable is large by its intrinsic size }`() {
        // Given
        val stubButtonDrawable = stubDrawable(intrinsicSizeDp = 300)
        val stubButton = compoundButton(buttonDrawable = stubButtonDrawable)

        // When
        val result = testedMapper.capture(stubButton, smallLargeOnlyContext())

        // Then
        assertThat(result).isNull()
        verifyNoInteractions(mockRasterizer)
        assertThat(fakePending).isEmpty()
    }

    @Test
    fun `M register the rasterized view W capture() { button drawable is small by its intrinsic size }`() {
        // Given
        val stubButtonDrawable = stubDrawable(intrinsicSizeDp = 24)
        val stubButton = compoundButton(buttonDrawable = stubButtonDrawable)
        val mockBitmap: Bitmap = mock()
        whenever(mockRasterizer.rasterize(any())).thenReturn(mockBitmap)

        // When
        val result = testedMapper.capture(stubButton, smallLargeOnlyContext()) as CapturedViewMapperResult.Wireframes

        // Then
        assertThat(result.wireframes.single()).isInstanceOf(CapturedWireframe.Pixel::class.java)
        assertThat(fakePending.single().bitmap).isSameAs(mockBitmap)
    }

    private fun verifyDrawCalls(canvas: Canvas, matrix: Matrix, view: View, clip: Rect, clipToBounds: Boolean) {
        inOrder(canvas, view) {
            verify(canvas).translate(-50f, -175f)
            verify(canvas).concat(matrix)
            if (clipToBounds) verify(canvas).clipRect(0, 0, 100, 50)
            verify(canvas).translate(-7f, -9f)
            verify(canvas).clipRect(clip)
            verify(view).draw(canvas)
        }
        if (!clipToBounds) verify(canvas, never()).clipRect(0, 0, 100, 50)
        verify(view, never()).alpha
    }

    private fun maskedContext(forge: Forge): CapturedMappingContext = fakeContext.copy(
        imagePrivacy = forge.anElementFrom(ImagePrivacy.MASK_ALL, ImagePrivacy.MASK_LARGE_ONLY),
        bounds = CapturedBounds(0, 0, 1000, 500)
    )

    private fun matrixOf(vararg values: Float): Matrix {
        val stubMatrix: Matrix = mock()
        whenever(stubMatrix.getValues(any())).thenAnswer {
            values.copyInto(it.getArgument(0))
            null
        }
        return stubMatrix
    }

    private fun view(): View {
        val stubView: View = mock()
        val stubResources = resources()
        whenever(stubView.resources).thenReturn(stubResources)
        whenever(stubView.width).thenReturn(100)
        whenever(stubView.height).thenReturn(50)
        return stubView
    }

    private fun ViewPixelCapture.captureTransformed(
        view: View,
        context: CapturedMappingContext,
        transform: ViewTransform?,
        clipToBounds: Boolean
    ) = captureTransformed(view, context, transform, clipToBounds, isCompositionHost = { false })

    private fun viewInWindow(): View {
        val stubView = view()
        val stubWindow = view()
        whenever(stubWindow.width).thenReturn(1000)
        whenever(stubWindow.height).thenReturn(800)
        whenever(stubView.rootView).thenReturn(stubWindow)
        return stubView
    }

    private fun resources(): Resources {
        val stubResources: Resources = mock()
        whenever(stubResources.displayMetrics).thenReturn(
            DisplayMetrics().apply {
                widthPixels = 1000
                heightPixels = 1000
            }
        )
        return stubResources
    }

    private fun smallLargeOnlyContext(): CapturedMappingContext = fakeContext.copy(
        imagePrivacy = ImagePrivacy.MASK_LARGE_ONLY,
        bounds = CapturedBounds(0, 0, 50, 50)
    )

    private fun stubDrawable(intrinsicSizeDp: Int): Drawable {
        val stubDrawable: Drawable = mock()
        whenever(stubDrawable.intrinsicWidth).thenReturn(intrinsicSizeDp)
        whenever(stubDrawable.intrinsicHeight).thenReturn(intrinsicSizeDp)
        return stubDrawable
    }

    private fun imageView(drawable: Drawable): ImageView {
        val stubImageView: ImageView = mock()
        val stubResources = resources()
        whenever(stubImageView.resources).thenReturn(stubResources)
        whenever(stubImageView.width).thenReturn(50)
        whenever(stubImageView.height).thenReturn(50)
        whenever(stubImageView.drawable).thenReturn(drawable)
        return stubImageView
    }

    private fun textView(compoundDrawables: Array<Drawable?>): TextView {
        val stubTextView: TextView = mock()
        val stubResources = resources()
        whenever(stubTextView.resources).thenReturn(stubResources)
        whenever(stubTextView.width).thenReturn(50)
        whenever(stubTextView.height).thenReturn(50)
        whenever(stubTextView.compoundDrawables).thenReturn(compoundDrawables)
        return stubTextView
    }

    private fun compoundButton(buttonDrawable: Drawable?): CompoundButton {
        val stubButton: CompoundButton = mock()
        val stubResources = resources()
        whenever(stubButton.resources).thenReturn(stubResources)
        whenever(stubButton.width).thenReturn(50)
        whenever(stubButton.height).thenReturn(50)
        whenever(stubButton.compoundDrawables).thenReturn(arrayOf<Drawable?>(null, null, null, null))
        whenever(stubButton.buttonDrawable).thenReturn(buttonDrawable)
        return stubButton
    }
}
