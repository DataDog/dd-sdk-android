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
import android.graphics.Outline
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.util.DisplayMetrics
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.CompoundButton
import android.widget.ImageView
import android.widget.TextView
import com.datadog.android.internal.sessionreplay.composition.CapturedBounds
import com.datadog.android.internal.sessionreplay.composition.CapturedWireframe
import com.datadog.android.internal.sessionreplay.composition.RumViewIdentityScope
import com.datadog.android.internal.system.BuildSdkVersionProvider
import com.datadog.android.sessionreplay.ImagePrivacy
import com.datadog.android.sessionreplay.R
import com.datadog.android.sessionreplay.TextAndInputPrivacy
import com.datadog.android.sessionreplay.forge.ForgeConfigurator
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedMappingContext
import com.datadog.android.sessionreplay.internal.composition.mapper.CapturedViewMapperResult
import com.datadog.android.sessionreplay.internal.composition.mapper.DefaultViewRasterizer
import com.datadog.android.sessionreplay.internal.composition.mapper.PixelCaptureEligibility
import com.datadog.android.sessionreplay.internal.composition.mapper.ViewRasterizer
import com.datadog.android.sessionreplay.utils.GlobalBounds
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.BoolForgery
import fr.xgouchet.elmyr.annotation.FloatForgery
import fr.xgouchet.elmyr.annotation.IntForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.MockedConstruction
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

    @Mock
    lateinit var mockDecoration: Drawable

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
        assertThat(fakePending.single().failure).isEqualTo(PixelFailure.PLACEHOLDER)
        assertThat(fakePending.single().placeholderBounds).isNull()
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
    fun `M emit a terminal placeholder without drawing W capture() { the detector cannot take the raster size }`() {
        // Given
        val sizesAsked = mutableListOf<Pair<Int, Int>>()
        val testedCapture = ViewPixelCapture(mock(), rasterizer = mockRasterizer, canMaskText = true) { width, height ->
            sizesAsked += width to height
            false
        }

        // When
        val result = testedCapture.capture(view(), fakeContext) as CapturedViewMapperResult.Wireframes

        // Then
        assertThat(result.isTerminal).isTrue()
        assertThat(result.wireframes.single()).isInstanceOf(CapturedWireframe.PrivacyPlaceholder::class.java)
        assertThat(sizesAsked).containsExactly(100 to 50)
        verifyNoInteractions(mockRasterizer)
        assertThat(fakePending).isEmpty()
    }

    @Test
    fun `M emit a terminal placeholder without drawing W captureTransformed() { the detector cannot take the size }`() {
        // Given
        val sizesAsked = mutableListOf<Pair<Int, Int>>()
        val testedCapture = ViewPixelCapture(mock(), rasterizer = mockRasterizer, canMaskText = true) { width, height ->
            sizesAsked += width to height
            false
        }

        // When
        val result = testedCapture.captureTransformed(view(), fakeContext, fakeTransform, true)
            as CapturedViewMapperResult.Wireframes

        // Then
        assertThat(result.isTerminal).isTrue()
        assertThat(result.wireframes.single()).isInstanceOf(CapturedWireframe.PrivacyPlaceholder::class.java)
        assertThat(sizesAsked).containsExactly(200 to 100)
        verifyNoInteractions(mockRasterizer)
        assertThat(fakePending).isEmpty()
    }

    @Test
    fun `M omit the decoration without drawing W captureDecoration() { the detector cannot take the size }`() {
        // Given
        var draws = 0
        val testedCapture = ViewPixelCapture(mock(), rasterizer = mockRasterizer, canMaskText = true) { _, _ ->
            false
        }

        // When
        val result = testedCapture.captureDecoration(view(), mock(), fakeContext, paintsViewContent = false) {
            draws++
            mock()
        }

        // Then
        assertThat(result).isNull()
        assertThat(draws).isEqualTo(0)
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
    fun `M skip drawing W captureDecoration() { large image, MASK_LARGE_ONLY }`(
        @IntForgery(min = 100, max = 2000) fakeLargeSide: Int
    ) {
        // Given
        val stubView = view()
        val mockBitmap: Bitmap = mock()
        whenever(mockDecoration.intrinsicWidth).thenReturn(fakeLargeSide)
        whenever(mockDecoration.intrinsicHeight).thenReturn(fakeLargeSide)
        var isRasterized = false

        // When
        val result = testedMapper.captureDecoration(
            stubView,
            mockDecoration,
            fakeContext.copy(imagePrivacy = ImagePrivacy.MASK_LARGE_ONLY),
            paintsViewContent = false
        ) {
            isRasterized = true
            mockBitmap
        }

        // Then
        assertThat(result).isNull()
        assertThat(isRasterized).isFalse()
        assertThat(fakePending).isEmpty()
    }

    @Test
    fun `M skip drawing W captureDecoration() { raster budget exhausted }`() {
        // Given
        val stubView = view()
        val mockBitmap: Bitmap = mock()
        var isRasterized = false

        // When
        val result = testedMapper.captureDecoration(
            stubView,
            mockDecoration,
            fakeContext.copy(rasterBudget = PixelRasterBudget(limitBytes = 0)),
            paintsViewContent = false
        ) {
            isRasterized = true
            mockBitmap
        }

        // Then
        assertThat(result).isNull()
        assertThat(isRasterized).isFalse()
        assertThat(fakePending).isEmpty()
    }

    @Test
    fun `M draw only what fits the budget W captureDecoration() { shared across captures }`() {
        // Given: the budget holds exactly one 100 x 50 raster.
        val stubView = view()
        val mockBitmap: Bitmap = mock()
        val fakeBudgetContext = fakeContext.copy(
            rasterBudget = PixelRasterBudget(limitBytes = PixelCaptureEligibility.rasterBytes(100, 50))
        )

        // When
        val first = testedMapper.captureDecoration(
            stubView,
            mockDecoration,
            fakeBudgetContext,
            paintsViewContent = false
        ) {
            mockBitmap
        }
        val second = testedMapper.captureDecoration(
            stubView,
            mockDecoration,
            fakeBudgetContext,
            paintsViewContent = false
        ) {
            mockBitmap
        }

        // Then
        assertThat(first).isInstanceOf(CapturedWireframe.Pixel::class.java)
        assertThat(second).isNull()
        assertThat(fakePending).hasSize(1)
    }

    @Test
    fun `M leave the view to the fallback without drawing W capture() { raster budget exhausted }`() {
        // When
        val result = testedMapper.capture(view(), fakeContext.copy(rasterBudget = PixelRasterBudget(limitBytes = 0)))

        // Then
        assertThat(result).isNull()
        assertThat(fakePending).isEmpty()
        verifyNoInteractions(mockRasterizer)
    }

    @Test
    fun `M free the budget W captureDecoration() { rasterization fails }`() {
        // Given: the budget holds exactly one 100 x 50 raster.
        val stubView = view()
        val mockBitmap: Bitmap = mock()
        val fakeBudgetContext = fakeContext.copy(
            rasterBudget = PixelRasterBudget(limitBytes = PixelCaptureEligibility.rasterBytes(100, 50))
        )

        // When
        val failed = testedMapper.captureDecoration(
            stubView,
            mockDecoration,
            fakeBudgetContext,
            paintsViewContent = false
        ) {
            null
        }
        val retried = testedMapper.captureDecoration(
            stubView,
            mockDecoration,
            fakeBudgetContext,
            paintsViewContent = false
        ) {
            mockBitmap
        }

        // Then
        assertThat(failed).isNull()
        assertThat(retried).isInstanceOf(CapturedWireframe.Pixel::class.java)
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

    @Test
    fun `M leave the container to the fallback W capture() { descendant is hidden }`() {
        // Given
        val stubChild = view()
        whenever(stubChild.getTag(R.id.datadog_hidden)).thenReturn(true)
        val stubParent = container(stubChild)
        val mockBitmap: Bitmap = mock()
        whenever(mockRasterizer.rasterize(any())).thenReturn(mockBitmap)

        // When
        val result = testedMapper.capture(stubParent, fakeContext)

        // Then
        assertThat(result).isNull()
        verifyNoInteractions(mockRasterizer)
        assertThat(fakePending).isEmpty()
    }

    @Test
    fun `M leave the container to the fallback W capture() { descendant masks all images }`() {
        // Given
        val stubChild = view()
        whenever(stubChild.getTag(R.id.datadog_image_privacy)).thenReturn(ImagePrivacy.MASK_ALL.name)
        val stubParent = container(stubChild)
        val mockBitmap: Bitmap = mock()
        whenever(mockRasterizer.rasterize(any())).thenReturn(mockBitmap)

        // When
        val result = testedMapper.capture(stubParent, fakeContext)

        // Then
        assertThat(result).isNull()
        verifyNoInteractions(mockRasterizer)
        assertThat(fakePending).isEmpty()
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
    fun `M emit a placeholder without drawing W captureTransformed() { view is a container }`() {
        // Given
        val stubGroup: ViewGroup = mock()
        val stubResources = resources()
        val mockBitmap: Bitmap = mock()
        whenever(stubGroup.resources).thenReturn(stubResources)
        whenever(mockRasterizer.rasterize(any(), any(), any())).thenReturn(mockBitmap)

        // When
        val result = testedMapper.captureTransformed(
            stubGroup,
            fakeContext,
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
    fun `M mask without drawing W capture subtree { child has a custom mapper }`() {
        // Given: a raster would bypass the masking the custom mapper applies to its view.
        val stubParent: ViewGroup = mock()
        val stubResources = resources()
        whenever(stubParent.resources).thenReturn(stubResources)
        val stubChild = view()
        whenever(stubParent.childCount).thenReturn(1)
        whenever(stubParent.getChildAt(0)).thenReturn(stubChild)
        val fakeCustomContext = fakeContext.copy(hasCustomMapper = { it === stubChild })

        // When
        val result = testedMapper.captureTransformed(
            stubParent,
            fakeCustomContext,
            fakeTransform,
            true
        ) as CapturedViewMapperResult.Wireframes

        // Then
        assertThat(result.wireframes.single()).isInstanceOf(CapturedWireframe.PrivacyPlaceholder::class.java)
        verifyNoInteractions(mockRasterizer)
    }

    @Test
    fun `M leave a placeholder W captureTransformed() { large overlay images cannot be inspected }`() {
        // Given
        val stubView = viewInWindow()
        val fakeSmallTransform = ViewTransform(fakeTransform.matrix, GlobalBounds(50, 175, 90, 90))
        val fakeMaskedContext = fakeContext.copy(imagePrivacy = ImagePrivacy.MASK_LARGE_ONLY)

        // When
        val result = testedMapper.captureTransformed(
            stubView,
            fakeMaskedContext,
            fakeSmallTransform,
            clipToBounds = false
        ) as CapturedViewMapperResult.Wireframes

        // Then
        assertThat(result.isTerminal).isTrue()
        val placeholder = result.wireframes.single() as CapturedWireframe.PrivacyPlaceholder
        assertThat(placeholder.bounds).isEqualTo(CapturedBounds(50, 175, 90, 90))
        assertThat(fakePending).isEmpty()
        verifyNoInteractions(mockRasterizer)
    }

    @Test
    fun `M raster one view size around the view W captureTransformed() { parent does not clip }`() {
        // Given
        val stubView = viewInWindow()
        val mockBitmap: Bitmap = mock()
        whenever(mockRasterizer.rasterize(any(), any(), any())).thenReturn(mockBitmap)
        val fakeInnerTransform = ViewTransform(fakeTransform.matrix, GlobalBounds(400, 300, 100, 50))

        // When
        val result = testedMapper.captureTransformed(
            stubView,
            fakeContext,
            fakeInnerTransform,
            false
        ) as CapturedViewMapperResult.Wireframes

        // Then
        assertThat(result.wireframes.single().bounds).isEqualTo(CapturedBounds(300, 200, 300, 250))
        val fakeRaster = argumentCaptor<ViewTransform>()
        verify(mockRasterizer).rasterize(any(), fakeRaster.capture(), eq(false))
        assertThat(fakeRaster.firstValue.pixelBounds).isEqualTo(GlobalBounds(300, 200, 300, 250))
        assertThat(fakePending.single().placeholderBounds).isEqualTo(CapturedBounds(400, 300, 100, 50))
    }

    @Test
    fun `M raster within the window W captureTransformed() { parent does not clip, view near the edge }`() {
        // Given
        val stubView = viewInWindow()
        val mockBitmap: Bitmap = mock()
        whenever(mockRasterizer.rasterize(any(), any(), any())).thenReturn(mockBitmap)

        // When
        testedMapper.captureTransformed(stubView, fakeContext, fakeTransform, false)

        // Then
        val fakeRaster = argumentCaptor<ViewTransform>()
        verify(mockRasterizer).rasterize(any(), fakeRaster.capture(), eq(false))
        assertThat(fakeRaster.firstValue.pixelBounds).isEqualTo(GlobalBounds(0, 0, 450, 475))
        assertThat(fakePending.single().placeholderBounds).isEqualTo(CapturedBounds(50, 175, 200, 100))
    }

    @Test
    fun `M emit a placeholder without drawing W captureTransformed() { parent does not clip, view outside window }`() {
        // Given
        val stubView = viewInWindow()
        val fakeOutsideTransform = ViewTransform(fakeTransform.matrix, GlobalBounds(-1000, 100, 100, 50))

        // When
        val result = testedMapper.captureTransformed(
            stubView,
            fakeContext,
            fakeOutsideTransform,
            false
        ) as CapturedViewMapperResult.Wireframes

        // Then
        val fakePlaceholder = result.wireframes.single() as CapturedWireframe.PrivacyPlaceholder
        assertThat(fakePlaceholder.bounds).isEqualTo(CapturedBounds(-1000, 100, 100, 50))
        verifyNoInteractions(mockRasterizer)
        assertThat(fakePending).isEmpty()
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
        assertThat(result.isTerminal).isTrue()
        val placeholder = result.wireframes.single() as CapturedWireframe.PrivacyPlaceholder
        assertThat(placeholder.bounds).isEqualTo(CapturedBounds(50, 175, 200, 100))
        assertThat(fakePending).isEmpty()
    }

    @Test
    fun `M draw with copied matrix and local clips W rasterize`(@BoolForgery fakeClipToBounds: Boolean) {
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
    fun `M clip to the rounded outline before drawing W rasterize { view clips to its outline }`(
        @FloatForgery(min = 1f, max = 50f) fakeRadius: Float
    ) {
        // Given
        val mockProvider: ViewOutlineProvider = mock()
        val stubView = outlinedView(mockProvider, fakeClipsToOutline = true)
        whenever(stubView.scrollX).thenReturn(7)
        whenever(stubView.scrollY).thenReturn(9)

        val rectangleArguments = mutableListOf<List<*>>()
        mockConstruction(RectF::class.java) { _, construction ->
            rectangleArguments.add(construction.arguments().toList())
        }.use { rectangles ->
            // When
            rasterizeWith(stubView, fakeAtLeastN = true, fakeRadius) { canvas, paths, outlines ->
                // Then
                assertThat(rectangleArguments).containsExactly(listOf(Rect(10, 5, 90, 45)))
                val mockPath = paths.constructed().single()
                verify(mockProvider).getOutline(stubView, outlines.constructed().single())
                val mockRectangle = rectangles.constructed().single()
                verify(mockPath).addRoundRect(mockRectangle, fakeRadius, fakeRadius, Path.Direction.CW)
                inOrder(canvas, stubView) {
                    verify(canvas).clipPath(mockPath)
                    verify(canvas).translate(-7f, -9f)
                    verify(stubView).draw(canvas)
                }
            }
        }
    }

    @Test
    fun `M draw without reading the outline W rasterize() { outline clipping is disabled }`(
        @BoolForgery fakeAtLeastN: Boolean,
        @FloatForgery(min = 1f, max = 50f) fakeRadius: Float
    ) {
        // Given
        val mockProvider: ViewOutlineProvider = mock()
        val stubView = outlinedView(mockProvider, fakeClipsToOutline = false)

        rasterizeWith(stubView, fakeAtLeastN, fakeRadius) { canvas, _, _ ->
            // Then
            verifyNoInteractions(mockProvider)
            verify(canvas, never()).clipPath(any<Path>())
            verify(stubView).draw(canvas)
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
        val result = testedMapper.capture(stubButton, unmaskedInputContext())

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
        val result = testedMapper.capture(stubButton, unmaskedInputContext()) as CapturedViewMapperResult.Wireframes

        // Then
        assertThat(result.wireframes.single()).isInstanceOf(CapturedWireframe.Pixel::class.java)
        assertThat(fakePending.single().bitmap).isSameAs(mockBitmap)
    }

    private fun verifyDrawCalls(canvas: Canvas, matrix: Matrix, view: View, clip: Rect, clipToBounds: Boolean) {
        inOrder(canvas, view) {
            verify(canvas).translate(-50f, -175f)
            verify(canvas).concat(matrix)
            if (clipToBounds) verify(canvas).clipRect(0, 0, 100, 50)
            verify(canvas).clipRect(clip)
            verify(canvas).translate(-7f, -9f)
            verify(view).draw(canvas)
        }
        if (!clipToBounds) verify(canvas, never()).clipRect(0, 0, 100, 50)
        verify(view, never()).alpha
    }

    private fun outlinedView(provider: ViewOutlineProvider, fakeClipsToOutline: Boolean): View {
        val stubView = view()
        whenever(stubView.clipToOutline).thenReturn(fakeClipsToOutline)
        whenever(stubView.outlineProvider).thenReturn(provider)
        return stubView
    }

    private fun rasterizeWith(
        stubView: View,
        fakeAtLeastN: Boolean,
        fakeRadius: Float,
        verifyDrawing: (Canvas, MockedConstruction<Path>, MockedConstruction<Outline>) -> Unit
    ) {
        val stubBuildSdkVersionProvider: BuildSdkVersionProvider = mock()
        whenever(stubBuildSdkVersionProvider.isAtLeastN).thenReturn(fakeAtLeastN)
        val testedRasterizer = DefaultViewRasterizer(mock(), stubBuildSdkVersionProvider)
        mockStatic(Bitmap::class.java).use { fakeBitmaps ->
            fakeBitmaps.`when`<Bitmap> { Bitmap.createBitmap(100, 50, Bitmap.Config.ARGB_8888) }.thenReturn(mock())
            mockConstruction(Outline::class.java) { mockOutline, _ ->
                whenever(mockOutline.getRect(any())).thenAnswer {
                    it.getArgument<Rect>(0).set(10, 5, 90, 45)
                    true
                }
                whenever(mockOutline.radius).thenReturn(fakeRadius)
            }.use { fakeOutlines ->
                mockConstruction(Path::class.java).use { fakePaths ->
                    mockConstruction(Canvas::class.java).use { fakeCanvases ->
                        assertThat(testedRasterizer.rasterize(stubView)).isNotNull()
                        verifyDrawing(fakeCanvases.constructed().single(), fakePaths, fakeOutlines)
                    }
                }
            }
        }
    }

    private fun maskedContext(forge: Forge): CapturedMappingContext = fakeContext.copy(
        imagePrivacy = forge.anElementFrom(ImagePrivacy.MASK_ALL, ImagePrivacy.MASK_LARGE_ONLY),
        bounds = CapturedBounds(0, 0, 1000, 500)
    )

    private fun view(): View {
        val stubView: View = mock()
        val stubResources = resources()
        whenever(stubView.resources).thenReturn(stubResources)
        whenever(stubView.width).thenReturn(100)
        whenever(stubView.height).thenReturn(50)
        return stubView
    }

    private fun container(stubChild: View): ViewGroup {
        val stubParent: ViewGroup = mock()
        val stubResources = resources()
        whenever(stubParent.resources).thenReturn(stubResources)
        whenever(stubParent.width).thenReturn(100)
        whenever(stubParent.height).thenReturn(50)
        whenever(stubParent.childCount).thenReturn(1)
        whenever(stubParent.getChildAt(0)).thenReturn(stubChild)
        return stubParent
    }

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

    private fun unmaskedInputContext(): CapturedMappingContext =
        smallLargeOnlyContext().copy(textAndInputPrivacy = TextAndInputPrivacy.MASK_SENSITIVE_INPUTS)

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
